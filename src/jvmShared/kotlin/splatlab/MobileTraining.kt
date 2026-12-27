package splatlab

import java.io.File
import kotlin.math.*

internal data class MobileView(val frame: Frame, val target: DoubleArray)
internal data class MobileResult(val count: Int, val pass: Int, val initialMse: Double, val bestMse: Double, val geometry: String,
                                 val adaptive: Boolean, val fixedMse: Double, val omitted: List<Int> = emptyList(),
                                 val aligned: Int = 0, val segmented: Boolean = false, val adjusted: Boolean = false, val silhouette: Boolean = false, val textured: Boolean = false, val loopCorrected: Boolean = false, val stereo: StereoStats? = null,
                                 val refinement: RefineStats? = null)

// Reduce rasterization cost while preserving pixel-center calibration.
internal fun trainingView(sample: Sample, simulated: Boolean, original: Sample?): MobileView {
    val f = sample.frame
    val (w,h) = f.imageSize
    val limit = if (simulated) 96 else if (f.objectCrop) 480 else 192
    val factor = (max(w,h)+limit-1)/limit
    val width = w/factor
    val height = h/factor
    require(width > 0 && height > 0)
    val k = f.intrinsicsPx
    val lens = Lens(k.fx/factor,k.fy/factor,(k.cx+.5)/factor-.5,(k.cy+.5)/factor-.5)
    val pixels = DoubleArray(width*height*3)
    for (y in 0 until height*factor) for (x in 0 until width*factor) {
        val i = y*w+x
        if ((simulated || f.fullColor && f.objectCrop && original == null) && sample.mm[i] == 0) continue
        val base = 3*(y/factor*width + x/factor)
        for (c in 0..2) pixels[base+c] += ((sample.colors[i] ushr (16-8*c)) and 255)/(255.0*factor*factor)
    }
    // Black outside the recorded box means unobserved, not black paint.
    if (original != null) {
        for (i in 0 until width*height) {
            val center = (i/width*factor+factor/2)*w + i%width*factor+factor/2
            if (original.mm[center] == 0) for (c in 0..2) pixels[3*i+c] = Double.NaN
        }
    }
    return MobileView(f.copy(imageSize=listOf(width,height),intrinsicsPx=lens,depth=null),pixels)
}

private data class Voxel(val x: Int, val y: Int, val z: Int)
private class Seed {
    var position = Vec(0.0,0.0,0.0)
    var weight = 0.0
    var r = 0.0
    var g = 0.0
    var b = 0.0

    fun add(p: Vec, mass: Double, red: Double, green: Double, blue: Double) {
        position += p
        weight += mass
        r += red
        g += green
        b += blue
    }
}

// Merge the entire grid when full so later camera views still contribute.
private class MobileGrid(cropped: Boolean = false, room: Boolean = false, private val detailedRoom: Boolean = false) {
    private val limit = if (detailedRoom) 65536 else if (room) 16384 else 8192
    var size = if (detailedRoom) .03 else if (room) .06 else if (cropped) .005 else .025
    var cells = linkedMapOf<Voxel,Seed>()

    private fun cell(p: Vec): Seed {
        fun index(v: Double) = floor(v/size).toInt()
        return cells.getOrPut(Voxel(index(p.x),index(p.y),index(p.z))) { Seed() }
    }

    fun model(source: String): GaussianBaseline {
        val seeds = cells.values
        val model = GaussianBaseline(seeds.map { it.position*(1/it.weight) },min(.05,size*.5),source)
        seeds.forEachIndexed { id,s -> model.initialize(id,s.r/s.weight,s.g/s.weight,s.b/s.weight) }
        return model
    }

    fun texturedModel(source: String, ref: Sample): GaussianBaseline? {
        val model = model(source).resized(DoubleArray(cells.size) { min(.05,size*.64) })
        val f = ref.frame
        val (w,h) = f.imageSize
        val pose = f.scanFromCameraGL
        var matched = 0
        cells.values.forEachIndexed { id,seed ->
            val p = seed.position*(1/seed.weight)
            val (x,y) = f.intrinsicsPx.project(p,pose) ?: return@forEachIndexed
            val u = x.roundToInt()
            val v = y.roundToInt()
            if (u !in 0 until w || v !in 0 until h) return@forEachIndexed
            val index = v*w+u
            val observed = ref.mm[index]*.001
            val range = -pose.rotate(p-pose.center,true).z
            // Reject masked pixels and surfaces hidden behind a nearer layer.
            if (observed == 0.0 || range-observed > min(.045,observed*.18)) return@forEachIndexed
            val color = ref.colors[index]
            fun mix(channel: Int,current: Double) = .1*current/seed.weight+.9*(color shr channel and 255)/255
            model.initialize(id,mix(16,seed.r),mix(8,seed.g),mix(0,seed.b))
            matched++
        }
        return model.takeIf { matched >= max(16,cells.size/5) }
    }

