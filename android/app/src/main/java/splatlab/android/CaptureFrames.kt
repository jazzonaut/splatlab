package splatlab.android

import android.media.Image
import java.io.File
import java.util.concurrent.CompletableFuture
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame as ArFrame
import com.google.ar.core.ImageMetadata
import com.google.ar.core.exceptions.DeadlineExceededException
import com.google.ar.core.exceptions.MetadataNotFoundException
import com.google.ar.core.exceptions.NotYetAvailableException
import com.google.ar.core.exceptions.ResourceExhaustedException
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

// At most one full camera buffer is being encoded per recording. A busy
// encoder defers the next capture, so accepted RGB and depth stay paired.
internal class CapturePhotos(cache: File) {
    private val folder = java.nio.file.Files.createTempDirectory(cache.toPath(),"camera-").toFile()
    // On a storage failure retain the last photo and stop accepting new
    // frames. The recording can still be saved after freeing disk space.
    private var pending: CompletableFuture<ByteArray?>? = null
    val storageFull get() = pending?.getNow(null) != null
    val ready: Boolean get() {
        val task = pending ?: return true
        if (!task.isDone) return false
        return task.join() == null
    }

    fun save(id: Int,width: Int,height: Int,y: Raster,u: Raster,v: Raster): () -> ByteArray {
        check(ready)
        val nv21 = copyCamera(width,height,y,u,v)
        val file = folder.resolve("$id.jpg")
        val task = CompletableFuture.supplyAsync<ByteArray?> {
            try {
                file.outputStream().buffered().use { encodeCamera(width,height,nv21,it) }
                null
            } catch (_: java.io.IOException) {
                val out = java.io.ByteArrayOutputStream()
                encodeCamera(width,height,nv21,out)
                out.toByteArray()
            }
        }
        pending = task
        return { task.get() ?: file.readBytes() }
    }

    fun close() {
        val task = pending
        if (task == null) folder.delete() else task.whenCompleteAsync { _,_ -> folder.deleteRecursively() }
    }
}

private fun copyCamera(width: Int,height: Int,y: Raster,u: Raster,v: Raster): ByteArray {
    require(width%2 == 0 && height%2 == 0)
    val nv21 = ByteArray(width*height*3/2)
    var p = 0
    for (row in 0 until height) for (x in 0 until width) nv21[p++] = y.byte(x,row).toByte()
    for (row in 0 until height/2) for (x in 0 until width/2) {
        nv21[p++] = v.byte(x,row).toByte()
        nv21[p++] = u.byte(x,row).toByte()
    }
    return nv21
}

private fun encodeCamera(width: Int,height: Int,nv21: ByteArray,out: java.io.OutputStream) {
    val photo = android.graphics.YuvImage(nv21,android.graphics.ImageFormat.NV21,width,height,null)
    check(photo.compressToJpeg(android.graphics.Rect(0,0,width,height),94,out))
}

private fun ArFrame.sensorTiming(): SensorTiming {
    val metadata = try {
        imageMetadata
    } catch (_: NotYetAvailableException) {
        return SensorTiming()
    } catch (_: ResourceExhaustedException) {
        return SensorTiming()
    }
    fun read(key: Int) = try { metadata.getLong(key) } catch (_: MetadataNotFoundException) { 0L }
    return SensorTiming(read(ImageMetadata.SENSOR_TIMESTAMP),read(ImageMetadata.SENSOR_EXPOSURE_TIME))
}

