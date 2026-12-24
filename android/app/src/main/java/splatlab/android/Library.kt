package splatlab.android

import android.graphics.BitmapFactory
import splatlab.ScanMode
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import java.io.File
import java.time.*
import java.time.format.DateTimeFormatter
import kotlin.math.*

private val mint = Color(0xff62e4cb)
private val ink = Color(0xff0d151c)
private val panel = Color(0xff15232e)
private val muted = Color(0xffa5b8c5)
internal val labColors = darkColorScheme(
    primary = mint, onPrimary = ink, secondary = mint, primaryContainer = Color(0xff164842),
    onPrimaryContainer = mint, secondaryContainer = Color(0xff28404b), onSecondaryContainer = Color.White,
    background = ink, surface = ink, surfaceVariant = Color(0xff1a2a35), onSurfaceVariant = muted,
    onSurface = Color(0xffedf5fa), outline = Color(0xff526975), outlineVariant = Color(0xff293a45)
)

@Composable
private fun Orbit() {
    Canvas(Modifier.size(106.dp)) {
        scale(size.width/106, pivot = Offset.Zero) {
            rotate(-18f,Offset(53f,53f)) {
                drawCircle(Brush.radialGradient(listOf(mint.copy(.18f),Color.Transparent),Offset(53f,53f),53f),53f,Offset(53f,53f))
                for (i in 0..960) {
                    val y = i/480f - 1
                    val radius = sqrt(1-y*y)
                    val x = radius*cos(i*2.399963f)
                    val z = radius*sin(i*2.399963f)
                    if (z > 0) drawCircle(mint.copy(.38f+.62f*z),.65f+.6f*z,Offset(53+34*x,53+34*y))
                }
                drawArc(Color(0xfffcb85b),-22f,224f,false,Offset(2f,37f),androidx.compose.ui.geometry.Size(102f,32f),style=Stroke(1.3f))
                drawCircle(Color(0xfffa705b),3.7f,Offset(91f,63.6f))
            }
        }
    }
}

internal fun scanTitle(id: String): String {
    if (id == "sim-orbit") return "Orbit demo"
    val time = id.removePrefix("sim-").toLongOrNull() ?: return "Scan $id"
    return Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MMM d, yyyy · HH:mm"))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Library(scans: List<File>, preparing: Boolean, update: Boolean, settings: () -> Unit,
                     capture: (String) -> Unit, replay: () -> Unit, demo: () -> Unit,
                     openFile: () -> Unit, select: (String) -> Unit, canDelete: Boolean, remove: (File) -> Unit) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    if (choosing) {
        ModalBottomSheet(onDismissRequest = { choosing = false },containerColor = ink,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            ModePicker { mode -> choosing = false; capture(mode.title) }
        }
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.ic_splatlab),null,Modifier.size(38.dp))
            Text("SplatLab",Modifier.weight(1f).padding(start=6.dp),fontSize=25.sp,fontWeight=FontWeight.Bold)
            GuideButton()
            BadgedBox(badge = { if (update) Badge(containerColor=mint) }) {
                IconButton(settings) {
                    Icon(painterResource(R.drawable.tune),"Settings")
                }
            }
        }
        Surface(shape=RoundedCornerShape(24.dp),color=panel,contentColor=labColors.onSurface) {
            Column(Modifier.background(Brush.horizontalGradient(listOf(panel,Color(0xff163437)))).padding(18.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("New scan",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
                        Text("Capture an object, surface or room.",Modifier.padding(top=6.dp),color=muted,style=MaterialTheme.typography.bodyMedium)
                    }
                    Orbit()
                }
                Button({ choosing = true }, Modifier.padding(top=12.dp).fillMaxWidth().heightIn(min=48.dp)) {
                    Text("Choose scan mode")
                }
            }
        }
        Text("Tools",style=MaterialTheme.typography.titleMedium,modifier=Modifier.padding(top=6.dp))
        Surface(shape=RoundedCornerShape(18.dp),color=panel,contentColor=labColors.onSurface) {
            Column {
                Tool("Open splat PLY",R.drawable.open_file,openFile)
                HorizontalDivider(Modifier.padding(start=54.dp))
                Tool("Open replay",R.drawable.play,replay)
                HorizontalDivider(Modifier.padding(start=54.dp))
                Tool(if (preparing) "Preparing scan…" else "Open reconstruction demo",R.drawable.cube,demo,!preparing)
            }
        }
        Text("Saved scans",style=MaterialTheme.typography.titleMedium,modifier=Modifier.padding(top=8.dp))
        if (scans.isEmpty()) Text("Your first scan will appear here.",color=muted,style=MaterialTheme.typography.bodyMedium)
        for (scan in scans) key(scan.name) {
            val preview by produceState<Pair<ImageBitmap?,Int>?>(null,scan) {
                value = withContext(Dispatchers.IO) {
                    runCatching {
                        val frames = readScan(scan).frames
                        val path = scan.resolve(frames.first().rgb).path
                        val options = BitmapFactory.Options().apply {
                            inSampleSize = (frames.first().imageSize.maxOrNull()!! / 192).coerceAtLeast(1)
                        }
                        BitmapFactory.decodeFile(path,options)?.asImageBitmap() to frames.size
                    }.getOrNull()
                }
            }
            Surface({ select(scan.name) },shape=RoundedCornerShape(16.dp),color=panel,contentColor=labColors.onSurface) {
                Row(Modifier.padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.size(54.dp).clip(RoundedCornerShape(10.dp)).background(ink)) {
                        preview?.first?.let { Image(it,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop) }
                    }
                    Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
                        Text(scanTitle(scan.name),fontWeight=FontWeight.Medium,style=MaterialTheme.typography.bodyMedium)
                        val type = if (scan.name.startsWith("sim-")) "Simulated" else "Camera"
                        Text(type + (preview?.let { " · ${it.second} photos" } ?: ""),color=muted,style=MaterialTheme.typography.bodySmall)
                    }
                    var confirm by remember { mutableStateOf(false) }
                    val title = scanTitle(scan.name)
                    IconButton(onClick = { confirm = true },enabled = canDelete && !preparing) {
                        Icon(painterResource(R.drawable.trash),"Delete $title",tint=muted)
                    }
                    if (confirm) AlertDialog(
                        onDismissRequest = { confirm = false },
                        title = { Text("Delete scan?") },
                        text = {
                            Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
                                preview?.first?.let {
                                    Image(it,null,Modifier.fillMaxWidth().height(126.dp).background(ink),contentScale=ContentScale.Fit)
                                }
                                Text(title,style=MaterialTheme.typography.titleMedium)
                                Text("This permanently removes all original photos, depth data, point clouds and models for this scan from this device. Exported files are kept.")
                            }
                        },
                        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } },
                        confirmButton = {
                            TextButton({ confirm = false; remove(scan) },enabled=canDelete && !preparing) {
                                Text("Delete",color=MaterialTheme.colorScheme.error)
                            }
                        })
                }
            }
        }
    }
}

