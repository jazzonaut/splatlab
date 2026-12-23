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
import java.io.File

internal object NativeTrainer {
    val available by lazy {
        emulatorCamera && android.os.Build.VERSION.SDK_INT >= 33 &&
            runCatching { System.loadLibrary("splatlab") }.isSuccess
    }
    external fun train(folder: String, steps: Int): Int
    external fun progress(): Int
}

internal class Reconstruction : ViewModel() {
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

    fun start(scan: File, models: File, steps: Int) {
        if (running) return
        current = scan.name
        running = true
        cancelled = false
        step = 0
        budget = steps
        status = "Preparing cameras and depth…"
        viewModelScope.launch {
            try {
                val winner = withContext(Dispatchers.IO) {
                    check(models.isDirectory || models.mkdirs())
                    val work = models.resolve(".working")
                    if (work.exists()) check(work.deleteRecursively())
                    val input = work.resolve("input")
                    val output = work.resolve("output")
                    try {
                        val count = prepareTraining(readScan(scan),input,output,steps,::saveImage)
                        ensureActive()
                        if (cancelled) return@withContext 0
                        withContext(Dispatchers.Main) { status = "Training from $count depth points" }
                        Log.i("SplatLab","Training $steps steps with $count seeds")
                        // Keep the cancellation signal alive until the blocking JNI call returns,
                        // including when the activity's ViewModel is cleared.
                        val selected = withContext(NonCancellable) {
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
                        ensureActive()
                        if (cancelled || selected == 0) return@withContext 0
                        check(selected in 1..steps)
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
                status = if (winner == 0) "Reconstruction cancelled" else ""
                if (winner > 0) finished++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SplatLab","Reconstruction failed",e)
                status = if (e is IllegalArgumentException) e.message ?: "Invalid scan"
                    else "Reconstruction failed. Check free space and Vulkan support."
            } finally {
                running = false
            }
        }
    }
}

@Composable
internal fun ReconstructionControls(scan: File, trainer: Reconstruction, open: (File) -> Unit,
                                    export: (android.net.Uri,File) -> Unit) {
    if (!NativeTrainer.available) return
    val models = remember(scan) { scan.parentFile!!.parentFile!!.resolve("models/${scan.name}") }
    val result = remember(scan,trainer.finished) {
        models.listFiles().orEmpty().filter { it.name.startsWith("model-") }.maxByOrNull { it.name }
    }
    var steps by rememberSaveable { mutableIntStateOf(200) }
    HorizontalDivider()
    Text("3D reconstruction",style = MaterialTheme.typography.titleMedium)
    if (trainer.running) {
        BackHandler {}
        Text(trainer.status)
        LinearProgressIndicator(progress = { trainer.step.toFloat()/trainer.budget },modifier = Modifier.fillMaxWidth())
        Text("Step ${trainer.step} of ${trainer.budget} · Keep SplatLab open")
        OutlinedButton(onClick = trainer::cancel) { Text("Cancel training") }
    } else {
        if (trainer.current == scan.name && trainer.status.isNotBlank()) Text(trainer.status)
        if (result != null) {
            val info = remember(result) { JSONObject(result.resolve("selection.json").readText()) }
            val model = result.resolve("best.ply")
            val save = rememberLauncherForActivityResult(
                ActivityResultContracts.CreateDocument("application/octet-stream")
            ) { uri -> if (uri != null) export(uri,model) }
            Text("Best step ${info.getInt("step")} of ${info.getInt("totalSteps")} · ${info.getInt("splats")} splats")
            Button({ open(model) }) { Text("View reconstruction") }
            OutlinedButton({ save.launch("${scan.name}-model.ply") }) { Text("Export splat PLY") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (n in listOf(200,2000)) {
                FilterChip(steps == n,{ steps = n },{ Text("$n steps") })
            }
        }
        Button({ trainer.start(scan,models,steps) }) {
            Text(if (result == null) "Reconstruct" else "Reconstruct again")
        }
    }
}
