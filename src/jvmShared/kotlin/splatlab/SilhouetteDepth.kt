package splatlab

import kotlin.math.*

/** Projection of a scan-space ray into another fixed camera. */
private class Silhouette(private val sample: Sample) {
    private val pose = sample.frame.scanFromCameraGL
    private val k = sample.frame.intrinsicsPx
    private val w = sample.frame.imageSize[0]
    private val h = sample.frame.imageSize[1]
    lateinit var origin: Vec
    lateinit var direction: Vec

    fun start(p: Vec) { origin = pose.rotate(p-pose.center,inverse=true) }
    fun ray(d: Vec) { direction = pose.rotate(d,inverse=true) }

    fun supports(z: Double): Boolean {
        val depth = -origin.z-z*direction.z
        if (depth < .08) return false
        val u = (k.cx+k.fx*(origin.x+z*direction.x)/depth).roundToInt()
        val v = (k.cy-k.fy*(origin.y+z*direction.y)/depth).roundToInt()
        return u in 0 until w && v in 0 until h && sample.mm[v*w+u] != 0
    }
}

// Find the first consistent point along a measured ray within a limited band
// of the sensor estimate. A majority vote tolerates incomplete silhouettes.
// This candidate competes with sensor geometry on separate validation views.
internal fun silhouetteDepth(samples: List<Sample>, tick: () -> Unit, consume: (Sample) -> Unit) {
    if (samples.size < 4) return
    val views = samples.map { Silhouette(it) }
    val required = ceil(.72*samples.size).toInt()
    for (sample in samples) {
        tick()
        val f = sample.frame
        val (w,h) = f.imageSize
        val pose = f.scanFromCameraGL
        val depths = IntArray(w*h)
        for (view in views) view.start(pose.center)
        val stride = max(1,(w+127)/128)
        for (y in 0 until h step stride) for (x in 0 until w step stride) {
            val i = y*w+x
            val mm = sample.mm[i]
            if (mm == 0) continue
            val direction = f.intrinsicsPx.unproject(x,y,1.0,pose)-pose.center
            for (view in views) view.ray(direction)
            val step = (mm/48).coerceIn(2,6)
            for (n in -10..10) {
                val d = mm+n*step
                if (d < 150) continue
                var hits = 0
                for ((j,view) in views.withIndex()) {
                    if (view.supports(d*.001)) hits++
                    if (hits >= required || hits+views.size-j-1 < required) break
                }
                if (hits >= required) {
                    // Avoid fabricating a front wall at the near search limit.
                    depths[i] = if (n == -10) mm else d
                    break
                }
            }
        }
        consume(sample.copy(mm=depths))
    }
}
