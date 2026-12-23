package splatlab

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import java.awt.Dimension
import java.io.File

fun main() {
    if (System.getenv("SPLATLAB_TRAIN") == "1") {
        val input = System.getenv("SPLATLAB_SCAN")?.let(::File) ?: generateF1(File("build/fixtures"))
        val output = File("runs/train-${System.currentTimeMillis()}")
        val scan = ScanFiles(input)
        if (BrushScene.configured() == BrushScene.DESK) {
            val steps = System.getenv("SPLATLAB_BRUSH_STEPS")?.toInt() ?: DEFAULT_BRUSH_STEPS
            writeDeskTrial(scan,output,steps)
            println("Saved desk trial in " + output.absolutePath)
            return
        }
        val result = trainBaseline(scan, output)
        if (result.datasetSha256 == F1_SHA256) {
            val steps = System.getenv("SPLATLAB_BRUSH_STEPS")?.toInt() ?: DEFAULT_BRUSH_STEPS
            writeBrushTrial(scan,result,output,steps)
            println("Brush trial: $steps steps in ${output.resolve("brush-f1.zip").absolutePath}")
        }
        println(result)
        println("Saved ${output.absolutePath}")
        return
    }
    System.getenv("SPLATLAB_EVALUATE_PLY")?.let { path ->
        evaluateCoverage(File(path), File("runs/coverage-${System.currentTimeMillis()}"))
        return
    }
    val directory = System.getenv("SPLATLAB_SCAN")?.let(::File) ?: run {
        val fixture = File("build/fixtures/F0")
        generateF0(fixture)
        fixture
    }
    val scan = ScanFiles(directory)
    val replay = Replay(scan)
    replay.seek(scan.frames.size)
    fun save(): String {
        val destination = File("runs/${System.currentTimeMillis()}")
        return "Saved " + exportCloud(destination, scan, replay).path
    }
    if (System.getenv("SPLATLAB_BATCH") == "1") {
        println(save())
        return
    }
    application {
        Window(onCloseRequest = ::exitApplication, title = "SplatLab · Replay",
            state = rememberWindowState(width = 1060.dp, height = 740.dp)) {
            window.minimumSize = Dimension(780,520)
            Studio(replay, directory.name, export = ::save)
        }
    }
}
