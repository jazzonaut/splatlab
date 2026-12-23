package splatlab

import java.io.File
import kotlin.math.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val SEED_CELLS_PER_METER = 40
private val reportJson = Json { encodeDefaults = true; prettyPrint = true }

@Serializable
data class TrainingResult(
    val datasetSha256: String, val trainIds: List<Int>, val heldOutIds: List<Int>,
    val gaussians: Int, val updates: Int, val initialPsnrDb: Double, val heldOutPsnrDb: Double,
    val trainSeconds: Double, val engine: String = "cpu-color-v1", val seedCellMeters: Double = 1.0/SEED_CELLS_PER_METER,
    val sigmaMeters: Double = SIGMA, val opacity: Double = OPACITY
)

private class View(sample: Sample) {
    val frame = sample.frame
    // Remove the emulator room, which has no simulated geometry.
    val target = DoubleArray(sample.colors.size*3) { i ->
        if (sample.mm[i/3] == 0) 0.0 else
            ((sample.colors[i/3] ushr (16-8*(i%3))) and 255)/255.0
    }

    fun save(folder: File, name: String, data: DoubleArray) {
        val pixels = IntArray(data.size/3) { i ->
            fun byte(channel: Int) = (data[3*i+channel]*255).roundToInt().coerceIn(0,255)
            (byte(0) shl 16) or (byte(1) shl 8) or byte(2)
        }
        saveRgb(folder.resolve("${frame.frameId}-$name.png"),frame,pixels)
    }
}

fun trainBaseline(scan: ScanFiles, output: File): TrainingResult {
    require(scan.manifest.depthSource == SimulatedDepth.SOURCE) { "Select a simulated sphere scan" }
    require(scan.frames.size in 4..32) { "Record 4 to 32 tracked frames" }
    require(scan.frames.all { it.tracking == "TRACKING" && it.segment == 0 && it.depth != null &&
        it.imageSize.all { dim -> dim <= 320 } }) { "Expected a single tracked segment with registered depth" }
    require(scan.frames.map { it.depth!!.timestampNs }.distinct().size == scan.frames.size) {
        "Repeated depth samples cannot be split across training and evaluation"
    }
    val hash = scan.digest()
    val training = mutableListOf<View>()
    val heldOut = mutableListOf<View>()
    val seedSamples = mutableListOf<Sample>()
    for (i in scan.frames.indices) {
        val sample = scan.read(i)
        if (i%5 == 2) {
            heldOut.add(View(sample))
        } else {
            training.add(View(sample))
            seedSamples.add(sample)
        }
    }
    val replay = Replay(object : FrameSource {
        override val frames = seedSamples.map { it.frame }
        override fun read(index: Int) = seedSamples[index]
    })
    replay.seek(seedSamples.size)
    fun cell(x: Double) = (x*SEED_CELLS_PER_METER).roundToInt()
    val points = replay.points.distinctBy { (p,_) ->
        Triple(cell(p.x),cell(p.y),cell(p.z))
    }
    require(points.isNotEmpty() && heldOut.any { v -> v.target.any { it > 0 } }) {
        "Keep the spheres visible in training and evaluation views"
    }
    require(output.mkdirs()) { "Choose a fresh training directory" }
    writePly(output.resolve("seeds.ply").outputStream(),points,true)
    val model = GaussianBaseline(points.map { it.position })
    fun evaluate(name: String): Double {
        var error = 0.0
        var count = 0
        for (view in heldOut) {
            val image = model.render(view.frame)
            view.save(output,name,image)
            for (i in image.indices) {
                val delta = image[i]-view.target[i]
                error += delta*delta
            }
            count += image.size
        }
        return -10*log10(max(1e-15,error/count))
    }
    heldOut.forEach { it.save(output,"target",it.target) }
    val before = evaluate("initial")
    val start = System.nanoTime()
    val epochs = 6
    repeat(epochs) {
        training.forEach { model.accumulate(it.frame,it.target) }
        model.update()
    }
    val seconds = (System.nanoTime()-start)/1e9
    val after = evaluate("trained")
    model.save(output.resolve("splats.ply"))
    val result = TrainingResult(hash,training.map { it.frame.frameId },heldOut.map { it.frame.frameId },
        points.size,epochs,before,after,seconds)
    output.resolve("provenance.json").writeText(reportJson.encodeToString(result))
    return result
}
