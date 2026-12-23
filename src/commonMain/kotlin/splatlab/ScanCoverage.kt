package splatlab

import kotlin.math.*

internal const val MAX_DOTS = 16000
internal enum class Support { WEAK, SINGLE, MULTIPLE }

internal class CoveragePoint(val position: Vec) {
    var support = Support.WEAK
        private set
    private var firstCamera: Vec? = null

    fun observe(camera: Vec, quality: Int) {
        if (quality < 64 || support == Support.MULTIPLE) return
        val first = firstCamera
        if (first == null) {
            firstCamera = camera
            support = Support.SINGLE
            return
        }
        // Compare rays to the same representative, so rotating in place never counts.
        val a = first-position
        val b = camera-position
        if (a.dot(b) < 0.996194698 * sqrt(a.dot(a)*b.dot(b))) support = Support.MULTIPLE
    }
}

private fun Vec.dot(v: Vec) = x*v.x+y*v.y+z*v.z

internal data class CoverageStats(val frames: Int, val points: Int, val samples: Int,
                                  val multiple: Int, val spanCm: Int, val lateralCm: Int = 0, val amber: Int = 0) {
    val percent get() = if (samples == 0) null else (100.0*multiple/samples).roundToInt()
}

/** One dot per 4 cm scene cell or 8 mm object cell. Thin by a stable hash to sample the entire path on large scans. */
internal class ScanCoverage(private val limit: Int = MAX_DOTS) {
    init { require(limit in 1..MAX_DOTS) }
    private val cells = mutableMapOf<Long,CoveragePoint>()
    private val stamps = mutableSetOf<Long>()
    private var mask = 0L
    private val cameras = mutableListOf<Vec>()
    private var span = 0.0
    private var lateral = 0.0
    private var firstAxis = Vec(0.0,0.0,-1.0)
    val points get() = cells.values
    var revision = 0
        private set

    private fun hash(key: Long): Long {
        val n = (key xor (key ushr 30)) * -4658895280553007687L
        return (n xor (n ushr 27)) * -7723592293110705685L
    }

    fun add(sample: Sample) {
        val frame = sample.frame
        val pose = frame.scanFromCameraGL
        if (cameras.isEmpty()) firstAxis = pose.rotate(Vec(0.0,0.0,-1.0))
        for (c in cameras) {
            val delta = c-pose.center
            span = max(span,delta.dot(delta))
            val side = delta.cross(firstAxis)
            lateral = max(lateral,side.dot(side))
        }
        cameras.add(pose.center)
        val stamp = frame.depth?.timestampNs?.toLong() ?: return
        if (!stamps.add(stamp)) return
        val w = frame.imageSize[0]
        val resolution = if (frame.objectCrop) 125 else 25
        fun index(x: Double) = floor(x*resolution).toLong() and 0x1fffffL
        for (i in sample.mm.indices) {
            val quality = sample.confidence[i].toInt() and 255
            if (quality == 0 || sample.mm[i] !in 150..8000) continue
            val p = frame.intrinsicsPx.unproject(i%w,i/w,sample.mm[i]/1000.0,pose)
            val key = (index(p.x) shl 42) or (index(p.y) shl 21) or index(p.z)
            if (hash(key) and mask != 0L) continue
            cells.getOrPut(key) { CoveragePoint(p) }.observe(pose.center,quality)
            while (cells.size > limit) {
                mask = (mask shl 1) or 1
                cells.keys.removeAll { hash(it) and mask != 0L }
            }
        }
        revision++
    }

    fun stats(count: Int) = CoverageStats(cameras.size,count,cells.size,
        points.count { it.support == Support.MULTIPLE },(100*sqrt(span)).roundToInt(),(100*sqrt(lateral)).roundToInt(),
        points.count { it.support == Support.SINGLE })
}
