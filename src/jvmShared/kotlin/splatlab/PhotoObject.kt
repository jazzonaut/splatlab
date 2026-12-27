package splatlab

import java.io.File
import kotlin.math.*

internal data class PhotoPick(val frameId: Int, val u: Double, val v: Double)

private fun Vec.dotPhoto(b: Vec) = x*b.x+y*b.y+z*b.z
private fun Vec.lengthPhoto() = sqrt(dotPhoto(this))
private fun Vec.unitPhoto() = this*(1/max(1e-9,lengthPhoto()))
private fun List<Double>.middle() = sorted()[size/2]
private const val SIDES = 32
private val dx = DoubleArray(SIDES) { cos(2*PI*it/SIDES) }
private val dy = DoubleArray(SIDES) { sin(2*PI*it/SIDES) }

private class Outline(val sample: Sample, val mask: BooleanArray, val x: Double, val y: Double,
                      val radius: Double, val clipped: Boolean) {
    val f = sample.frame
    val pose = f.scanFromCameraGL
    val origin = pose.center
    val lens = f.intrinsicsPx
    val ray = pose.rotate(Vec((x-lens.cx)/lens.fx,(lens.cy-y)/lens.fy,-1.0)).unitPhoto()
    val angular = radius/lens.fx
    val w = f.imageSize.first()
    val h = f.imageSize.last()
    val right = pose.rotate(Vec(lens.fx,0.0,0.0))
    val down = pose.rotate(Vec(0.0,-lens.fy,0.0))
    val forward = pose.rotate(Vec(0.0,0.0,-1.0))

    // Compensate a small image-plane offset between the tracked pose and
    // the observed silhouette. Never move a clipped or validation outline.
    fun registered(center: Vec): Outline {
        if (clipped) return this
        val (u,v) = lens.project(center,pose) ?: return this
        val fraction = min(.85,.22*radius/max(1.0,hypot(x-u,y-v)))
        val adjusted = lens.copy(cx=lens.cx+(x-u)*fraction,cy=lens.cy+(y-v)*fraction)
        return Outline(sample.copy(frame=f.copy(intrinsicsPx=adjusted)),mask,x,y,radius,clipped)
    }

    fun pixel(p: Vec): Int {
        val a = p-origin
        val z = a.dotPhoto(forward)
        if (z <= .1) return -1
        val u = (lens.cx+a.dotPhoto(right)/z).roundToInt()
        val v = (lens.cy+a.dotPhoto(down)/z).roundToInt()
        return if (u in 0 until w && v in 0 until h) v*w+u else -1
    }

    fun error(p: Vec): Double {
        val a = p-origin
        val z = a.dotPhoto(ray)
        return if (z < .11) Double.POSITIVE_INFINITY else a.cross(ray).lengthPhoto()/(angular*z)
    }
}

private fun hue(c: Int): Vec {
    val r = (c shr 16 and 255).toDouble()
    val g = (c shr 8 and 255).toDouble()
    val b = (c and 255).toDouble()
    return Vec(r-g,g-b,b-r)
}

// Relative chroma keeps shadowed foreground connected across exposure changes.
// Keep a noise floor so dark neutral pixels cannot dominate the outline.
private fun isChromatic(c: Int, hue: Vec): Boolean {
    val peak = maxOf(c shr 16 and 255,c shr 8 and 255,c and 255)
    return hue.lengthPhoto() > max(28.0,.48*peak)
}

