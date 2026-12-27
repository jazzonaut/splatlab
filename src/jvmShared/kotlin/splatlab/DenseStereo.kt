package splatlab

import kotlin.math.*

internal fun Photo.patch(i: Int, values: IntArray): Double {
    var sum = 0
    var j = 0
    for (dy in -2..2) for (dx in -2..2) {
        val a = gray[i+dy*width+dx]
        values[j++] = a
        sum += a
    }
    var variance = 0
    for (k in values.indices) {
        val a = 25*values[k]-sum
        values[k] = a
        variance += a*a
    }
    return sqrt(variance/25.0)
}

// Rotate a partner image into the reference orientation once. Parallel
// virtual cameras make a fronto-parallel plane sweep a scaled translation.
private class PartnerView(val id: Int, val ref: Photo, val other: Photo) {
    private val k = ref.frame.intrinsicsPx
    private val offset = ref.pose.rotate(ref.pose.center-other.pose.center,true)
    private val valid = BooleanArray(ref.gray.size)
    private fun native(x: Int,y: Int): Pair<Double,Double>? {
        val ray = ref.pose.rotate(Vec((x-k.cx)/k.fx,(k.cy-y)/k.fy,-1.0))
        return other.frame.intrinsicsPx.project(other.pose.center+ray,other.pose)
    }
    private val image = Photo(ref.sample).also { warped ->
        for (i in warped.gray.indices) {
            val (u,v) = native(i%ref.width,i/ref.width) ?: continue
            if (u < 0 || v < 0 || u >= other.width-1 || v >= other.height-1) continue
            val x = u.toInt()
            val y = v.toInt()
            val j = y*other.width+x
            val a = u-x
            val b = v-y
            val g = other.gray
            warped.gray[i] = ((1-b)*((1-a)*g[j]+a*g[j+1])+
                b*((1-a)*g[j+other.width]+a*g[j+other.width+1])).roundToInt()
            valid[i] = true
        }
    }
    private var dx = 0.0
    private var dy = 0.0
    private var x = 0
    private var y = 0
    fun aim(u: Int,v: Int) {
        x = u
        y = v
        dx = k.fx*offset.x+(x-k.cx)*offset.z
        dy = -k.fy*offset.y+(y-k.cy)*offset.z
    }
    fun disparity(z: Double) = hypot(dx,dy)/max(.01,z-offset.z)
    private fun score(u: Int,v: Int,patch: IntArray,norm: Double): Double {
        val w = ref.width
        if (u !in 2 until w-2 || v !in 2 until ref.height-2) return -1.0
        val p = v*w+u
        if (!valid[p-2*w-2] || !valid[p-2*w+2] || !valid[p+2*w-2] || !valid[p+2*w+2]) return -1.0
        return image.correlation(u,v,patch,norm)
    }
    fun at(z: Double,patch: IntArray,norm: Double): Double {
        if (z-offset.z < .06) return -1.0
        val u = x+dx/(z-offset.z)
        val v = y+dy/(z-offset.z)
        if (u < 2 || v < 2 || u >= ref.width-3 || v >= ref.height-3) return -1.0
        val w = ref.width
        val p = v.toInt()*w+u.toInt()
        if (!valid[p-2*w-2] || !valid[p-2*w+3] || !valid[p+3*w-2] || !valid[p+3*w+3]) return -1.0
        val a = u-u.toInt()
        val b = v-v.toInt()
        val g = image.gray
        var dot = 0.0
        var sum = 0.0
        var square = 0.0
        var j = 0
        for (row in -2..2) for (col in -2..2) {
            val i = p+row*w+col
            val l = (1-b)*((1-a)*g[i]+a*g[i+1])+b*((1-a)*g[i+w]+a*g[i+w+1])
            dot += l*patch[j++]
            sum += l
            square += l*l
        }
        val variance = 25*square-sum*sum
        return if (variance < 10000) -1.0 else dot/(norm*sqrt(variance))
    }
    fun match(z: Double,patch: IntArray,norm: Double): Observation? {
        if (z-offset.z < .06) return null
        val u = (x+dx/(z-offset.z)).roundToInt()
        val v = (y+dy/(z-offset.z)).roundToInt()
        val r = if (ref.width > 400) 8 else 4
        var best = .83
        var bx = -1
        var by = -1
        for (j in v-r..v+r) for (i in u-r..u+r) {
            val s = score(i,j,patch,norm)
            if (s > best) { best = s; bx = i; by = j }
        }
        if (bx < 0) return null
        for (j in v-r..v+r) for (i in u-r..u+r) {
            if ((abs(i-bx)>1 || abs(j-by)>1) && score(i,j,patch,norm) > best-.055) return null
        }
        val (a,b) = native(bx,by) ?: return null
        return Observation(id,a,b)
    }
}

