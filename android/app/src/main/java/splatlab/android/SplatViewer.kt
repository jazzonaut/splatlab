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
import splatlab.ScanDirectory
import splatlab.textureViews
import kotlinx.coroutines.ensureActive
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
    var room by remember(uri) { mutableStateOf<ScanDirectory?>(null) }
    var available by remember(uri) { mutableStateOf(emptyList<Int>()) }
    LaunchedEffect(uri) {
        try {
            val (label, scene) = withContext(Dispatchers.IO) {
                val label = resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
                label to checkNotNull(resolver.openInputStream(uri)).use { SplatModel.read(it) }
            }
            if (folder != null) {
                val scan = withContext(Dispatchers.IO) { readScan(folder).takeIf { it.isRoom } }
                if (scan != null) {
                    available = withContext(Dispatchers.IO) {
                        scan.frames.indices.filter { i ->
                            scan.frames[i].depth?.let { it.source != "arcore-features" } == true && scan.hasTexture(i)
                        }
                    }
                    room = scan
                }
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
                    else -> OrbitView(scene,room,available) { error = "Could not render this model with OpenGL ES 3." }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.OrbitView(scene: SplatModel, room: ScanDirectory?, available: List<Int>, failed: () -> Unit) {
    val path = remember(room) { room?.frames?.map { it.scanFromCameraGL }.orEmpty() }
    var textured by rememberSaveable { mutableStateOf(true) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var inside by rememberSaveable { mutableStateOf(path.isNotEmpty()) }
    var slide by rememberSaveable { mutableFloatStateOf(0f) }
    val position = slide.roundToInt()
    val axisZ = Vec(0.0,0.0,1.0)
    // Interpolate camera positions so the textured geometry shows parallax
    // between measured poses as well as at the captured views.
    fun interpolate(get: (Pose)->Vec): Vec? {
        if (!inside || path.isEmpty()) return null
        val i = slide.toInt().coerceIn(path.indices)
        val t = (slide-i).toDouble()
        return get(path[i])*(1-t)+get(path[min(i+1,path.lastIndex)])*t
    }
    val eye = interpolate { it.center }
    val axis = interpolate { it.rotate(axisZ) }
    val heading = if (axis == null) 0f else atan2(axis.x,axis.z).toFloat()
    val tilt = if (axis == null) 0f else asin(axis.y.coerceIn(-1.0,1.0)).toFloat()
    var yaw by rememberSaveable { mutableFloatStateOf(0f) }
    var pitch by rememberSaveable { mutableFloatStateOf(0f) }
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    val azimuth = heading+yaw
    val elevation = (tilt+pitch).coerceIn(-1.55f,1.55f)
    val back = Vec((sin(azimuth)*cos(elevation)).toDouble(),sin(elevation).toDouble(),
        (cos(azimuth)*cos(elevation)).toDouble())
    val sources = if (textured && room != null && eye != null)
        textureViews(room.frames,available,eye,back) else emptyList()
    var loaded by remember(room) { mutableStateOf(emptyMap<Int,RoomTexture>()) }
    var unavailable by remember(room,sources) { mutableStateOf(false) }
    LaunchedEffect(room,sources) {
        if (room == null) return@LaunchedEffect
        loaded = loaded.filterKeys { it in sources }
        for (id in sources) {
            if (id in loaded) continue
            val photo = withContext(Dispatchers.IO) {
                try { loadTexture(room,id) } catch (e: java.io.IOException) { null }
                catch (e: IllegalArgumentException) { null }
            } ?: continue
            ensureActive()
            loaded = loaded + (id to photo)
        }
        unavailable = loaded.isEmpty()
    }
    val frame = room?.frames?.getOrNull(position)
    val focal = if (frame == null || available.isEmpty()) .77f*1.13f else
        (frame.intrinsicsPx.fy/frame.imageSize.min()).toFloat().coerceIn(.75f,2.5f)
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
            renderer.orbit = Orbit(azimuth,elevation,zoom,eye,focal,sources.mapNotNull { id -> loaded[id] })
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
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp),horizontalAlignment = Alignment.CenterHorizontally) {
        if (path.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilterChip(inside,{
                    inside = !inside
                    yaw = 0f; pitch = 0f; zoom = 1f
                },{ Text("Inside room") })
                if (inside && available.isNotEmpty()) {
                    Spacer(Modifier.width(8.dp))
                    FilterChip(textured,{ textured = !textured },{ Text("Photo textures") })
                }
                if (inside) Text("   View "+(position+1)+" / "+path.size,style=MaterialTheme.typography.bodySmall)
            }
            if (inside && path.size > 1) Slider(slide,{ slide = it },
                onValueChangeFinished = { slide = slide.roundToInt().toFloat() },
                valueRange=0f..path.lastIndex.toFloat())
            if (inside && textured && available.isNotEmpty() && (sources.isEmpty() || unavailable))
                Text("Showing splats outside photo coverage",style=MaterialTheme.typography.bodySmall)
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
