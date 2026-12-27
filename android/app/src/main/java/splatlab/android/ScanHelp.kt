package splatlab.android

import splatlab.zoomCoordinate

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
internal fun GuideButton(mode: splatlab.ScanMode? = null, beforeOpen: () -> Unit = {}) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { beforeOpen(); open = true },contentPadding=PaddingValues(horizontal=6.dp)) {
        Text("Guide")
    }
    if (open) AlertDialog(onDismissRequest = { open = false },
        title = { Text("Scanning guide") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Section("Before you start","Use soft, even light. Avoid glare and moving shadows. Keep the subject still and leave room to move safely. Keep most of each view in the next photo.")
                Section("If no photos appear","Open Options → Scan details for the last photo check and the reasons photos were skipped. The camera retries automatically. If it keeps missing photos or reporting a timing error, save any photos you have and reopen the scanner.")
                Section("In dim light","Take small steps and pause briefly after each one. Keep edges or patterns in view.")
                Section("How to move",when (mode) {
                    null -> "Choose Full object to walk all the way around, Partial object for one side, Surface for flat areas, or Room to map the walls. Free lets you choose your own path."
                    splatlab.ScanMode.FULL -> "Walk around the object with the camera pointed at its center. The white dot shows your angle. Fill the gaps in the ring, then lift the phone to see the top."
                    splatlab.ScanMode.PARTIAL -> "Walk in a short arc. Keep both edges of the side you want in view. You can stop without circling the object."
                    splatlab.ScanMode.ROOM -> "Walk along the walls. If the last photo appears, line up its features or revisit a recent view. Once matched, move 5–10 cm sideways to save the next photo. Visit blank areas, look up and down, then return to the white start dot."
                    splatlab.ScanMode.SURFACE -> "Slide sideways while facing the surface. Move down a little and sweep back. Keep some of the previous row in view."
                    splatlab.ScanMode.FREE -> "Take slow steps sideways. Keep part of the last view in each new photo. Turning in place can leave gaps."
                })
                if (mode == splatlab.ScanMode.FULL || mode == splatlab.ScanMode.PARTIAL)
                    Section("Yellow stripes","Show striped areas from another angle. Stripes fade with repeated views. They need depth and only show visible areas. Check the far side and top too. Use Options to hide stripes.")
                if (mode == splatlab.ScanMode.FULL || mode == splatlab.ScanMode.PARTIAL)
                    Section("Optional selection","Tap the object before starting. Adjust the box with + and −. Use Less depth to leave out objects behind it. Skip this step to let the app find the object.")
                Section("Movement arrows","Move the phone as shown while keeping your subject in view. Aim means tilt or turn the phone. Amber arrows help you return to the last photo. Check your footing before stepping.")
                Section("Camera zoom","Pinch the camera view or tap the zoom number to change magnification. Zoom helps you check details. The full photo is still saved and used for 3D.")
                Section("Watch the photo count","Move slowly. Keep most of the last photo in view. If the app asks you to go back, retrace your last step until the photo count increases. Four photos is the minimum to try a model.")
                Section("Check for gaps","Pause to inspect the 3D preview. Drag to turn it. If Gaps appears, gray areas need more photos. The preview can miss details.")
                Section("Save and build","Tap Save scan, then open the scan in your library and choose Build 3D model. Keep the app open while it works.")
                Section("What gets saved","Every scan saves full photos, including the background. Exported scans and room meshes can include these photos.")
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
internal fun BoxScope.SelectionOverlay(view: BoxView, picker: ObjectPicker, editable: Boolean, zoom: Float = 1f) {
    var wire by remember { mutableStateOf(false) }
    Canvas(Modifier.matchParentSize()) {
        clipRect {
            view.outlines.forEachIndexed { index, p ->
                val color = if (index == view.count-1) Color(0xff43ffd2) else Color.White
                fun vertex(i: Int) = Offset(zoomCoordinate(p[i*2],center.x,zoom),
                    zoomCoordinate(p[i*2+1],center.y,zoom))
                val target = vertex(8)
                drawCircle(Color.Black.copy(alpha=.6f),8.dp.toPx(),target)
                drawCircle(color,6.dp.toPx(),target)
                drawCircle(Color.Black,3.dp.toPx(),target)
                if (wire) for (i in 0..7) for (bit in listOf(1,2,4)) if (i and bit == 0) {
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
                Text(if (view.adding) "Tap another object to add it"
                    else "Adjust the box to fit your object",Modifier.padding(top=6.dp),
                    style=MaterialTheme.typography.labelSmall)
                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    FilterChip(view.adding,{ picker.toggleAdd() },{ Text(if (view.adding) "Cancel" else "Add") },
                        enabled=view.count < 4)
                    FilterChip(view.shallow,{ picker.toggleDepth() },{ Text("Less depth") })
                    FilterChip(wire,{ wire = !wire },{ Text("Box") })
                }
            }
            when {
                view.warning != null -> Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(view.warning,Modifier.weight(1f).padding(8.dp),style=MaterialTheme.typography.bodySmall)
                    TextButton({ picker.dismiss() }) { Text(if (view.count == 0) "Use scene" else "Keep boxes") }
                }
                view.count == 0 -> Text("Optional · Tap the object to select it",Modifier.padding(10.dp),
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