    // Use the third nearest neighbor to resist a single noisy pair. Bound both
    // the search and the largest footprint to avoid painting across large gaps.
    fun scales(): DoubleArray {
        val scales = DoubleArray(cells.size)
        cells.entries.forEachIndexed { id,(key,seed) ->
            val p = seed.position*(1/seed.weight)
            var first = size*size*4
            var second = first
            var third = first
            for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) {
                val s = cells[Voxel(key.x+dx,key.y+dy,key.z+dz)] ?: continue
                if (s === seed) continue
                val delta = s.position*(1/s.weight)-p
                val d = delta.x*delta.x+delta.y*delta.y+delta.z*delta.z
                when {
                    d < first -> { third = second; second = first; first = d }
                    d < second -> { third = second; second = d }
                    d < third -> third = d
                }
            }
            scales[id] = (.66*sqrt(third)).coerceIn(min(.04,.38*size),min(.075,1.3*size))
        }
        return scales
    }

    fun add(sample: Sample) {
        val f = sample.frame
        val w = f.imageSize.first()
        for (i in sample.mm.indices) {
            val depth = sample.mm[i]
            val mass = (sample.confidence[i].toInt() and 255)/255.0
            if (depth !in 150..8000 || mass == 0.0) continue
            val p = f.intrinsicsPx.unproject(i%w,i/w,depth/1000.0,f.scanFromCameraGL)
            val color = sample.colors[i]
            fun channel(shift: Int) = ((color ushr shift) and 255)*mass/255
            cell(p).add(p*mass,mass,channel(16),channel(8),channel(0))
            while (cells.size > limit) {
                val previous = cells
                cells = linkedMapOf()
                size *= if (detailedRoom) 1.25 else 2.0
                for (s in previous.values) {
                    cell(s.position*(1/s.weight)).add(s.position,s.weight,s.r,s.g,s.b)
                }
            }
        }
    }
}

internal fun mobileHoldout(frames: List<Frame>): Set<Int> {
    // Prefer RGB-only frames for validation when raw depth is intermittent.
    val count = max(1,frames.size/5)
    // Preserve consecutive baselines when there are no depth observations.
    return if (frames.none { it.depth != null }) frames.indices.toList().takeLast(count).toSet()
    else List(count) { i ->
        val range = i*frames.size/count until (i+1)*frames.size/count
        val middle = (range.first+range.last)/2
        range.minBy { abs(it-middle) + if (frames[it].depth == null) 0 else frames.size }
    }.toSet()
}

