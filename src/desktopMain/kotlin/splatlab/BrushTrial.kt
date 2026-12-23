package splatlab

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.*
import kotlinx.serialization.json.*

internal const val DEFAULT_BRUSH_STEPS = 2000
private const val IMAGE_SCALE = 3
private const val SPLAT_CAP = 16384

internal fun orbitPose(yaw: Int, elevation: Int): Pose {
    val half = Math.toRadians(yaw.toDouble())/2
    val heading = Pose(listOf(0.0,sin(half),0.0,cos(half)),listOf(0.0,0.0,0.0))
    return elevatedPose(heading,elevation.toDouble())
}

// Fuse registered synthetic depth only at training poses. The original F1
// desktop seed file remains separate from the full orbit used by Brush.
private fun orbitSeeds(training: List<Frame>, cellSize: Double, scene: BrushScene): List<Point> {
    val seeds = linkedMapOf<Triple<Int,Int,Int>,Point>()
    val (w,h) = training.first().imageSize
    val raster = SimulatedDepth.Raster(w,h)
    fun cell(x: Double) = (x/cellSize).roundToInt()
    for (frame in training) {
        val lens = frame.intrinsicsPx
        val pose = frame.scanFromCameraGL
        scene.render(lens,pose,raster)
        for (i in raster.mm.indices) {
            if (raster.mm[i] == 0) continue
            val p = lens.unproject(i%w,i/w,raster.mm[i]/1000.0,pose)
            seeds.getOrPut(Triple(cell(p.x),cell(p.y),cell(p.z))) { Point(p,raster.colors[i]) }
        }
    }
    require(seeds.size in 1..SPLAT_CAP)
    return seeds.values.toList()
}

// Compose world yaw with local pitch. The GL camera looks down its negative Z axis.
internal fun elevatedPose(horizontal: Pose, degrees: Double): Pose {
    val (_,sy,_,cy) = horizontal.qxyzw
    val pitch = Math.toRadians(-degrees)
    val sx = sin(pitch/2)
    val cx = cos(pitch/2)
    val rotation = Pose(listOf(cy*sx,sy*cx,-sy*sx,cy*cx),listOf(0.0,0.0,0.0))
    val center = Vec(0.0,0.0,-1.6) + rotation.rotate(Vec(0.0,0.0,1.6))
    return rotation.copy(tMeters = listOf(center.x,center.y,center.z))
}

/** Standalone Brush input for the pinned F1 scene. No Android app dependency. */
internal fun writeBrushTrial(scan: ScanFiles, run: TrainingResult, output: File, steps: Int = DEFAULT_BRUSH_STEPS) {
    require(steps in 1..2000) { "Brush steps must be between 1 and 2000" }
    require(run.datasetSha256 == F1_SHA256 && scan.digest() == F1_SHA256)
    require(run.gaussians in 1..SPLAT_CAP)
    writeOrbit(scan,run.trainIds,run.heldOutIds,run.seedCellMeters,output,steps,BrushScene.SPHERES)
}

internal fun writeDeskTrial(scan: ScanFiles, output: File, steps: Int) {
    require(scan.digest() == F1_SHA256)
    require(steps in 1..2000)
    val validation = listOf(3,8,13)
    val training = scan.frames.map { it.frameId }.filterNot { it in validation }
    check(output.mkdirs())
    writeOrbit(scan,training,validation,.025,output,steps,BrushScene.DESK)
}

