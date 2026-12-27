package splatlab

import kotlin.math.*

internal enum class BuildQuality(val title: String, val passes: Int, val pixels: Int, val budget: Int) {
    QUICK("Quick",3,960,65536), HIGH("High quality",5,1280,90000), MAXIMUM("Maximum quality",8,1920,131072)
}

internal class RefineStats {
    var edges = 0
    var loops = 0
    var calibrated = 0
    var stereo = 0
    var added = 0
    var split = 0
    var textureSplits = 0
    var pruned = 0
    var selected = 0
    var cameras = emptyList<Frame>()
    var width = 0
    var before = 0.0
    var after = 0.0
    override fun toString() = "edges=$edges loops=$loops calibrated=$calibrated stereo=$stereo added=$added split=$split texture=$textureSplits pruned=$pruned selected=$selected width=$width validation=$before->$after"
}

internal fun Sample.reduced(limit: Int): Sample {
    val (w,h) = frame.imageSize
    if (max(w,h) <= limit) return this
    val scale = limit.toDouble()/max(w,h)
    val width = max(1,(w*scale).roundToInt())
    val height = max(1,(h*scale).roundToInt())
    val sx = width.toDouble()/w
    val sy = height.toDouble()/h
    val k = frame.intrinsicsPx
    val rgb = IntArray(width*height)
    val z = IntArray(if (mm.isEmpty()) 0 else rgb.size)
    val q = ByteArray(z.size)
    for (i in rgb.indices) {
        val x = i%width
        val y = i/width
        val start = x*w/width
        val row = y*h/height
        var r = 0
        var g = 0
        var b = 0
        var n = 0
        for (v in row until (y+1)*h/height) for (u in start until (x+1)*w/width) {
            val c = colors[v*w+u]
            r += c shr 16 and 255
            g += c shr 8 and 255
            b += c and 255
            n++
        }
        rgb[i] = -16777216 or (r/n shl 16) or (g/n shl 8) or (b/n)
        if (z.isNotEmpty()) {
            val p = ((y+.5)/sy).toInt()*w+((x+.5)/sx).toInt()
            z[i] = mm[p]
            q[i] = confidence[p]
        }
    }
    val lens = Lens(k.fx*sx,k.fy*sy,(k.cx+.5)*sx-.5,(k.cy+.5)*sy-.5)
    return Sample(frame.copy(imageSize=listOf(width,height),intrinsicsPx=lens),rgb,z,q)
}

internal fun neighbours(frames: List<Frame>, i: Int, count: Int): List<Int> {
    val p = frames[i].scanFromCameraGL
    val axis = Vec(0.0,0.0,-1.0)
    val forward = p.rotate(axis)
    return frames.indices.mapNotNull { j ->
        val q = frames[j].scanFromCameraGL
        val d = (p.center-q.center).norm3()
        val a = (forward-q.rotate(axis)).norm3()
        if (i == j || a > 1.15 || d > 2.4) null else j to (a+.48*d)
    }.sortedBy { it.second }.take(count).map { it.first }
}

private data class Tie(val a: Vec,val b: Vec,val rgbA: Int,val rgbB: Int)
private data class Link(val i: Int,val j: Int,val ties: List<Tie>,val ratios: DoubleArray)

/** Register revisits as well as temporal neighbours. Corrections live in world
 * coordinates, with independent camera rotations around each optical center. */
internal class ReconstructionGraph(val frames: List<Frame>, private val stats: RefineStats) {
    val gains = Array(frames.size) { DoubleArray(3) { 1.0 } }
    private val poses = frames.map { it.scanFromCameraGL }.toMutableList()

