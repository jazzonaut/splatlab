package splatlab.android

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.opengl.EGL14
import android.opengl.GLES20
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ar.core.Config
import com.google.ar.core.Session
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import splatlab.*

/** Opt in only on the API 30 virtual-scene camera with ARCore installed. */
class VirtualCameraTest {
    @Test fun acquireOriginalInEveryMode() {
        assumeTrue(emulatorCamera && InstrumentationRegistry.getArguments().getString("virtualCamera") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val root = java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(),"camera-test-").toFile()
        val photos = CapturePhotos(app.cacheDir)
        val session = Session(app)
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(EGL14.eglInitialize(display,null,0,null,0))
        val options = intArrayOf(EGL14.EGL_RENDERABLE_TYPE,EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE,EGL14.EGL_PBUFFER_BIT,EGL14.EGL_NONE)
        val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
        check(EGL14.eglChooseConfig(display,options,0,configs,0,1,IntArray(1),0))
        val gl = EGL14.eglCreateContext(display,configs[0],EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE),0)
        val surface = EGL14.eglCreatePbufferSurface(display,configs[0],
            intArrayOf(EGL14.EGL_WIDTH,1,EGL14.EGL_HEIGHT,1,EGL14.EGL_NONE),0)
        check(EGL14.eglMakeCurrent(display,surface,surface,gl))
        try {
            selectCaptureCamera(session)
            val size = session.cameraConfig.imageSize
            // The virtual ARCore profile advertises 1080p even on the API
            // 30 emulator whose actual camera HAL tops out at 1280 × 960.
            val metadata = app.getSystemService(CameraManager::class.java)
                .getCameraCharacteristics(session.cameraConfig.cameraId)
            val sizes = metadata.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
                .getOutputSizes(ImageFormat.YUV_420_888)
            val expected = sizes.firstOrNull { it == size } ?: sizes.maxBy { it.width.toLong()*it.height }
            android.util.Log.i("SplatLabPhoto","Requested $size, YUV sizes ${sizes.toList()}")
            session.configure(Config(session))
            val texture = IntArray(1)
            GLES20.glGenTextures(1,texture,0)
            session.setCameraTextureName(texture[0])
            session.setDisplayGeometry(0,1080,1920)
            session.resume()
            val pose = Pose(listOf(0.0,0.0,0.0,1.0),listOf(0.0,0.0,0.0))
            for (mode in ScanMode.entries) {
                val recording = Recording(mode.title)
                val until = android.os.SystemClock.elapsedRealtime()+15000
                while (recording.frames.isEmpty() && android.os.SystemClock.elapsedRealtime() < until) {
                    val frame = session.update()
                    if (frame.timestamp == 0L) continue
                    val result = captureSample(frame,pose,1,null,null,
                        mode == ScanMode.FULL || mode == ScanMode.PARTIAL,mode == ScanMode.ROOM,photos) { PhotoAttempt.Taken(it) }
                    if (result !is PhotoAttempt.Taken) continue
                    val sample = result.sample
                    assertTrue("Unexpected crop ${sample.frame.photoUv}",sample.colors.count { it == 0 } < sample.colors.size/100)
                    recording.append(sample)
                }
                assertEquals(mode.title,1,recording.frames.size)
                val scan = readScan(saveRecording(root,mode.name,recording))
                val f = scan.frames.single()
                assertEquals(listOf(expected.width,expected.height),f.photoSize)
                assertEquals(6,f.photoUv.size)
                val detail = scan.detail(0,scan.read(0))
                android.util.Log.i("SplatLabPhoto","${mode.title} ${f.photoSize} registered ${f.imageSize} detail ${detail.frame.imageSize}")
                if (size.width > f.imageSize.first()) assertTrue(detail.frame.imageSize.first() > f.imageSize.first())
            }
        } finally {
            session.pause()
            session.close()
            EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display,surface)
            EGL14.eglDestroyContext(display,gl)
            EGL14.eglTerminate(display)
            photos.close()
            root.deleteRecursively()
        }
    }
}