/** Depth-weighted seeds, optional object cleanup and validation-selected refinement. */
internal fun trainMobile(source: FrameSource, simulated: Boolean, file: File, passes: Int,
                         preview: ((SplatModel) -> Unit)? = null, cleanup: Boolean = true, pick: PhotoPick? = null,
                         quality: BuildQuality = BuildQuality.QUICK, meter: BuildMeter? = null,
                         baseEnd: Double = 1.0, progress: (Int) -> Unit): MobileResult {
    val frames = source.frames
    require(passes in 1..8)
    require(frames.size in 4..(if (source.isRoom) ROOM_FRAMES else 32)) { "Capture at least four views." }
    require(frames.all { it.tracking == "TRACKING" && it.segment == 0 && it.imageSize.max() <= (if (it.objectCrop || it.fullColor) 480 else 320) && it.imageSize.min() <= 320 }) {
        "Choose a single tracked scan."
    }
    val cropped = frames.first().objectCrop
    require(frames.all { it.objectCrop == cropped })
    var grid = MobileGrid(cropped,source.isRoom,source.isRoom && !simulated)
    val training = mutableListOf<MobileView>()
    val validation = mutableListOf<MobileView>()
    val seen = mutableSetOf<String>()
    // Fuse all non-validation depth, but bound render work across long walks.
    val holdout = validationIds(source)
    val available = frames.indices.filterNot { it in holdout }
    val colorViews = if (source.isRoom && available.size > 40)
        List(40) { available[it*available.lastIndex/39] }.toSet() else available.toSet()
    val correction = roomCorrection(source,holdout) { progress(0) }
    val objectMode = (source as? ScanDirectory)?.manifest?.mode in listOf("Partial object","Full object","Object")
    if (cleanup && !simulated && (objectMode || cropped) && frames.all { it.objectCount <= 1 }) {
        fitPhotoObject(source,pick,holdout,file,passes,preview,meter,baseEnd,progress)?.let { return it }
        require(pick == null) { "Could not match this subject across views. Try another tap or reset the target." }
    }
    val fit = if (cleanup && cropped && !simulated && frames.all { it.depth != null && it.objectCount <= 1 }) {
        refineObjects(source,holdout) { progress(-2) }
    } else null
    val fusion = if (source.isRoom && !simulated) RoomFusion() else null
    val scenePhotos = !simulated && !cropped && source is ScanDirectory && frames.any { it.photoSize.isNotEmpty() }
    val stereo = if ((fusion != null || scenePhotos) && source is ScanDirectory)
        SceneStereo(source,holdout,correction,meter,.08*baseEnd) { progress(-3) } else null
    meter?.begin("Building surface depth",frames.size,baseEnd*if (stereo?.stats != null) .88 else .45)
    for (index in frames.indices) {
        if (index > 0) meter?.advance()
        progress(0)
        val sample = when {
            fit != null -> fit.samples[index] ?: continue
            index in holdout -> source.read(index).corrected(correction,index,frames.lastIndex)
            else -> stereo?.read(index) ?: source.read(index).corrected(correction,index,frames.lastIndex).let {
                if (scenePhotos && it.frame.depth?.source != "arcore-features")
                    source.detail(index,it) else it
            }
        }
        // Train colors only on foreground. Score against all observed pixels,
        // including the background that should be transparent after cleanup.
        val observed = if (fit == null) null else if (index in holdout) fit.originals[index] else sample
        if (index in holdout) {
            validation.add(trainingView(sample,simulated,observed))
        } else {
            val fresh = sample.frame.depth?.let { seen.add(it.timestampNs) } == true
            val aligned = if (fresh && fusion != null) fusion.accept(sample) else sample
            if (index in colorViews) training.add(trainingView(sample,simulated,observed))
            if (fresh) grid.add(aligned)
        }
    }
    meter?.advance()
    require(!cropped || grid.cells.size >= 32) { "Too few points in the box. Reposition it or improve lighting and try again." }
    val geometry = when {
        simulated && source.isRoom -> SimulatedRoom.SOURCE
        simulated -> SimulatedDepth.SOURCE
        grid.cells.size < 32 -> {
            grid.cells.clear()
            estimatePhotoDepth(source,frames.indices.filterNot { it in holdout },{ progress(-1) },grid::add)
            "multi-view-rgb"
        }
        frames.any { it.depth?.source == "arcore-features" } -> {
            if (!cropped && grid.cells.size < 500) {
                estimatePhotoDepth(source,frames.indices.filterNot { it in holdout },{ progress(-1) },grid::add)
            }
            "arcore-tracking-and-depth"
        }
        frames.any { it.depth?.source == "arcore-automatic" } -> "arcore-depth"
        else -> "arcore-raw"
    }
    if (grid.cells.size < 32 && !cropped && quality != BuildQuality.QUICK && source is ScanDirectory) {
        // A sparse seed matcher can fail on a wide baseline. Let the independent
        // sweep try before declaring a photo-only scan unreconstructable.
        val wide = WideStereo(available.map { frames[it] },quality,{ i,limit ->
            val id = available[i]
            val raw = source.read(id)
            if (limit > raw.frame.imageSize.max()) source.detail(id,raw) else raw
        }) { progress(-3) }
        wide.prepare()
        for (i in available.indices) grid.add(wide.depth(i))
    }
    require(grid.cells.size >= 32) {
        "Too few matching details. Move sideways around a textured subject in good light. Keep views overlapping."
    }
    fun prune(grid: MobileGrid, cameras: Collection<Sample>, requireHalfOfAllViews: Boolean = false) {
        var checked = 0
        val supported = grid.cells.filterValues { seed ->
            if (checked++ % 256 == 0) progress(-2)
            val p = seed.position*(1/seed.weight)
            var hits = 0
            var tested = 0
            for (s in cameras) {
                val f = s.frame
                val (x,y) = f.intrinsicsPx.project(p,f.scanFromCameraGL) ?: continue
                val (w,h) = f.imageSize
                val u = x.roundToInt()
                val v = y.roundToInt()
                if (u !in 0 until w || v !in 0 until h) continue
                tested++
                if (s.mm[v*w+u] != 0) hits++
            }
            hits >= 2 && (if (requireHalfOfAllViews) hits*2 >= cameras.size else hits*5 >= tested*3)
        }
        if (supported.size >= max(32,grid.cells.size/5)) grid.cells.keys.retainAll(supported.keys)
    }
    if (fit != null) prune(grid,fit.samples.filterKeys { it !in holdout }.values)
    var model = grid.model(geometry)
    fun score(candidate: GaussianBaseline): Double {
        var sum = 0.0
        var n = 0
        for (view in validation) {
            val image = candidate.render(view.frame)
            for (i in image.indices) {
                if (view.target[i].isNaN()) continue
                n++
                val delta = image[i]-view.target[i]
                sum += delta*delta
            }
        }
        require(n > 0) { "No validation pixels in the selected object." }
        return sum/n
    }
    var silhouette = false
    if (fit != null) {
        val candidate = MobileGrid(true)
        silhouetteDepth(fit.samples.filterKeys { it !in holdout }.values.toList(),{ progress(-2) },candidate::add)
        if (candidate.cells.size >= max(64,grid.cells.size/5)) {
            val alternate = candidate.model(geometry)
            if (score(alternate) < score(model)) {
                model = alternate
                grid = candidate
                silhouette = true
            }
        }
    }
    meter?.begin("Fitting base colors",passes*training.size,baseEnd*.94)
    val scales = grid.scales()
    val initial = score(model)
    var best = initial
    var winner = 0
    val refineGeometry = cropped && !simulated
    var selected = if (refineGeometry) model.duplicate() else null
    var fixed = model.resized(scales)
    model.save(file)
    preview?.invoke(model.snapshot())
    for (pass in 1..passes) {
        for (view in training) {
            progress(pass-1)
            model.accumulate(view.frame,view.target)
            meter?.advance()
        }
        model.update()
        val mse = score(model)
        if (mse < best) {
            best = mse
            winner = pass
            model.save(file)
            fixed = model.resized(scales)
            if (refineGeometry) selected = model.duplicate()
            preview?.invoke(model.snapshot())
        }
        progress(pass)
    }
    // Challenge the exact fixed-size winner, keeping it on ties or regressions.
    meter?.begin("Checking surface coverage",2*training.size,baseEnd)
    val fixedMse = best
    var fixedPass = winner
    var refined = fixed
    var lowest = score(fixed)
    for (factor in if (fusion == null) listOf(.6,.8) else listOf(.6,.8,1.2,1.4,1.6,1.8)) {
        val candidate = fixed.resized(DoubleArray(scales.size) { scales[it]*factor })
        val error = score(candidate)
        if (error < lowest) {
            lowest = error
            refined = candidate
        }
    }
    for (extra in 0..2) {
        if (extra > 0) {
            for (view in training) {
                progress(passes)
                refined.accumulate(view.frame,view.target)
                meter?.advance()
            }
            refined.update()
        }
        val error = score(refined)
        if (error < best) {
            best = error
            refined.save(file)
            if (refineGeometry) selected = refined.duplicate()
            preview?.invoke(refined.snapshot())
        }
    }
    val adaptive = best < fixedMse
    var adjusted = false
    if (refineGeometry) {
        var candidate = requireNotNull(selected)
        repeat(3) {
            for (view in training) {
                progress(passes)
                candidate.accumulateGeometry(view.frame,view.target)
            }
            candidate = candidate.move()
            val error = score(candidate)
            if (error < best) {
                adjusted = true
                best = error
                candidate.save(file)
                preview?.invoke(candidate.snapshot())
            }
        }
    }
    // Prefer a coherent texture from one training camera over smearing
    // misregistered detail across views. Unseen voxels retain fused colors.
    var textured = false
    if (fit != null) {
        val cameras = fit.samples.filterKeys { it !in holdout }.values.toList()
        // Test a small range bias on close objects. Translate each depth cloud
        // toward its camera by 4% of mean range without shrinking the object.
        // Keep the original poses for texture projection and validation.
        val corrected = MobileGrid(true)
        for (s in cameras.distinctBy { it.frame.depth?.timestampNs }) {
            progress(passes)
            val pose = s.frame.scanFromCameraGL
            var total = 0.0
            var count = 0
            for (d in s.mm) if (d > 0) { total += d; count++ }
            if (count == 0) continue
            val p = pose.center+pose.rotate(Vec(0.0,0.0,total/count*.001*.04))
            corrected.add(s.copy(frame=s.frame.copy(scanFromCameraGL=pose.copy(tMeters=listOf(p.x,p.y,p.z)))))
        }
        prune(corrected,cameras,requireHalfOfAllViews=true)
        val references = if (corrected.cells.size >= max(64,grid.cells.size/5)) min(12,cameras.size) else 0
        var lowestError = Double.POSITIVE_INFINITY
        var detail: GaussianBaseline? = null
        for (i in 0 until references) {
            progress(passes)
            val ref = cameras[i*cameras.size/references]
            val candidate = corrected.texturedModel(geometry,ref) ?: continue
            val error = score(candidate)
            if (error < lowestError) {
                lowestError = error
                detail = candidate
            }
        }
        if (detail != null) {
            val candidate = detail
            for (iteration in 0..min(2,passes)) {
                if (iteration > 0) {
                    for (view in training) {
                        progress(passes)
                        candidate.accumulate(view.frame,view.target)
                    }
                    candidate.update()
                }
                val error = if (iteration == 0) lowestError else score(candidate)
                if (error < best) {
                    grid = corrected
                    silhouette = false
                    textured = true
                    fixedPass = iteration
                    adjusted = false
                    best = error
                    candidate.save(file)
                    preview?.invoke(candidate.snapshot())
                }
            }
        }
    }
    val omitted = if (fit == null) emptyList() else frames.indices.filterNot { it in fit.samples }.map { frames[it].frameId }
    return MobileResult(grid.cells.size,fixedPass,initial,best,geometry,adaptive && !textured,fixedMse,omitted,
        fit?.aligned ?: 0,fit != null,adjusted,silhouette,textured,loopCorrected=correction != null,stereo=stereo?.stats)
}

