package splatlab.android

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
class GapRendererTest {
    @Test fun stripesOnlyChangeForegroundPixels() {
        assumeTrue(emulatorCamera && InstrumentationRegistry.getArguments().getString("virtualCamera") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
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
            intArrayOf(EGL14.EGL_WIDTH,480,EGL14.EGL_HEIGHT,640,EGL14.EGL_NONE),0)
        check(EGL14.eglMakeCurrent(display,surface,surface,gl))
        try {
            selectCaptureCamera(session)
            session.configure(Config(session))
            val renderer = CameraRenderer(session,Config.DepthMode.DISABLED,Recording(ScanMode.FULL.title),
                null,{0},ObjectPicker {}) { _,_,_ -> }
            renderer.onSurfaceCreated(null,null)
            renderer.onSurfaceChanged(null,480,640)
            session.setDisplayGeometry(0,480,640)
            session.resume()
            var frame = session.update()
            val until = android.os.SystemClock.elapsedRealtime()+15000
            while (frame.timestamp == 0L && android.os.SystemClock.elapsedRealtime() < until) frame = session.update()
            assertTrue(frame.timestamp > 0L)
            val pose = Pose(listOf(0.0,0.0,0.0,1.0),listOf(0.0,0.0,0.0))
            val raster = SimulatedDepth.Raster(160,120)
            val lens = textureLens(frame.camera,160,120)
            SimulatedDepth.render(lens,pose,raster)
            val gaps = ObjectGaps()
            assertTrue(gaps.update(pose,lens,160,raster.mm,raster.confidence,null,1))
            val raw = Raw(160,120,1,raster.mm,raster.confidence,raster.colors)
            fun render(show: Boolean): IntArray {
                renderer.showGaps = show
                renderer.draw(frame,raw,gaps.stripes)
                val data = java.nio.ByteBuffer.allocateDirect(480*640*4)
                GLES20.glReadPixels(0,0,480,640,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,data)
                assertEquals(GLES20.GL_NO_ERROR,GLES20.glGetError())
                return IntArray(480*640) { i ->
                    val j = ((639-i/480)*480+i%480)*4
                    android.graphics.Color.rgb(data[j].toInt() and 255,data[j+1].toInt() and 255,data[j+2].toInt() and 255)
                }
            }
            val plain = render(false)
            val marked = render(true)
            val changed = marked.indices.filter { plain[it] != marked[it] }
            assertTrue(changed.size > 2000)

            assertArrayEquals(plain,render(false))
            val selection = SelectionMask()
            val box = ObjectBox(Vec(0.0,0.0,-1.24),Vec(0.0,1.0,0.0),Vec(0.0,0.0,-1.0),40)
            selection.update(listOf(box),pose,lens,160,raster.mm,raster.confidence,true)
            assertTrue(gaps.update(pose,lens,160,raster.mm,raster.confidence,selection.kept,null))
            assertTrue(gaps.stripes.indices.none { gaps.stripes[it] && !selection.kept[it] })
            val selected = render(true)
            assertTrue(selected.indices.count { plain[it] != selected[it] } in 1000 until changed.size)
            assertTrue(selected.indices.all { plain[it] == selected[it] ||
                android.graphics.Color.green(plain[it]) > android.graphics.Color.red(plain[it]) })
            if (InstrumentationRegistry.getArguments().getString("screens") == "true") {
                app.cacheDir.resolve("stripes.png").outputStream().use {
                    val image = android.graphics.Bitmap.createBitmap(marked,480,640,android.graphics.Bitmap.Config.ARGB_8888)
                    image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
                    image.recycle()
                }
            }
            assertTrue(changed.all { android.graphics.Color.green(plain[it]) > android.graphics.Color.red(plain[it]) })
        } finally {
            session.pause()
            session.close()
            EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display,surface)
            EGL14.eglDestroyContext(display,gl)
            EGL14.eglTerminate(display)
        }
    }
}