private fun writeOrbit(scan: ScanFiles, trainIds: List<Int>, heldOutIds: List<Int>, cellSize: Double,
                       output: File, steps: Int, scene: BrushScene) {
    output.resolve("scene.txt").writeText(scene.id)
    // Retain F1's original camera frusta. Render new rays at
    // the finer pixel centers instead of interpolating the low-resolution RGB.
    val base = scan.frames.first().intrinsicsPx
    val lens = Lens(base.fx*IMAGE_SCALE,base.fy*IMAGE_SCALE,
        (base.cx+.5)*IMAGE_SCALE-.5,(base.cy+.5)*IMAGE_SCALE-.5)
    val size = scan.frames.first().imageSize.map { it*IMAGE_SCALE }
    val (w,h) = size
    val raster = SimulatedDepth.Raster(w,h)
    val images = output.resolve("brush-rgb")
    check(images.mkdir())
    // Keep the original front arcs and IDs. Fill the remaining 262 degrees
    // without duplicating the seam or the held-out front cameras.
    val level = scan.frames.filter { it.frameId in trainIds }
    val front = level + listOf(30.0,-30.0).flatMapIndexed { band, degrees ->
        level.map { frame ->
            val id = frame.frameId + (band+1)*scan.frames.size
            frame.copy(frameId=id, rgb="capture/rgb/$id.png", depth=null,
                scanFromCameraGL=elevatedPose(frame.scanFromCameraGL,degrees))
        }
    }
    fun camera(id: Int, yaw: Int, elevation: Int) = level.first().copy(
        frameId=id, rgb="capture/rgb/$id.png", depth=null, scanFromCameraGL=orbitPose(yaw,elevation))
    var nextId = front.maxOf { it.frameId } + 1
    val training = front + listOf(0,30,-30).flatMap { elevation ->
        (55..305 step 10).map { yaw -> camera(nextId++,yaw,elevation) }
    }
    val validation = scan.frames.filter { it.frameId in heldOutIds } +
        listOf(80 to 15,170 to -15,260 to 15).map { (yaw,elevation) -> camera(nextId++,yaw,elevation) }
    val seeds = orbitSeeds(training,cellSize,scene)
    val seedFile = output.resolve("brush-seeds.ply")
    writePly(seedFile.outputStream(),seeds,scene == BrushScene.SPHERES)
    println("Brush orbit: ${training.size} training, ${validation.size} validation, ${seeds.size} seeds")
    fun transforms(frames: List<Frame>) = buildJsonObject {
        put("w",w)
        put("h",h)
        put("fl_x",lens.fx)
        put("fl_y",lens.fy)
        put("cx",lens.cx+.5)
        put("cy",lens.cy+.5)
        put("ply_file_path","seeds.ply")
        putJsonArray("frames") {
            for (frame in frames) addJsonObject {
                put("file_path",frame.rgb)
                val pose = frame.scanFromCameraGL
                val x = pose.rotate(Vec(1.0,0.0,0.0))
                val y = pose.rotate(Vec(0.0,1.0,0.0))
                val z = pose.rotate(Vec(0.0,0.0,1.0))
                val t = pose.center
                // Nerfstudio expects rows of the OpenGL camera-to-world matrix.
                put("transform_matrix",Json.encodeToJsonElement(listOf(
                    listOf(x.x,y.x,z.x,t.x),listOf(x.y,y.y,z.y,t.y),
                    listOf(x.z,y.z,z.z,t.z),listOf(0.0,0.0,0.0,1.0)
                )))
            }
        }
    }

    ZipOutputStream(output.resolve("brush-${scene.id}.zip").outputStream().buffered()).use { zip ->
        fun entry(name: String, data: ByteArray) {
            zip.putNextEntry(ZipEntry(name).apply { time = 0 })
            zip.write(data)
            zip.closeEntry()
        }
        entry("args.txt",("--total-train-iters $steps --max-splats $SPLAT_CAP --sh-degree 0 " +
            "--max-scene-batch-cache-size 32MiB --seed 42 --lod-levels 0 " +
            "--eval-every 100 --eval-save-to-disk " +
            "--export-path /sdcard/Android/data/com.splats.app/files/brush-${scene.id}-hd/").toByteArray())
        entry("transforms_train.json",transforms(training).toString().toByteArray())
        entry("transforms_val.json",transforms(validation).toString().toByteArray())
        entry("seeds.ply",seedFile.readBytes())
        for (frame in training + validation) {
            scene.render(lens,frame.scanFromCameraGL,raster)
            val file = images.resolve(frame.rgb.substringAfterLast('/'))
            saveRgb(file,frame.copy(imageSize=size,intrinsicsPx=lens),raster.colors)
            entry(frame.rgb,file.readBytes())
        }
    }
}