@Composable
private fun Tool(label: String, icon: Int, click: () -> Unit, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth().clickable(enabled=enabled,onClick=click).padding(horizontal=16.dp).heightIn(min=54.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Icon(painterResource(icon),null,tint=mint,modifier=Modifier.size(21.dp))
        Text(label,Modifier.weight(1f).padding(horizontal=16.dp),fontSize=15.sp)
        Text("›",color=muted,fontSize=22.sp)
    }
}

@Composable
internal fun SettingsScreen(updates: Updates, back: () -> Unit, install: () -> Unit, devices: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
        TextButton(back) { Text("‹  Library") }
        Text("Settings",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
        Surface(shape=RoundedCornerShape(20.dp),color=panel,contentColor=labColors.onSurface) {
            Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text("App updates",style=MaterialTheme.typography.titleLarge)
                Text("SplatLab ${BuildConfig.VERSION_NAME} · Build ${BuildConfig.VERSION_CODE}" +
                    if (BuildConfig.DEBUG) " · Dev" else "",color=muted)
                Text(updates.status,style=MaterialTheme.typography.bodyMedium)
                if (updates.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (updates.release != null && !BuildConfig.DEBUG) {
                    Button(if (updates.ready) install else updates::download,Modifier.fillMaxWidth(),enabled=!updates.busy) {
                        Text(if (updates.ready) "Install update" else "Download update")
                    }
                }
                OutlinedButton(updates::checkLatest,Modifier.fillMaxWidth(),enabled=!updates.busy) { Text("Check for updates") }
                HorizontalDivider()
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("Check daily on launch",Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
                    Switch(updates.daily,updates::toggleDaily)
                }
            }
        }
        Text("Device checks",style=MaterialTheme.typography.titleMedium)
        CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.bodyMedium) { devices() }
    }
}

@Composable
private fun ModePicker(select: (ScanMode) -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(start=20.dp,end=20.dp,bottom=22.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text("Scan mode",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
        for (mode in ScanMode.entries) {
            Surface({ select(mode) },shape=RoundedCornerShape(18.dp),color=panel,contentColor=labColors.onSurface) {
                Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                    Canvas(Modifier.size(46.dp)) {
                        scale(size.width/46f,pivot=Offset.Zero) {
                            val gold = Color(0xfffcb85b)
                            when (mode) {
                                ScanMode.SURFACE -> {
                                    for (i in 0..4) for (j in 0..2) drawCircle(mint,1.8f,Offset(7f+8*i,9f+7*j))
                                    drawLine(gold,Offset(6f,34f),Offset(40f,34f),2f)
                                    drawCircle(gold,3.5f,Offset(40f,34f))
                                }
                                ScanMode.PARTIAL, ScanMode.FULL -> {
                                    drawCircle(mint,8f,Offset(23f,23f))
                                    val sweep = if (mode == ScanMode.FULL) 360f else 150f
                                    drawArc(gold,15f,sweep,false,Offset(4f,4f),androidx.compose.ui.geometry.Size(38f,38f),style=Stroke(2f))
                                    drawCircle(gold,3.5f,Offset(41.35f,27.92f))
                                }
                                ScanMode.ROOM -> {
                                    val walls = Path().apply {
                                        moveTo(18f,39f); lineTo(5f,39f); lineTo(5f,7f); lineTo(40f,7f)
                                        lineTo(40f,39f); lineTo(28f,39f); lineTo(28f,28f)
                                        moveTo(28f,7f); lineTo(28f,17f); lineTo(40f,17f)
                                    }
                                    drawPath(walls,mint,style=Stroke(2.5f))
                                    drawCircle(gold,3.8f,Offset(17f,23f))
                                }
                                ScanMode.FREE -> {
                                    val line = Path().apply { moveTo(5f,32f); cubicTo(13f,-15f,31f,61f,41f,12f) }
                                    drawPath(line,mint,style=Stroke(2.5f))
                                    drawCircle(gold,3.5f,Offset(41f,12f))
                                }
                            }
                        }
                    }
                    Column(Modifier.weight(1f).padding(horizontal=16.dp)) {
                        Text(mode.title,style=MaterialTheme.typography.titleMedium)
                        Text(mode.description,style=MaterialTheme.typography.bodyMedium,color=muted)
                    }
                    Text("›",color=muted,fontSize=22.sp)
                }
            }
        }
    }
}
