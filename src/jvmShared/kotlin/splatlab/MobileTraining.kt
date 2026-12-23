package splatlab

import java.io.File
import kotlin.math.*

private data class MobileView(val frame: Frame, val target: DoubleArray)
internal data class MobileResult(val count: Int, val pass: Int, val initialMse: Double, val bestMse: Double, val geometry: String)

// Reduce rasterization cost while preserving pixel-center calibration.
private fun trainingView(sample: Sample, simulated: Boolean): MobileView {
    val f = sample.frame
    val (w,h) = f.imageSize
    val factor = (max(w,h)+95)/96
    val width = w/factor
    val height = h/factor
    require(width > 0 && height > 0)
    val k = f.intrinsicsPx
    val lens = Lens(k.fx/factor,k.fy/factor,(k.cx+.5)/factor-.5,(k.cy+.5)/factor-.5)
    val pixels = DoubleArray(width*height*3)
    for (y in 0 until height*factor) for (x in 0 until width*factor) {
        val i = y*w+x
        if (simulated && sample.mm[i] == 0) continue
        val base = 3*(y/factor*width + x/factor)
        for (c in 0..2) pixels[base+c] += ((sample.colors[i] ushr (16-8*c)) and 255)/(255.0*factor*factor)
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
private class MobileGrid {
    var size = .025
    var cells = linkedMapOf<Voxel,Seed>()

    private fun cell(p: Vec): Seed {
        fun index(v: Double) = floor(v/size).toInt()
        return cells.getOrPut(Voxel(index(p.x),index(p.y),index(p.z))) { Seed() }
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
            while (cells.size > 8192) {
                val previous = cells
                cells = linkedMapOf()
                size *= 2
                for (s in previous.values) {
                    cell(s.position*(1/s.weight)).add(s.position,s.weight,s.r,s.g,s.b)
                }
            }
        }
    }
}

/** Fixed geometry, depth-weighted RGB initialization and multi-view color fitting. */
internal fun trainMobile(source: FrameSource, simulated: Boolean, file: File, passes: Int,
                         progress: (Int) -> Unit): MobileResult {
    val frames = source.frames
    require(passes in 1..8)
    require(frames.size in 4..32) { "Capture at least four views." }
    require(frames.all { it.tracking == "TRACKING" && it.segment == 0 && it.imageSize.max() <= 320 }) {
        "Choose a single tracked scan."
    }
    val grid = MobileGrid()
    val training = mutableListOf<MobileView>()
    val validation = mutableListOf<MobileView>()
    val seen = mutableSetOf<String>()
    // Prefer RGB-only frames for validation when raw depth is intermittent.
    val count = max(1,frames.size/5)
    // Preserve consecutive baselines when there are no depth observations.
    val holdout = if (frames.none { it.depth != null }) frames.indices.toList().takeLast(count).toSet()
    else List(count) { i ->
        val range = i*frames.size/count until (i+1)*frames.size/count
        val middle = (range.first+range.last)/2
        range.minBy { abs(it-middle) + if (frames[it].depth == null) 0 else frames.size }
    }.toSet()
    for (index in frames.indices) {
        progress(0)
        val sample = source.read(index)
        val view = trainingView(sample,simulated)
        if (index in holdout) {
            validation.add(view)
        } else {
            training.add(view)
            val depth = sample.frame.depth
            if (depth != null && seen.add(depth.timestampNs)) grid.add(sample)
        }
    }
    val geometry = when {
        simulated -> SimulatedDepth.SOURCE
        grid.cells.size < 32 -> {
            grid.cells.clear()
            estimatePhotoDepth(source,frames.indices.filterNot { it in holdout },{ progress(-1) },grid::add)
            "multi-view-rgb"
        }
        frames.any { it.depth?.source == "arcore-features" } -> {
            if (grid.cells.size < 500) {
                estimatePhotoDepth(source,frames.indices.filterNot { it in holdout },{ progress(-1) },grid::add)
            }
            "arcore-tracking-and-depth"
        }
        frames.any { it.depth?.source == "arcore-automatic" } -> "arcore-depth"
        else -> "arcore-raw"
    }
    require(grid.cells.size >= 32) {
        "Too few matching details. Move sideways around a textured subject in good light. Keep views overlapping."
    }
    val seeds = grid.cells.values
    val model = GaussianBaseline(seeds.map { it.position*(1/it.weight) },min(.05,grid.size*.5),
        geometry)
    seeds.forEachIndexed { id,s -> model.initialize(id,s.r/s.weight,s.g/s.weight,s.b/s.weight) }
    fun score(): Double {
        var sum = 0.0
        var n = 0
        for (view in validation) {
            val image = model.render(view.frame)
            for (i in image.indices) {
                val delta = image[i]-view.target[i]
                sum += delta*delta
            }
            n += image.size
        }
        return sum/n
    }
    val initial = score()
    var best = initial
    var winner = 0
    model.save(file)
    for (pass in 1..passes) {
        for (view in training) {
            progress(pass-1)
            model.accumulate(view.frame,view.target)
        }
        model.update()
        val mse = score()
        if (mse < best) {
            best = mse
            winner = pass
            model.save(file)
        }
        progress(pass)
    }
    return MobileResult(seeds.size,winner,initial,best,geometry)
}
