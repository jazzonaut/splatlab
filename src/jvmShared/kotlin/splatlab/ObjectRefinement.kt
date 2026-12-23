package splatlab

import kotlin.math.*

internal data class ObjectFit(val samples: Map<Int,Sample>, val aligned: Int, val originals: Map<Int,Sample>)

private data class Cut(val sample: Sample, val fraction: Double, val sharpness: Double, val border: Double)

private class Region(val sample: Sample) {
    val w = sample.frame.imageSize[0]
    val h = sample.frame.imageSize[1]
    val valid = BooleanArray(w*h) { sample.mm[it] in 150..8000 && sample.confidence[it].toInt()!=0 }
    val count = valid.count { it }
    val chroma = IntArray(w*h) { i ->
        val c = sample.colors[i]
        val r = c shr 16 and 255
        val g = c shr 8 and 255
        val b = c and 255
        val hi = maxOf(r,g,b)
        min(3*(hi-minOf(r,g,b))/2,255*(hi-minOf(r,g,b))/(hi+30))
    }
    val mask = BooleanArray(w*h)
    var area = 0
    var sharpness = 0.0
    var border = 0.0

    // Two chroma groups. Require strong separation and check that the more
    // colorful group is concentrated inside the crop before trusting it.
    fun segment(): Boolean {
        if (count < 100) return false
        var low = 24
        var high = 148
        repeat(5) {
            var a = 0; var b = 0; var n = 0
            for (i in valid.indices) if (valid[i]) {
                if (chroma[i] <= (low+high)/2) { a += chroma[i]; n++ } else b += chroma[i]
            }
            if (n == 0 || n == count) return false
            low = a/n
            high = b/(count-n)
        }
        if (high-low < 52 || high < 90) return false
        val threshold = low+(high-low)*.4
        val queue = IntArray(mask.size)
        val seen = BooleanArray(mask.size)
        fun component(seed: Int, foreground: Boolean): Int {
            var start = 0
            var end = 0
            fun add(i: Int) {
                if (!seen[i] && (if (foreground) valid[i] && chroma[i] >= threshold else valid[i] && !mask[i])) {
                    seen[i] = true
                    queue[end++] = i
                }
            }
            add(seed)
            while (start < end) {
                val i = queue[start++]
                if (i%w > 0) add(i-1)
                if (i%w < w-1) add(i+1)
                if (i >= w) add(i-w)
                if (i+w < mask.size) add(i+w)
            }
            return end
        }
        for (i in mask.indices) if (!seen[i] && valid[i] && chroma[i] >= threshold) {
            val n = component(i,true)
            if (n > area) {
                mask.fill(false)
                for (j in 0 until n) mask[queue[j]] = true
                area = n
            }
        }
        if (area < max(40,count/10)) return false
        // Restore small enclosed low-chroma details such as labels and highlights.
        seen.fill(false)
        for (i in mask.indices) if (valid[i] && !mask[i] && !seen[i]) {
            val n = component(i,false)
            if (n > area/7) continue
            if ((0 until n).all { val p = queue[it]; valid[p] && p%w in 1 until w-1 && p/w in 1 until h-1 }) {
                for (j in 0 until n) mask[queue[j]] = true
            }
        }
        area = mask.count { it }
        var edges = 0
        var touches = 0
        var energy = 0.0
        var pixels = 0
        for (i in mask.indices) if (mask[i]) {
            val outside = i%w == 0 || i%w == w-1 || i < w || i >= mask.size-w
            if (outside || !valid[i-1] || !valid[i+1] || !valid[i-w] || !valid[i+w]) touches++
            if (outside || !mask[i-1] || !mask[i+1] || !mask[i-w] || !mask[i+w]) edges++
            else {
                fun gray(k: Int) = sample.colors[k] shr 8 and 255
                val lap = 4*gray(i)-gray(i-1)-gray(i+1)-gray(i-w)-gray(i+w)
                energy += min(4096,lap*lap)
                pixels++
            }
        }
        border = touches.toDouble()/max(1,edges)
        sharpness = energy/max(1,pixels)
        return true
    }

    fun cut(): Cut {
        val colors = sample.colors.copyOf()
        val depths = sample.mm.copyOf()
        val quality = sample.confidence.copyOf()
        for (i in mask.indices) if (!mask[i]) {
            colors[i] = 0xff000000.toInt()
            depths[i] = 0
            quality[i] = 0
        }
        return Cut(Sample(sample.frame,colors,depths,quality),area.toDouble()/mask.size,sharpness,border)
    }
}

private fun List<Double>.median() = sorted()[size/2]
private fun Vec.norm() = sqrt(x*x+y*y+z*z)
private fun List<Vec>.middle() = Vec(map { it.x }.median(),map { it.y }.median(),map { it.z }.median())

