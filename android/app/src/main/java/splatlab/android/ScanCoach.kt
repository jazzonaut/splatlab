package splatlab.android

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import splatlab.*
import kotlin.math.*

internal data class Guidance(val state: String, val action: String, val caption: String)

internal fun guidance(mode: ScanMode, count: Int, progress: GuideProgress, cue: CameraCue,
                      running: Boolean, saving: Boolean, selected: Boolean, missed: Boolean): Guidance {
    val full = count >= mode.frameLimit
    val state = when {
        saving -> "Saving"
        cue.problemTitle != null -> cue.problemTitle
        full -> "Photo limit reached"
        cue.interrupted -> if (count == 0) "Getting ready" else "Waiting for camera"
        running && cue.aligned -> "View matched"
        running && cue.reference != null -> "Matching last photo"
        running && cue.stalled && count == 0 -> "No photos yet"
        running && cue.stalled -> "No new photos"
        running -> "Scanning"
        cue.warning -> "Check the camera"
        count > 0 -> "Paused"
        else -> "Ready"
    }
    val action = when {
        saving -> "Keeping your photos on this device…"
        cue.problemTitle != null -> cue.action
        full -> "Save your scan to build the model."
        cue.interrupted || cue.warning -> cue.action
        !running && count in 1..3 -> "Resume and move a little to the side."
        !running && count >= 4 -> "Check for gaps, then resume or save."
        !running -> when (mode) {
            ScanMode.ROOM -> "Face a wall with a doorway or furniture."
            ScanMode.SURFACE -> "Face the surface straight on."
            ScanMode.FREE -> "Frame the area you want to scan."
            else -> if (selected) "Fit the whole object inside the box." else "Center the object in the camera."
        }
        missed -> "Move back until the object is centered."
        else -> cue.action
    }
    val caption = when {
        saving -> "Keep SplatLab open."
        cue.problemTitle != null -> "See Options → Scan details."
        full -> "You can make the model from the saved scan."
        cue.interrupted -> if (running) "No new photos until the camera is ready." else mode.title
        running && cue.evidence != null -> cue.evidence
        running && cue.reference != null -> "Checking recent saved views."
        running && cue.stalled && count == 0 -> "See Options → Scan details for capture checks."
        count == 0 -> if (running) "Photos are taken automatically." else "The camera takes photos automatically as you move."
        count < 4 -> if (count == 3) "1 more photo to try a 3D model" else "${4-count} more photos to try a 3D model"
        mode == ScanMode.FULL -> "${progress.directions} of $SECTORS angles around the object"
        mode == ScanMode.ROOM -> "${progress.room?.directions ?: 0} of $ROOM_SECTORS directions around the room"
        count >= mode.frameLimit-3 -> "${mode.frameLimit-count} photo slots left"
        else -> "You have enough photos to try a model."
    }
    return Guidance(state,action,caption)
}

@Composable
internal fun ScanCoach(mode: ScanMode, count: Int, progress: GuideProgress, cue: CameraCue,
                       running: Boolean, saving: Boolean, selected: Boolean, missed: Boolean) {
    val guide = guidance(mode,count,progress,cue,running,saving,selected,missed)
    val color = if (!saving && (cue.interrupted || cue.warning || missed)) Color(0xffffcc83) else labColors.primary
    val pulse = remember { Animatable(1f) }
    LaunchedEffect(count) {
        if (count > 0 && running) {
            pulse.snapTo(1.12f)
            pulse.animateTo(1f,tween(230))
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=8.dp),
        verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            if (running && !cue.interrupted && !saving)
                Box(Modifier.padding(end=7.dp).size(9.dp).background(color,CircleShape))
            Text(guide.state,Modifier.weight(1f),style=MaterialTheme.typography.labelLarge,color=color)
            if (count > 0) {
                Text(if (count == 1) "1 photo" else "$count photos",
                    Modifier.graphicsLayer { scaleX = pulse.value; scaleY = pulse.value },
                    style=MaterialTheme.typography.labelLarge,color=labColors.onSurface)
            }
        }
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
            if (mode == ScanMode.FULL && count > 0 && !saving) AngleRing(progress)
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                Text(guide.action,Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold,minLines=2)
                Text(guide.caption,style=MaterialTheme.typography.bodySmall,color=labColors.onSurfaceVariant)
            }
        }
        if (count in 1..3 && !saving) {
            Row(Modifier.fillMaxWidth().padding(top=3.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                repeat(4) { i ->
                    Box(Modifier.weight(1f).height(4.dp).background(if (i < count) labColors.primary
                        else labColors.outlineVariant,CircleShape))
                }
            }
        }
    }
}

