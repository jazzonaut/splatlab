package splatlab

import kotlin.math.*

/** Depth evidence for the live view only. Never modifies the recording. */
internal class ObjectGaps {
    private class View(val pose: Pose, val lens: Lens, val width: Int, val height: Int,
                       val stride: Int, val depth: ShortArray) {
        val x = pose.rotate(Vec(1.0,0.0,0.0))
        val y = pose.rotate(Vec(0.0,1.0,0.0))
        val z = pose.rotate(Vec(0.0,0.0,-1.0))
        val center = pose.center
        fun sees(dx: Double, dy: Double, dz: Double): Boolean {
            val range = dx*z.x + dy*z.y + dz*z.z
            if (range <= .1) return false
            val u = ((lens.cx + lens.fx*(dx*x.x+dy*x.y+dz*x.z)/range)/stride).roundToInt()
            val v = ((lens.cy - lens.fy*(dx*y.x+dy*y.y+dz*y.z)/range)/stride).roundToInt()
            if (u !in 0 until width || v !in 0 until height) return false
            val mm = depth[v*width+u].toInt()
            return mm > 0 && abs(mm-range*1000) <= max(12.0,range*20)
        }
    }

    private val views = mutableListOf<View>()
    private val stamps = mutableSetOf<Long>()
    private var queue = IntArray(0)
    private var region = BooleanArray(0)
    var stripes = BooleanArray(0)
        private set

    // Without a tap, estimate only the connected foreground near the crosshair.
    private fun foreground(w: Int, mm: IntArray, quality: ByteArray): BooleanArray {
        region.fill(false)
        val h = mm.size/w
        val seed = (h/2)*w+w/2
        val d = mm[seed]
        if (d !in 150..3000 || (quality[seed].toInt() and 255) < 64) return region
        var head = 0
        var tail = 1
        queue[0] = seed
        region[seed] = true
        while (head < tail) {
            val i = queue[head++]
            fun visit(j: Int) {
                if (!region[j] && abs(mm[j]-d) <= d/4 && abs(mm[j]-mm[i]) <= max(12,d/55) &&
                    (quality[j].toInt() and 255) >= 64) {
                    queue[tail++] = j
                    region[j] = true
                }
            }
            if (i%w > 0) visit(i-1)
            if (i%w < w-1) visit(i+1)
            if (i >= w) visit(i-w)
            if (i+w < mm.size) visit(i+w)
        }
        // A wall or table filling the view is an ambiguous selection.
        if (tail > mm.size*.75 || tail < 24) region.fill(false)
        return region
    }

    fun update(pose: Pose, lens: Lens, w: Int, mm: IntArray, quality: ByteArray,
               selected: BooleanArray?, acceptedStamp: Long?): Boolean {
        if (stripes.size != mm.size) {
            stripes = BooleanArray(mm.size)
            region = BooleanArray(mm.size)
            queue = IntArray(mm.size)
        }
        stripes.fill(false)
        val h = mm.size/w
        val step = (max(w,h)+239)/240
        val cols = (w+step-1)/step
        val rows = (h+step-1)/step
        val mask = selected ?: foreground(w,mm,quality)
        fun valid(i: Int) = mask[i] && mm[i] in 150..8000 && (quality[i].toInt() and 255) >= 64
        if (acceptedStamp != null && stamps.add(acceptedStamp)) {
            val depths = ShortArray(rows*cols) { j ->
                val i = (j/cols*w+j%cols)*step
                if (valid(i)) mm[i].toShort() else 0
            }
            views.add(View(pose,lens,cols,rows,step,depths))
        }
        val origin = pose.center
        val right = pose.rotate(Vec(1.0,0.0,0.0))
        val up = pose.rotate(Vec(0.0,1.0,0.0))
        val forward = pose.rotate(Vec(0.0,0.0,-1.0))
        var marked = 0
        for (v in 0 until h step step) for (u in 0 until w step step) {
            val i = v*w+u
            if (!valid(i)) continue
            val z = mm[i]*.001
            val x = (u-lens.cx)*z/lens.fx
            val y = (lens.cy-v)*z/lens.fy
            val px = origin.x + right.x*x + up.x*y + forward.x*z
            val py = origin.y + right.y*x + up.y*y + forward.y*z
            val pz = origin.z + right.z*x + up.z*y + forward.z*z
            if (covered(px,py,pz)) continue
            for (b in v until min(v+step,h)) for (a in u until min(u+step,w)) {
                if (valid(b*w+a)) stripes[b*w+a] = true
            }
            marked++
        }
        if (marked < 12) stripes.fill(false)
        return marked >= 12
    }

    // Test against saved depth to reject occluded surfaces. Turning in place
    // cannot satisfy the same five-degree baseline as ScanCoverage.
    private fun covered(x: Double, y: Double, z: Double): Boolean {
        var ax = 0.0
        var ay = 0.0
        var az = 0.0
        var length = 0.0
        for (i in views.indices) {
            val view = views[i]
            val dx = x-view.center.x
            val dy = y-view.center.y
            val dz = z-view.center.z
            if (!view.sees(dx,dy,dz)) continue
            val n = sqrt(dx*dx+dy*dy+dz*dz)
            if (length == 0.0) {
                ax = dx
                ay = dy
                az = dz
                length = n
            } else if (ax*dx+ay*dy+az*dz < .996194698*length*n) return true
        }
        return false
    }
}
