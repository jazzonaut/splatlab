package splatlab.android

import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.widget.Toast
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.roundToInt
import androidx.compose.ui.input.pointer.pointerInput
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.background
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import com.google.ar.core.ArCoreApk
import com.google.ar.core.CameraConfig
import com.google.ar.core.CameraConfigFilter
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

// ARCore lists preferred configurations first. Keep its ordering on ties.
internal fun selectCaptureCamera(session: Session) {
    val configs = session.getSupportedCameraConfigs(CameraConfigFilter(session)
        .setFacingDirection(CameraConfig.FacingDirection.BACK))
    val best = configs.maxByOrNull { it.imageSize.width.toLong()*it.imageSize.height } ?: return
    session.cameraConfig = best
}

class CaptureActivity : ComponentActivity() {
    private var photos: CapturePhotos? = null
    private var saveJob: Job? = null
    private var installRequested = false
    private var renderer: CameraRenderer? = null
    private var preview by mutableStateOf<GLSurfaceView?>(null)
    private var status by mutableStateOf(CameraCue("Starting the camera…",interrupted=true))
    private var earlySave by mutableStateOf(false)
    private var details by mutableStateOf(false)
    private var running by mutableStateOf(false)
    private var captureEnded by mutableStateOf(false)

    private fun setRecording(active: Boolean) {
        running = active
        renderer?.running = active
        if (active) window.addFlags(FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(FLAG_KEEP_SCREEN_ON)
    }

    private var saving by mutableStateOf(false)
    private var saveFailure by mutableStateOf<String?>(null)
    private val previewChoice by lazy { mutableStateOf(objectMode) }
    private var showPreview get() = previewChoice.value
        set(value) { previewChoice.value = value }
    private var draft by mutableStateOf<PhotoDraft?>(null)
    private var showGaps by mutableStateOf(true)
    private var coverage by mutableStateOf(false)
    private var progress by mutableStateOf(GuideProgress())
    private var stats by mutableStateOf(CoverageStats(0,0,0,0,0))
    private var overlay by mutableIntStateOf(0)
    private var discard by mutableStateOf(false)
    private var resumed by mutableStateOf(false)
    private var autoFocus by mutableStateOf(false)
    private var torch by mutableStateOf(false)
    private var hasTorch by mutableStateOf(false)
    private var zoom by mutableFloatStateOf(1f)
    private fun setCameraZoom(value: Float) {
        zoom = value.coerceIn(1f,3f)
        renderer?.zoom = zoom
    }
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
                        Row(Modifier.fillMaxWidth().zIndex(1f).background(labColors.surface),verticalAlignment=Alignment.CenterVertically) {
                            TextButton(::requestExit,enabled=!saving) { Text("Back") }
                            Text(recording.mode,Modifier.weight(1f),style=MaterialTheme.typography.titleSmall,maxLines=2)
                            GuideButton(ScanMode.from(recording.mode)) { setRecording(false) }
                            Box {
                                var menu by remember { mutableStateOf(false) }
                                TextButton({ menu = true },enabled=!saving) { Text("Options") }
                                DropdownMenu(menu,{ menu=false }) {
                                    DropdownMenuItem(text={ Text(if (autoFocus) "Use fixed focus" else "Use autofocus") },
                                        enabled=!configuring,onClick={ menu=false; cameraControl(auto=!autoFocus) })
                                    if (objectMode) DropdownMenuItem(
                                        text={ Text(if (showGaps && !coverage && overlay == 0) "Hide stripes" else "Show stripes") },
                                        onClick={
                                            showGaps = !showGaps || coverage || overlay != 0
                                            overlay = 0
                                            coverage = false
                                            renderer?.overlay = 0
                                            renderer?.showCoverage = false
                                            renderer?.showGaps = showGaps
                                            menu=false
                                        })
                                    DropdownMenuItem(text={ Text(if (coverage && overlay == 0) "Hide coverage dots" else "Show coverage dots") },
                                        onClick={
                                            coverage = !coverage || overlay != 0
                                            overlay = 0
                                            renderer?.overlay = 0
                                            renderer?.showCoverage = coverage
                                            menu=false
                                        })
                                    for ((i,label) in listOf("Camera view","Depth view","Depth confidence").withIndex()) {
                                        DropdownMenuItem(text={ Text(label) },onClick={
                                            overlay=i
                                            renderer?.overlay=i
                                            menu=false
                                        })
                                    }
                                    HorizontalDivider()
                                    DropdownMenuItem(text={ Text("Scan details") },onClick={ menu=false; details=true })
                                }
                            }
                        }
                        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                            preview?.let { surface ->
                                AndroidView(factory = { surface }, modifier = Modifier.fillMaxSize().testTag("cameraFeed")
                                    .pointerInput(saving,configuring) {
                                        if (saving || configuring) return@pointerInput
                                        awaitEachGesture {
                                            awaitFirstDown(requireUnconsumed=false)
                                            do {
                                                val event = awaitPointerEvent()
                                                if (event.changes.count { it.pressed } >= 2) {
                                                    setCameraZoom(zoom * event.calculateZoom())
                                                    event.changes.forEach { it.consume() }
                                                }
                                            } while (event.changes.any { it.pressed })
                                        }
                                    }
                                    .pointerInput(running,hasFrames,saving,configuring) {
                                        detectTapGestures { point ->
                                            if (!saving && !configuring) {
                                                if (objectMode && !running && !hasFrames) {
                                                    overlay = 0
                                                    renderer?.overlay = 0
                                                    picker.tap(zoomCoordinate(point.x,size.width/2f,1f/zoom),
                                                        zoomCoordinate(point.y,size.height/2f,1f/zoom))
                                                }
                                                else cameraControl(auto = true)
                                            }
                                        }
                                    })
                                if (objectMode && selection.count == 0 && !hasFrames && !saving)
                                    FramingGuide(Modifier.matchParentSize())
                                if (objectMode) SelectionOverlay(selection,picker,!hasFrames && !running && !saving,zoom)
                                if (!saving) {
                                    val label = "${(zoom*10).roundToInt()/10f}×"
                                    FilledTonalButton({
                                        setCameraZoom(when {
                                            zoom < 1.49f -> 1.5f
                                            zoom < 1.99f -> 2f
                                            zoom < 2.99f -> 3f
                                            else -> 1f
                                        })
                                    },Modifier.align(Alignment.CenterStart).padding(6.dp)
                                        .semantics { contentDescription = "Camera preview zoom $label. Tap to change." },
                                        contentPadding=PaddingValues(horizontal=10.dp)) { Text(label) }
                                }
                                Row(Modifier.align(Alignment.TopStart).padding(6.dp),
                                    horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                                    if (hasTorch) FilledTonalButton({ cameraControl(light = !torch) },
                                        enabled = !configuring && !saving) { Text(if (torch) "Light on" else "Light off") }
                                    if (overlay != 0 || coverage) FilledTonalButton({
                                        overlay = 0
                                        coverage = false
                                        renderer?.overlay = 0
                                        renderer?.showCoverage = false
                                    }) { Text("Camera view") }
                                }
                                if (!saving && hasFrames) FilledTonalButton({ showPreview=!showPreview },
                                    Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                                    Text(when {
                                        !showPreview -> "3D preview"
                                        recording.isRoom -> "Room map"
                                        else -> "Hide preview"
                                    })
                                }
                                if (showPreview && hasFrames && !saving) renderer?.let {
                                    CapturePreview(it,objectMode && !recording.simulated,
                                        Modifier.align(Alignment.TopEnd).padding(top=64.dp,end=10.dp)
                                            .width(if (running) 140.dp else 190.dp)) { result -> draft = result }
                                }
                                Column(Modifier.align(Alignment.BottomCenter).padding(8.dp),
                                    horizontalAlignment=Alignment.CenterHorizontally,
                                    verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                    if (running && !saving && !status.interrupted && selection.warning == null)
                                        status.movement?.let { MovementPrompt(it) }
                                    if (hasFrames && !saving && showGaps && !coverage && overlay == 0 && status.striped) {
                                        Surface(shape=MaterialTheme.shapes.medium,
                                            color=labColors.surface.copy(alpha=.94f)) {
                                            Text("Show striped areas from another angle",Modifier.padding(8.dp),
                                                style=MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                }
                                if (!showPreview && !saving) progress.room?.let { map ->
                                    RoomPlan(map,Modifier.align(Alignment.TopEnd).padding(top=64.dp,end=10.dp)
                                        .width(if (running) 148.dp else 206.dp),compact=running)
                                }
                                if (running && !saving && !status.aligned) status.reference?.let {
                                    LastRoomPhoto(it,Modifier.align(Alignment.TopStart)
                                        .padding(top=64.dp,start=10.dp).width(108.dp).heightIn(max=220.dp))
                                }
                            }
                        }
                        val mode = ScanMode.from(recording.mode)
                        val currentDraft = draft?.takeIf { showPreview && it.frames == stats.frames }
                        val cue = if (selection.warning != null && !status.interrupted)
                            CameraCue(if (selection.count == 0) "Choose Use scene to skip selection." else "Choose Keep boxes to continue.",warning=true) else status
                        ScanCoach(mode,stats.frames,progress,cue,running,saving,selection.count > 0,
                            running && currentDraft?.latestMatched == false)
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                            if (!captureEnded) Button(enabled = resumed && !saving && (running || selection.warning == null),
                                onClick = { setRecording(!running) },modifier=Modifier.weight(1f).heightIn(min=50.dp)) {
                                Text(when { running -> "Pause"; hasFrames -> "Resume"; else -> "Start scanning" })
                            }
                            if (hasFrames) {
                                val saveAction = {
                                    if (stats.frames < 4) {
                                        setRecording(false)
                                        earlySave = true
                                    } else save()
                                }
                                if (captureEnded || !running && stats.frames >= 4) {
                                    Button(saveAction,Modifier.weight(1f).heightIn(min=50.dp),enabled=!saving) { Text("Save scan") }
                                } else {
                                    OutlinedButton(saveAction,Modifier.weight(1f).heightIn(min=50.dp),enabled=!saving) { Text("Save scan") }
                                }
                            }
                        }
                    }
                    if (earlySave) AlertDialog(onDismissRequest={ earlySave=false },
                        title={ Text("Save without a 3D model?") },
                        text={ Text("A 3D model needs at least four photos from different positions. You can still save these photos.") },
                        confirmButton={ TextButton({ earlySave=false; setRecording(true) },enabled=resumed && !captureEnded) { Text("Resume scan") } },
                        dismissButton={ TextButton({ earlySave=false; save() }) { Text("Save anyway") } })
                    saveFailure?.let { message ->
                        AlertDialog(onDismissRequest={ saveFailure=null },
                            title={ Text("Scan wasn’t saved") },
                            text={ Text(message) },
                            confirmButton={ TextButton({ saveFailure=null; save() }) { Text("Retry save") } },
                            dismissButton={ TextButton({ saveFailure=null }) { Text("Close") } })
                    }
                    if (details) AlertDialog(onDismissRequest={ details=false },
                        title={ Text("Scan details") },
                        text={
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                Text(status.detail)
                                LiveStats(stats,progress,ScanMode.from(recording.mode),
                                    draft?.takeIf { showPreview && it.frames == stats.frames },true,Modifier)
                            }
                        },confirmButton={ TextButton({ details=false }) { Text("Close") } })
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
                    status = CameraCue("This device can only open saved scans.",interrupted=true)
                    return
                }
                val ar = ArCoreApk.getInstance()
                if (ar.requestInstall(this,!installRequested) == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                    installRequested = true
                    return
                }
                val session = Session(this)
                try {
                    if (!recording.simulated) {
                        selectCaptureCamera(session)
                        photos = CapturePhotos(cacheDir)
                    }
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
                    renderer = CameraRenderer(session,mode,recording,photos,
                        { window.decorView.display?.rotation ?: 0 },picker) { text, snapshot, direction ->
                        runOnUiThread {
                            captureEnded = snapshot.frames >= recording.limit || renderer?.failed == true
                            if (running && (picker.blocked || captureEnded)) setRecording(false)
                            progress = direction
                            stats = snapshot
                            hasFrames = snapshot.frames > 0
                            if (!saving) status = text
                        }
                    }.also { it.suggestTorch = hasTorch; it.zoom = zoom }
                } catch (e: Exception) {
                    photos?.close()
                    photos = null
                    session.close()
                    throw e
                }
            }
            startPreview()
        } catch (e: Exception) {
            cameraUnavailable(e)
        }
    }

    private fun cameraUnavailable(e: Exception) {
        status = CameraCue(if (hasFrames) "Save the photos you have." else "Go back and try again.",
            e.javaClass.simpleName,interrupted=true,problemTitle="Camera unavailable")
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
        photos?.let { store ->
            val job = saveJob
            if (job == null) store.close() else job.invokeOnCompletion { store.close() }
        }
        renderer?.session?.let { session -> Thread { session.close() }.start() }
        super.onDestroy()
    }

    private fun save() {
        if (saving || !hasFrames) return
        setRecording(false)
        saving = true
        // Let any in-flight capture finish without interrupting tracking.
        // The GL thread owns the recording until the surface is paused.
        val snapshot = CompletableDeferred<Recording>()
        if (resumed) checkNotNull(preview).queueEvent { snapshot.complete(recording.snapshot()) }
        else snapshot.complete(recording.snapshot())
        saveJob = lifecycleScope.launch {
            val scan = snapshot.await()
            val result = withContext(Dispatchers.IO) {
                val prefix = if (scan.simulated) "sim-" else ""
                runCatching { saveRecording(filesDir.resolve("scans"),prefix+System.currentTimeMillis(),scan) }
            }
            if (result.isSuccess) {
                val message = if (scan.frames.size < 4) "Photos saved to your library."
                    else "Scan saved. Open it in your library to build a 3D model."
                android.widget.Toast.makeText(this@CaptureActivity,message,android.widget.Toast.LENGTH_LONG).show()
                finish()
            } else {
                saving = false
                val failure = result.exceptionOrNull()!!
                android.util.Log.e("SplatLab","Saving scan failed",failure)
                val cause = when (failure) {
                    is java.io.FileNotFoundException -> "A file needed to save the scan could not be opened."
                    is java.io.IOException -> "Couldn’t read or write the scan. Check available storage."
                    else -> "Try saving again."
                }
                saveFailure = "Keep this scan open. $cause (${failure.javaClass.simpleName})"
                // The user may have backgrounded and returned while saving.
                if (!resumed && !captureEnded && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    try { startPreview() } catch (e: Exception) { cameraUnavailable(e) }
                }
            }
        }
    }
}

@Composable
internal fun LiveStats(stats: CoverageStats, progress: GuideProgress, mode: ScanMode, draft: PhotoDraft?, showCoverage: Boolean, modifier: Modifier) {
    Surface(modifier.widthIn(max = 480.dp).fillMaxWidth(),shape = MaterialTheme.shapes.large,
        color = labColors.surface.copy(alpha=.91f)) {
        Column(Modifier.padding(horizontal=14.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text("${mode.title} · ${stats.frames} of ${mode.frameLimit} photos")
            Text("${stats.samples} depth samples · ${stats.spanCm} cm span")
            Text("${stats.lateralCm} cm sideways · ${progress.angle}° between views")
            if (draft != null) {
                Text("${draft.matched} matched photos · ${draft.percent}% of visible area revisited")
            } else if (showCoverage) {
                Text(stats.percent?.let { "$it% of depth points seen from several angles" } ?: "No depth points yet")
            }
            Text("These measurements only cover what the camera has seen.",style=MaterialTheme.typography.bodySmall)
        }
    }
}
