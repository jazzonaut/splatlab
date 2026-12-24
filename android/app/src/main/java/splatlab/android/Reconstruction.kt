package splatlab.android

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import org.json.JSONObject
import splatlab.SplatModel
import splatlab.prepareTraining
import splatlab.buildModel
import splatlab.BuildQuality
import splatlab.PhotoPick
import java.io.File

internal object NativeTrainer {
    val available by lazy {
        emulatorCamera && android.os.Build.VERSION.SDK_INT >= 33 &&
            runCatching { System.loadLibrary("splatlab") }.isSuccess
    }
    external fun train(folder: String, steps: Int): Int
    external fun progress(): Int
}

private class TrainingStopped : Exception()

internal class Reconstruction : ViewModel() {
    var preview by mutableStateOf<SplatModel?>(null)
        private set
    var running by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    var step by mutableIntStateOf(0)
        private set
    var budget by mutableIntStateOf(0)
        private set
    var finished by mutableIntStateOf(0)
        private set
    var current: String? = null
        private set
    @Volatile private var cancelled = false

    fun cancel() {
        cancelled = true
        status = "Stopping…"
    }

    override fun onCleared() {
        cancelled = true
    }

    fun start(scan: File, models: File, steps: Int, cleanup: Boolean, pick: PhotoPick? = null) {
        if (running) return
        current = scan.name
        preview = null
        running = true
        cancelled = false
        step = 0
        budget = steps
        status = "Getting your photos ready…"
        viewModelScope.launch {
            try {
                val winner = withContext(Dispatchers.IO) {
                    check(models.isDirectory || models.mkdirs())
                    val work = models.resolve(".working")
                    if (work.exists()) check(work.deleteRecursively())
                    val input = work.resolve("input")
                    val output = work.resolve("output")
                    try {
                        val selected = if (steps <= 8) {
                            check(output.mkdirs())
                            val source = readScan(scan)
                            val context = currentCoroutineContext()
                            val quality = BuildQuality.entries.first { it.passes == steps }
                            val result = buildModel(source,output.resolve("best.ply"),quality,preview = { preview = it },cleanup = cleanup,pick = pick) { pass ->
                                context.ensureActive()
                                if (cancelled) throw TrainingStopped()
                                if (pass >= 0) step = pass
                                status = when {
                                    pass == -6 -> "Checking the model against other views…"
                                    pass == -4 -> "Aligning views and balancing colors…"
                                    pass == -3 -> "Matching details across photos…"
                                    pass == -2 -> "Finding the object in each photo…"
                                    pass < 0 -> "Matching details across photos…"
                                    pass == steps -> "Finishing the model…"
                                    pass == 0 -> "Building the shape…"
                                    else -> "Refining colors…"
                                }
                            }
                            val info = JSONObject().put("engine","cpu").put("geometry",result.geometry).put("step",result.pass)
                                .put("totalSteps",steps).put("splats",result.count)
                                .put("loopCorrected",result.loopCorrected).put("cleanup",cleanup).put("silhouette",result.silhouette)
                                .put("aligned",result.aligned).put("segmented",result.segmented)
                                .put("skipped",result.omitted.size).put("adjusted",result.adjusted).put("textured",result.textured)
                                .put("adaptive",result.adaptive).put("fixedMse",result.fixedMse)
                                .put("initialMse",result.initialMse).put("bestMse",result.bestMse)
                            info.put("quality",quality.title)
                            result.refinement?.let { r ->
                                info.put("viewLinks",r.edges).put("revisits",r.loops).put("balanced",r.calibrated)
                                    .put("verifiedDepth",r.stereo).put("detailPixels",r.width)
                                    .put("splits",r.split).put("pruned",r.pruned).put("detailPass",r.selected)
                            }
                            result.stereo?.let { s ->
                                val refined = result.refinement?.cameras.orEmpty()
                                output.resolve("poses.csv").writeText(if (refined.isEmpty()) s.poseCsv()
                                    else s.copy().also { it.cameras = refined }.poseCsv())
                                info.put("tracks",s.tracks).put("refinedPoses",s.moved).put("stereoPixels",s.pixels)
                                    .put("beforePx",s.beforePx).put("afterPx",s.afterPx).put("originals",s.originals)
                            }
                            output.resolve("selection.json").writeText(info.toString())
                            result.pass
                        } else {
                            val count = prepareTraining(readScan(scan),input,output,steps,::saveImage)
                            ensureActive()
                            if (cancelled) return@withContext -1
                            withContext(Dispatchers.Main) { status = "Building the model…" }
                            Log.i("SplatLab","Training $steps steps with $count seeds")
                            // Keep the cancellation signal alive until the blocking JNI call returns,
                            // including when the activity's ViewModel is cleared.
                            withContext(NonCancellable) {
                                val poll = launch {
                                    delay(300)
                                    while (isActive) {
                                        if (cancelled) {
                                            input.resolve("cancel").createNewFile()
                                            break
                                        }
                                        val progress = NativeTrainer.progress()
                                        withContext(Dispatchers.Main) { step = progress }
                                        delay(350)
                                    }
                                }
                                try {
                                    NativeTrainer.train(input.absolutePath,steps)
                                } finally {
                                    poll.cancelAndJoin()
                                }
                            }
                        }
                        ensureActive()
                        if (cancelled || (steps > 8 && selected == 0)) return@withContext -1
                        check(selected in 0..steps)
                        val meta = output.resolve("selection.json")
                        val choice = JSONObject(meta.readText())
                        check(choice.getInt("step") == selected && choice.getInt("totalSteps") == steps)
                        val best = output.resolve("best.ply")
                        val model = best.inputStream().use { SplatModel.read(it) }
                        check(model.count == choice.getInt("splats"))
                        // Publish the verified pair together. Failed reruns leave the old model intact.
                        val stage = work.resolve("ready")
                        check(stage.mkdir())
                        check(meta.renameTo(stage.resolve(meta.name)))
                        check(best.renameTo(stage.resolve(best.name)))
                        val poses = output.resolve("poses.csv")
                        if (poses.isFile) check(poses.renameTo(stage.resolve(poses.name)))
                        val next = models.resolve("model-${System.currentTimeMillis()}")
                        check(stage.renameTo(next))
                        models.listFiles().orEmpty().filter { it.name.startsWith("model-") && it != next }
                            .forEach { it.deleteRecursively() }
                        Log.i("SplatLab","Selected $selected of $steps with ${model.count} splats")
                        selected
                    } finally {
                        work.deleteRecursively()
                    }
                }
                status = if (winner < 0) "Reconstruction cancelled" else ""
                if (winner >= 0) finished++
            } catch (_: TrainingStopped) {
                status = "Reconstruction cancelled"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SplatLab","Reconstruction failed",e)
                status = if (e is IllegalArgumentException) e.message ?: "Invalid scan"
                    else "Reconstruction failed. Check free space and retry."
            } finally {
                preview = null
                running = false
            }
        }
    }
}

