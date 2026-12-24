package splatlab

import kotlin.math.*

/** Reproject into recent independent depth frames. A closer surface can
 * occlude this point. Only observed free space contradicts it. */
internal class RoomFusion {
    private val history = ArrayDeque<Sample>()

    fun accept(s: Sample, balance: Boolean = true): Sample {
        if (s.mm.isEmpty() || s.frame.depth?.source == "arcore-features") return s
        val f = s.frame
        val w = f.imageSize.first()
        val confidence = s.confidence.copyOf()
        val ratios = Array(3) { mutableListOf<Double>() }
        for (i in s.mm.indices) {
            val z = s.mm[i]
            if (z !in 150..8000 || (confidence[i].toInt() and 255) < 64) {
                confidence[i] = 0
                continue
            }
            if (history.isEmpty()) continue
            val point = f.intrinsicsPx.unproject(i%w,i/w,z*.001,f.scanFromCameraGL)
            var conflicts = 0
            var matches = 0
            for (prev in history) {
                val pose = prev.frame.scanFromCameraGL
                val (x,y) = prev.frame.intrinsicsPx.project(point,pose) ?: continue
                val (width,height) = prev.frame.imageSize
                val u = x.roundToInt()
                val v = y.roundToInt()
                if (u !in 0 until width || v !in 0 until height) continue
                val j = v*width+u
                if ((prev.confidence[j].toInt() and 255) < 64) continue
                val observed = prev.mm[j]
                val delta = observed+1000*pose.rotate(point-pose.center,true).z
                val tolerance = max(50.0,.045*observed)
                if (delta > tolerance) conflicts++
                if (abs(delta) > tolerance) continue
                matches++
                if (!balance || i%7 != 0) continue
                for (channel in 0..2) {
                    val a = prev.colors[j] shr (channel*8) and 255
                    val b = s.colors[i] shr (channel*8) and 255
                    if (a in 24..235 && b in 24..235) ratios[channel].add(a.toDouble()/b)
                }
            }
            if (matches == 0 && conflicts >= 2) confidence[i] = 0
        }
        // Median ratios ignore isolated reflections. Bound the correction
        // and skip channels without enough usable midtones.
        val gain = ratios.map { values ->
            if (values.size < 96) 1.0 else values.sorted()[values.size/2].coerceIn(.75,1.33)
                .let { if (it in .92..1.08) 1.0 else it }
        }
        val colors = if (gain.all { it == 1.0 }) s.colors else IntArray(s.colors.size) { i ->
            val c = s.colors[i]
            var result = c and -0x1000000
            for (k in 0..2) {
                val value = ((c shr (8*k) and 255)*gain[k]).roundToInt().coerceAtMost(255)
                result = result or (value shl (8*k))
            }
            result
        }
        val filtered = s.copy(confidence=confidence,colors=colors)
        if (history.size == 3) history.removeFirst()
        // Compare against original colors to prevent cumulative gain drift.
        history.addLast(s.copy(confidence=confidence))
        return filtered
    }
}