// Match connected chromatic regions across the photos. An explicit tap takes
// precedence over the stored depth hint. Never treat missing depth as black.
private fun outline(s: Sample, pick: PhotoPick?, preferred: Vec?): Outline? {
    val f = s.frame
    val (w,h) = f.imageSize
    val n = w*h
    val legacy = f.objectCrop && !f.fullColor
    val target = pick?.takeIf { it.frameId == f.frameId }
    val candidates = BooleanArray(n)
    for (i in candidates.indices) {
        val c = s.colors[i]
        val v = hue(c)
        candidates[i] = isChromatic(c,v) && (preferred == null || v.unitPhoto().dotPhoto(preferred) > .45)
    }
    val queue = IntArray(n)
    var best = 0.0
    var bestPixels = IntArray(0)
    for (seed in candidates.indices) {
        if (!candidates[seed]) continue
        var head = 0
        var tail = 0
        var support = 0
        var nearest = Double.POSITIVE_INFINITY
        fun add(i: Int) {
            if (candidates[i]) { candidates[i] = false; queue[tail++] = i }
        }
        add(seed)
        while (head < tail) {
            val i = queue[head++]
            val x = i%w
            val y = i/w
            val u = x-w*(target?.u ?: .5)
            val v = y-h*(target?.v ?: .5)
            nearest = min(nearest,u*u+v*v)
            if (f.objectCrop && s.mm.getOrNull(i) != 0) support++
            if (x > 0) add(i-1)
            if (x+1 < w) add(i+1)
            if (y > 0) add(i-w)
            if (y+1 < h) add(i+w)
        }
        if (tail < max(40,n/300) || target != null && nearest > h*h*.0064) continue
        val score = (tail+if (pick == null) support*2 else 0)/(1+nearest*12/(h*h))
        if (score > best) { best = score; bestPixels = queue.copyOf(tail) }
    }
    if (bestPixels.isEmpty() || bestPixels.size > .68*n) return null
    // Intersect supporting half planes to close highlights and printed labels.
    val bounds = DoubleArray(SIDES) { Double.NEGATIVE_INFINITY }
    for (i in bestPixels) for (j in bounds.indices)
        bounds[j] = max(bounds[j],dx[j]*(i%w)+dy[j]*(i/w))
    val x = (bounds[0]-bounds[16])*.5
    val y = (bounds[8]-bounds[24])*.5
    val radius = (bounds[0]+bounds[16]+bounds[8]+bounds[24])*.25
    if (radius < 4 || bestPixels.size < radius*radius*.55) return null
    val mask = BooleanArray(n)
    var missing = 0
    var total = 0
    for (i in mask.indices) {
        val u = i%w
        val v = i/w
        if (bounds.indices.any { dx[it]*u+dy[it]*v > bounds[it]+.5 }) continue
        mask[i] = true
        total++
        if (legacy && s.mm[i] == 0) missing++
    }
    return Outline(s,mask,x,y,radius,missing > total/12 || x-radius < 1 || y-radius < 1 ||
        x+radius >= w-1 || y+radius >= h-1)
}

private fun triangulate(views: List<Outline>): Vec? {
    // Generate centers from non-parallel ray pairs, then minimize perpendicular
    // distances over the consensus set. A changed tracking origin cannot vote
    // itself into the fit with a single late frame.
    var best = 0.0
    var center: Vec? = null
    for ((i,a) in views.withIndex()) for (b in views.take(i)) {
        val d = b.origin-a.origin
        val c = a.ray.dotPhoto(b.ray)
        if (abs(c) > .98 || d.lengthPhoto() < .025) continue
        val z = (d.dotPhoto(a.ray)-c*d.dotPhoto(b.ray))/(1-c*c)
        val p = (a.origin+a.ray*z+b.origin+b.ray*(z*c-d.dotPhoto(b.ray)))*.5
        val score = views.sumOf { max(0.0,1-(it.error(p)/.43).pow(2)) }
        if (score > best) { best = score; center = p }
    }
    var p = center ?: return null
    repeat(18) {
        val good = views.filter { it.error(p) < .35 }
        if (good.size < 3) return null
        p = good.map { it.origin+it.ray*((p-it.origin).dotPhoto(it.ray)) }.reduce(Vec::plus)*(1.0/good.size)
    }
    return p
}

private const val PHOTO_SOURCE = "photo-silhouettes"

private data class Shell(val model: GaussianBaseline, val views: List<Outline>,
                         val validation: Collection<Outline>, val draft: PhotoDraft?)

internal data class PhotoDraft(val color: SplatModel, val coverage: SplatModel,
                              val frames: Int, val matched: Int, val visible: Int,
                              val confirmed: Int, val cells: Int, val spread: Int, val latestMatched: Boolean) {
    val percent get() = 100*confirmed/max(1,visible)
    fun advice(mode: ScanMode, progress: GuideProgress): String = when {
        frames >= 32 -> "Frame limit · Save scan"
        !latestMatched -> "Last view missed · Recenter the subject"
        mode == ScanMode.FULL && progress.directions < SECTORS -> "Circle toward gaps in the ring"
        mode == ScanMode.FULL && progress.extra < 2 -> "Raise the camera and angle down"
        mode == ScanMode.FULL && confirmed*100 < cells*62 -> "Orbit the draft · Revisit gray sides"
        matched < 8 || spread < 55 -> "Step sideways in a wider arc"
        percent < 60 -> "Revisit amber from a new angle"
        mode == ScanMode.FULL -> "Good orbit · Check gaps, then save"
        else -> "Good for this side · Save if it looks right"
    }
}

