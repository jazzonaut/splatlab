package splatlab

import java.io.File
import kotlin.math.*

internal fun buildModel(scan: ScanDirectory,file: File,quality: BuildQuality,
                        preview: ((SplatModel)->Unit)? = null,cleanup: Boolean = true,pick: PhotoPick? = null,
                        meter: BuildMeter? = null, progress: (Int)->Unit): MobileResult {
    // Depth fusion dominates scans with original photos. Higher presets also
    // spend significant time rasterizing the larger refinement levels.
    val dense = scan.frames.any { it.photoSize.isNotEmpty() && it.depth != null }
    val baseEnd = when (quality) {
        BuildQuality.QUICK -> 1.0
        BuildQuality.HIGH -> if (dense) .36 else .24
        BuildQuality.MAXIMUM -> if (dense) .17 else .16
    }
    val base = trainMobile(scan,scan.simulatedDepth,file,3,preview,cleanup,pick,quality,meter,baseEnd,progress)
    if (quality == BuildQuality.QUICK) return base
    return refineModel(scan,file,quality,base,pick,meter,baseEnd,progress)
}

internal fun validationIds(source: FrameSource) =
    if (source.isRoom && source.frames.size > 40) List(8) { (2*it+1)*source.frames.size/16 }.toSet()
    else mobileHoldout(source.frames)

