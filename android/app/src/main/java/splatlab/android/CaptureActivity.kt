package splatlab.android

import android.graphics.Bitmap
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
                                AndroidView(factory = { surface }, modifier = Modifier.fillMaxSize())
                            }
                        }
                        Row {
                            TextButton(onClick = ::requestExit, enabled = !saving) { Text("Back") }
                            val modes = listOf("RGB","Depth","Confidence")
                            if (renderer?.depth == true || recording.simulated) {
                                OutlinedButton(onClick = {
                                    overlay = (overlay+1)%3
                                    renderer?.overlay = overlay
                                }) { Text(if (recording.simulated) "Simulated · ${modes[overlay]}" else "View: ${modes[overlay]}") }
                            } else if (renderer != null) Text("RGB only · No depth")
                        }
                        Text(if (saving) "Saving locally…" else status)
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
                    val raw = !recording.simulated && session.isDepthModeSupported(Config.DepthMode.RAW_DEPTH_ONLY)
                    session.configure(Config(session).apply {
                        depthMode = if (raw) Config.DepthMode.RAW_DEPTH_ONLY else Config.DepthMode.DISABLED
                        updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                    })
                    renderer = CameraRenderer(session,raw,recording,
                        { window.decorView.display?.rotation ?: 0 }) { text ->
                        val captured = recording.frames.isNotEmpty()
                        runOnUiThread {
                            hasFrames = captured
                            if (!saving) status = text
                        }
                    }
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
