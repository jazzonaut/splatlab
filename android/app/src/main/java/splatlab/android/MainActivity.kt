package splatlab.android

import android.Manifest
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import splatlab.*

internal val emulatorCamera get() = android.os.Build.HARDWARE in setOf("ranchu","goldfish")

class MainActivity : ComponentActivity() {
    private val updates by viewModels<Updates>()
    private val trainer by viewModels<Reconstruction>()
    private var preparingDemo by mutableStateOf(false)
    private val prefs by lazy { getSharedPreferences("replay", MODE_PRIVATE) }
    private val synthetic by lazy {
        val scan = SyntheticScan()
        Replay(scan).apply { seek(prefs.getInt("cursor", scan.frames.size).coerceIn(0, scan.frames.size)) }
    }
    private var exports by mutableIntStateOf(0)
    private var scans by mutableStateOf(emptyList<File>())
    private var simulate by mutableStateOf(emulatorCamera)
    private var mode by mutableStateOf<String?>(null)
    private var selected by mutableStateOf<String?>(null)

    override fun onResume() {
        super.onResume()
        scans = filesDir.resolve("scans").listFiles().orEmpty()
            .filter { !it.isHidden && it.resolve("manifest.json").isFile }.sortedByDescending { it.name }
    }

    private fun removeScan(scan: File) {
        if (scan !in scans || preparingDemo || trainer.running || exports > 0) return
        runCatching { detachScan(filesDir,scan) }.onSuccess {
            scans = scans - scan
            lifecycleScope.launch(Dispatchers.IO) { cleanRemovedScans(filesDir) }
        }.onFailure {
            Toast.makeText(this,"Could not delete scan. Try again.",Toast.LENGTH_LONG).show()
        }
    }

