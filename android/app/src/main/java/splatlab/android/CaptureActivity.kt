package splatlab.android

import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import android.opengl.GLSurfaceView
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session
import kotlinx.coroutines.*
import splatlab.*
import java.io.File

fun saveRecording(root: File, id: String, recording: Recording): File =
    writeCapture(root,id,recording,recording.mode,recording.gaps,::saveImage)

internal fun saveImage(file: File, sample: Sample) {
    val (w,h) = sample.frame.imageSize
    val bitmap = Bitmap.createBitmap(sample.colors,w,h,Bitmap.Config.ARGB_8888)
    try {
        file.outputStream().buffered().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
    } finally {
        bitmap.recycle()
    }
}

class CaptureActivity : ComponentActivity() {
    private var installRequested = false
    private var renderer: CameraRenderer? = null
    private var preview by mutableStateOf<GLSurfaceView?>(null)
    private var status by mutableStateOf("Starting ARCore…")
    private var running by mutableStateOf(false)
    private var saving by mutableStateOf(false)
    private var overlay by mutableIntStateOf(0)
    private var discard by mutableStateOf(false)
    private var resumed = false
    private var autoFocus by mutableStateOf(false)
    private var torch by mutableStateOf(false)
    private var hasTorch by mutableStateOf(false)
    private var configuring by mutableStateOf(false)

