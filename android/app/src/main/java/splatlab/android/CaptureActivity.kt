package splatlab.android

import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.widget.Toast
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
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
    private var captureEnded by mutableStateOf(false)

    private fun setRecording(active: Boolean) {
        running = active
        renderer?.running = active
        if (active) window.addFlags(FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(FLAG_KEEP_SCREEN_ON)
    }

    private var saving by mutableStateOf(false)
    private val previewChoice by lazy { mutableStateOf(objectMode) }
    private var showPreview get() = previewChoice.value
        set(value) { previewChoice.value = value }
    private var draft by mutableStateOf<PhotoDraft?>(null)
    private var coverage by mutableStateOf(true)
    private var progress by mutableStateOf(GuideProgress())
    private var stats by mutableStateOf(CoverageStats(0,0,0,0,0))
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

    private var selection by mutableStateOf(BoxView())
    private val picker = ObjectPicker { view -> runOnUiThread { selection = view } }
    private val objectMode by lazy { ScanMode.from(recording.mode) in listOf(ScanMode.PARTIAL,ScanMode.FULL) }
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
                                    .pointerInput(running,hasFrames,saving,configuring) {
                                        detectTapGestures { point ->
                                            if (!saving && !configuring) {
                                                if (objectMode && !running && !hasFrames) {
                                                    overlay = 0
                                                    renderer?.overlay = 0
                                                    picker.tap(point.x,point.y)
                                                }
                                                else cameraControl(auto = true)
                                            }
                                        }
                                    })
                                if (objectMode) SelectionOverlay(selection,picker,!hasFrames && !running && !saving)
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
                                if (showPreview && hasFrames && !saving) renderer?.let {
                                    CapturePreview(it,objectMode && !recording.simulated,
                                        Modifier.align(Alignment.TopEnd).padding(top=64.dp,end=10.dp)
                                            .width(if (running) 140.dp else 190.dp)) { result -> draft = result }
                                }
                                if (!showPreview && !saving) progress.room?.let { map ->
                                    RoomPlan(map,Modifier.align(Alignment.TopEnd).padding(top=64.dp,end=10.dp)
                                        .width(if (running) 148.dp else 206.dp),compact=running)
                                }
                                if (stats.frames > 0) {
                                    LiveStats(stats,progress,ScanMode.from(recording.mode),
                                        draft?.takeIf { showPreview && it.frames == stats.frames },coverage && overlay == 0,Modifier.align(Alignment.BottomCenter).padding(10.dp))
                                } else if (!objectMode && !autoFocus && !running && !saving) {
                                    Surface(Modifier.align(Alignment.BottomCenter).padding(8.dp),
                                        shape = MaterialTheme.shapes.medium,color = labColors.surface.copy(alpha=.85f)) {
                                        Text("Center your subject and tap for autofocus",Modifier.padding(8.dp),
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton(onClick = ::requestExit, enabled = !saving) { Text("Back") }
                            val modes = listOf("RGB","Depth","Confidence")
                            if (renderer != null) {
                                OutlinedButton(onClick = {
                                    overlay = (overlay+1)%3
                                    renderer?.overlay = overlay
                                },contentPadding = PaddingValues(horizontal = 12.dp)) { Text(modes[overlay]) }
                                FilterChip(coverage && overlay == 0,{
                                    coverage = !coverage || overlay != 0
                                    overlay = 0
                                    renderer?.overlay = 0
                                    renderer?.showCoverage = coverage
                                },{ Text("Coverage") })
                                GuideButton { setRecording(false) }
                            }
                        }
                        Text(if (saving) "Saving locally…" else status, minLines = 3, maxLines = 3,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium)
                        Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                            Button(enabled = preview != null && !saving && !captureEnded && (running || selection.warning == null), onClick = {
                                setRecording(!running)
                            }) { Text(if (running) "Pause" else "Record") }
                            OutlinedButton(enabled = hasFrames && !saving, onClick = ::save) {
                                Text("Save scan")
                            }
                            FilterChip(showPreview,{ showPreview = !showPreview },{ Text(if (recording.isRoom && showPreview) "Map" else "3D preview") },enabled = preview != null && !saving)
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
                    val config = Config(session).apply {
                        depthMode = mode
                        updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                    }
                    val defaultFocus = config.focusMode
                    if (objectMode && !emulatorCamera) config.focusMode = Config.FocusMode.AUTO
                    try {
                        session.configure(config)
                    } catch (e: com.google.ar.core.exceptions.UnsupportedConfigurationException) {
                        if (config.focusMode == defaultFocus) throw e
                        config.focusMode = defaultFocus
                        session.configure(config)
                    }
                    autoFocus = session.config.focusMode == Config.FocusMode.AUTO
                    renderer = CameraRenderer(session,mode,recording,
                        { window.decorView.display?.rotation ?: 0 },picker) { text, snapshot, direction ->
                        runOnUiThread {
                            captureEnded = snapshot.frames >= recording.limit || renderer?.failed == true
                            if (running && (picker.blocked || captureEnded)) setRecording(false)
                            progress = direction
                            stats = snapshot
                            hasFrames = snapshot.frames > 0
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
        setRecording(false)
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

@Composable
internal fun LiveStats(stats: CoverageStats, progress: GuideProgress, mode: ScanMode, draft: PhotoDraft?, showCoverage: Boolean, modifier: Modifier) {
    Surface(modifier.widthIn(max = 480.dp).fillMaxWidth(),shape = MaterialTheme.shapes.large,
        color = labColors.surface.copy(alpha=.91f)) {
        Column(Modifier.padding(horizontal=14.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            if (mode != ScanMode.FREE) {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    if (mode == ScanMode.FULL) {
                        Canvas(Modifier.size(42.dp).padding(2.dp)) {
                            for (i in 0 until SECTORS) {
                                val active = progress.sectors and (1 shl i) != 0
                                drawArc(if (i == progress.current) Color.White else if (active) labColors.primary else labColors.outline,
                                    -90f-i*15f-6f,12f,false,style=Stroke(4.dp.toPx()))
                            }
                        }
                    }
                    val detail = when (mode) {
                        ScanMode.ROOM -> progress.room?.let { "Up "+it.upper.countOneBits()+" · Down "+it.lower.countOneBits() } ?: "Walk slowly"
                        ScanMode.SURFACE -> "${stats.lateralCm} cm across"
                        ScanMode.PARTIAL -> "${progress.angle}° view spread"
                        ScanMode.FULL -> "${progress.directions}/$SECTORS directions" +
                            if (progress.extra > 0) " · +${progress.extra} tilted" else ""
                        else -> ""
                    }
                    Text("${mode.title} · $detail",style=MaterialTheme.typography.labelLarge,color=labColors.primary)
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                for (value in listOf("${stats.frames}/${mode.frameLimit} frames","${stats.samples} dots","${stats.spanCm} cm span")) {
                    Text(value,style=MaterialTheme.typography.labelLarge,fontWeight=FontWeight.Bold)
                }
            }
            if (draft != null) {
                Text(draft.advice(mode,progress),style=MaterialTheme.typography.labelLarge,color=labColors.primary)
                Text("Draft · "+draft.matched+" views · "+draft.percent+"% of visible area revisited",
                    style=MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    for ((label,tint) in listOf("Revisited" to Color(0xff29ff82),"One angle" to Color(0xffffc22b),
                        "Unclear" to Color(0xffb0bacc))) {
                        Text("● "+label,color=tint,style=MaterialTheme.typography.labelSmall)
                    }
                }
            } else if (showCoverage) {
                val percent = stats.percent
                if (percent == null) {
                    if (mode != ScanMode.SURFACE) Text("Photo matching · ${stats.lateralCm} cm sideways",style=MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(progress={ (stats.lateralCm/10f).coerceAtMost(1f) },modifier=Modifier.fillMaxWidth())
                    Text(when {
                        stats.lateralCm < 10 -> "Aim for 10 cm of sideways movement"
                        stats.frames < 4 -> "Capture at least four overlapping views"
                        else -> "No live depth · Try reconstruction after saving"
                    },style=MaterialTheme.typography.bodySmall)
                } else {
                    val green = Color(0xff29ff82)
                    Text("$percent% of depth dots revisited",style=MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(progress={ percent/100f },modifier=Modifier.fillMaxWidth(),color=green)
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                        for ((color,label) in listOf(green to "Multi-angle",Color(0xffffc22b) to "One angle",
                                Color(0xffff4752) to "Weak")) {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Box(Modifier.size(8.dp).background(color,CircleShape))
                                Text(label,Modifier.padding(start=5.dp),style=MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}