@Composable
internal fun MovementPrompt(move: CameraMovement) {
    val accent = if (move.returning) Color(0xffffcc83) else Color(0xff66ffcf)
    val right = move.arrow == MoveArrow.RIGHT
    val pulse = remember { Animatable(0f) }
    LaunchedEffect(move) {
        pulse.snapTo(0f)
        pulse.animateTo(1f,tween(400))
    }
    Surface(shape=CircleShape,color=Color(0xe6111b24)) {
        Row(Modifier.padding(horizontal=16.dp,vertical=9.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            if (right) Text(move.label,color=Color.White,style=MaterialTheme.typography.titleSmall)
            Canvas(Modifier.size(28.dp)) {
                val u = size.width/28
                val axis = when (move.arrow) {
                    MoveArrow.LEFT -> Offset(-1f,0f)
                    MoveArrow.RIGHT -> Offset(1f,0f)
                    MoveArrow.DOWN -> Offset(0f,1f)
                    MoveArrow.UP -> Offset(0f,-1f)
                    else -> Offset.Zero
                }
                if (axis == Offset.Zero) {
                    val t = if (move.arrow == MoveArrow.NEARER) pulse.value else 1f-pulse.value
                    drawCircle(accent,3*u)
                    drawCircle(accent,(7+5*t)*u,style=Stroke(2*u))
                } else {
                    val cross = Offset(-axis.y,axis.x)
                    val tip = center+axis*((5+6*pulse.value)*u)
                    drawLine(accent,center-axis*(11*u),tip,3*u,StrokeCap.Round)
                    for (sign in listOf(-1,1)) drawLine(accent,tip,
                        tip-axis*(8*u)+cross*(sign*8*u),3*u,StrokeCap.Round)
                }
            }
            if (!right) Text(move.label,color=Color.White,style=MaterialTheme.typography.titleSmall)
        }
    }
}

@Composable
internal fun FramingGuide(modifier: Modifier) {
    Canvas(modifier) {
        val half = size.minDimension*.35f
        val length = half*.19f
        for (x in listOf(-1f,1f)) for (y in listOf(-1f,1f)) {
            val p = center+Offset(x*half,y*half)
            fun bracket(color: Color, width: Float) {
                drawLine(color,p,p-Offset(x*length,0f),width,StrokeCap.Round)
                drawLine(color,p,p-Offset(0f,y*length),width,StrokeCap.Round)
            }
            bracket(Color.Black.copy(alpha=.45f),5.dp.toPx())
            bracket(Color.White,2.dp.toPx())
        }
    }
}

@Composable
private fun AngleRing(progress: GuideProgress) {
    Canvas(Modifier.size(58.dp).padding(6.dp).semantics {
        contentDescription = "Captured ${progress.directions} of $SECTORS angles"
    }) {
        for (i in 0 until SECTORS) {
            val filled = progress.sectors and (1 shl i) != 0
            val angle = -90f-i*360f/SECTORS
            drawArc(if (filled) labColors.primary else labColors.outline,angle-5f,10f,false,
                style=Stroke((if (filled) 4.dp else 2.dp).toPx(),cap=StrokeCap.Butt))
            if (i == progress.current) {
                val a = angle*PI/180
                drawCircle(Color.White,3.dp.toPx(),center+Offset(cos(a).toFloat(),sin(a).toFloat())*(size.width/2))
            }
        }
        drawCircle(labColors.primary,5.dp.toPx(),style=Stroke(2.dp.toPx()))
    }
}
