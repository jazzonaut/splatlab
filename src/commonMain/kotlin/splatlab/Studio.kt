package splatlab

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.*

private val mint = Color(0xff62e4cb)
private val ink = Color(0xff0d151c)
private val panel = Color(0xff15222d)
private val subtle = Color(0xffa5b8c5)

@Composable
fun Studio(replay: Replay, title: String, onCursor: (Int) -> Unit = {}, export: () -> String) {
    var cursor by remember { mutableIntStateOf(replay.cursor) }
    var playing by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("Drag the cloud to orbit") }
    val total = replay.source.frames.size
    val cloud = remember(cursor) { replay.points.toList() }
    fun move(target: Int) {
        try {
            replay.seek(target)
            note = "Drag the cloud to orbit"
        } catch (e: Exception) {
            playing = false
            note = e.message ?: "Cannot read frame"
        }
        cursor = replay.cursor
        onCursor(cursor)
    }
    LaunchedEffect(playing) {
        while (playing && !replay.finished) {
            delay(replay.delayMs)
            move(cursor+1)
        }
        playing = false
    }

    MaterialTheme(colorScheme = darkColorScheme(primary = mint, onPrimary = ink)) {
        Surface(color = ink, contentColor = Color(0xffedf6fa), modifier = Modifier.fillMaxSize()) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val narrow = maxWidth < 620.dp
                val showTitle = maxWidth > 350.dp
                val short = maxHeight < 460.dp
                val gap = if (short) 2.dp else if (narrow) 8.dp else 16.dp
                Column(Modifier.padding(if (short || narrow) 8.dp else 24.dp),
                    verticalArrangement = Arrangement.spacedBy(gap)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("SplatLab", fontSize = 25.sp, fontWeight = FontWeight.Bold)
                        if (showTitle) Text("   /   $title", color = subtle)
                        Spacer(Modifier.weight(1f))
                        Button(enabled = cloud.isNotEmpty(), onClick = {
                            playing = false
                            note = runCatching(export).getOrElse { it.message ?: "Export failed" }
                        }) { Text("Export PLY") }
                    }
                    Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(panel)) {
                        Cloud(cloud)
                        Column(Modifier.padding(if (short || narrow) 8.dp else 18.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text("${cloud.size} points", color = mint, fontSize = 20.sp)
                            val frame = replay.current
                            Text(frame?.let { "${it.cameraId}  /  ${it.tracking}" } ?: "Ready", color = subtle)
                            if (!short) Text("${replay.stats.accepted} samples   ·   Confidence ${replay.stats.meanConfidence}/255", color = subtle)
                        }
                        if (!short || note != "Drag the cloud to orbit") Text(note, Modifier.align(Alignment.BottomStart).padding(10.dp), color = subtle)
                    }
                    val frameLabel = "Frame ${replay.current?.frameId ?: 0}   ·   $cursor / $total"
                    if (narrow) Text(frameLabel)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        val padding = PaddingValues(horizontal = if (narrow) 6.dp else 16.dp)
                        OutlinedButton(contentPadding = padding, onClick = { playing = false; move(0) }) { Text("Rewind") }
                        Button(contentPadding = padding, onClick = {
                            if (replay.finished) move(0)
                            playing = !playing
                        }) { Text(if (playing) "Pause" else "Play") }
                        OutlinedButton(contentPadding = padding, enabled = cursor < total, onClick = {
                            playing = false
                            move(cursor+1)
                        }) { Text("Step") }
                        OutlinedButton(contentPadding = padding, enabled = cursor < total, onClick = {
                            playing = false
                            move(total)
                        }) { Text(if (narrow) "Finish" else "Full speed") }
                        if (!narrow) {
                            Spacer(Modifier.weight(1f))
                            Text(frameLabel)
                        }
                    }
                    Slider(value = cursor.toFloat(), onValueChange = {
                        playing = false
                        move(it.roundToInt())
                    }, valueRange = 0f..total.toFloat(), steps = total-1)
                }
            }
        }
    }
}

@Composable
private fun Cloud(cloud: List<Point>) {
    var yaw by remember { mutableFloatStateOf(-.65f) }
    var pitch by remember { mutableFloatStateOf(.36f) }
    // Camera-relative scans can lie several metres away from the origin.
    val (pivot, span) = remember(cloud) {
        if (cloud.isEmpty()) Vec(.0,.0,.0) to 1.5f else {
            val x = cloud.map { it.position.x }.sorted()
            val y = cloud.map { it.position.y }.sorted()
            val z = cloud.map { it.position.z }.sorted()
            val lo = cloud.size / 100
            val hi = cloud.lastIndex - lo
            fun middle(values: List<Double>) = (values[lo]+values[hi])/2
            val extent = maxOf(x[hi]-x[lo],y[hi]-y[lo],z[hi]-z[lo]).toFloat()
            Vec(middle(x),middle(y),middle(z)) to max(.2f,extent)
        }
    }
    Canvas(Modifier.fillMaxSize().pointerInput(Unit) {
        detectDragGestures { _, delta ->
            yaw += delta.x*.008f
            pitch = (pitch + delta.y*.008f).coerceIn(-1.5f,1.5f)
        }
    }) {
        val scale = size.minDimension * .62f / span
        val c = cos(yaw)
        val s = sin(yaw)
        val cp = cos(pitch)
        val sp = sin(pitch)
        fun screen(x: Float, y: Float, z: Float) = center + Offset(
            c*x+s*z, sp*(c*z-s*x)-cp*y
        ) * scale
        for (i in -10..10) {
            val a = i*.1f*span
            val line = Color(0xff273b48)
            drawLine(line,screen(a,-.5f*span,-span),screen(a,-.5f*span,span))
            drawLine(line,screen(-span,-.5f*span,a),screen(span,-.5f*span,a))
        }
        for ((position,rgb) in cloud.sortedBy { (p,_) -> cp*(c*p.z-s*p.x)+sp*p.y }) {
            val p = position - pivot
            drawCircle(Color(rgb), max(1.2f,size.minDimension*.0025f), screen(p.x.toFloat(),p.y.toFloat(),p.z.toFloat()))
        }
    }
}
