package splatlab.android

import android.media.Image
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame as ArFrame
import com.google.ar.core.exceptions.NotYetAvailableException
import splatlab.*
import kotlin.math.roundToInt

private fun Image.plane(index: Int) = planes[index].let { Raster(it.buffer,it.rowStride,it.pixelStride) }

data class Raw(val width: Int, val height: Int, val time: Long, val mm: IntArray, val quality: ByteArray,
               val simulatedColors: IntArray? = null, val automatic: Boolean = false, val features: Boolean = false)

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

// Full depth has no confidence map. Use unit weight for valid estimates only
// and label it explicitly so the viewer never presents it as measured confidence.
internal fun selectDepth(raw: Raw?, objectScan: Boolean = false, full: () -> Raw?): Raw? {
    val valid = raw?.mm?.indices?.count { raw.mm[it] > 0 && raw.quality[it].toInt() != 0 } ?: 0
    if (raw != null && valid >= maxOf(32,raw.mm.size/(if (objectScan) 2 else 100))) return raw
    val dense = full()
    return if (dense != null && dense.mm.count { it > 0 } > valid) dense
        else raw?.takeIf { valid > 0 }
}

internal fun readDepth(frame: ArFrame, automatic: Boolean, objectScan: Boolean): Raw? = selectDepth(rawDepth(frame),objectScan) {
    if (!automatic) null else try {
        frame.acquireDepthImage16Bits().use { image ->
            val w = image.width
            val h = image.height
            val plane = image.plane(0)
            val mm = IntArray(w*h) { plane.depth(it%w,it/w) }
            Raw(w,h,image.timestamp,mm,ByteArray(mm.size) { if (mm[it] > 0) -1 else 0 },automatic = true)
        }
    } catch (_: NotYetAvailableException) { null }
}

// ARCore's sparse tracking landmarks are world coordinates. Project them into
// the same camera texture grid as the captured RGB, keeping the nearest hit.
internal fun trackingDepth(frame: ArFrame): Raw? = try {
    frame.acquirePointCloud().use { cloud ->
        val points = cloud.points
        if (!points.hasRemaining()) return null
        val camera = frame.camera
        val (tw,th) = camera.textureIntrinsics.imageDimensions
        val scale = maxOf(1,(tw+319)/320,(th+239)/240)
        val w = tw/scale
        val h = th/scale
        val lens = textureLens(camera,w,h)
        val inverse = camera.pose.inverse()
        val p = FloatArray(4)
        val local = FloatArray(3)
        val mm = IntArray(w*h)
        val weights = ByteArray(mm.size)
        while (points.remaining() >= 4) {
            points.get(p)
            inverse.transformPoint(p,0,local,0)
            val z = -local[2]
            if (z !in .15f..8f || p[3] !in .1f..1f) continue
            val x = (lens.cx+lens.fx*local[0]/z).roundToInt()
            val y = (lens.cy-lens.fy*local[1]/z).roundToInt()
            if (x !in 0 until w || y !in 0 until h) continue
            val i = y*w+x
            val distance = (z*1000).roundToInt()
            if (mm[i] != 0 && mm[i] <= distance) continue
            mm[i] = distance
            weights[i] = (255*p[3]).roundToInt().toByte()
        }
        if (mm.none { it > 0 }) null else Raw(w,h,cloud.timestamp,mm,weights,features=true)
    }
} catch (_: NotYetAvailableException) { null }

// The image belongs to this ARCore Frame. Its exposure timestamp can be
// offset from the Android camera metadata (5 ms on the virtual scene).
// ARCore's pose timestamp can use a different clock altogether.
internal fun matchesCameraImage(imageNs: Long, cameraNs: Long, frameNs: Long): Boolean =
    imageNs > 0 && (imageNs == frameNs ||
        (cameraNs > 0 && kotlin.math.abs(imageNs - cameraNs) <= 10_000_000L))

// Copy before the camera image closes. Encode off the GL thread and retain
// only the compressed photo until the recording is saved or discarded.
internal fun originalPhoto(width: Int,height: Int,y: Raster,u: Raster,v: Raster): () -> ByteArray {
    val nv21 = ByteArray(width*height*3/2)
    var p = 0
    for (row in 0 until height) for (x in 0 until width) nv21[p++] = y.byte(x,row).toByte()
    for (row in 0 until height/2) for (x in 0 until width/2) {
        nv21[p++] = v.byte(x,row).toByte()
        nv21[p++] = u.byte(x,row).toByte()
    }
    val compressed = java.util.concurrent.CompletableFuture.supplyAsync {
        val out = java.io.ByteArrayOutputStream()
        val photo = android.graphics.YuvImage(nv21,android.graphics.ImageFormat.NV21,width,height,null)
        check(photo.compressToJpeg(android.graphics.Rect(0,0,width,height),94,out))
        out.toByteArray()
    }
    return { compressed.get() }
}

// ARCore raw depth is in texture coordinates. Sample the CPU image through
// ARCore's crop mapping, never by stretching the entire YUV image.
fun captureSample(frame: ArFrame, pose: Pose, id: Int, raw: Raw?, selection: BooleanArray? = null,
                  preservePhoto: Boolean = false, room: Boolean = false): Sample? = try {
    frame.acquireCameraImage().use { image ->
        if (selection != null && raw == null) return null
        if (!matchesCameraImage(image.timestamp, frame.androidCameraTimestamp, frame.timestamp)) return null
        val camera = frame.camera
        val k = camera.textureIntrinsics
        val (tw,th) = k.imageDimensions
        val scale = if (room) maxOf(1,((raw?.width ?: tw)+191)/192,((raw?.height ?: th)+143)/144)
            else maxOf(1, ((raw?.width ?: tw)+319)/320, ((raw?.height ?: th)+239)/240)
        // Keep a registered grid, sampling YUV independently of the depth
        // resolution. Replicated depth cells add color detail, not range data.
        val detail = preservePhoto || (selection != null && raw != null && !raw.features && raw.simulatedColors == null)
        val ratio = minOf(1.0,480.0/tw,320.0/th,image.width.toDouble()/tw,image.height.toDouble()/th)
        val w = if (detail) (tw*ratio).roundToInt() else (raw?.width ?: tw)/scale
        val h = if (detail) (th*ratio).roundToInt() else (raw?.height ?: th)/scale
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
            val j = if (raw == null) 0 else if (detail)
                ((i/w*raw.height+h/2)/h).coerceAtMost(raw.height-1)*raw.width +
                    ((i%w*raw.width+w/2)/w).coerceAtMost(raw.width-1)
            else (i/w*raw.height/h)*raw.width + (i%w*raw.width/w)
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
            if (raw != null && (selection == null || selection[j])) {
                mm[i] = raw.mm[j]
                quality[i] = raw.quality[j]
                if (mm[i] > 0 && raw.simulatedColors != null) colors[i] = raw.simulatedColors[j]
            }
        }
        val size = listOf(w,h)
        val name = id.toString().padStart(6,'0')
        val calibration = "rear-$id"
        val depth = raw?.let { Depth(it.time.toString(),"capture/depth/$name.u16le",
            "capture/confidence/$name.u8",size,calibration,when {
                it.automatic -> "arcore-automatic"
                it.features -> "arcore-features"
                else -> null
            }) }
        val record = Frame(id,0,frame.timestamp.toString(),calibration,"TRACKING",
            "capture/rgb/$name.png",size,lens,pose,depth,fullColor=preservePhoto)
        Sample(record,colors,mm,quality,if (preservePhoto) originalPhoto(image.width,image.height,y,u,v) else null)
    }
} catch (_: NotYetAvailableException) { null }
