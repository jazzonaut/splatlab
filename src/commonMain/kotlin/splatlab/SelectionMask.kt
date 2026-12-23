package splatlab

import kotlin.math.*

/** Per-frame depth selection shared by the camera overlay and RGB capture. */
internal class SelectionMask {
    private var queue = IntArray(0)
    private var tags = IntArray(0)
    var kept = BooleanArray(0)
        private set
    var count = 0
        private set

    fun update(boxes: List<ObjectBox>, pose: Pose, lens: Lens, width: Int, mm: IntArray,
               quality: ByteArray, dense: Boolean) {
        if (mm.size != kept.size) {
            queue = IntArray(mm.size)
            tags = IntArray(mm.size)
            kept = BooleanArray(mm.size)
        }
        kept.fill(false)
        count = 0
        val h = mm.size/width
        for (box in boxes) {
            val (x,y) = lens.project(box.hit,pose) ?: continue
            tags.fill(0)
            var available = 0
            for (i in mm.indices) {
                if (mm[i] !in 150..8000 || quality[i].toInt() == 0) continue
                val point = lens.unproject(i%width,i/width,mm[i]*.001,pose)
                if (box.contains(point)) {
                    tags[i] = -1
                    available++
                }
            }
            if (available == 0) continue
            // Sparse landmarks have no reliable connectivity. For dense depth
            // prefer the connected piece under the projected tap. Do not cut
            // away the rest if the component is too small to trust.
            var winner = 0
            if (dense && available >= 32 && x in 0.0..width.toDouble() && y in 0.0..h.toDouble()) {
                var best = Double.POSITIVE_INFINITY
                var tag = 0
                val limit = (box.widthCm*1.1).roundToInt().coerceIn(18,80)
                for (start in tags.indices) {
                    if (tags[start] != -1) continue
                    tag++
                    var head = 0
                    var tail = 1
                    queue[0] = start
                    tags[start] = tag
                    var nearest = Double.POSITIVE_INFINITY
                    while (head < tail) {
                        val i = queue[head++]
                        val dx = i%width-x
                        val dy = i/width-y
                        nearest = min(nearest,dx*dx+dy*dy)
                        fun add(j: Int) {
                            if (tags[j] == -1 && abs(mm[i]-mm[j]) <= limit) {
                                tags[j] = tag
                                queue[tail++] = j
                            }
                        }
                        if (i%width > 0) add(i-1)
                        if (i%width < width-1) add(i+1)
                        if (i >= width) add(i-width)
                        if (i+width < mm.size) add(i+width)
                    }
                    if (tail >= max(12,available/5) && nearest < best && nearest < 16) {
                        best = nearest
                        winner = tag
                    }
                }
            }
            for (i in tags.indices) if (!kept[i] && tags[i] != 0 && (winner == 0 || tags[i] == winner)) {
                kept[i] = true
                count++
            }
        }
    }
}
