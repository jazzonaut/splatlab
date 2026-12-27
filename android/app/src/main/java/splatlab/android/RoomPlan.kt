package splatlab.android

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import splatlab.*
import kotlin.math.*

@Composable
internal fun LastRoomPhoto(reference: RoomReference, modifier: Modifier) {
    val image = remember(reference) {
        val (w,h) = reference.sample.frame.imageSize
        val rgb = Bitmap.createBitmap(reference.sample.colors,w,h,Bitmap.Config.ARGB_8888)
        val matrix = Matrix().apply { setRotate(reference.rotation.toFloat()) }
        Bitmap.createBitmap(rgb,0,0,w,h,matrix,false).asImageBitmap()
    }
    Surface(modifier,shape=MaterialTheme.shapes.medium,color=Color(0xf20a171f)) {
        Column(Modifier.padding(6.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Text("Last photo",style=MaterialTheme.typography.labelMedium,color=Color(0xffffcc83))
            Image(image,"Last saved room view",Modifier.fillMaxWidth().aspectRatio(image.width.toFloat()/image.height))
        }
    }
}

@Composable
internal fun RoomPlan(map: RoomMap, modifier: Modifier, compact: Boolean = false) {
    val teal = Color(0xff42efd1)
    val gold = Color(0xffffbd48)
    val dark = Color(0xff0a171f)
    val extent = remember(map.surfaces,map.path.size) {
        val points = map.surfaces.map { it.point }+map.path
        ceil((points.maxOfOrNull { max(abs(it.x),abs(it.z)) } ?: 0.0)+.25).toInt().coerceAtLeast(2)
    }
    Surface(modifier,shape=MaterialTheme.shapes.medium,color=dark.copy(alpha=.95f)) {
        Column(Modifier.padding(8.dp)) {
            Text("Room map",style=MaterialTheme.typography.labelLarge,color=teal)
            Canvas(Modifier.fillMaxWidth().aspectRatio(1f).semantics {
                contentDescription = "Top-down room coverage, "+map.directions+" of 12 directions"
            }) {
                val r = size.minDimension*.47f
                val m = r*.86f/extent
                fun xy(p: MapPoint) = center+Offset((p.x*m).toFloat(),(p.z*m).toFloat())
                fun radial(angle: Double,d: Float) = Offset(sin(angle).toFloat()*d,-cos(angle).toFloat()*d)
                for (i in -extent..extent step max(1,extent/8)) {
                    val edge = extent*m
                    val offset = i*m
                    val grid = Color(0xff263844)
                    drawLine(grid,center+Offset(offset,-edge),center+Offset(offset,edge))
                    drawLine(grid,center+Offset(-edge,offset),center+Offset(edge,offset))
                }
                for (cell in map.surfaces) {
                    val radius = max(1.5.dp.toPx(),m*.06f)
                    if (cell.repeated) drawCircle(teal,radius,xy(cell.point))
                    else drawCircle(gold,radius,xy(cell.point),style=Stroke(1.dp.toPx()))
                }
                for (i in 1 until map.path.size)
                    drawLine(Color(0xff8daaff),xy(map.path[i-1]),xy(map.path[i]),2.dp.toPx())
                for (i in 0 until ROOM_SECTORS) {
                    val a = i*2*PI/ROOM_SECTORS
                    val color = if (map.sectors and (1 shl i) != 0) teal else Color(0xff516471)
                    drawLine(color,center+radial(a,r*.93f),center+radial(a,r),3.dp.toPx())
                }
                drawCircle(Color.White,2.dp.toPx(),center+radial(map.heading,r))
                map.path.firstOrNull()?.let { drawCircle(Color.White,3.dp.toPx(),xy(it)) }
                val here = xy(map.camera)
                val arrow = Path().apply {
                    val tip = here+radial(map.heading,9.dp.toPx())
                    val left = here+radial(map.heading-2.45,7.dp.toPx())
                    val right = here+radial(map.heading+2.45,7.dp.toPx())
                    moveTo(tip.x,tip.y); lineTo(left.x,left.y); lineTo(right.x,right.y); close()
                }
                drawPath(arrow,Color(0xff94afff))
                drawPath(arrow,dark,style=Stroke(1.dp.toPx()))
            }
            Text("You are at the arrow",style=MaterialTheme.typography.labelSmall,color=Color.White)
            if (!compact) {
                Text("The outer dot shows where you aim",style=MaterialTheme.typography.labelSmall,color=Color.White)
                if (map.path.isNotEmpty())
                    Text("The white dot on the path is your start",style=MaterialTheme.typography.labelSmall,color=Color.White)
                if (map.surfaces.isNotEmpty())
                    Text("Yellow dots need another view",style=MaterialTheme.typography.labelSmall,color=gold)
                else if (map.path.isNotEmpty())
                    Text("No depth dots yet. Your photos still count.",style=MaterialTheme.typography.labelSmall,color=teal)
            }
        }
    }
}
