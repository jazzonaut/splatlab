package splatlab

import java.io.File
import kotlin.math.roundToInt
import kotlinx.serialization.json.*

/** Write only app-generated inputs. Filenames retain original photo IDs and all coordinates are metres. */
internal fun prepareTraining(scan: ScanDirectory, input: File, output: File, steps: Int,
                             saveImage: (File, Sample) -> Unit): Int {
    val frames = scan.frames
    require(steps in 1..2000)
    require(frames.size in 4..32) { "Capture at least four views." }
    require(frames.all { it.segment == 0 && it.tracking == "TRACKING" && it.imageSize.max() <= 480 }) {
        "Use a single tracked scan with images up to 480 pixels."
    }
    val simulated = scan.manifest.depthSource == SimulatedDepth.SOURCE
    val seeds = linkedMapOf<Triple<Int,Int,Int>,Point>()
    val seen = mutableSetOf<String>()
    val cameraDir = input.resolve("images")
    check(cameraDir.mkdirs() && output.mkdirs())
    val cameras = mutableListOf<Frame>()
    for (index in frames.indices) {
        val registered = scan.read(index)
        val sample = if (simulated || registered.frame.objectCrop) registered else scan.detail(index,registered)
        val f = sample.frame
        cameras.add(f)
        val width = f.imageSize.first()
        if (simulated) {
            require(f.depth != null) { "A simulated frame is missing depth." }
            for (i in sample.colors.indices) if (sample.mm[i] == 0) sample.colors[i] = 0xff000000.toInt()
        }
        saveImage(cameraDir.resolve("${f.frameId}.png"),sample)
        val depth = f.depth ?: continue
        if (seeds.size >= 16384 || index%5 == 2 || !seen.add(depth.timestampNs)) continue
        fun cell(x: Double) = (x*40).roundToInt()
        for (i in sample.mm.indices) {
            if (sample.mm[i] <= 0 || sample.confidence[i].toInt() == 0) continue
            val p = f.intrinsicsPx.unproject(i%width,i/width,sample.mm[i]/1000.0,f.scanFromCameraGL)
            seeds.getOrPut(Triple(cell(p.x),cell(p.y),cell(p.z))) { Point(p,sample.colors[i]) }
            if (seeds.size == 16384) break
        }
    }
    require(seeds.size >= 32) { "Too little depth. Capture more views with depth." }
    writePly(input.resolve("seeds.ply").outputStream(),seeds.values,simulated)
    for (validation in listOf(false,true)) {
        val json = buildJsonObject {
            put("ply_file_path","seeds.ply")
            putJsonArray("frames") {
                cameras.forEachIndexed { index,f ->
                    if ((index%5 == 2) != validation) return@forEachIndexed
                    addJsonObject {
                        put("file_path","images/${f.frameId}.png")
                        put("w",f.imageSize[0])
                        put("h",f.imageSize[1])
                        val k = f.intrinsicsPx
                        put("fl_x",k.fx)
                        put("fl_y",k.fy)
                        put("cx",k.cx+.5)
                        put("cy",k.cy+.5)
                        val pose = f.scanFromCameraGL
                        val x = pose.rotate(Vec(1.0,0.0,0.0))
                        val y = pose.rotate(Vec(0.0,1.0,0.0))
                        val z = pose.rotate(Vec(0.0,0.0,1.0))
                        val t = pose.center
                        put("transform_matrix",Json.encodeToJsonElement(listOf(
                            listOf(x.x,y.x,z.x,t.x),listOf(x.y,y.y,z.y,t.y),
                            listOf(x.z,y.z,z.z,t.z),listOf(0.0,0.0,0.0,1.0))))
                    }
                }
            }
        }
        val split = if (validation) "val" else "train"
        input.resolve("transforms_$split.json").writeText(json.toString())
    }
    input.resolve("args.txt").writeText("--total-train-iters $steps --max-splats 16384 --sh-degree 0 " +
        "--max-scene-batch-cache-size 32MiB --seed 42 --lod-levels 0 --eval-every 100 " +
        "--export-path ${output.absolutePath}")
    return seeds.size
}
