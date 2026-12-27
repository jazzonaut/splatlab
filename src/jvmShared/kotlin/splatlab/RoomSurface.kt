package splatlab

import kotlin.math.*

/** A calibrated, indexed depth surface. Texture coordinates address the full
 * camera image, including the sensor crop. Positions are in scan metres. */
internal class RoomSurface(val vertices: FloatArray, val triangles: IntArray,
                           private val regular: Int, private val nearby: Int) {
    // At the original center even an abrupt depth edge projects exactly.
    // Avoid stretching the same edge across a gap when parallax is visible.
    fun indexCount(distance: Double) = when {
        distance < .005 -> triangles.size
        distance < .08 -> nearby
        else -> regular
    }
}

internal fun roomSurface(s: Sample): RoomSurface? {
    val f = s.frame
    val (w,h) = f.imageSize
    val uv = f.photoUv
    if (w < 2 || h < 2 || uv.size != 6 || s.mm.size != w*h || s.confidence.size != w*h ||
        f.depth == null || f.depth.source == "arcore-features") return null
    val stride = max(1,(max(w,h)+199)/200)
    val cols = (w-2)/stride+2
    val rows = (h-2)/stride+2
    val vertices = FloatArray(cols*rows*5)
    val depths = IntArray(cols*rows)
    val triangles = IntArray((cols-1)*(rows-1)*6)
    var n = 0
    var band = 0
    var regular = 0
    var nearby = 0
    fun triangle(i: Int,j: Int,k: Int) {
        val near = minOf(depths[i],depths[j],depths[k])
        val far = maxOf(depths[i],depths[j],depths[k])
        if (near == 0) return
        val group = when {
            far-near <= max(45,near/14) -> 0
            far-near <= max(100,near/4) -> 1
            else -> 2
        }
        if (group != band) return
        triangles[n++] = i
        triangles[n++] = j
        triangles[n++] = k
    }
    for (row in 0 until rows) for (col in 0 until cols) {
        val x = min(col*stride,w-1)
        val y = min(row*stride,h-1)
        val i = row*cols+col
        val at = y*w+x
        val z = s.mm[at]
        if (z in 150..8000 && (s.confidence[at].toInt() and 255) >= 64) {
            val p = f.intrinsicsPx.unproject(x,y,z*.001,f.scanFromCameraGL)
            val u = x.toFloat()/(w-1)
            val v = y.toFloat()/(h-1)
            fun axis(k: Int) = uv[k]+u*(uv[k+2]-uv[k])+v*(uv[k+4]-uv[k])
            val a = axis(0)
            val b = axis(1)
            if (a in 0f..1f && b in 0f..1f) {
                depths[i] = z
                vertices[i*5] = p.x.toFloat()
                vertices[i*5+1] = p.y.toFloat()
                vertices[i*5+2] = p.z.toFloat()
                vertices[i*5+3] = a
                vertices[i*5+4] = b
            }
        }
    }
    for (level in 0..2) {
        band = level
        for (row in 1 until rows) for (col in 1 until cols) {
            val i = row*cols+col
            triangle(i-cols-1,i-1,i-cols)
            triangle(i-cols,i-1,i)
        }
        if (level == 0) regular = n
        if (level == 1) nearby = n
    }
    return if (n == 0) null else RoomSurface(vertices,triangles.copyOf(n),regular,nearby)
}

/** Prefer the nearest camera facing this direction. A second and third
 * view cover regions beyond its field of view or missing sensor depth. */
internal fun textureViews(frames: List<Frame>, available: List<Int>, eye: Vec, back: Vec): List<Int> =
    available.mapNotNull { id ->
        val pose = frames[id].scanFromCameraGL
        val distance = (pose.center-eye).norm3()
        val angle = (pose.rotate(Vec(0.0,0.0,1.0))-back).norm3()
        if (distance > 1.1 || angle > 1.1) null else id to (distance*1.6+angle)
    }.sortedBy { it.second }.take(3).map { it.first }
