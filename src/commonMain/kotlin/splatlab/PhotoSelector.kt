package splatlab

import kotlin.math.*

internal enum class PhotoIssue(val key: String, val hint: String) {
    DARK("tooDark","Add light so the camera can see details."),
    GLARE("glare","Move away from glare or bright light."),
    BLUR("blur","Hold steady and let the camera focus."),
    DETAIL("insufficientDetail","Include edges or patterns in different parts of the view."),
    OVERLAP("insufficientOverlap","Go back to the last view, then move slowly until the count goes up."),
    MATCHES("weakMatches","Too few details match. Pause with the same edges in view."),
    MOTION("waitingForMovement","Take a small step sideways.")
}

internal data class PhotoDecision(val issue: PhotoIssue? = null, val overlap: Int? = null,
                                  val matches: Int = 0, val probes: Int = 0,
                                  val waitForMotion: Boolean = false, val recovered: Boolean = false,
                                  val retrace: Boolean = false, val depthOverlap: Int? = null,
                                  val earlier: Int = 0) {
    val hint get() = issue?.hint
    val insufficientOverlap get() = issue == PhotoIssue.OVERLAP
}

/** Resolution-bounded camera checks. The reference advances only after append. */
internal class PhotoSelector(mode: ScanMode) {
    private var last: SelectionView? = null
    private val recent = ArrayDeque<SelectionView>()
    private var pending: SelectionView? = null
    private val sharpness = mutableListOf<Double>()
    private var failures = 0
    private val room = mode == ScanMode.ROOM
    private val objectMode = mode == ScanMode.FULL || mode == ScanMode.PARTIAL

    fun evaluate(sample: Sample, early: Boolean = false, recovering: Boolean = false): PhotoDecision {
        pending = null
        val b = SelectionView(sample)
        if (b.dark > .87) return PhotoDecision(PhotoIssue.DARK)
        if (b.bright > .87) return PhotoDecision(PhotoIssue.GLARE)
        val a = last
        // Every accepted view becomes the next reference. A single region
        // can never meet the two-region match requirement, even on a retry.
        if (b.probes.size < 4 || b.regionCount < 2)
            return PhotoDecision(PhotoIssue.DETAIL,probes=b.probes.size)
        if (a != null && b.sharp < sharpness.sorted()[sharpness.size/2]*.18) {
            failures++
            return PhotoDecision(PhotoIssue.BLUR)
        }
        if (a == null) {
            pending = b
            return PhotoDecision()
        }
        val decision = compare(a,b,early)
        if (!room || !recovering || decision.issue != PhotoIssue.OVERLAP && decision.issue != PhotoIssue.MATCHES)
            return decision

        // Reconnect through a nearby saved view if the last one is a dead end.
        // Require broad, strong evidence and reject repeats of that view too.
        // Test the closest pose first so a return to a saved pose isn't
        // accepted as a new view merely because another photo overlaps it.
        val nearest = recent.withIndex().sortedBy { (_,ref) ->
            val t = b.pose.center-ref.pose.center
            val q = b.pose.qxyzw
            val dot = q.indices.sumOf { q[it]*ref.pose.qxyzw[it] }
            t.x*t.x+t.y*t.y+t.z*t.z + 4*(1-dot*dot)
        }
        for ((i,ref) in nearest) {
            val measured = PhotoLink(ref,b)
            // Bound the extra inverse-depth search on the camera thread.
            val link = if (i == nearest.first().index && measured.canVerifyDepth)
                PhotoLink(ref,b,ignoreDepth=true) else measured
            if (!link.strong) continue
            val overlap = min(measured.projectedOverlap,link.overlap)
            val matched = PhotoDecision(null,overlap,link.matches,ref.probes.size,
                depthOverlap=measured.overlap.takeIf { link !== measured },earlier=i+1)
            if (link.motion < .035) return matched.copy(issue=PhotoIssue.MOTION)
            if (early && overlap > 85) continue
            pending = b
            failures = 0
            return matched
        }
        return decision
    }