    private fun cameraControl(auto: Boolean = autoFocus, light: Boolean = torch) {
        val camera = renderer ?: return
        if (!resumed || saving || configuring) return
        if (auto && autoFocus && light == torch) {
            Toast.makeText(this,"Continuous autofocus is on. Center the subject.",Toast.LENGTH_SHORT).show()
            return
        }
        configuring = true
        val canSuggestTorch = hasTorch && !light
        camera.configure { config ->
            val applied = try {
                config.focusMode = if (auto) Config.FocusMode.AUTO else Config.FocusMode.FIXED
                config.flashMode = if (light) Config.FlashMode.TORCH else Config.FlashMode.OFF
                camera.session.configure(config)
                camera.suggestTorch = canSuggestTorch
                true
            } catch (_: RuntimeException) {
                false
            }
            runOnUiThread {
                configuring = false
                if (applied) {
                    autoFocus = auto
                    torch = light
                } else {
                    Toast.makeText(this,"Camera setting unavailable",Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private var hasFrames by mutableStateOf(false)
    private val recording by lazy { Recording(intent.getStringExtra("mode") ?: "Free",
        emulatorCamera && intent.getBooleanExtra("simulate",false)) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            BackHandler { requestExit() }
            MaterialTheme(colorScheme = labColors) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding().padding(8.dp)) {
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            preview?.let { surface ->
                                AndroidView(factory = { surface }, modifier = Modifier.fillMaxSize()
                                    .clickable(enabled = !saving && !configuring, onClickLabel = "Enable autofocus") {
                                        cameraControl(auto = true)
                                    })
                                Row(Modifier.align(Alignment.TopCenter).padding(8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilledTonalButton({ cameraControl(auto = !autoFocus) },enabled = !configuring && !saving) {
                                        Text(if (autoFocus) "Auto focus" else "Fixed focus")
                                    }
                                    if (hasTorch) FilledTonalButton({ cameraControl(light = !torch) },
                                        enabled = !configuring && !saving) {
                                        Text(if (torch) "Torch on" else "Torch off")
                                    }
                                }
                                if (!autoFocus && !running && !saving) {
                                    Surface(Modifier.align(Alignment.BottomCenter).padding(8.dp),
                                        shape = MaterialTheme.shapes.medium,color = labColors.surface.copy(alpha=.85f)) {
                                        Text("Center your subject and tap for autofocus",Modifier.padding(8.dp),
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                        Row {
                            TextButton(onClick = ::requestExit, enabled = !saving) { Text("Back") }
                            val modes = listOf("RGB","Depth","Confidence")
                            if (renderer != null) {
                                OutlinedButton(onClick = {
                                    overlay = (overlay+1)%3
                                    renderer?.overlay = overlay
                                }) { Text(if (recording.simulated) "Simulated · ${modes[overlay]}" else "View: ${modes[overlay]}") }
                            }
                        }
                        Text(if (saving) "Saving locally…" else status, minLines = 4,
                            style = MaterialTheme.typography.bodyMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(enabled = preview != null && !saving, onClick = {
                                running = !running
                                renderer?.running = running
                            }) { Text(if (running) "Pause" else "Record") }
                            OutlinedButton(enabled = hasFrames && !saving, onClick = ::save) {
                                Text("Save scan")
                            }
                        }
                    }
                    if (discard) AlertDialog(onDismissRequest = { discard = false },
                        title = { Text("Discard this recording?") },
                        confirmButton = { TextButton(onClick = { finish() }) { Text("Discard") } },
                        dismissButton = { TextButton(onClick = { discard = false }) { Text("Keep recording") } })
                }
            }
        }
    }

    private fun requestExit() {
        if (saving) return
        if (running || hasFrames) discard = true else finish()
    }

    override fun onResume() {
        super.onResume()
        if (saving) return
        try {
            if (renderer == null) {
                val graphics = getSystemService(android.app.ActivityManager::class.java)
                if (graphics.deviceConfigurationInfo.reqGlEsVersion < 0x30000) {
                    status = "Live capture requires OpenGL ES 3. Replay is still available."
                    return
                }
                val ar = ArCoreApk.getInstance()
                if (ar.requestInstall(this,!installRequested) == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                    installRequested = true
                    return
                }
                val session = Session(this)
                try {
                    val mode = when {
                        recording.simulated -> Config.DepthMode.DISABLED
                        session.isDepthModeSupported(Config.DepthMode.AUTOMATIC) -> Config.DepthMode.AUTOMATIC
                        session.isDepthModeSupported(Config.DepthMode.RAW_DEPTH_ONLY) -> Config.DepthMode.RAW_DEPTH_ONLY
                        else -> Config.DepthMode.DISABLED
                    }
                    hasTorch = runCatching {
                        getSystemService(CameraManager::class.java).getCameraCharacteristics(session.cameraConfig.cameraId)
                            .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                    }.getOrDefault(false)
                    session.configure(Config(session).apply {
                        autoFocus = focusMode == Config.FocusMode.AUTO
                        depthMode = mode
                        updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                    })
                    renderer = CameraRenderer(session,mode,recording,
                        { window.decorView.display?.rotation ?: 0 }) { text ->
                        val captured = recording.frames.isNotEmpty()
                        runOnUiThread {
                            hasFrames = captured
                            if (!saving) status = text
                        }
                    }.also { it.suggestTorch = hasTorch }
                } catch (e: Exception) {
                    session.close()
                    throw e
                }
            }
            startPreview()
        } catch (e: Exception) {
            status = "ARCore unavailable (${e.javaClass.simpleName}). Return to the library to replay scans."
        }
    }

    private fun startPreview() {
        val camera = renderer ?: return
        camera.session.resume()
        resumed = true
        if (preview == null) {
            preview = GLSurfaceView(this).apply {
                setEGLContextClientVersion(3)
                setEGLConfigChooser(8,8,8,8,16,0)
                setRenderer(camera)
            }
        } else preview?.onResume()
    }

    private fun stopPreview() {
        if (!resumed) return
        running = false
        renderer?.running = false
        preview?.onPause()
        renderer?.session?.pause()
        resumed = false
    }

    override fun onPause() {
        stopPreview()
        super.onPause()
    }

    override fun onDestroy() {
        renderer?.session?.let { session -> Thread { session.close() }.start() }
        super.onDestroy()
    }

    private fun save() {
        stopPreview()
        if (recording.frames.isEmpty()) {
            status = "Record a tracked frame first"
            startPreview()
            return
        }
        saving = true
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val prefix = if (recording.simulated) "sim-" else ""
                runCatching { saveRecording(filesDir.resolve("scans"),prefix+System.currentTimeMillis(),recording) }
            }
            if (result.isSuccess) {
                finish()
            } else {
                saving = false
                status = "Save failed. Free some space and try again."
            }
        }
    }
}