/** Conflated camera snapshots are append-only for the lifetime of a recording.
 * Cache outlines so only new photos need segmentation on each update. */
internal class LivePhotoDraft {
    private val cache = mutableMapOf<Int,Outline?>()
    fun update(samples: List<Sample>, checkActive: () -> Unit): PhotoDraft? {
        if (samples.size < 5 || samples.any { it.frame.objectCount > 1 }) return null
        val source = object : FrameSource {
            override val frames = samples.map { it.frame }
            override fun read(index: Int) = samples[index]
        }
        return buildShell(source,null,mobileHoldout(source.frames),cache) { checkActive() }?.draft
    }
}

internal fun objectMask(sample: Sample, pick: PhotoPick? = null, reference: Sample? = null): BooleanArray? {
    val preferred = if (pick == null || reference == null) null else {
        val (w,h) = reference.frame.imageSize
        val color = reference.colors[(pick.u*w).toInt().coerceIn(0,w-1)+w*(pick.v*h).toInt().coerceIn(0,h-1)]
        hue(color).takeIf { isChromatic(color,it) }?.unitPhoto()
    }
    return outline(sample,pick,preferred)?.mask
}

private fun buildShell(source: FrameSource, pick: PhotoPick?, holdout: Set<Int>,
                       cache: MutableMap<Int,Outline?>?, progress: (Int) -> Unit): Shell? {
    val preferred = pick?.let {
        val s = source.read(source.frames.indexOfFirst { f -> f.frameId == it.frameId })
        val (w,h) = s.frame.imageSize
        val pixel = (it.u*w).toInt().coerceIn(0,w-1)+w*(it.v*h).toInt().coerceIn(0,h-1)
        hue(s.colors[pixel]).takeIf { v -> isChromatic(s.colors[pixel],v) }?.unitPhoto()
    }
    val outlines = source.frames.indices.mapNotNull { i ->
        progress(-2)
        val region = if (cache != null && cache.containsKey(i)) cache[i]
            else outline(source.read(i),pick,preferred).also { cache?.put(i,it) }
        region?.let { i to it }
    }.toMap()
    val training = outlines.filterKeys { it !in holdout }.values.toList()
    val center = triangulate(training) ?: return null
    val inliers = training.filter { it.error(center) < .40 }
    if (inliers.size < max(4,training.size/3)) return null
    val radius = inliers.map { it.angular*(center-it.origin).lengthPhoto() }.middle()
    if (radius !in .008..1.5) return null
    fun accepts(a: Outline) = a.error(center) < .40 &&
        a.angular*(center-a.origin).lengthPhoto()/radius in .62..1.50
    val views = inliers.filter(::accepts).map { if (cache == null) it.registered(center) else it }
    val validation = outlines.filter { (i,v) -> i in holdout && accepts(v) }.values
    if (views.size < 4 || validation.isEmpty() || views.none { a -> views.any { a.ray.dotPhoto(it.ray) < .9 } }) return null
    if (pick != null && outlines.values.none { it.f.frameId == pick.frameId && accepts(it) }) return null

    // Carve a bounded visual hull. Missing pixels in legacy crops are unknown.
    val side = if (cache == null) 160 else 36
    val middle = (side-1)*.5
    val plane = side*side
    val step = radius*2.7/side
    val volume = BooleanArray(side*plane)
    fun point(i: Int) = center+Vec(i%side-middle,i/side%side-middle,i/plane-middle)*step
    for (i in volume.indices) {
        if (i%plane == 0) progress(-2)
        val p = point(i)
        if ((p-center).lengthPhoto() > 1.22*radius) continue
        var tested = 0
        var hits = 0
        for (view in views) {
            val j = view.pixel(p)
            if (j < 0 || view.f.objectCrop && !view.f.fullColor && view.sample.mm[j] == 0) continue
            tested++
            if (view.mask[j]) hits++
        }
        volume[i] = tested >= 3 && hits >= tested-tested/5
    }
    val positions = ArrayList<Vec>()
    val colors = ArrayList<Vec>()
    val mapPoints = ArrayList<Vec>()
    val mapColors = ArrayList<Vec>()
    var visible = 0
    var confirmed = 0
    val adjacent = intArrayOf(-1,1,-side,side,-plane,plane)
    for (i in volume.indices) {
        if (!volume[i] || adjacent.count { volume[i+it] } !in 2..5) continue
        val p = point(i)
        val normal = (p-center).unitPhoto()
        var first: Vec? = null
        var multiple = false
        var weight = 0.0
        var color = Vec(0.0,0.0,0.0)
        for (view in views) {
            val j = view.pixel(p)
            if (j < 0 || !view.mask[j] || view.f.objectCrop && !view.f.fullColor && view.sample.mm[j] == 0) continue
            val direction = (view.origin-p).unitPhoto()
            val incidence = direction.dotPhoto(normal)
            // Exclude grazing views. Require two actual camera rays at least
            // 12 degrees apart before marking a patch well supported.
            if (cache != null && incidence >= .35) {
                if (first == null) first = direction
                else if (first.dotPhoto(direction) <= .9781476) multiple = true
            }
            if (incidence < .12) continue
            val w = incidence.pow(if (cache == null) 18 else 8)*if (view.clipped) .35 else 1.0
            val c = view.sample.colors[j]
            color += Vec((c shr 16 and 255).toDouble(),(c shr 8 and 255).toDouble(),(c and 255).toDouble())*w
            weight += w
        }
        if (cache != null) {
            mapPoints.add(p)
            if (first != null) visible++
            if (multiple) confirmed++
            mapColors.add(when {
                multiple -> Vec(.12,.95,.58)
                first != null -> Vec(1.0,.72,.10)
                else -> Vec(.34,.39,.46)
            })
        }
        if (weight < .000001) continue
        positions.add(p)
        colors.add(color*(1/(255*weight)))
    }
    if (positions.size !in 128..65536) return null
    val model = GaussianBaseline(positions,step*.76,PHOTO_SOURCE)
    colors.forEachIndexed { i,c -> model.initialize(i,c.x,c.y,c.z) }
    if (cache == null) return Shell(model,views,validation,null)
    val map = GaussianBaseline(mapPoints,step*.76,PHOTO_SOURCE)
    mapColors.forEachIndexed { i,c -> map.initialize(i,c.x,c.y,c.z) }
    val matched = views+validation
    val spread = views.maxOf { a -> views.maxOf { b ->
        acos(a.ray.dotPhoto(b.ray).coerceIn(-1.0,1.0))*180/PI
    } }.roundToInt()
    val draft = PhotoDraft(model.snapshot(),map.snapshot(),source.frames.size,matched.size,
        visible,confirmed,mapPoints.size,spread,matched.any { it.f.frameId == source.frames.last().frameId })
    return Shell(model,views,validation,draft)
}