@Composable
internal fun ReconstructionControls(scan: File, trainer: Reconstruction, hasDepth: Boolean, open: (File) -> Unit,
                                    export: (android.net.Uri,File) -> Unit, singleObject: Boolean, pick: PhotoPick? = null, room: Boolean = false) {
    val native = !room && hasDepth && NativeTrainer.available
    val models = remember(scan) { scan.parentFile!!.parentFile!!.resolve("models/${scan.name}") }
    val result = remember(scan,trainer.finished) {
        models.listFiles().orEmpty().filter { it.name.startsWith("model-") }.maxByOrNull { it.name }
    }
    var cleanup by rememberSaveable { mutableStateOf(true) }
    var steps by rememberSaveable { mutableIntStateOf(if (native && !singleObject) 200 else BuildQuality.HIGH.passes) }
    HorizontalDivider()
    var advanced by rememberSaveable { mutableStateOf(false) }
    Text("3D model",style = MaterialTheme.typography.titleMedium)
    if (trainer.running) {
        BackHandler {}
        Text(trainer.status)
        if (trainer.step == 0 || trainer.step == trainer.budget) LinearProgressIndicator(Modifier.fillMaxWidth())
        else LinearProgressIndicator(progress = { trainer.step.toFloat()/trainer.budget },modifier = Modifier.fillMaxWidth())
        Text("Keep SplatLab open while your model is being built.")
        OutlinedButton(onClick = trainer::cancel) { Text("Cancel") }
    } else {
        if (trainer.current == scan.name && trainer.status.isNotBlank()) Text(trainer.status)
        if (result != null) {
            val info = remember(result) { JSONObject(result.resolve("selection.json").readText()) }
            val model = result.resolve("best.ply")
            val save = rememberLauncherForActivityResult(
                ActivityResultContracts.CreateDocument("application/octet-stream")
            ) { uri -> if (uri != null) export(uri,model) }
            Button({ open(model) },Modifier.fillMaxWidth()) { Text("View 3D model") }
            if (info.optBoolean("cleanup") && !info.optBoolean("segmented"))
                Text("The background may still be visible. Try selecting the object in a photo.")
            if (advanced) {
            if (info.has("quality")) Text(info.getString("quality"))
            if (info.has("detailPass")) {
                Text(if (info.optInt("detailPass") == 0) "Kept the first model after comparing it with your photos."
                    else "Refined with ${info.optInt("verifiedDepth")} verified depth samples.",
                    style=MaterialTheme.typography.bodySmall)
            }
            val best = info.getInt("step")
            val label = when {
                info.optString("engine") != "cpu" -> "Best step $best"
                best == 0 -> "Initial model"
                else -> "Best pass $best"
            }
            if (info.optString("geometry") == "photo-silhouettes") Text("Shape from photo outlines")
            if (info.optString("geometry") == "multi-view-rgb") Text("Estimated from photos")
            Text("$label · ${info.getInt("splats")} splats")
            if (info.has("stereoPixels")) {
                Text("${info.optInt("refinedPoses")} poses refined · ${info.optInt("stereoPixels")} stereo samples",
                    style=MaterialTheme.typography.bodySmall)
            }
            if (info.optBoolean("segmented")) {
                Text("Object cleanup · "+info.optInt("skipped")+" skipped"+if (info.optInt("aligned") > 0) " · "+info.optInt("aligned")+" aligned" else "",
                    style=MaterialTheme.typography.bodySmall)
            }
            if (info.optBoolean("textured")) Text("Detail from matching view",style=MaterialTheme.typography.bodySmall)
            if (info.optBoolean("loopCorrected")) Text("Adjusted return drift",style=MaterialTheme.typography.bodySmall)
            if (info.optBoolean("adjusted")) Text("Refined geometry",style=MaterialTheme.typography.bodySmall)
            if (info.optBoolean("adaptive")) Text("Adaptive splat sizes",color=labColors.primary,style=MaterialTheme.typography.bodySmall)
            OutlinedButton({ save.launch("${scan.name}-model.ply") }) { Text("Export splat PLY") }
            }
        }
        if (result == null) Text(if (!hasDepth) "The app will look for matching details in your photos. This works best if you moved sideways."
            else "Turn these photos into a model you can rotate and zoom.",style=MaterialTheme.typography.bodyMedium)
        TextButton({ advanced = !advanced }) { Text(if (advanced) "Hide model options" else "Model options") }
        if (advanced) {
            Text("Model quality",style=MaterialTheme.typography.titleSmall)
            for (quality in BuildQuality.entries) {
                FilterChip(steps == quality.passes,{ steps = quality.passes },{ Text(quality.title) })
            }
            Text(when (steps) {
                3 -> "A fast first look."
                5 -> "Checks more angles and refines fine details."
                8 -> "Uses more memory and time. Keep the app open."
                else -> "Experimental trainer"
            },style=MaterialTheme.typography.bodySmall)
            if (native) Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                for (n in listOf(200,2000)) FilterChip(steps == n,{ steps = n },{ Text("$n steps") })
            }
            if (singleObject && steps <= 8) {
                FilterChip(cleanup,{ cleanup = !cleanup },{ Text(if (cleanup) "Object cleanup on" else "Object cleanup off") })
                Text("Photo fitting works best with one colorful object on a plain surface. Turn off to use the original selection or scene.",
                    style=MaterialTheme.typography.bodySmall)
            }
        }
        val start = { trainer.start(scan,models,steps,singleObject && cleanup,if (cleanup) pick else null) }
        if (result == null) Button(start,Modifier.fillMaxWidth()) { Text("Build 3D model") }
        else OutlinedButton(start,Modifier.fillMaxWidth()) { Text("Build again") }
    }
}