    private fun compare(a: SelectionView, b: SelectionView, early: Boolean): PhotoDecision {
        var link = PhotoLink(a,b)
        val n = a.probes.size
        val required = max(4,ceil(n*.28).toInt())
        var recovered = false
        var depthOverlap: Int? = null
        var projected = 100
        fun result(issue: PhotoIssue?, wait: Boolean = false) =
            PhotoDecision(issue,min(projected,link.overlap),link.matches,n,wait,recovered,depthOverlap=depthOverlap)
        // Automatic depth can shift as the phone learns a wall's distance.
        // Only reconsider an occlusion veto, never an out-of-frame view.
        // Verify the same pair independently using the RGB-only matcher.
        if (room && link.canVerifyDepth) {
            val rgb = PhotoLink(a,b,ignoreDepth=true)
            if (rgb.strong) {
                depthOverlap = link.overlap
                projected = link.projectedOverlap
                link = rgb
            }
        }
        if (link.overlap < 65) return result(PhotoIssue.OVERLAP)
        if (link.matches < required || link.regions < 2) {
            // Retry against the same saved photo. Smoothing suppresses independent
            // sensor noise but makes accidental matches easier, so demand more evidence.
            if (++failures < 2) return result(PhotoIssue.MATCHES)
            val retry = PhotoLink(a,b,denoise=true)
            if (retry.overlap < 65 || retry.matches < max(6,required) || retry.regions < 3)
                return result(PhotoIssue.MATCHES).copy(retrace=true)
            link = retry
            recovered = true
        }
        failures = 0
        // Accept an intermediate view before a normal movement threshold
        // would lose overlap, but don't spend slots on tiny changes.
        if (early && min(projected,link.overlap) > 85) return result(null,true)
        if (link.motion < .006 || link.motion < .035 && (!objectMode || link.baseline < .03))
            return result(PhotoIssue.MOTION)
        pending = b
        return result(null)
    }

    fun commit() {
        val accepted = checkNotNull(pending)
        if (room) last?.let {
            recent.addFirst(it)
            if (recent.size > 4) recent.removeLast()
        }
        last = accepted
        sharpness.add(accepted.sharp)
        pending = null
    }
}

private const val R = 3
private const val MIN_VARIANCE = 49*49*4

private class SelectionView(sample: Sample) {
    val pose = sample.frame.scanFromCameraGL
    private val size = sample.frame.imageSize
    private val scale = max(1,(max(size[0],size[1])+159)/160)
    val w = size[0]/scale
    val h = size[1]/scale
    val k = sample.frame.intrinsicsPx.run { Lens(fx/scale,fy/scale,cx/scale,cy/scale) }
    val gray = IntArray(w*h)
    val smoothed by lazy {
        val pixels = gray.copyOf()
        for (y in 1 until h-1) for (x in 1 until w-1) {
            val i = y*w+x
            fun row(p: Int) = gray[p-1]+2*gray[p]+gray[p+1]
            pixels[i] = (row(i-w)+2*row(i)+row(i+w)+8)/16
        }
        pixels
    }
    val depth = IntArray(w*h)
    val automatic = sample.frame.depth?.source == "arcore-automatic"
    val crop = sample.frame.objectCrop && sample.frame.depth?.source != "arcore-features"
    val probes = ArrayList<Int>(80)
    val regions = IntArray(80)
    val regionCount get() = regions.fold(0) { mask,bit -> mask or bit }.countOneBits()
    val dark: Double
    val bright: Double
    val sharp: Double