internal fun fitPhotoObject(source: FrameSource, pick: PhotoPick?, holdout: Set<Int>, file: File,
                            passes: Int, preview: ((SplatModel) -> Unit)?, meter: BuildMeter?,
                            baseEnd: Double, progress: (Int) -> Unit): MobileResult? {
    meter?.begin("Finding the object",1,.04*baseEnd)
    val (shell,views,validation) = buildShell(source,pick,holdout,null,progress) ?: return null
    // Project the hull into each original camera to bound the depth search.
    // Unobserved regions cannot seed stereo or receive background colors.
    val indices = views.map { view -> source.frames.indexOfFirst { it.frameId == view.f.frameId } }
    fun detail(i: Int): Sample {
        val s = views[i].sample
        return (source as? ScanDirectory)?.detail(indices[i],s) ?: s
    }
    fun prior(i: Int): Sample {
        val s = detail(i)
        val f = s.frame
        val (w,h) = f.imageSize
        val pose = f.scanFromCameraGL
        val mm = IntArray(w*h)
        val confidence = ByteArray(w*h)
        val view = views[i]
        for (p in shell.centers) {
            val (u,v) = f.intrinsicsPx.project(p,pose) ?: continue
            val x = u.roundToInt()
            val y = v.roundToInt()
            val z = (-1000*pose.rotate(p-pose.center,true).z).roundToInt()
            if (z <= 0) continue
            for (b in max(0,y-2)..min(h-1,y+2)) for (a in max(0,x-2)..min(w-1,x+2)) {
                val j = b*w+a
                if (mm[j] != 0 && mm[j] <= z) continue
                if (!view.mask[b*view.h/h*view.w+a*view.w/w]) continue
                mm[j] = z
                confidence[j] = -1
            }
        }
        return s.copy(mm=mm,confidence=confidence)
    }
    meter?.begin("Aligning photos",views.size,.12*baseEnd)
    val stereo = DenseStereo(views.map { it.f },::prior,meter) { progress(-3) }
    val snapshot = shell.snapshot()
    val spacing = snapshot.data[3].toDouble()/.76
    val points = shell.centers.toMutableList()
    val detailColors = mutableListOf<Int>()
    val occupied = mutableSetOf<Long>()
    meter?.begin("Building object detail",views.size,.8*baseEnd)
    for (i in views.indices) {
        stereo.refine(i) { p,color,_ ->
            // Reject floating edge matches outside the multi-view foreground.
            var hits = 0
            for (v in views) {
                val j = v.pixel(p)
                if (j >= 0 && v.mask[j]) hits++
            }
            if (hits < views.size) return@refine
            fun key(a: Double) = floor(a/(spacing*.72)).toLong() and 0x1fffffL
            val cell = (key(p.x) shl 42) or (key(p.y) shl 21) or key(p.z)
            if (points.size < 65536 && occupied.add(cell)) {
                points.add(p)
                detailColors.add(color)
            }
        }
        meter?.advance()
    }
    val model = if (detailColors.isEmpty()) shell else {
        val radii = DoubleArray(points.size) { spacing*if (it < shell.centers.size) .76 else .50 }
        GaussianBaseline(points,spacing*.76,PHOTO_SOURCE,radii).also { m ->
            for (j in shell.centers.indices) {
                val b = j*SplatModel.STRIDE+12
                m.initialize(j,snapshot.data[b].toDouble(),snapshot.data[b+1].toDouble(),snapshot.data[b+2].toDouble())
            }
            detailColors.forEachIndexed { j,c ->
                m.initialize(j+shell.centers.size,(c shr 16 and 255)/255.0,(c shr 8 and 255)/255.0,(c and 255)/255.0)
            }
        }
    }
    fun target(v: Outline): MobileView {
        val s = v.sample
        val pixels = IntArray(s.colors.size) { i -> if (v.mask[i]) s.colors[i] else 0 }
        return trainingView(s.copy(colors=pixels,frame=s.frame.copy(objectCrop=true,fullColor=false)),false,
            if (s.frame.objectCrop && !s.frame.fullColor) s else null)
    }
    val tests = validation.map(::target)
    // Build one full-resolution target at a time on memory-constrained phones.
    fun score(): Double {
        var sum = 0.0
        var count = 0
        for (v in tests) {
            val image = model.render(v.frame)
            for (i in image.indices) if (!v.target[i].isNaN()) {
                val d = image[i]-v.target[i]
                sum += d*d
                count++
            }
        }
        return sum/count
    }
    val initial = score()
    if (!initial.isFinite()) return null
    var best = initial
    var winner = 0
    model.save(file)
    preview?.invoke(model.snapshot())
    meter?.begin("Fitting object colors",passes*views.size,baseEnd)
    for (pass in 1..passes) {
        for ((i,view) in views.withIndex()) {
            progress(pass-1)
            val v = target(view).let { it.copy(frame=it.frame.copy(scanFromCameraGL=stereo.pose(i))) }
            model.accumulate(v.frame,v.target)
            meter?.advance()
        }
        model.update()
        val error = score()
        if (error < best) {
            best = error
            winner = pass
            model.save(file)
            preview?.invoke(model.snapshot())
        }
    }
    val used = (views+validation).map { it.f.frameId }.toSet()
    return MobileResult(model.centers.size,winner,initial,best,PHOTO_SOURCE,false,initial,
        source.frames.map { it.frameId }.filterNot { it in used },segmented=true,silhouette=true,stereo=stereo.stats)
}
