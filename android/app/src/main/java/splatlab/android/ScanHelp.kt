package splatlab.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.dp

@Composable
internal fun GuideButton(beforeOpen: () -> Unit = {}) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { beforeOpen(); open = true },contentPadding=PaddingValues(horizontal=6.dp)) {
        Text("Guide")
    }
    if (open) AlertDialog(onDismissRequest = { open = false },
        title = { Text("Scanning guide") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Section("1   Light and focus","Use bright, even light. Keep the subject still. Include nearby textured edges so tracking can start. Try Auto focus. Use the torch if needed, but watch for glare on glossy surfaces.")
                Section("2   Pick your subject","Choose Partial object for one side or Full object for a complete orbit. Before recording, tap the middle of the object. For a cup, tap the printed front, away from the rim. Move sideways slowly if depth is missing. If the distance warning appears, step back toward 50 cm and keep the object centered.")
                Section("3   Fit the box","Use − and + to fit the last box around the whole subject, including the handle. Bright areas show the depth samples inside. Try Shallow for one side if objects behind it are also bright. Tap to add up to four boxes. Undo removes the last one. A detected tabletop can trim the bottom. Anything inside may remain. Outside pixels are saved black.")
                Section("4   Record","Boxes lock with the first frame. Skip selection to capture the scene. Surface and Free always capture the scene. Walk in a slow arc, keeping overlapping views. For a flat surface, slide sideways. Aim for at least four sharp frames.")
                Section("5   Read coverage","Green means seen from different angles. Amber needs another angle. Red means weak depth. The percentage counts sampled areas only. Saved cloud colors come from the camera. RGB shows the camera. Depth shows distance. Confidence needs raw depth.")
                Section("6   Check and save","Turn on 3D preview. Drag to rotate and pinch to zoom. Pause to check for gaps. Tap Record to resume after reading this guide. Save scan, open it in the library, then tap Reconstruct. Choose View reconstruction or Export splat PLY.")
                Section("Object cleanup","When reconstructing one object, try cleanup to separate strong color from a plain background. It can skip blurry or clipped views. If details disappear, switch cleanup off and reconstruct again. Original frames are preserved.")
                Section("No depth?","Boxes require reliable depth. Dismiss the warning to record the full scene. Even at zero points, overlapping photos may work if you move sideways instead of turning in place.")
            }
        },
        confirmButton = { TextButton({ open = false }) { Text("Close") } })
}

@Composable
private fun Section(title: String, body: String) {
    Column {
        Text(title,style=MaterialTheme.typography.titleSmall,color=MaterialTheme.colorScheme.primary)
        Text(body,style=MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun BoxScope.SelectionOverlay(view: BoxView, picker: ObjectPicker, editable: Boolean) {
    Canvas(Modifier.matchParentSize()) {
        clipRect {
            view.outlines.forEachIndexed { index, p ->
                val color = if (index == view.count-1) Color(0xff43ffd2) else Color.White
                fun vertex(i: Int) = Offset(p[i*2],p[i*2+1])
                for (i in 0..7) for (bit in listOf(1,2,4)) if (i and bit == 0) {
                    drawLine(Color.Black.copy(alpha=.65f),vertex(i),vertex(i+bit),3.dp.toPx())
                    drawLine(color,vertex(i),vertex(i+bit),1.6.dp.toPx())
                }
            }
        }
    }
    if (!editable) return
    Surface(Modifier.align(Alignment.BottomCenter).padding(6.dp),
        shape=MaterialTheme.shapes.medium,color=labColors.surface.copy(alpha=.93f)) {
        Column(horizontalAlignment=Alignment.CenterHorizontally) {
            if (view.count > 0 && view.warning == null) {
                FilterChip(view.shallow,{ picker.toggleDepth() },
                    { Text(if (view.shallow) "Shallow · half depth" else "Shallow") })
            }
            when {
                view.warning != null -> Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(view.warning,Modifier.weight(1f).padding(8.dp),style=MaterialTheme.typography.bodySmall)
                    TextButton({ picker.dismiss() }) { Text(if (view.count == 0) "Use scene" else "Keep boxes") }
                }
                view.count == 0 -> Text("Tap an object or record the whole scene",Modifier.padding(10.dp),
                    style=MaterialTheme.typography.bodySmall)
                else -> Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("Box ${view.count}" + if (view.trimmed) " · Trimmed" else "",Modifier.padding(start=10.dp),
                        style=MaterialTheme.typography.labelMedium)
                    val step = if (view.widthCm > 40) 10 else 2
                    IconButton({ picker.resize(-step) },enabled=view.widthCm > 6) { Text("−",style=MaterialTheme.typography.titleLarge) }
                    Text("${view.widthCm} cm",style=MaterialTheme.typography.labelLarge)
                    IconButton({ picker.resize(step) },enabled=view.widthCm < 200) { Text("+",style=MaterialTheme.typography.titleLarge) }
                    TextButton({ picker.undo() }) { Text("Undo") }
                }
            }
        }
    }
}