    init {
        var blacks = 0
        var whites = 0
        var count = 0
        var energy = 0.0
        var contrast = 0.0
        var left = w
        var top = h
        var right = 0
        var bottom = 0
        for (i in gray.indices) {
            val p = (i/w*size[0]+i%w)*scale
            var sum = 0
            for (dy in 0 until scale) for (dx in 0 until scale) {
                val c = sample.colors[p+dy*size[0]+dx]
                sum += (c shr 16 and 255)+2*(c shr 8 and 255)+(c and 255)
            }
            gray[i] = sum/(4*scale*scale)
            if (p < sample.mm.size && sample.mm[p] in 150..8000 && (sample.confidence[p].toInt() and 255) >= 64)
                depth[i] = sample.mm[p]
            if (crop && depth[i] == 0) continue
            left = min(left,i%w)
            top = min(top,i/w)
            right = max(right,i%w+1)
            bottom = max(bottom,i/w+1)
            count++
            if (gray[i] < 14) blacks++
            if (gray[i] > 247) whites++
        }
        dark = blacks.toDouble()/max(1,count)
        bright = whites.toDouble()/max(1,count)
        // One textured location per tile. Strong corners get priority over edges.
        // Tile the selection itself so a small crop can still earn distributed matches.
        fun rowEdge(y: Int) = top+(bottom-top)*y/8
        fun colEdge(x: Int) = left+(right-left)*x/10
        for (row in 0 until 8) for (col in 0 until 10) {
            var best = 0
            var score = 0
            var peak = 0
            var peakScore = 0
            var noise = 0
            var samples = 0
            var low = 255
            var high = 0
            for (y in max(R,rowEdge(row)) until min(h-R,rowEdge(row+1)))
                for (x in max(R,colEdge(col)) until min(w-R,colEdge(col+1))) {
                    val i = y*w+x
                    if (crop && depth[i] == 0) continue
                    val lap = 4*gray[i]-gray[i-1]-gray[i+1]-gray[i-w]-gray[i+w]
                    energy += lap*lap
                    val across = gray[i]-gray[i+R]
                    val down = gray[i]-gray[i+R*w]
                    contrast += across*across+down*down
                    high = max(high,gray[i])
                    low = min(low,gray[i])
                    // Mixed differences cancel smooth ramps. Average gradients
                    // across three rows/columns to favor edges over single hot pixels.
                    noise += abs(gray[i]-gray[i+1]-gray[i+w]+gray[i+w+1])
                    samples++
                    val xDiff = gray[i-1]-gray[i+1]
                    val yDiff = gray[i-w]-gray[i+w]
                    val raw = abs(xDiff)+abs(yDiff)+min(abs(xDiff),abs(yDiff))
                    if (raw > peakScore) { peakScore = raw; peak = i }
                    val dx = abs(xDiff+gray[i-w-1]-gray[i-w+1]+gray[i+w-1]-gray[i+w+1])/3
                    val dy = abs(yDiff+gray[i-w-1]-gray[i+w-1]+gray[i-w+1]-gray[i+w+1])/3
                    val strength = dx+dy+min(dx,dy)
                    if (strength > score) { score = strength; best = i }
                }
            val threshold = ((high-low)/3).coerceIn(8,24)
            val noiseFloor = 4*noise/max(1,samples)
            // Preserve precise corner locations for high-contrast detail.
            val strong = high-low >= 60 && peakScore >= 24
            if (strong || score >= max(threshold,noiseFloor)) {
                // Ignore isolated pixels too faint to pass the matcher's
                // patch contrast check, even when they pass the edge test.
                val p = if (strong) peak else best
                var sum = 0
                var squares = 0
                for (dy in -R..R) for (dx in -R..R) {
                    val v = gray[p+dy*w+dx]
                    sum += v
                    squares += v*v
                }
                if (49*squares-sum*sum < MIN_VARIANCE) continue
                regions[probes.size] = 1 shl (row/2*5+col/2)
                probes.add(p)
            }
        }
        // A gain change scales both energies equally. Blur primarily removes
        // high frequencies, while detail spanning several pixels survives.
        sharp = energy/max(contrast,16.0*max(1,count))
    }
}

