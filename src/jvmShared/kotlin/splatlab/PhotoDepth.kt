package splatlab

import kotlin.math.*

internal class Photo(val sample: Sample) {
    val frame = sample.frame
    val pose = frame.scanFromCameraGL
    val width = frame.imageSize[0]
    val height = frame.imageSize[1]
    val gray = IntArray(width*height) { i ->
        val c = sample.colors[i]
        ((c shr 16 and 255) + 2*(c shr 8 and 255) + (c and 255))/4
    }

    // Normalized correlation tolerates exposure changes between views.
    fun correlation(x: Int, y: Int, patch: IntArray, norm: Double): Double {
        if (x !in 2 until width-2 || y !in 2 until height-2) return -1.0
        var dot = 0
        var sum = 0
        var square = 0
        var j = 0
        for (dy in -2..2) for (dx in -2..2) {
            val p = gray[(y+dy)*width+x+dx]
            dot += patch[j++]*p
            sum += p
            square += p*p
        }
        val variance = 25*square-sum*sum
        return if (variance < 10000) -1.0 else dot/(norm*sqrt(variance.toDouble()))
    }
}

private fun Vec.length() = sqrt(x*x+y*y+z*z)

internal class Partner(val photo: Photo, origin: Vec) {
    val shift = photo.pose.rotate(origin-photo.pose.center,inverse=true)
    val lens = photo.frame.intrinsicsPx
    var ray = shift
    var displacement = 0.0

    fun align(direction: Vec) {
        ray = photo.pose.rotate(direction,inverse=true)
        displacement = hypot(lens.fx*(shift.x*ray.z-ray.x*shift.z),lens.fy*(shift.y*ray.z-ray.y*shift.z))
    }

    fun score(inverse: Double, patch: IntArray, norm: Double): Double {
        val z = -(ray.z+shift.z*inverse)
        if (z < .2) return -1.0
        val u = lens.cx+lens.fx*(ray.x+shift.x*inverse)/z
        val v = lens.cy-lens.fy*(ray.y+shift.y*inverse)/z
        return photo.correlation(u.roundToInt(),v.roundToInt(),patch,norm)
    }
}

// Sweep inverse depth along each calibrated ray. Require agreement from two
// translated cameras and reject weak texture, tiny parallax and ambiguous peaks.
internal fun estimatePhotoDepth(source: FrameSource, indices: List<Int>, checkActive: () -> Unit,
                                consume: (Sample) -> Unit) {
    // Load only the reference and its two partners. Keeping all detailed
    // photos resident can exhaust the heap on a long RGB-only recording.
    fun photo(i: Int): Photo {
        val sample = source.read(i)
        return Photo(if (source is ScanDirectory) source.detail(i,sample) else sample)
    }
    fun origin(i: Int) = source.frames[i].scanFromCameraGL.center
    val patch = IntArray(25)
    val scores = DoubleArray(193)
    for (id in indices.filterIndexed { i,_ -> i % ((indices.size+7)/8) == 0 }) {
        checkActive()
        val center = origin(id)
        val partners = indices.filter { (origin(it)-center).length() in 0.025..0.85 }
            .sortedBy { abs((origin(it)-center).length()-.09) }
        val a = partners.firstOrNull() ?: continue
        val b = partners.firstOrNull { (origin(it)-origin(a)).length() >= .025 } ?: continue
        val ref = photo(id)
        val first = Partner(photo(a),center)
        val second = Partner(photo(b),center)
        val mm = IntArray(ref.gray.size)
        val confidence = ByteArray(mm.size)
        val stride = 2
        for (y in 2 until ref.height-2 step stride) {
            checkActive()
            for (x in 2 until ref.width-2 step stride) {
                var j = 0
                var sum = 0
                for (dy in -2..2) for (dx in -2..2) {
                    val value = ref.gray[(y+dy)*ref.width+x+dx]
                    patch[j++] = value
                    sum += value
                }
                var variance = 0
                for (i in patch.indices) {
                    patch[i] = 25*patch[i]-sum
                    variance += patch[i]*patch[i]
                }
                if (variance < 562500) continue
                val norm = sqrt(variance/25.0)
                val ray = ref.frame.intrinsicsPx.unproject(x,y,1.0,ref.pose)-center
                first.align(ray)
                second.align(ray)
                val baseline = max(first.displacement,second.displacement)
                if (baseline < .6) continue
                val step = max(1.0/80,.65/baseline)
                var peak = -1
                var best = .76
                var n = 0
                while (n < scores.size) {
                    val inv = .125+n*step
                    if (inv > 5.0) break
                    val left = first.score(inv,patch,norm)
                    val right = if (left > .55) second.score(inv,patch,norm) else -1.0
                    val score = if (right > .55) (left+right)*.5 else -1.0
                    scores[n] = score
                    if (score > best) {
                        best = score
                        peak = n
                    }
                    n++
                }
                if (peak < 0) continue
                val inv = .125+peak*step
                if (inv*baseline < 2.0) continue
                if ((0 until n).any { abs(it-peak)*step*baseline > 2.0 && scores[it] > best-.08 }) continue
                val i = y*ref.width+x
                mm[i] = (1000/inv).roundToInt()
                confidence[i] = (255*best).roundToInt().toByte()
            }
        }
        // Isolated patch matches are unreliable, especially on repeated textures.
        val depths = mm.copyOf()
        for (i in depths.indices) {
            val d = depths[i]
            if (d == 0) continue
            var support = 0
            for (dy in -stride..stride step stride) for (dx in -stride..stride step stride) {
                if (abs(depths[i+dy*ref.width+dx]-d) <= max(50,d/8)) support++
            }
            if (support < 3) mm[i] = 0
        }
        consume(ref.sample.copy(mm=mm,confidence=confidence))
    }
}