internal class DenseStereo(private val inputs: List<Frame>, private val load: (Int) -> Sample,
                          private val meter: BuildMeter? = null, private val tick: () -> Unit) {
    private val cache = linkedMapOf<Int,Photo>()
    private val originals = mutableSetOf<Int>()
    private val calibrated = inputs.toMutableList()
    private var poses = inputs
    private fun photo(i: Int): Photo {
        cache.remove(i)?.let { cache[i] = it; return it }
        tick()
        if (cache.size >= 5) cache.remove(cache.keys.first())
        val s = load(i)
        if (s.frame.imageSize != inputs[i].imageSize) originals.add(i)
        calibrated[i] = s.frame
        val f = s.frame.copy(scanFromCameraGL=if (poses === inputs) s.frame.scanFromCameraGL else poses[i].scanFromCameraGL)
        return Photo(s.copy(frame=f)).also { cache[i] = it }
    }

    private fun neighbours(i: Int,ref: Photo): List<PartnerView> {
        val p = ref.pose
        val forward = p.rotate(Vec(0.0,0.0,-1.0))
        val candidates = poses.indices.mapNotNull { j ->
            val q = poses[j].scanFromCameraGL
            val separation = (p.center-q.center).norm3()
            val angle = (forward-q.rotate(Vec(0.0,0.0,-1.0))).norm3()
            if (separation !in .014..0.85 || angle > .85) null
            else j to angle+.6*separation+.01*abs(j-i)
        }.sortedBy { it.second }
        val selected = mutableListOf<Int>()
        for ((j,_) in candidates) {
            if (selected.any { (poses[it].scanFromCameraGL.center-poses[j].scanFromCameraGL.center).norm3() < .012 }) continue
            selected.add(j)
            if (selected.size == 3) break
        }
        if (selected.size < 2) return emptyList()
        return selected.map { PartnerView(it,ref,photo(it)) }
    }

    private fun landmarks(): List<Landmark> {
        val tracks = mutableListOf<Landmark>()
        val patch = IntArray(25)
        for (i in inputs.indices) {
            if (i > 0) meter?.advance()
            val ref = photo(i)
            val partners = neighbours(i,ref)
            if (partners.isEmpty()) continue
            val w = ref.width
            val stride = max(4,w/(if (inputs.size > 32) 60 else 145))
            for (y in 3 until ref.height-3 step stride) for (x in 3 until w-3 step stride) {
                val j = y*w+x
                val z = ref.sample.mm[j]*.001
                if (z !in .1..8.0 || ref.sample.confidence[j].toInt() == 0) continue
                val norm = ref.patch(j,patch)
                if (norm < 165) continue
                val obs = mutableListOf(Observation(i,x.toDouble(),y.toDouble()))
                for (other in partners) {
                    other.aim(x,y)
                    other.match(z,patch,norm)?.let(obs::add)
                }
                if (obs.size >= 3) tracks.add(Landmark(ref.frame.intrinsicsPx.unproject(x,y,z,ref.pose),obs))
            }
        }
        meter?.advance()
        return tracks
    }

    val stats: StereoStats
    init {
        val tracks = landmarks()
        val (adjusted,report) = adjustBundle(calibrated.toList(),tracks,tick)
        poses = adjusted
        cache.clear()
        stats = report.copy(originals=originals.size).also { it.cameras = adjusted }
    }

    fun pose(index: Int) = poses[index].scanFromCameraGL

    // Search every textured pixel over a bounded interval in inverse depth.
    // Fallback depth and confidence survive when stereo is underconstrained.
    fun refine(index: Int, onMatch: ((Vec,Int,Double) -> Unit)? = null): Sample {
        val ref = photo(index)
        val s = ref.sample
        val partners = neighbours(index,ref)
        if (partners.size < 2) return s
        val w = ref.width
        val patch = IntArray(25)
        val result = DoubleArray(s.mm.size)
        val scores = DoubleArray(25)
        for (y in 2 until ref.height-2) {
            if (y%16 == 0) tick()
            for (x in 2 until w-2) {
                val j = y*w+x
                val z = s.mm[j]*.001
                if (z !in .1..8.0 || s.confidence[j].toInt() == 0) continue
                val norm = ref.patch(j,patch)
                if (norm < 100) continue
                var baseline = 0.0
                var usable = 0
                for (p in partners) {
                    p.aim(x,y)
                    val d = p.disparity(z)
                    baseline = max(baseline,d)
                    if (d >= 1.5) usable++
                }
                if (usable < 2 || baseline < 4) continue
                val half = ceil(baseline*.16/.7).toInt().coerceIn(2,12)
                var best = .78
                var peak = -1
                for (k in 0..2*half) {
                    val depth = z/(1+.16*(k-half)/half)
                    var a = -1.0
                    var b = -1.0
                    for (n in partners.indices) {
                        val score = partners[n].at(depth,patch,norm)
                        if (score > a) { b = a; a = score } else if (score > b) b = score
                    }
                    val score = if (b < .63) -1.0 else (a+b)*.5
                    scores[k] = score
                    if (score > best || score == best && abs(k-half)<abs(peak-half)) {
                        best = score
                        peak = k
                    }
                }
                if (peak <= 0 || peak >= 2*half) continue
                if ((0..2*half).any { abs(it-peak)*.16*baseline/half > 1.5 && scores[it] > best-.045 }) continue
                result[j] = z/(1+.16*(peak-half)/half)
            }
        }
        val mm = s.mm.copyOf()
        for (j in result.indices) {
            val z = result[j]
            if (z == 0.0) continue
            var count = 0
            var total = 0.0
            for (dy in -1..1) for (dx in -1..1) {
                val d = result[j+dy*w+dx]
                if (abs(d-z) < z*.035) { count++; total += d }
            }
            if (count < 4) continue
            val depth = total/count
            // Below ten pixels of parallax a half-pixel matching error
            // rivals the depth sensor. Fuse by inverse depth uncertainty.
            var disparity = 0.0
            for (p in partners) {
                p.aim(j%w,j/w)
                disparity = max(disparity,p.disparity(depth))
            }
            val weight = disparity*disparity/(disparity*disparity+64)
            mm[j] = (s.mm[j]+weight*(1000*depth-s.mm[j])).roundToInt()
            stats.pixels++
            onMatch?.invoke(ref.frame.intrinsicsPx.unproject(j%w,j/w,depth,ref.pose),s.colors[j],depth)
        }
        return s.copy(mm=mm)
    }
}


/** One graph over independent training depth frames. No validation pixels
 * or duplicate sensor timestamps participate in either optimization. */
internal class SceneStereo(scan: ScanDirectory, excluded: Set<Int>, correction: Vec?,
                           meter: BuildMeter? = null, alignmentEnd: Double = 0.0, tick: () -> Unit) {
    private val ids = scan.frames.indices.filter { i ->
        i !in excluded && scan.frames[i].depth?.let { it.source != "arcore-features" } == true
    }.distinctBy { scan.frames[it].depth!!.timestampNs }
    init { if (ids.size >= 3) meter?.begin("Aligning photos",ids.size,alignmentEnd) }
    private val engine = if (ids.size < 3) null else DenseStereo(ids.map { scan.frames[it] },{ j ->
        val i = ids[j]
        scan.detail(i,scan.read(i).corrected(correction,i,scan.frames.lastIndex))
    },meter,tick)
    val stats get() = engine?.stats
    fun read(index: Int): Sample? {
        val i = ids.indexOf(index)
        return if (i < 0) null else engine?.refine(i)
    }
}
