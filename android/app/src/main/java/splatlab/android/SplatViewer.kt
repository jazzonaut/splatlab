package splatlab.android

import android.net.Uri
import android.opengl.GLSurfaceView
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import splatlab.SplatModel
import splatlab.Pose
import splatlab.Vec
import kotlin.math.*

@Composable
internal fun SplatViewer(uri: Uri, folder: java.io.File? = null, back: () -> Unit) {
    BackHandler(onBack = back)
    val context = LocalContext.current
    val resolver = context.contentResolver
    var error by remember(uri) { mutableStateOf<String?>(null) }
    var name by remember(uri) { mutableStateOf("Gaussian PLY") }
    var model by remember(uri) { mutableStateOf<SplatModel?>(null) }
    var path by remember(uri) { mutableStateOf(emptyList<Pose>()) }
    LaunchedEffect(uri) {
        try {
            val (label, scene) = withContext(Dispatchers.IO) {
                val label = resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
                label to checkNotNull(resolver.openInputStream(uri)).use { SplatModel.read(it) }
            }
            if (folder != null) path = withContext(Dispatchers.IO) {
                val scan = readScan(folder)
                if (scan.isRoom) scan.frames.map { it.scanFromCameraGL } else emptyList()
            }
            name = label ?: name
            model = scene
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = if (e is IllegalArgumentException) e.message ?: "Invalid model"
                else "Could not read this file. Choose a degree-zero Gaussian PLY."
        }
    }
    MaterialTheme(colorScheme = labColors) {
        Surface(Modifier.fillMaxSize()) {
            Column {
                val scene = model
                Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = back) { Text("Library") }
                    Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        if (scene != null) Text("${scene.count} splats",style = MaterialTheme.typography.bodySmall)
                    }
                }
                when {
                    error != null -> Text(error.orEmpty(),Modifier.padding(24.dp))
                    scene == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    else -> OrbitView(scene,path) { error = "Could not render this model with OpenGL ES 3." }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.OrbitView(scene: SplatModel, path: List<Pose>, failed: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var inside by rememberSaveable { mutableStateOf(path.isNotEmpty()) }
    var position by rememberSaveable { mutableIntStateOf(0) }
    val eye = if (inside) path.getOrNull(position) else null
    val axis = eye?.rotate(Vec(0.0,0.0,1.0))
    val heading = if (axis == null) 0f else atan2(axis.x,axis.z).toFloat()
    val tilt = if (axis == null) 0f else asin(axis.y.coerceIn(-1.0,1.0)).toFloat()
    var yaw by rememberSaveable { mutableFloatStateOf(0f) }
    var pitch by rememberSaveable { mutableFloatStateOf(0f) }
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    val renderer = remember(scene) { SplatRenderer(scene) { scope.launch { failed() } } }
    val view = remember(renderer) {
        GLSurfaceView(context).apply {
            setEGLContextClientVersion(3)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        }
    }
    val lifecycle = (context as MainActivity).lifecycle
    DisposableEffect(view,lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) view.onPause()
            if (event == Lifecycle.Event.ON_RESUME) view.onResume()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    Box(Modifier.weight(1f).fillMaxWidth()) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize(), update = {
            renderer.orbit = Orbit(heading+yaw,(tilt+pitch).coerceIn(-1.55f,1.55f),zoom,eye?.center)
            it.requestRender()
        })
        Box(Modifier.fillMaxSize().semantics { contentDescription = "3D splat view" }.pointerInput(scene) {
            detectTransformGestures { _, pan, scale, _ ->
                yaw = (yaw - pan.x*4f/size.width) % 6.2831855f
                pitch = (pitch + pan.y*4f/size.width).coerceIn(-1.55f,1.55f)
                zoom = (zoom*scale).coerceIn(0.5f,4f)
            }
        })
    }
    Column(Modifier.fillMaxWidth().padding(12.dp),horizontalAlignment = Alignment.CenterHorizontally) {
        if (path.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilterChip(inside,{
                    inside = !inside
                    yaw = 0f; pitch = 0f; zoom = 1f
                },{ Text("Inside room") })
                if (inside) Text("   View "+(position+1)+" / "+path.size)
            }
            if (inside) Slider(position.toFloat(),{ position = it.roundToInt() },
                valueRange=0f..path.lastIndex.toFloat(),steps=max(0,path.size-2))
        }
        Text(if (inside) "Drag to look around · Slide to move" else "Drag to orbit · Pinch to zoom",style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp),verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton({ zoom = (zoom/1.25f).coerceAtLeast(.5f) },enabled = zoom > .5f) { Text("−") }
            Text("${(zoom*100).toInt()}%")
            OutlinedButton({ zoom = (zoom*1.25f).coerceAtMost(4f) },enabled = zoom < 4f) { Text("+") }
            Button({ yaw = 0f; pitch = 0f; zoom = 1f }) { Text("Reset") }
        }
    }
}