    private fun connect(i: Int,j: Int,a: Photo,b: Photo): Link? {
        val ties = mutableListOf<Tie>()
        val patch = IntArray(25)
        val stride = max(3,a.width/40)
        val radius = max(3,a.width/35)
        for (y in 3 until a.height-3 step stride) for (x in 3 until a.width-3 step stride) {
            val p = y*a.width+x
            val z = a.sample.mm.getOrNull(p) ?: continue
            if (z !in 150..8000 || a.sample.confidence[p].toInt() and 255 < 64) continue
            val norm = a.patch(p,patch)
            if (norm < 150) continue
            val point = a.frame.intrinsicsPx.unproject(x,y,z*.001,poses[i])
            val (u,v) = b.frame.intrinsicsPx.project(point,poses[j]) ?: continue
            if (u !in 2.0..b.width-3.0 || v !in 2.0..b.height-3.0) continue
            var best = .81
            var second = -1.0
            var index = -1
            for (dy in -radius..radius) for (dx in -radius..radius) {
                val xx = u.roundToInt()+dx
                val yy = v.roundToInt()+dy
                val score = b.correlation(xx,yy,patch,norm)
                if (score > best) {
                    second = best
                    best = score
                    index = yy*b.width+xx
                } else second = max(second,score)
            }
            if (index < 0 || best-second < .016) continue
            val d = b.sample.mm.getOrNull(index) ?: continue
            if (d !in 150..8000 || b.sample.confidence[index].toInt() and 255 < 64) continue
            val other = b.frame.intrinsicsPx.unproject(index%b.width,index/b.width,d*.001,poses[j])
            if ((point-other).norm3() > .018+.065*z*.001) continue
            ties.add(Tie(point-poses[i].center,other-poses[j].center,a.sample.colors[p],b.sample.colors[index]))
        }
        if (ties.size < 8) return null
        fun median(v: List<Double>) = v.sorted()[v.size/2]
        val shift = poses[i].center-poses[j].center
        val residuals = ties.map { it.a-it.b+shift }
        val center = Vec(median(residuals.map { it.x }),median(residuals.map { it.y }),median(residuals.map { it.z }))
        val valid = ties.filterIndexed { k,t -> (residuals[k]-center).norm3() < .008+.024*t.a.norm3() }
        if (valid.size < 8 || valid.size*2 < ties.size) return null
        val ratios = DoubleArray(3) { c ->
            val values = valid.mapNotNull {
                val x = it.rgbA shr (16-8*c) and 255
                val y = it.rgbB shr (16-8*c) and 255
                if (x in 20..235 && y in 20..235) ln(x.toDouble()/y) else null
            }
            if (values.size < 6) 0.0 else median(values).coerceIn(-.55,.55)
        }
        return Link(i,j,valid,ratios)
    }

    fun solve(load: (Int)->Photo,tick: ()->Unit): List<Frame> {
        val links = mutableListOf<Link>()
        val cache = linkedMapOf<Int,Photo>()
        fun photo(i: Int): Photo = cache.getOrPut(i) {
            if (cache.size >= 7) cache.remove(cache.keys.first())
            load(i)
        }
        for (i in frames.indices) {
            tick()
            val adjacent = neighbours(frames,i,10)
            val candidates = (adjacent.take(4)+adjacent.filter { abs(i-it) >= 5 }.take(2)+listOf(i+1,i+2)).distinct()
            for (j in candidates) if (j in frames.indices && j > i)
                connect(i,j,photo(i),photo(j))?.let { links.add(it) }
        }
        cache.clear()
        stats.edges = links.size
        stats.loops = links.count { it.j-it.i >= 5 }
        val delta = Array(poses.size) { DoubleArray(6) }
        val logs = Array(poses.size) { DoubleArray(3) }
        // Block Gauss-Seidel on a robust linearized SE(3) correspondence graph.
        fun corrected(i: Int,p: Vec): Vec {
            val d = delta[i]
            return poses[i].center+p+Vec(d[0],d[1],d[2])+Vec(d[3],d[4],d[5]).cross(p)
        }
        repeat(12) {
            tick()
            for (i in 1 until poses.size) {
                val eq = Equations(6)
                val color = DoubleArray(3)
                var weight = 1.0
                for (k in 0..5) eq.prior(k,if (k<3) .04 else .025,0.0)
                for (j in listOf(i-1,i+1)) if (j in poses.indices)
                    for (k in 0..5) eq.prior(k,.014,delta[j][k])
                for (link in links) {
                    if (i != link.i && i != link.j) continue
                    val first = i == link.i
                    val j = if (first) link.j else link.i
                    val n = min(60,link.ties.size).toDouble()
                    for (c in 0..2) color[c] += n*(logs[j][c]+(if (first) -1 else 1)*link.ratios[c])
                    weight += n
                    for (tie in link.ties) {
                        val p = if (first) tie.a else tie.b
                        val target = corrected(j,if (first) tie.b else tie.a)
                        val r = target-poses[i].center-p
                        val err = (target-corrected(i,p)).norm3()
                        val w = 1000.0/(1+(err/.035).pow(2))
                        eq.add(doubleArrayOf(1.0,0.0,0.0,0.0,p.z,-p.y),r.x,w)
                        eq.add(doubleArrayOf(0.0,1.0,0.0,-p.z,0.0,p.x),r.y,w)
                        eq.add(doubleArrayOf(0.0,0.0,1.0,p.y,-p.x,0.0),r.z,w)
                    }
                }
                delta[i] = eq.solve().map { it.coerceIn(-.045,.045) }.toDoubleArray()
                for (c in 0..2) logs[i][c] = (color[c]/weight).coerceIn(-.4,.4)
            }
        }
        for (i in frames.indices) for (c in 0..2) gains[i][c] = exp(logs[i][c])
        stats.calibrated = gains.count { it.any { g -> abs(g-1) > .005 } }
        return frames.mapIndexed { i,f -> f.copy(scanFromCameraGL=poses[i].shift(delta[i])) }
    }
}