// Match high-contrast interior patches near their calibrated projections.
// Only apply a small translation if independent matches agree in 3D.
internal fun translation(a: Photo,b: Photo): Vec? {
    val offsets = mutableListOf<Vec>()
    val lens = a.frame.intrinsicsPx
    val other = b.frame.intrinsicsPx
    val patch = IntArray(25)
    val radius = (b.width/12).coerceIn(5,18)
    val step = max(3,a.width/32)
    for (y in 3 until a.height-3 step step) for (x in 3 until a.width-3 step step) {
        val z = a.sample.mm[y*a.width+x]
        if (z == 0) continue
        val p = lens.unproject(x,y,z/1000.0,a.pose)
        val (u,v) = other.project(p,b.pose) ?: continue
        var sum = 0
        var n = 0
        for (dy in -2..2) for (dx in -2..2) {
            val k = (y+dy)*a.width+x+dx
            if (a.sample.mm[k] != 0) { patch[n++] = a.gray[k]; sum += a.gray[k] }
        }
        if (n != 25) continue
        var norm = 0.0
        for (i in patch.indices) {
            patch[i] = 25*patch[i]-sum
            norm += patch[i]*patch[i]
        }
        if (norm < 1000000) continue
        val scale = sqrt(norm/25)
        var best = .83
        var bx = -1; var by = -1
        val cx = u.roundToInt(); val cy = v.roundToInt()
        for (ty in max(2,cy-radius)..min(b.height-3,cy+radius))
            for (tx in max(2,cx-radius)..min(b.width-3,cx+radius)) {
                if (b.sample.mm[ty*b.width+tx] == 0) continue
                val score = b.correlation(tx,ty,patch,scale)
                if (score > best) { best = score; bx = tx; by = ty }
            }
        if (bx < 0) continue
        val q = other.unproject(bx,by,b.sample.mm[by*b.width+bx]/1000.0,b.pose)
        if ((q-p).norm() < .045) offsets.add(q-p)
    }
    if (offsets.size < 5) return null
    val center = offsets.middle()
    val inliers = offsets.filter { (it-center).norm() < .009 }
    if (inliers.size < max(5,offsets.size/2)) return null
    return inliers.middle()
}

internal fun refineObjects(source: FrameSource, holdout: Set<Int>, tick: () -> Unit): ObjectFit? {
    // Only keep the masked samples and original validation views in memory.
    val originals = mutableMapOf<Int,Sample>()
    val segmented = mutableMapOf<Int,Cut>()
    for (i in source.frames.indices) {
        tick()
        val sample = source.read(i)
        if (i in holdout) originals[i] = sample
        val region = Region(sample)
        if (region.segment()) segmented[i] = region.cut()
    }
    val train = segmented.filterKeys { it !in holdout }
    if (train.size < max(3.0,(source.frames.size-holdout.size)*.6) || !holdout.all { it in segmented }) return null
    if (train.values.map { it.border }.median() > .65) return null
    val typical = train.values.map { it.fraction }.median()
    val sharp = train.values.map { it.sharpness }.median()
    val good = segmented.filter { (i,r) ->
        i in holdout || (r.fraction >= typical*.48 && r.sharpness >= sharp*.12 && r.border < .85)
    }
    val keys = good.keys.filterNot { it in holdout }
    if (keys.size < 3) return null
    val samples = good.mapValues { it.value.sample }.toMutableMap()
    val photos = keys.associateWith { Photo(samples.getValue(it)) }
    val shifts = mutableMapOf<Int,MutableList<Vec>>()
    val pairs = keys.flatMapIndexed { index,i ->
        keys.drop(index+1).sortedBy { j -> (photos.getValue(i).pose.center-photos.getValue(j).pose.center).norm() }
            .take(2).map { j -> i to j }
    }
    for ((i,j) in pairs) {
        tick()
        val a = photos.getValue(i); val b = photos.getValue(j)
        if ((a.pose.center-b.pose.center).norm() > .12) continue
        val delta = translation(a,b) ?: continue
        shifts.getOrPut(i) { mutableListOf() }.add(delta*.5)
        shifts.getOrPut(j) { mutableListOf() }.add(delta*(-.5))
    }
    for ((i,list) in shifts) {
        val sample = samples.getValue(i)
        val pose = sample.frame.scanFromCameraGL
        val t = pose.center+list.reduce(Vec::plus)*(1.0/list.size)
        samples[i] = sample.copy(frame=sample.frame.copy(scanFromCameraGL=pose.copy(tMeters=listOf(t.x,t.y,t.z))))
    }
    return ObjectFit(samples,shifts.size,originals)
}
