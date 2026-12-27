package splatlab

import kotlin.math.*

/** Independent inverse-depth search, followed by fine-scale match refinement.
 * Keep only compact range maps across cameras, never a full cost volume. */
internal class WideStereo(private val frames: List<Frame>,private val quality: BuildQuality,
                          private val load: (Int,Int)->Sample, private val tick: ()->Unit) {
    private val maximum = quality == BuildQuality.MAXIMUM
    private val small = if (maximum) 208 else 160
    private val coarse = arrayOfNulls<Sample>(frames.size)
    private val cache = linkedMapOf<Int,Photo>()
    private fun partners(i: Int): List<Int> {
        val ids = mutableListOf<Int>()
        val pos = frames[i].scanFromCameraGL.center
        for (j in neighbours(frames,i,14)) {
            val p = frames[j].scanFromCameraGL.center
            if ((p-pos).norm3() < .014 || ids.any { (frames[it].scanFromCameraGL.center-p).norm3() < .012 }) continue
            ids.add(j)
            if (ids.size == if (maximum) 5 else 4) break
        }
        return ids
    }

    private fun photo(i: Int,limit: Int): Photo {
        cache.remove(i)?.let { cache[i] = it; return it }
        if (cache.size >= 7) cache.remove(cache.keys.first())
        tick()
        return Photo(load(i,limit).reduced(limit)).also { cache[i] = it }
    }

    private fun sweep(i: Int,limit: Int,parent: Sample?): Sample {
        val ref = photo(i,limit)
        val others = partners(i).map { Partner(photo(it,limit),ref.pose.center) }
        val w = ref.width
        val mm = IntArray(ref.gray.size)
        val q = ByteArray(mm.size)
        val patch = IntArray(25)
        val scores = DoubleArray(129)
        val f = ref.frame
        val pw = parent?.frame?.imageSize?.first() ?: 0
        val ph = parent?.frame?.imageSize?.last() ?: 0
        if (others.size >= 2) for (y in 2 until ref.height-2) {
            if (y%12 == 0) tick()
            for (x in 2 until w-2) {
                val j = y*w+x
                if (f.objectCrop && (ref.sample.colors[j] and 0xffffff) == 0) continue
                val seed = if (parent == null) 0 else parent.mm[(y*ph/ref.height)*pw+x*pw/w]
                if (parent != null && seed == 0) continue
                val norm = ref.patch(j,patch)
                if (norm < 120) continue
                val ray = f.intrinsicsPx.unproject(x,y,1.0,ref.pose)-ref.pose.center
                var b = 0.0
                for (other in others) { other.align(ray); b = max(b,other.displacement) }
                if (b < .45) continue
                val middle = if (seed == 0) 0.0 else 1000.0/seed
                val span = if (seed == 0) 0.0 else max(.035*middle,2.0*w/pw/b)
                val low = if (seed == 0) .125 else max(.125,middle-span)
                val high = if (seed == 0) 6.65 else min(6.65,middle+span)
                val steps = ceil((high-low)*b/.85).toInt().coerceIn(4,if (seed == 0) 128 else 18)
                val step = (high-low)/steps
                var peak = -1
                var best = if (seed == 0) .81 else .76
                for (t in 0..steps) {
                    val inv = low+t*step
                    var first = -1.0
                    var second = -1.0
                    for (o in others) {
                        if (o.displacement*inv < 1.2) continue
                        val score = o.score(inv,patch,norm)
                        if (score > first) { second = first; first = score }
                        else if (score > second) second = score
                    }
                    val score = if (second > .64) .5*(first+second) else -1.0
                    scores[t] = score
                    if (score > best) { best = score; peak = t }
                }
                if (peak < 0 || (0..steps).any { abs(it-peak)*step*b > 2.5 && scores[it] > best-.045 }) continue
                mm[j] = (1000/(low+peak*step)).roundToInt()
                q[j] = (255*best).roundToInt().toByte()
            }
        }
        val raw = mm.copyOf()
        for (j in mm.indices) if (raw[j] > 0) {
            var n = 0
            for (dy in -1..1) for (dx in -1..1)
                if (abs(raw[j+dy*w+dx]-raw[j]) < max(14,raw[j]/14)) n++
            if (n < 3) { mm[j] = 0; q[j] = 0 }
        }
        return Sample(f,ref.sample.colors,mm,q)
    }

    fun prepare(meter: BuildMeter? = null) {
        for (i in frames.indices) {
            val s = sweep(i,small,null)
            coarse[i] = s.copy(colors=IntArray(0))
            meter?.advance()
        }
        cache.clear()
    }

    fun geometry(i: Int): Sample {
        val s = requireNotNull(coarse[i])
        return s.copy(colors=load(i,small).reduced(small).colors)
    }

    fun depth(i: Int): Sample {
        val parent = requireNotNull(coarse[i])
        val limit = if (maximum) 640 else 400
        val s = if (frames[i].imageSize.max() <= small && frames[i].photoSize.isEmpty())
            geometry(i).copy(mm=parent.mm.copyOf(),confidence=parent.confidence.copyOf()) else sweep(i,limit,parent)
        val w = s.frame.imageSize.first()
        val checks = partners(i).map { requireNotNull(coarse[it]) }
        for (j in s.mm.indices) {
            val z = s.mm[j]
            if (z == 0) continue
            val point = s.frame.intrinsicsPx.unproject(j%w,j/w,.001*z,s.frame.scanFromCameraGL)
            var seen = 0
            var sum = 0.0
            var mass = 0.0
            for (other in checks) {
                val f = other.frame
                val (u,v) = f.intrinsicsPx.project(point,f.scanFromCameraGL) ?: continue
                val (width,height) = f.imageSize
                val x = u.roundToInt()
                val y = v.roundToInt()
                if (x !in 0 until width || y !in 0 until height) continue
                val p = y*width+x
                val d = other.mm[p]
                if (d == 0) continue
                val expected = -1000*f.scanFromCameraGL.rotate(point-f.scanFromCameraGL.center,true).z
                if (abs(d-expected) > max(12.0,expected*.04)) continue
                val back = f.intrinsicsPx.unproject(x,y,d*.001,f.scanFromCameraGL)
                val uv = s.frame.intrinsicsPx.project(back,s.frame.scanFromCameraGL) ?: continue
                if (hypot(uv.first-j%w,uv.second-j/w) > 1.6*w/width) continue
                val weight = (other.confidence[p].toInt() and 255)/255.0
                sum += -1000*s.frame.scanFromCameraGL.rotate(back-s.frame.scanFromCameraGL.center,true).z*weight
                mass += weight
                seen++
            }
            if (seen == 0) { s.mm[j] = 0; s.confidence[j] = 0 }
            else s.mm[j] = ((2*z+sum)/(2+mass)).roundToInt()
        }
        return s
    }
}
