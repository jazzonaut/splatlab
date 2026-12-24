package splatlab.android

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ar.core.CameraConfig
import com.google.ar.core.CameraConfigFilter
import com.google.ar.core.Config
import com.google.ar.core.Session
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import splatlab.*
import java.nio.ByteBuffer

class PhotoCaptureTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun largestRearCameraCanConfigureDepthAfterSelection() {
        assumeTrue(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
        val session = Session(context)
        try {
            val candidates = session.getSupportedCameraConfigs(CameraConfigFilter(session))
                .filter { it.facingDirection == CameraConfig.FacingDirection.BACK }
            selectCaptureCamera(session)
            val chosen = session.cameraConfig
            assertEquals(CameraConfig.FacingDirection.BACK,chosen.facingDirection)
            assertEquals(candidates.maxOf { it.imageSize.width.toLong()*it.imageSize.height },
                chosen.imageSize.width.toLong()*chosen.imageSize.height)
            val config = Config(session)
            if (session.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) config.depthMode = Config.DepthMode.AUTOMATIC
            session.configure(config)
            android.util.Log.i("SplatLabPhoto","Selected ${chosen.imageSize} from ${candidates.map { it.imageSize }}")
        } finally { session.close() }
    }

    @Test fun fullSizeJpegSurvivesAndroidCaptureSaveAndDetailLoad() {
        val store = CapturePhotos(context.cacheDir)
        val root = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(),"archive-").toFile()
        try {
            val w = 3072
            val h = 2048
            fun plane(width: Int,height: Int,stride: Int): Raster {
                val row = width*stride+16
                return Raster(ByteBuffer.wrap(ByteArray(row*height) { 128.toByte() }),row,stride)
            }
            val jpeg = store.save(1,w,h,plane(w,h,1),plane(w/2,h/2,2),plane(w/2,h/2,2))
            val sample = orbitRecording().read(0)
            val frame = sample.frame.copy(fullColor=true,photoSize=listOf(w,h),depth=null,
                photoUv=listOf(.08f,0f,.91f,0f,.08f,.986f))
            val scan = Recording("Free")
            scan.append(Sample(frame,IntArray(96*72) { 0xff828282.toInt() },intArrayOf(),byteArrayOf(),jpeg))
            val dir = saveRecording(root,"free",scan)
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(dir.resolve("capture/originals/000001.jpg").path,options)
            assertEquals(w,options.outWidth)
            assertEquals(h,options.outHeight)
            val source = readScan(dir)
            assertEquals(listOf(960,720),source.detail(0,source.read(0)).frame.imageSize)
            assertTrue(store.ready)
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }
}