    private var splatUri by mutableStateOf<Uri?>(null)
    private val openSplat = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) splatUri = uri
    }

    private val roomMesh = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val id = selected
        if (uri != null && id != null) saveOutput(uri) {
            writeRoomMesh(readScan(filesDir.resolve("scans/$id")),it)
        }
    }

    private val denseRoom = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val id = selected
        if (uri != null && id != null) saveOutput(uri) {
            writeDenseRoom(readScan(filesDir.resolve("scans/$id")),it)
        }
    }

    private val dataset = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val id = selected
        if (uri != null && id != null) {
            saveOutput(uri) { writeDataset(filesDir.resolve("scans/$id"),it) }
        }
    }

    private var exportCursor = 0
    private val save = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val id = selected
        val cursor = exportCursor
        if (uri != null) saveOutput(uri) { out ->
            val source = if (id == null) SyntheticScan() else readScan(filesDir.resolve("scans/$id"))
            val cloud = Replay(source).apply { seek(cursor) }
            writePly(out,cloud.points,(source as? ScanDirectory)?.simulatedDepth == true,source.isRoom)
        }
    }

    private fun export(uri: Uri, file: File) {
        saveOutput(uri) { out -> out.use { file.inputStream().use { input -> input.copyTo(it) } } }
    }

    private fun saveOutput(uri: Uri, writer: (java.io.OutputStream) -> Unit) {
        exports++
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { checkNotNull(contentResolver.openOutputStream(uri,"wt")).use(writer) }
            }
            exports--
            Toast.makeText(this@MainActivity,
                if (result.isSuccess) "Export saved" else "Could not save export",
                Toast.LENGTH_LONG).show()
        }
    }

    private fun demoScan() {
        preparingDemo = true
        lifecycleScope.launch {
            try {
                val folder = withContext(Dispatchers.IO) {
                    val root = filesDir.resolve("scans")
                    val existing = root.resolve("sim-orbit")
                    if (existing.isDirectory) existing
                    else saveRecording(root,existing.name,orbitRecording(2))
                }
                scans = (listOf(folder)+scans).distinct()
                selected = folder.name
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity,"Could not prepare demo scan",Toast.LENGTH_LONG).show()
            } finally { preparingDemo = false }
        }
    }

    private var report by mutableStateOf("Camera access is optional. Replay works without it.")
    private val camera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val requested = mode
        mode = null
        if (!allowed) {
            report = "Camera permission denied. Replay remains available."
            Toast.makeText(this,report,Toast.LENGTH_LONG).show()
        } else if (requested != null) {
            startActivity(Intent(this,CaptureActivity::class.java).putExtra("mode",requested).putExtra("simulate",simulate))
        } else {
            report = "Checking camera support…"
            lifecycleScope.launch {
                report = withContext(Dispatchers.IO) { cameraReport(this@MainActivity) }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch(Dispatchers.IO) { cleanRemovedScans(filesDir) }
        // Legacy exports used a shared scratch PLY. New exports stream directly.
        cacheDir.resolve("export.ply").delete()
        exportCursor = savedInstanceState?.getInt("exportCursor") ?: 0
        simulate = savedInstanceState?.getBoolean("simulate") ?: emulatorCamera
        splatUri = savedInstanceState?.getString("splat")?.let(Uri::parse)
        selected = savedInstanceState?.getString("scan")
        mode = savedInstanceState?.getString("mode")
        val updater = updates
        setContent {
            var settings by rememberSaveable { mutableStateOf(false) }
            var inReplay by rememberSaveable { mutableStateOf(false) }
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                val id = selected
                val uri = splatUri
                if (uri != null) {
                    SplatViewer(uri,id?.let { filesDir.resolve("scans/$it") }) { splatUri = null }
                } else if (id != null) {
                    SavedScan(filesDir.resolve("scans/$id"), { selected = null },
                        { dataset.launch("scan-$id.zip") }, { launchPly(it,id) },trainer,{ splatUri = Uri.fromFile(it) },::export,
                        { roomMesh.launch("room-$id.zip") },{ denseRoom.launch("room-$id-dense.ply") },exports > 0)
                } else if (inReplay) {
                    BackHandler { inReplay = false }
                    Studio(synthetic, "F0", onCursor = { cursor ->
                        prefs.edit { putInt("cursor", cursor) }
                    }) {
                        launchPly(synthetic,"F0")
                    }
                } else {
                    MaterialTheme(colorScheme = labColors) {
                        Surface(Modifier.fillMaxSize()) {
                            if (!settings) {
                                Library(scans,preparingDemo,updater.release != null,{ settings = true },
                                    { name ->
                                        mode = name
                                        camera.launch(Manifest.permission.CAMERA)
                                    },{ inReplay = true },::demoScan,
                                    { openSplat.launch(arrayOf("*/*")) },{ selected = it },
                                    !trainer.running && exports == 0,::removeScan)
                            } else {
                                BackHandler { settings = false }
                                SettingsScreen(updater,{ settings = false },{ updater.install(this@MainActivity) }) {
                                    if (emulatorCamera) {
                                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                            Text("Simulate depth",Modifier.weight(1f))
                                            Switch(checked = simulate, onCheckedChange = { simulate = it })
                                        }
                                    }
                                    Text(remember { deviceReport(this@MainActivity) })
                                    OutlinedButton(onClick = { camera.launch(Manifest.permission.CAMERA) }) {
                                        Text("Check camera and depth")
                                    }
                                    Text(report)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("simulate",simulate)
        outState.putString("splat",splatUri?.toString())
        outState.putString("scan",selected)
        outState.putInt("exportCursor",exportCursor)
        outState.putString("mode",mode)
        super.onSaveInstanceState(outState)
    }

    private fun launchPly(replay: Replay, id: String): String {
        exportCursor = replay.cursor
        save.launch("$id-${replay.cursor}.ply")
        return "Drag the cloud to orbit"
    }
}

private fun cameraPixels(file: File,w: Int,h: Int): IntArray {
    val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path))
    try {
        require(bitmap.width == w && bitmap.height == h)
        return IntArray(w*h).also { bitmap.getPixels(it,0,w,0,0,w,h) }
    } finally { bitmap.recycle() }
}

fun readScan(folder: File): ScanDirectory = object : ScanDirectory(folder,::cameraPixels) {
    // Limit temporary bitmap memory while retaining the complete JPEG on disk.
    override fun decodeOriginal(sample: Sample,file: File,w: Int,h: Int,limit: Int): Sample {
        val options = BitmapFactory.Options()
        var factor = 1
        while (maxOf(w,h)/factor >= limit*2) factor *= 2
        options.inSampleSize = factor
        val image = BitmapFactory.decodeFile(file.path,options) ?: return sample
        try {
            val pixels = IntArray(image.width*image.height)
            image.getPixels(pixels,0,image.width,0,0,image.width,image.height)
            return registeredDetail(sample,image.width,image.height,pixels,limit)
        } finally { image.recycle() }
    }
}

@Composable
private fun SavedScan(folder: File, back: () -> Unit, zip: () -> Unit, ply: (Replay) -> String,
                      trainer: Reconstruction, open: (File) -> Unit, export: (Uri,File) -> Unit,
                      mesh: () -> Unit, densePly: () -> Unit, exporting: Boolean) {
    var viewer by rememberSaveable { mutableStateOf(false) }
    var index by rememberSaveable { mutableIntStateOf(0) }
    val result by produceState<Result<Replay>?>(null,folder) {
        value = withContext(Dispatchers.IO) {
            runCatching { Replay(readScan(folder)).apply { seek(source.frames.size) } }
        }
    }
    BackHandler { if (viewer) viewer = false else back() }
    val replay = result?.getOrNull()
    val simulated = (replay?.source as? ScanDirectory)?.simulatedDepth == true
    if (viewer && replay != null) {
        Studio(replay,if (simulated) "Simulated" else "Scan",export = { ply(replay) })
        return
    }
    MaterialTheme(colorScheme = labColors) {
        Surface(Modifier.fillMaxSize()) {
            ScanLayout(trainer) {
                TextButton(onClick = back, enabled = !trainer.running) { Text("Library") }
                if (replay == null) {
                    Text(if (result == null) "Loading scan…" else "Could not read this scan")
                } else {
                    Text(scanTitle(folder.name), style = MaterialTheme.typography.titleLarge)
                    val mode = (replay.source as? ScanDirectory)?.manifest?.mode
                    val label = when (mode) {
                        null, "Replay", "Synthetic" -> ""
                        "Object" -> "Object"
                        else -> mode
                    }
                    val details = listOfNotNull(label.takeIf { it.isNotEmpty() },if (simulated) "Simulated depth" else null)
                    if (details.isNotEmpty()) Text(details.joinToString(" · "),color = labColors.primary)
                    val frames = replay.source.frames
                    Text(if (frames.size == 1) "1 photo" else "${frames.size} photos")
                    if (replay.source.isRoom) {
                        val plan by produceState<RoomMap?>(null,folder) {
                            value = withContext(Dispatchers.IO) {
                                val survey = RoomSurvey()
                                for (i in frames.indices) {
                                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                    survey.add(replay.source.read(i))
                                }
                                survey.at(frames.last().scanFromCameraGL)
                            }
                        }
                        plan?.let { RoomPlan(it,Modifier.fillMaxWidth().widthIn(max=340.dp)) }
                        Text("Observed surfaces · Blank areas may be unscanned",style=MaterialTheme.typography.bodySmall)
                    }
                    val image = remember(index) {
                        BitmapFactory.decodeFile(folder.resolve(frames[index].rgb).path).asImageBitmap()
                    }
                    val single = !simulated && frames.all { it.objectCount <= 1 } &&
                        (frames.all { it.objectCrop } || mode in listOf("Object","Partial object","Full object"))
                    var pick by remember(folder) { mutableStateOf<PhotoPick?>(null) }
                    if (frames.any { it.fullColor }) {
                        val size = frames.first().photoSize
                        val label = if (size.size == 2) "Photos ${size[0]} × ${size[1]} · " else ""
                        val exports = if (mode == "Room") "Mesh and dataset ZIPs include" else "Dataset ZIP includes"
                        Text("$label$exports full photos and background.",style=MaterialTheme.typography.bodySmall)
                    }
                    val live = trainer.preview
                    if (live != null) {
                        PreviewOrbit(androidx.compose.ui.platform.LocalContext.current as ComponentActivity,
                            live,Modifier.fillMaxWidth().height(220.dp))
                        Text("Preview · Drag to turn the model",style=MaterialTheme.typography.bodySmall)
                    } else if (single) {
                        val frame = frames[index]
                        Box(Modifier.fillMaxWidth().aspectRatio(image.width.toFloat()/image.height)
                            .pointerInput(frame.frameId,trainer.running) {
                                detectTapGestures { point ->
                                    if (!trainer.running) pick = PhotoPick(frame.frameId,
                                        point.x.toDouble()/size.width,point.y.toDouble()/size.height)
                                }
                            }) {
                            Image(image,"Tap to select subject",Modifier.fillMaxSize())
                            pick?.takeIf { it.frameId == frame.frameId }?.let { target ->
                                Canvas(Modifier.matchParentSize()) {
                                    val p = Offset(size.width*target.u.toFloat(),size.height*target.v.toFloat())
                                    drawCircle(androidx.compose.ui.graphics.Color.Black,10.dp.toPx(),p,style=Stroke(5.dp.toPx()))
                                    drawCircle(labColors.primary,10.dp.toPx(),p,style=Stroke(2.dp.toPx()))
                                }
                            }
                        }
                        if (pick == null) Text("Optional · Tap the object you want to keep.",
                            style=MaterialTheme.typography.bodySmall)
                        else TextButton({ pick = null },enabled = !trainer.running) {
                            Text("Target on frame ${pick?.frameId} · Reset to auto")
                        }
                    } else Image(image,"Camera frame",Modifier.fillMaxWidth().height(220.dp))
                    if (live == null && frames.size > 1) Slider(index.toFloat(),{ index = it.toInt() },
                        valueRange = 0f..frames.lastIndex.toFloat(),steps = frames.size-2)
                    if (frames.size >= 4) ReconstructionControls(folder,trainer,replay.points.isNotEmpty(),open,export,
                        single,pick,replay.source.isRoom)
                    else Text("This scan has fewer than four photos. Start a new scan to make a 3D model.")
                    var tools by remember(folder) { mutableStateOf(false) }
                    TextButton({ tools = !tools }) { Text(if (tools) "Hide scan tools" else "Scan tools and exports") }
                    if (tools) {
                        if (replay.points.isNotEmpty()) {
                            Button(onClick = { viewer = true },modifier = Modifier.fillMaxWidth(),enabled = !trainer.running) { Text("View point cloud") }
                        }
                        if (replay.source.isRoom) {
                            val dense = frames.any { f -> f.depth?.let { it.source != "arcore-features" } == true }
                            if (dense) {
                                if (exporting) {
                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                    Text("Saving export…",style=MaterialTheme.typography.bodySmall)
                                }
                                if (frames.any { it.supportsDensePly() }) {
                                    OutlinedButton(onClick = densePly,modifier = Modifier.fillMaxWidth(),enabled = !trainer.running && !exporting) {
                                        Text("Export dense splat PLY")
                                    }
                                    Text("For desktop Gaussian viewers. Up to 276 MB. May exceed this app’s viewer limit.",style=MaterialTheme.typography.bodySmall)
                                }
                                OutlinedButton(onClick = mesh,modifier = Modifier.fillMaxWidth(),enabled = !trainer.running && !exporting) {
                                    Text("Export textured mesh ZIP")
                                }
                                Text("Includes camera images. Unzip and open room.obj with its materials. Depth gaps may leave holes.",style=MaterialTheme.typography.bodySmall)
                            } else Text("Mesh export needs surface depth. Try photo reconstruction.",style=MaterialTheme.typography.bodySmall)
                        }
                        OutlinedButton(onClick = zip,modifier = Modifier.fillMaxWidth()) { Text("Export dataset ZIP") }
                        Text("Includes full photos, camera positions and available depth.",style = MaterialTheme.typography.bodySmall,color = labColors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun ScanLayout(trainer: Reconstruction, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        if (trainer.running) BuildStatus(trainer)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),content=content)
    }
}