internal fun refineModel(scan: ScanDirectory,file: File,quality: BuildQuality,base: MobileResult,
                         pick: PhotoPick? = null, meter: BuildMeter? = null, baseEnd: Double = 0.0,
                         progress: (Int)->Unit): MobileResult {
    fun stage(name: String, units: Int, end: Double) =
        meter?.begin(name,units,baseEnd+(1-baseEnd)*end)
    val stats = RefineStats()
    val validation = validationIds(scan)
    val ids = scan.frames.indices.filter { it !in validation && scan.frames[it].frameId !in base.omitted }
    val tests = validation.filter { scan.frames[it].frameId !in base.omitted }
    if (ids.size < 3 || tests.isEmpty()) return base
    val original = file.inputStream().use(SplatModel::read)
    val texture = scan.isRoom && !scan.simulatedDepth
    val capacity = if (texture && quality == BuildQuality.HIGH) 110000 else quality.budget
    val model = AdaptiveSplats(original,max(original.count,capacity))
    val poses = base.stereo?.cameras.orEmpty().associateBy { it.frameId }
    val correction = if (base.loopCorrected) roomCorrection(scan,validation) { progress(-4) } else null
    val initial = ids.map { id ->
        val f = scan.frames[id]
        val p = poses[f.frameId]?.scanFromCameraGL ?: if (correction == null) f.scanFromCameraGL
            else scan.read(id).corrected(correction,id,scan.frames.lastIndex).frame.scanFromCameraGL
        f.copy(scanFromCameraGL=p)
    }
    val reference = pick?.let { target -> ids.find { scan.frames[it].frameId == target.frameId }?.let(scan::read) }
    val masks = mutableMapOf<Int,BooleanArray>()
    fun sample(id: Int,limit: Int): Sample {
        val raw = scan.read(id)
        val s = if (limit > raw.frame.imageSize.max()) scan.detail(id,raw,max(limit,960)) else raw
        val outline = base.geometry == "photo-silhouettes"
        if (!outline && !raw.frame.objectCrop) return s
        val mask = masks.getOrPut(id) {
            if (outline) objectMask(raw,pick,reference) ?: BooleanArray(raw.colors.size)
            else BooleanArray(raw.colors.size) { raw.mm[it] > 0 }
        }
        val (w,h) = s.frame.imageSize
        val (rw,rh) = raw.frame.imageSize
        for (i in s.colors.indices) if (!mask[i/w*rh/h*rw+i%w*rw/w]) {
            s.colors[i] = 0
            if (s.mm.isNotEmpty()) { s.mm[i] = 0; s.confidence[i] = 0 }
        }
        return s.copy(frame=s.frame.copy(objectCrop=true))
    }
    fun score(): Double = tests.map { id ->
        progress(-6)
        val s = sample(id,quality.pixels).reduced(quality.pixels)
        val frame = s.corrected(correction,id,scan.frames.lastIndex).frame
        model.render(frame,s.colors,tick={ progress(-6) }).also { meter?.advance() }
    }.average()
    stage("Checking the initial model",tests.size,.015)
    stats.before = score()
    stats.after = stats.before
    var frames = initial
    fun load(i: Int,limit: Int): Sample {
        val s = sample(ids[i],limit)
        return s.copy(frame=s.frame.copy(scanFromCameraGL=frames[i].scanFromCameraGL))
    }
    val graph = ReconstructionGraph(initial,stats)
    val missingDepth = frames.count { it.depth == null || it.depth.source == "arcore-features" }
    val bootstrap = if (missingDepth*2 >= frames.size) {
        stage("Estimating photo depth",frames.size,.09)
        WideStereo(initial,BuildQuality.HIGH,::load) { progress(-3) }.also { it.prepare(meter) }
    } else null
    stage("Aligning views and colors",frames.size+12,if (bootstrap != null) .11 else .025)
    frames = graph.solve({ i ->
        val f = frames[i]
        val s = if (bootstrap != null && (f.depth == null || f.depth.source == "arcore-features"))
            bootstrap.geometry(i) else load(i,192).reduced(192)
        Photo(s)
    }) { progress(-4); meter?.advance() }
    val maximum = quality == BuildQuality.MAXIMUM
    val stereo = WideStereo(frames,quality,::load) { progress(-3) }
    stage("Matching surface details",frames.size,if (bootstrap != null) .19 else .065)
    stereo.prepare(meter)
    val bounds = if (!base.segmented) null else {
        fun corner(minimum: Boolean): Vec {
            fun coordinate(c: Int): Double = (0 until original.count).let { ids ->
                if (minimum) ids.minOf { original.data[16*it+c] }.toDouble()
                else ids.maxOf { original.data[16*it+c] }.toDouble()
            }
            return Vec(coordinate(0),coordinate(1),coordinate(2))
        }
        corner(true) to corner(false)
    }
    val slots = max(0,(quality.budget-model.count)/2/frames.size)
    val fitStart = if (bootstrap != null) .28 else .12
    stage("Verifying surface depth",frames.size,fitStart-.03)
    for (i in frames.indices) {
        progress(-3)
        model.seed(stereo.depth(i),slots,graph.gains[i],stats,bounds)
        meter?.advance()
    }
    fun checkpoint(pass: Int) {
        val error = score()
        if (error < stats.after) {
            stats.after = error
            stats.selected = pass
            model.save(file)
        }
    }
    if (stats.added > 0) {
        stage("Checking new surfaces",tests.size,fitStart)
        checkpoint(3)
    }
    val levels = if (maximum) listOf(384,640,960,1280,quality.pixels) else listOf(480,quality.pixels)
    val weights = levels.map { .04+(it.toDouble()/quality.pixels).pow(2) }
    val fitEnd = if (texture) .87 else 1.0
    var end = fitStart
    for ((level,limit) in levels.withIndex()) {
        val width = (fitEnd-fitStart)*weights[level]/weights.sum()
        end = (end+width).coerceAtMost(1.0)
        stage("Refining colors · ${level+1}/${levels.size}",frames.size,end-width*.06)
        val pass = 4+level
        for (i in frames.indices) {
            progress(pass-1)
            val s = load(i,limit).reduced(limit)
            stats.width = max(stats.width,s.frame.imageSize.max())
            val gain = graph.gains[i]
            val lut = IntArray(768) { n -> ((n%256)*gain[n/256]).roundToInt().coerceAtMost(255) }
            for (p in s.colors.indices) {
                val rgb = s.colors[p]
                s.colors[p] = (lut[rgb shr 16 and 255] shl 16) or
                    (lut[256+(rgb shr 8 and 255)] shl 8) or lut[512+(rgb and 255)]
            }
            model.render(s.frame,s.colors,true,{ progress(pass-1) })
            meter?.advance()
        }
        model.update(level == 0 || maximum && level == 2,stats)
        stage("Checking against saved photos",tests.size,end)
        checkpoint(pass)
        progress(pass)
    }
    if (stats.selected > 0) stats.cameras = frames
    if (texture) {
        // Later joint geometry/color updates can lose validation. Fit detail
        // to the actual winning geometry, using the original camera exposures.
        model.restore(file.inputStream().use(SplatModel::read))
        stage("Fitting surface texture",ids.size,.975)
        for (id in ids) {
            progress(-5)
            val limit = if (maximum) 960 else 640
            val s = scan.detail(id,scan.read(id),limit).corrected(correction,id,scan.frames.lastIndex)
            model.render(s.frame,s.colors,tick={ progress(-5) },collectTexture=true)
            meter?.advance()
        }
        val added = model.splitTexture()
        if (added > 0) {
            stage("Checking fine texture",tests.size,1.0)
            val error = score()
            if (error < stats.after) {
                stats.after = error
                stats.textureSplits = added
                model.save(file)
            }
        }
    }
    stage("Reading the selected model",1,1.0)
    val saved = file.inputStream().use(SplatModel::read)
    meter?.advance()
    return base.copy(count=saved.count,pass=if (stats.selected > 0) stats.selected else base.pass,
        initialMse=stats.before,fixedMse=stats.before,bestMse=stats.after,
        adjusted=base.adjusted || stats.selected > 0,adaptive=base.adaptive || stats.selected > 0,
        refinement=stats)
}
