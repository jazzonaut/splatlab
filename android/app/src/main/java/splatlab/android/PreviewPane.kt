package splatlab.android

import android.opengl.GLSurfaceView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import splatlab.LiveReconstruction
import splatlab.Sample
import splatlab.SplatModel

@Composable
internal fun CapturePreview(camera: CameraRenderer, modifier: Modifier) {
    var scene by remember { mutableStateOf<SplatModel?>(null) }
    var message by remember { mutableStateOf("Record to begin") }
    val activity = LocalContext.current as ComponentActivity
    LaunchedEffect(camera) {
        val queue = Channel<List<Sample>>(Channel.CONFLATED)
        val builder = LiveReconstruction()
        camera.previewSink = { queue.trySend(it) }
        try {
            for (samples in queue) {
                val count = samples.size
                message = if (scene == null) "Building…" else "Updating…"
                val next = withContext(Dispatchers.Default) {
                    builder.update(samples) { ensureActive() }
                }
                if (next != null && scene !== next) {
                    scene = next
                    message = "${next.count} splats"
                } else if (scene != null) {
                    message = "Last good view"
                } else {
                    message = if (count < 4) "Need 4 views" else "Move sideways"
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("SplatLab","Preview unavailable",e)
            message = "Preview unavailable"
        } finally {
            camera.previewSink = null
            queue.close()
        }
    }
    Surface(modifier,shape=MaterialTheme.shapes.medium,color=labColors.surface.copy(alpha=.96f)) {
        Column(Modifier.padding(6.dp),
            horizontalAlignment=Alignment.CenterHorizontally) {
            val model = scene
            if (model != null) {
                PreviewOrbit(activity,model,Modifier.fillMaxWidth().aspectRatio(1f))
            }
            Text(message,style=MaterialTheme.typography.labelSmall,
                modifier=Modifier.background(labColors.surface,MaterialTheme.shapes.small).padding(horizontal=8.dp,vertical=4.dp))
        }
    }
}

@Composable
internal fun PreviewOrbit(activity: ComponentActivity, scene: SplatModel, modifier: Modifier) {
    var failed by remember { mutableStateOf(false) }
    if (failed) {
        Text("Preview unavailable",style=MaterialTheme.typography.bodySmall)
        return
    }
    val scope = rememberCoroutineScope()
    val renderer = remember { SplatRenderer(scene) { scope.launch { failed = true } } }
    val view = remember {
        GLSurfaceView(activity).apply {
            setZOrderMediaOverlay(true)
            setEGLContextClientVersion(3)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        }
    }
    DisposableEffect(view) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) view.onPause()
            if (event == Lifecycle.Event.ON_RESUME) view.onResume()
        }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }
    Box(modifier.semantics { contentDescription = "3D preview, drag to orbit and pinch to zoom" }) {
        AndroidView(factory = { view },modifier = Modifier.matchParentSize(),update = {
            renderer.model = scene
            it.requestRender()
        })
        Box(Modifier.matchParentSize().pointerInput(view) {
            detectTransformGestures { _,pan,scale,_ ->
                val old = renderer.orbit
                renderer.orbit = Orbit(old.yaw-pan.x*4/size.width,
                    (old.pitch+pan.y*4/size.width).coerceIn(-1.55f,1.55f),
                    (old.zoom*scale).coerceIn(.5f,4f))
                view.requestRender()
            }
        })
    }
}