/** Single-worker preview. Inputs are append-only snapshots taken on the capture thread. */
internal class LiveReconstruction(private val room: Boolean = false) {
    private lateinit var grid: MobileGrid
    private val seen = mutableSetOf<Long>()
    private var processed = 0
    private var matched = 0
    private var last: SplatModel? = null

    fun update(samples: List<Sample>, checkActive: () -> Unit): SplatModel? {
        require(samples.size in processed..(if (room) ROOM_FRAMES else 32))
        if (samples.isEmpty()) return null
        val cropped = samples.first().frame.objectCrop
        if (processed == 0) grid = MobileGrid(cropped,room)
        var changed = false
        while (processed < samples.size) {
            checkActive()
            val sample = samples[processed++]
            val stamp = sample.frame.depth?.timestampNs?.toLong() ?: continue
            if (seen.add(stamp)) {
                grid.add(sample)
                changed = true
            }
        }
        // Estimate a small recent window for photo-only captures. Do not mix
        // repeated photo matches into the incremental sensor grid.
        if (!cropped && grid.cells.size < 32 && samples.size >= 4 && matched != samples.size) {
            val photos = samples.takeLast(6)
            val source = object : FrameSource {
                override val frames = photos.map { it.frame }
                override fun read(index: Int) = photos[index]
            }
            val estimate = MobileGrid()
            estimatePhotoDepth(source,photos.indices.toList(),checkActive,estimate::add)
            matched = samples.size
            if (estimate.cells.size >= 32) last = estimate.model("photos").resized(estimate.scales()).snapshot()
        } else if (changed && grid.cells.size >= 32) {
            last = grid.model("live").resized(grid.scales()).snapshot()
        }
        return last
    }
}
