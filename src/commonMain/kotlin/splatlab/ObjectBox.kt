package splatlab

import kotlin.math.*

private fun Vec.dotAxis(axis: Vec) = x*axis.x + y*axis.y + z*axis.z

/** All distances are in the scan anchor's coordinate system, in metres. */
internal class ObjectBox(
    val hit: Vec, private val up: Vec, private val forward: Vec,
    val widthCm: Int, private val supportHeight: Double? = null, val shallow: Boolean = false
) {
    private val right = forward.cross(up)
    private val half = widthCm / 200.0
    // A tap is on the near surface. Leave some room for noisy depth in front.
    private val depth = half*(if (shallow) .5 else 1.0)
    private val center = hit + forward*(depth-.35*half)
    private val bottom = max(-half, supportHeight?.let { it + .006 } ?: -half)
    val trimmed get() = bottom > -half

    fun resized(cm: Int) = ObjectBox(hit,up,forward,cm.coerceIn(6,200),supportHeight,shallow)
    fun toggleDepth() = ObjectBox(hit,up,forward,widthCm,supportHeight,!shallow)

    fun contains(point: Vec): Boolean {
        val d = point-center
        val y = d.dotAxis(up)
        return y >= bottom && y <= half && abs(d.dotAxis(right)) <= half && abs(d.dotAxis(forward)) <= depth
    }

    fun corners() = List(8) { i ->
        center + right*(if (i and 1 == 0) -half else half) +
            up*(if (i and 2 == 0) bottom else half) + forward*(if (i and 4 == 0) -depth else depth)
    }

    companion object {
        fun place(hit: Vec, camera: Pose, up: Vec, cm: Int, supportHeight: Double?): ObjectBox {
            val ray = hit-camera.center
            val flat = ray-up*ray.dotAxis(up)
            val direction = if (flat.dotAxis(flat) > .0001) flat else {
                val axis = if (abs(up.x) < .9) Vec(1.0,0.0,0.0) else Vec(0.0,0.0,1.0)
                axis.cross(up)
            }
            return ObjectBox(hit,up,direction*(1/sqrt(direction.dotAxis(direction))),cm,
                supportHeight?.takeIf { it < -.01 })
        }
    }
}

/** Ignore holes and isolated depth spikes in a small patch around the tap. */
internal fun tapDepth(x: Int, y: Int, width: Int, height: Int, mm: IntArray, quality: ByteArray): Int? {
    if (x !in 0 until width || y !in 0 until height) return null
    val values = mutableListOf<Int>()
    for (v in max(0,y-2)..min(height-1,y+2)) for (u in max(0,x-2)..min(width-1,x+2)) {
        val i = v*width+u
        if (mm[i] in 150..8000 && (quality[i].toInt() and 255) >= 64) values.add(mm[i])
    }
    if (values.size < 3) return null
    values.sort()
    return values[values.size/2]
}

// Dense depth at a boundary may have a background majority in the patch.
internal fun reliableHitDepth(x: Int, y: Int, width: Int, height: Int, mm: IntArray, quality: ByteArray): Int? {
    val median = tapDepth(x,y,width,height,mm,quality) ?: return null
    val i = y*width+x
    if ((quality[i].toInt() and 255) < 64 || mm[i] !in 150..8000) return null
    return median.takeIf { abs(mm[i]-it) <= max(30,it*8/100) }
}

// Only mutate a fresh capture, before it is shared with replay or preview.
internal fun Sample.keepObjects(boxes: List<ObjectBox>): Sample? {
    if (boxes.isEmpty()) return this
    if (frame.depth == null) return null
    val w = frame.imageSize.first()
    var kept = 0
    for (i in mm.indices) {
        if (mm[i] in 150..8000 && confidence[i].toInt() != 0) {
            val p = frame.intrinsicsPx.unproject(i%w,i/w,mm[i]/1000.0,frame.scanFromCameraGL)
            if (boxes.any { it.contains(p) }) {
                kept++
                continue
            }
        }
        if (!frame.fullColor) colors[i] = 0xff000000.toInt()
        mm[i] = 0
        confidence[i] = 0
    }
    return if (kept < 8) null else copy(frame=frame.copy(objectCrop=true,objectCount=boxes.size))
}