// ARCore raw depth is in texture coordinates. Sample the CPU image through
// ARCore's crop mapping, never by stretching the entire YUV image.
internal fun captureSample(frame: ArFrame, pose: Pose, id: Int, raw: Raw?, selection: BooleanArray?,
                           objectMode: Boolean, room: Boolean, photos: CapturePhotos?,
                           accept: (Sample) -> PhotoAttempt): PhotoAttempt {
    if (selection != null && raw == null)
        return PhotoAttempt.Skipped("selectionDepthMissing","No depth for the selection. Move sideways slowly.")
    val acquired = try {
        frame.acquireCameraImage()
    } catch (_: NotYetAvailableException) {
        return PhotoAttempt.Skipped("cameraUnavailable","Camera hasn’t delivered a photo yet. Retrying…",retryNextFrame=true)
    } catch (_: DeadlineExceededException) {
        return PhotoAttempt.Skipped("frameExpired","Camera frame expired. Retrying…",retryNextFrame=true)
    } catch (_: ResourceExhaustedException) {
        return PhotoAttempt.Skipped("cameraBusy","Camera buffers are busy. Retrying…",retryNextFrame=true)
    }
    return acquired.use { image ->
        checkCameraImage(image.timestamp,frame.androidCameraTimestamp,frame.timestamp,frame::sensorTiming)
            ?.let { return it }
        val camera = frame.camera
        val k = camera.textureIntrinsics
        val (tw,th) = k.imageDimensions
        val scale = if (room) maxOf(1,((raw?.width ?: tw)+191)/192,((raw?.height ?: th)+143)/144)
            else maxOf(1, ((raw?.width ?: tw)+319)/320, ((raw?.height ?: th)+239)/240)
        // Keep a registered grid, sampling YUV independently of the depth
        // resolution. Replicated depth cells add color detail, not range data.
        val detail = (objectMode && photos != null) || (selection != null && raw != null && !raw.features && raw.simulatedColors == null)
        val ratio = minOf(1.0,480.0/tw,320.0/th,image.width.toDouble()/tw,image.height.toDouble()/th)
        val roomRatio = minOf(ratio,320.0/tw,240.0/th)
        val roomColor = room && raw?.simulatedColors == null && raw?.features != true
        val w = if (roomColor) (tw*roomRatio).roundToInt() else if (detail) (tw*ratio).roundToInt() else (raw?.width ?: tw)/scale
        val h = if (roomColor) (th*roomRatio).roundToInt() else if (detail) (th*ratio).roundToInt() else (raw?.height ?: th)/scale
        val lens = textureLens(camera,w,h)
        val uv = FloatArray(w*h*2)
        for (i in 0 until w*h) {
            uv[2*i] = (i%w).toFloat()/w
            uv[2*i+1] = (i/w).toFloat()/h
        }
        val coords = FloatArray(uv.size)
        // The camera HAL can deliver a different size from the advertised
        // CPU stream. Apply the crop in normalized space to the actual image.
        frame.transformCoordinates2d(Coordinates2d.TEXTURE_NORMALIZED,uv,Coordinates2d.IMAGE_NORMALIZED,coords)
        // A wider requested stream can be a center crop of the delivered
        // image (e.g. ARCore 16:9, virtual camera 4:3). Undo that crop.
        val (requestedW,requestedH) = camera.imageIntrinsics.imageDimensions
        val ratioToImage = (requestedW.toFloat()/requestedH)/(image.width.toFloat()/image.height)
        val cropW = image.width*minOf(1f,ratioToImage)
        val cropH = image.height*minOf(1f,1f/ratioToImage)
        for (i in 0 until w*h) {
            coords[2*i] = coords[2*i]*cropW+(image.width-cropW)*.5f
            coords[2*i+1] = coords[2*i+1]*cropH+(image.height-cropH)*.5f
        }
        val y = image.plane(0)
        val u = image.plane(1)
        val v = image.plane(2)
        val colors = IntArray(w*h)
        val mm = IntArray(if (raw == null) 0 else w*h)
        val quality = ByteArray(mm.size)
        for (i in colors.indices) {
            val j = if (raw == null) 0 else if (detail || roomColor)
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
        val photoUv = if (photos != null) listOf(0,w-1,w*(h-1)).flatMap { i ->
            listOf((coords[2*i]+.5f)/image.width,(coords[2*i+1]+.5f)/image.height)
        } else emptyList()
        val record = Frame(id,0,frame.timestamp.toString(),calibration,"TRACKING",
            "capture/rgb/$name.png",size,lens,pose,depth,fullColor=photos != null,photoUv=photoUv,
            photoSize=if (photos != null) listOf(image.width,image.height) else emptyList())
        when (val result = accept(Sample(record,colors,mm,quality))) {
            is PhotoAttempt.Skipped -> result
            is PhotoAttempt.Taken -> result.copy(sample=result.sample.copy(
                originalJpeg=photos?.save(id,image.width,image.height,y,u,v)))
        }
    }
}
