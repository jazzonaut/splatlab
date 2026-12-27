package splatlab

import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

// Bound both the depth working set and the maximum output size.
internal fun Frame.supportsDensePly() = depth?.let { it.source != "arcore-features" } == true &&
    imageSize[0].toLong()*imageSize[1] <= 320*240

// Cover different parts of the walk first, before considering overlapping views.
private fun keyframes(frames: List<Frame>): List<Int> {
    val candidates = frames.indices.filter { frames[it].supportsDensePly() }.toMutableList()
    val axis = Vec(0.0,0.0,1.0)
    val selected = mutableListOf<Int>()
    val distance = DoubleArray(frames.size) { Double.MAX_VALUE }
    while (candidates.isNotEmpty() && selected.size < 16) {
        val i = candidates.maxBy { distance[it] }
        candidates.remove(i)
        selected.add(i)
        val a = frames[i].scanFromCameraGL
        for (j in candidates) {
            val b = frames[j].scanFromCameraGL
            distance[j] = min(distance[j],(a.center-b.center).norm3() +
                (a.rotate(axis)-b.rotate(axis)).norm3())
        }
    }
    return selected
}

// Record ownership on the depth grid so nearby views do not paint the same
// surface repeatedly. Preserve occluded surfaces seen through a different ray.
private class Patch(val id: Int,val sample: Sample) {
    val keep = BooleanArray(sample.mm.size)
    val f = sample.frame
    val pose = f.scanFromCameraGL
    val lens = f.intrinsicsPx
    val w = f.imageSize[0]
    val h = f.imageSize[1]

    fun covers(point: Vec): Boolean {
        val p = pose.rotate(point-pose.center,true)
        if (p.z >= -.1) return false
        val x = (lens.cx-lens.fx*p.x/p.z).roundToInt()
        val y = (lens.cy+lens.fy*p.y/p.z).roundToInt()
        if (x !in 0 until w || y !in 0 until h) return false
        val at = y*w+x
        val mm = sample.mm[at]
        // A new sample in front of this measurement would have blocked it.
        // Keep only genuinely hidden background behind an owned ray.
        return keep[at] && -p.z*1000 <= mm+max(65.0,mm*.18)
    }
}

/** Stream a larger degree-zero Gaussian file for desktop viewers. Only
 * one high-resolution photograph needs to be decoded at a time. */
internal fun writeDenseRoom(scan: FrameSource, output: OutputStream): Int {
    require(scan.isRoom)
    val patches = mutableListOf<Patch>()
    var count = 0
    for (id in keyframes(scan.frames)) {
        val s = scan.read(id)
        val patch = Patch(id,s)
        var added = 0
        for (i in s.mm.indices) {
            if (s.mm[i] !in 150..8000 || (s.confidence[i].toInt() and 255) < 64) continue
            val p = patch.lens.unproject(i%patch.w,i/patch.w,s.mm[i]*.001,patch.pose)
            if (patches.any { it.covers(p) }) continue
            patch.keep[i] = true
            added++
        }
        if (added > 0) {
            patches.add(patch)
            count += added*4
        }
    }
    require(count > 0) { "No usable room surface depth" }
    val out = output.buffered(65536)
    out.write(gaussianHeader(count))
    val row = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN)
    val dc = FloatArray(256) { ((it/255.0-.5)/.28209479177).toFloat() }
    for (patch in patches) {
        val s = patch.sample
        val w = patch.w
        val h = patch.h
        val detail = (scan as? ScanDirectory)?.detail(patch.id,s,2*w) ?: s
        val (dw,dh) = detail.frame.imageSize
        val k = patch.lens
        val lens = Lens(2*k.fx,2*k.fy,2*k.cx,2*k.cy)
        val q = patch.pose.qxyzw
        for (i in patch.keep.indices) {
            if (!patch.keep[i]) continue
            val z = s.mm[i]*.001
            val sx = ln(.74*z/lens.fx).toFloat()
            val sy = ln(.74*z/lens.fy).toFloat()
            for (dy in 0..1) for (dx in 0..1) {
                val x = 2*(i%w)+dx
                val y = 2*(i/w)+dy
                val p = lens.unproject(x,y,z,patch.pose)
                val color = detail.colors[(y*dh/(2*h))*dw+x*dw/(2*w)]
                row.clear()
                row.putFloat(p.x.toFloat()).putFloat(p.y.toFloat()).putFloat(p.z.toFloat())
                row.putFloat(sx).putFloat(sy).putFloat(min(sx,sy)-.9f)
                row.putFloat(3.3f)
                for (j in 3..6) row.putFloat(q[j%4].toFloat())
                for (j in 2 downTo 0) row.putFloat(dc[color shr (8*j) and 255])
                out.write(row.array())
            }
        }
    }
    out.flush()
    return count
}
