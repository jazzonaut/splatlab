package splatlab.android

import android.opengl.GLSurfaceView
import androidx.activity.ComponentActivity
import splatlab.LivePhotoDraft
import splatlab.PhotoDraft
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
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
internal fun CapturePreview(camera: CameraRenderer, photoMode: Boolean, modifier: Modifier,
                            publish: (PhotoDraft?) -> Unit) {
    var scene by remember(camera) { mutableStateOf<SplatModel?>(null) }
    var draft by remember(camera) { mutableStateOf<PhotoDraft?>(null) }
    var message by remember(camera) { mutableStateOf("Building…") }
    LaunchedEffect(camera) {
        val queue = Channel<List<Sample>>(Channel.CONFLATED)
        val builder = LiveReconstruction(camera.isRoom)
        val photos = LivePhotoDraft()
        camera.previewSink = { queue.trySend(it) }
        try {
            for (samples in queue) {
                val count = samples.size
                val single = photoMode && samples.first().frame.objectCount <= 1
                val (fit,next) = withContext(Dispatchers.Default) {
                    val photo = if (single) photos.update(samples) { ensureActive() } else null
                    photo to (photo?.color ?: builder.update(samples) { ensureActive() })
                }
                draft = fit
                publish(fit)
                scene = next
                message = when {
                    fit != null -> "Photo draft"
                    single && count < 5 -> "Preview after 5 photos"
                    single -> "Still matching photos"
                    next != null -> "Early preview"
                    count < 4 -> "Preview after 4 photos"
                    else -> "Waiting for more views"
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("SplatLab","Preview unavailable",e)
            publish(null)
            draft = null
            scene = null
            message = "Preview unavailable"
        } finally {
            camera.previewSink = null
            queue.close()
        }
    }
    DraftCard(scene,draft,message,modifier)
}

@Composable
internal fun DraftCard(scene: SplatModel?, draft: PhotoDraft?, message: String, modifier: Modifier) {
    var map by remember { mutableStateOf(false) }
    val activity = LocalContext.current as ComponentActivity
    Surface(modifier,shape=MaterialTheme.shapes.medium,color=labColors.surface.copy(alpha=.96f)) {
        Column(Modifier.padding(6.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            val model = if (map) draft?.coverage ?: scene else scene
            if (model != null) PreviewOrbit(activity,model,Modifier.fillMaxWidth().aspectRatio(1f))
            if (draft != null) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
                    for ((label,active) in listOf("Draft" to false,"Gaps" to true)) {
                        TextButton({ map = active },contentPadding=PaddingValues(horizontal=4.dp),
                            modifier=Modifier.weight(1f).height(44.dp)) {
                            Text(label,color=if (map == active) labColors.primary else labColors.onSurface,
                                fontWeight=if (map == active) androidx.compose.ui.text.font.FontWeight.Bold else null)
                        }
                    }
                }
                if (map) Text("Gray areas need more photos",style=MaterialTheme.typography.labelSmall,
                    modifier=Modifier.padding(4.dp))
            } else Text(message,
                style=MaterialTheme.typography.labelSmall,modifier=Modifier.padding(4.dp))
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
    Box(modifier.clipToBounds().semantics { contentDescription = "3D preview, drag to orbit and pinch to zoom" }) {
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
