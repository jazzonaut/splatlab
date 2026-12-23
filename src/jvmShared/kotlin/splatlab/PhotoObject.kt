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
        candidates[i] = v.lengthPhoto() > 70 && (preferred == null || v.unitPhoto().dotPhoto(preferred) > .45)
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

internal fun fitPhotoObject(source: FrameSource, pick: PhotoPick?, holdout: Set<Int>, file: File,
                            passes: Int, preview: ((SplatModel) -> Unit)?, progress: (Int) -> Unit): MobileResult? {
    val preferred = pick?.let {
        val s = source.read(source.frames.indexOfFirst { f -> f.frameId == it.frameId })
        val (w,h) = s.frame.imageSize
        val pixel = (it.u*w).toInt().coerceIn(0,w-1)+w*(it.v*h).toInt().coerceIn(0,h-1)
        hue(s.colors[pixel]).takeIf { v -> v.lengthPhoto() > 40 }?.unitPhoto()
    }
    val outlines = source.frames.indices.mapNotNull { i ->
        progress(-2)
        outline(source.read(i),pick,preferred)?.let { i to it }
    }.toMap()
    val training = outlines.filterKeys { it !in holdout }.values.toList()
    val center = triangulate(training) ?: return null
    val inliers = training.filter { it.error(center) < .40 }
    if (inliers.size < max(4,training.size/3)) return null
    val radius = inliers.map { it.angular*(center-it.origin).lengthPhoto() }.middle()
    if (radius !in .008..1.5) return null
    fun accepts(a: Outline) = a.error(center) < .40 &&
        a.angular*(center-a.origin).lengthPhoto()/radius in .62..1.50
    val views = inliers.filter(::accepts)
    val validation = outlines.filter { (i,v) -> i in holdout && accepts(v) }.values
    if (views.size < 4 || validation.isEmpty() || views.none { a -> views.any { a.ray.dotPhoto(it.ray) < .9 } }) return null
    if (pick != null && outlines.values.none { it.f.frameId == pick.frameId && accepts(it) }) return null

    // Carve a bounded visual hull. Missing pixels in legacy crops are unknown.
    val side = 64
    val plane = side*side
    val step = radius*2.7/side
    val volume = BooleanArray(side*plane)
    fun point(i: Int) = center+Vec(i%side-31.5,i/side%side-31.5,i/plane-31.5)*step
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
    val adjacent = intArrayOf(-1,1,-side,side,-plane,plane)
    for (i in volume.indices) {
        if (!volume[i] || adjacent.count { volume[i+it] } !in 2..5) continue
        val p = point(i)
        val normal = (p-center).unitPhoto()
        var weight = 0.0
        var color = Vec(0.0,0.0,0.0)
        for (view in views) {
            val j = view.pixel(p)
            if (j < 0 || !view.mask[j] || view.f.objectCrop && !view.f.fullColor && view.sample.mm[j] == 0) continue
            val incidence = (view.origin-p).unitPhoto().dotPhoto(normal)
            if (incidence < .12) continue
            val w = incidence.pow(8)*if (view.clipped) .35 else 1.0
            val c = view.sample.colors[j]
            color += Vec((c shr 16 and 255).toDouble(),(c shr 8 and 255).toDouble(),(c and 255).toDouble())*w
            weight += w
        }
        if (weight < .000001) continue
        positions.add(p)
        colors.add(color*(1/(255*weight)))
    }
    if (positions.size !in 128..8192) return null
    val model = GaussianBaseline(positions,step*.76,PHOTO_SOURCE)
    colors.forEachIndexed { i,c -> model.initialize(i,c.x,c.y,c.z) }
    fun target(v: Outline): MobileView {
        val s = v.sample
        val pixels = IntArray(s.colors.size) { i -> if (v.mask[i]) s.colors[i] else 0 }
        return trainingView(s.copy(colors=pixels,frame=s.frame.copy(objectCrop=true,fullColor=false)),false,
            if (s.frame.objectCrop && !s.frame.fullColor) s else null)
    }
    val tests = validation.map(::target)
    val train = views.map(::target)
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
    for (pass in 1..passes) {
        for (v in train) {
            progress(pass-1)
            model.accumulate(v.frame,v.target)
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
    return MobileResult(positions.size,winner,initial,best,PHOTO_SOURCE,false,initial,
        source.frames.map { it.frameId }.filterNot { it in used },segmented=true,silhouette=true)
}