private class PhotoLink(val a: SelectionView, val b: SelectionView, denoise: Boolean = false,
                        private val ignoreDepth: Boolean = false) {
    private val reference = if (denoise) a.smoothed else a.gray
    private val current = if (denoise) b.smoothed else b.gray
    private val offset = b.pose.rotate(a.pose.center-b.pose.center,true)
    val baseline = sqrt(offset.x*offset.x+offset.y*offset.y+offset.z*offset.z)
    private val patch = IntArray(49)
    private var norm = 0.0
    private var regionMask = 0
    val regions get() = regionMask.countOneBits()
    val matches: Int
    val motion: Double
    val overlap: Int
    val projectedOverlap: Int
    val canVerifyDepth get() = !a.crop && !b.crop && (a.automatic || b.automatic) &&
        overlap < 65 && projectedOverlap >= 65
    val strong get() = overlap >= 65 && regions >= 4 &&
        matches >= max(8,ceil(a.probes.size*.4).toInt())

    init {
        val shifts = mutableListOf<Double>()
        val ranges = mutableListOf<Double>()
        for ((index,i) in a.probes.withIndex()) {
            val x = i%a.w
            val y = i/a.w
            var sum = 0
            var j = 0
            for (dy in -R..R) for (dx in -R..R) {
                val value = reference[i+dy*a.w+dx]
                patch[j++] = value
                sum += value
            }
            var variance = 0.0
            for (t in patch.indices) {
                val v = patch[t]*49-sum
                patch[t] = v
                variance += v*v
            }
            norm = sqrt(variance/49)
            if (variance < 49.0*MIN_VARIANCE) continue
            val ray = b.pose.rotate(a.k.unproject(x,y,1.0,a.pose)-a.pose.center,true)
            var best = if (denoise) .85 else .76
            var range = 0.0
            var shift = 0.0
            // Sweep inverse depth along the epipolar line when depth is absent.
            val measured = if (ignoreDepth) 0 else a.depth[i]
            val steps = if (measured > 0) 4 else (baseline*b.k.fx*6).toInt().coerceIn(4,64)
            var lastU = -100
            var lastV = -100
            for (s in 0..steps) {
                val inv = if (measured > 0) (800.0+100*s)/measured else .1+6.5*s/steps
                val z = -ray.z-offset.z*inv
                if (z < .15) continue
                val u = (b.k.cx+b.k.fx*(ray.x+offset.x*inv)/z).roundToInt()
                val v = (b.k.cy-b.k.fy*(ray.y+offset.y*inv)/z).roundToInt()
                if (u == lastU && v == lastV) continue
                lastU = u
                lastV = v
                for (yy in v-1..v+1) for (xx in u-1..u+1) {
                    if (xx !in R until b.w-R || yy !in R until b.h-R) continue
                    val p = yy*b.w+xx
                    if (b.crop && b.depth[p] == 0) continue
                    val score = correlation(p)
                    if (score > best) {
                        best = score
                        range = 1/inv
                        shift = hypot(xx.toDouble()/b.w-x.toDouble()/a.w,yy.toDouble()/b.h-y.toDouble()/a.h)
                    }
                }
            }
            if (range == 0.0) continue
            regionMask = regionMask or a.regions[index]
            ranges.add(range)
            shifts.add(shift)
        }
        matches = shifts.size
        motion = shifts.sorted().getOrNull(matches/2) ?: 0.0
        val fallback = ranges.sorted().getOrNull(matches/2) ?: 1.0
        val forward = visible(a,b,fallback)
        val backward = visible(b,a,fallback)
        projectedOverlap = min(forward.projected,backward.projected)
        overlap = min(forward.visible,backward.visible)
    }

    // Zero-mean normalized correlation tolerates a change in gain or brightness.
    private fun correlation(p: Int): Double {
        var sum = 0
        var squares = 0
        var dot = 0
        var j = 0
        for (dy in -R..R) for (dx in -R..R) {
            val v = current[p+dy*b.w+dx]
            sum += v
            squares += v*v
            dot += patch[j++]*v
        }
        val variance = 49*squares-sum*sum
        return if (variance < MIN_VARIANCE) 0.0 else dot/(norm*sqrt(variance.toDouble()))
    }

    private data class Coverage(val projected: Int, val visible: Int)

    private fun visible(from: SelectionView, to: SelectionView, fallback: Double): Coverage {
        // Precompute the relative transform once per direction on the GL thread.
        fun rotate(p: Vec) = to.pose.rotate(from.pose.rotate(p),true)
        val right = rotate(Vec(1.0,0.0,0.0))
        val up = rotate(Vec(0.0,1.0,0.0))
        val forward = rotate(Vec(0.0,0.0,-1.0))
        val origin = to.pose.rotate(from.pose.center-to.pose.center,true)
        var total = 0
        var inside = 0
        var projected = 0
        for (y in 1 until from.h step 3) for (x in 1 until from.w step 3) {
            val mm = if (ignoreDepth) 0 else from.depth[y*from.w+x]
            if (from.crop && mm == 0) continue
            total++
            val distance = if (mm > 0) mm*.001 else fallback
            val dx = (x-from.k.cx)*distance/from.k.fx
            val dy = (from.k.cy-y)*distance/from.k.fy
            val z = -(origin.z+right.z*dx+up.z*dy+forward.z*distance)
            if (z <= 0.0) continue
            val xx = (to.k.cx+to.k.fx*(origin.x+right.x*dx+up.x*dy+forward.x*distance)/z).roundToInt()
            val yy = (to.k.cy-to.k.fy*(origin.y+right.y*dx+up.y*dy+forward.y*distance)/z).roundToInt()
            if (xx !in 0 until to.w || yy !in 0 until to.h) continue
            val other = to.depth[yy*to.w+xx]
            if (to.crop && other == 0) continue
            projected++
            if (mm > 0 && other > 0 && z*1000 > other*1.12+40) continue
            inside++
        }
        fun percent(n: Int) = (100.0*n/max(1,total)).roundToInt()
        return Coverage(percent(projected),percent(inside))
    }
}
