package splatlab

import java.io.File
import kotlin.math.*

internal fun buildModel(scan: ScanDirectory,file: File,quality: BuildQuality,
                        preview: ((SplatModel)->Unit)? = null,cleanup: Boolean = true,pick: PhotoPick? = null,
                        progress: (Int)->Unit): MobileResult {
    val base = trainMobile(scan,scan.simulatedDepth,file,3,preview,cleanup,pick,quality,progress)
    if (quality == BuildQuality.QUICK) return base
    return refineModel(scan,file,quality,base,pick,progress)
}

internal fun validationIds(source: FrameSource) =
    if (source.isRoom && source.frames.size > 40) List(8) { (2*it+1)*source.frames.size/16 }.toSet()
    else mobileHoldout(source.frames)

internal fun refineModel(scan: ScanDirectory,file: File,quality: BuildQuality,base: MobileResult,
                         pick: PhotoPick? = null,progress: (Int)->Unit): MobileResult {
    val stats = RefineStats()
    val validation = validationIds(scan)
    val ids = scan.frames.indices.filter { it !in validation && scan.frames[it].frameId !in base.omitted }
    val tests = validation.filter { scan.frames[it].frameId !in base.omitted }
    if (ids.size < 3 || tests.isEmpty()) return base
    val original = file.inputStream().use(SplatModel::read)
    val model = AdaptiveSplats(original,max(original.count,quality.budget))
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
        model.render(frame,s.colors,tick={ progress(-6) })
    }.average()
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
        WideStereo(initial,BuildQuality.HIGH,::load) { progress(-3) }.also { it.prepare() }
    } else null
    frames = graph.solve({ i ->
        val f = frames[i]
        val s = if (bootstrap != null && (f.depth == null || f.depth.source == "arcore-features"))
            bootstrap.geometry(i) else load(i,192).reduced(192)
        Photo(s)
    }) { progress(-4) }
    val maximum = quality == BuildQuality.MAXIMUM
    val stereo = WideStereo(frames,quality,::load) { progress(-3) }
    stereo.prepare()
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
    for (i in frames.indices) {
        progress(-3)
        model.seed(stereo.depth(i),slots,graph.gains[i],stats,bounds)
    }
    fun checkpoint(pass: Int) {
        val error = score()
        if (error < stats.after) {
            stats.after = error
            stats.selected = pass
            model.save(file)
        }
    }
    if (stats.added > 0) checkpoint(3)
    val levels = if (maximum) listOf(384,640,960,1280,quality.pixels) else listOf(480,quality.pixels)
    for ((level,limit) in levels.withIndex()) {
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
        }
        model.update(level == 0 || maximum && level == 2,stats)
        checkpoint(pass)
        progress(pass)
    }
    if (stats.selected > 0) stats.cameras = frames
    val saved = file.inputStream().use(SplatModel::read)
    return base.copy(count=saved.count,pass=if (stats.selected > 0) stats.selected else base.pass,
        initialMse=stats.before,fixedMse=stats.before,bestMse=stats.after,
        adjusted=base.adjusted || stats.selected > 0,adaptive=base.adaptive || stats.selected > 0,
        refinement=stats)
}
