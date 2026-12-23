package splatlab.android

import android.media.Image
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame as ArFrame
import com.google.ar.core.exceptions.NotYetAvailableException
import splatlab.*
import kotlin.math.roundToInt

private fun Image.plane(index: Int) = planes[index].let { Raster(it.buffer,it.rowStride,it.pixelStride) }

data class Raw(val width: Int, val height: Int, val time: Long, val mm: IntArray, val quality: ByteArray,
               val simulatedColors: IntArray? = null)

internal fun textureLens(camera: com.google.ar.core.Camera, w: Int, h: Int): Lens {
    val k = camera.textureIntrinsics
    val (tw,th) = k.imageDimensions
    val (fx,fy) = k.focalLength
    val (cx,cy) = k.principalPoint
    return Lens(fx.toDouble()*w/tw,fy.toDouble()*h/th,cx.toDouble()*w/tw,cy.toDouble()*h/th)
}

fun rawDepth(frame: ArFrame): Raw? = try {
    frame.acquireRawDepthImage16Bits().use { image ->
        frame.acquireRawDepthConfidenceImage().use { confidence ->
            val w = image.width
            val h = image.height
            if (confidence.timestamp != image.timestamp || confidence.width != w || confidence.height != h)
                return null
            val depth = image.plane(0)
            val quality = confidence.plane(0)
            Raw(w,h,image.timestamp,IntArray(w*h) { depth.depth(it%w,it/w) },
                ByteArray(w*h) { quality.byte(it%w,it/w).toByte() })
        }
    }
} catch (_: NotYetAvailableException) { null }

// The image belongs to this ARCore Frame. Its exposure timestamp can be
// offset from the Android camera metadata (5 ms on the virtual scene).
// ARCore's pose timestamp can use a different clock altogether.
internal fun matchesCameraImage(imageNs: Long, cameraNs: Long, frameNs: Long): Boolean =
    imageNs > 0 && (imageNs == frameNs ||
        (cameraNs > 0 && kotlin.math.abs(imageNs - cameraNs) <= 10_000_000L))

// ARCore raw depth is in texture coordinates. Sample the CPU image through
// ARCore's crop mapping, never by stretching the entire YUV image.
fun captureSample(frame: ArFrame, pose: Pose, id: Int, raw: Raw?): Sample? = try {
    frame.acquireCameraImage().use { image ->
        if (!matchesCameraImage(image.timestamp, frame.androidCameraTimestamp, frame.timestamp)) return null
        val camera = frame.camera
        val k = camera.textureIntrinsics
        val (tw,th) = k.imageDimensions
        val scale = maxOf(1, ((raw?.width ?: tw)+319)/320, ((raw?.height ?: th)+239)/240)
        val w = (raw?.width ?: tw)/scale
        val h = (raw?.height ?: th)/scale
        val lens = textureLens(camera,w,h)
        val uv = FloatArray(w*h*2)
        for (i in 0 until w*h) {
            uv[2*i] = (i%w).toFloat()/w
            uv[2*i+1] = (i/w).toFloat()/h
        }
        val coords = FloatArray(uv.size)
        frame.transformCoordinates2d(Coordinates2d.TEXTURE_NORMALIZED,uv,Coordinates2d.IMAGE_PIXELS,coords)
        val y = image.plane(0)
        val u = image.plane(1)
        val v = image.plane(2)
        val colors = IntArray(w*h)
        val mm = IntArray(if (raw == null) 0 else w*h)
        val quality = ByteArray(mm.size)
        for (i in colors.indices) {
            val x = coords[i*2].roundToInt()
            val row = coords[2*i+1].roundToInt()
            if (x !in 0 until image.width || row !in 0 until image.height) continue
            val l = 298*(y.byte(x,row)-16)+128
            val a = u.byte(x/2,row/2)-128
            val b = v.byte(x/2,row/2)-128
            val red = ((l+409*b) shr 8).coerceIn(0,255)
            val green = ((l-100*a-208*b) shr 8).coerceIn(0,255)
            val blue = ((l+516*a) shr 8).coerceIn(0,255)
            colors[i] = 0xff000000.toInt() or (red shl 16) or (green shl 8) or blue
            if (raw != null) {
                val j = (i/w*raw.height/h)*raw.width + (i%w*raw.width/w)
                mm[i] = raw.mm[j]
                quality[i] = raw.quality[j]
                if (mm[i] > 0 && raw.simulatedColors != null) colors[i] = raw.simulatedColors[j]
            }
        }
        val size = listOf(w,h)
        val name = id.toString().padStart(6,'0')
        val calibration = "rear-$id"
        val depth = raw?.let { Depth(it.time.toString(),"capture/depth/$name.u16le",
            "capture/confidence/$name.u8",size,calibration) }
        val record = Frame(id,0,frame.timestamp.toString(),calibration,"TRACKING",
            "capture/rgb/$name.png",size,lens,pose,depth)
        Sample(record,colors,mm,quality)
    }
} catch (_: NotYetAvailableException) { null }
