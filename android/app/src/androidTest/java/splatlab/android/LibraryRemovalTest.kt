package splatlab.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import splatlab.orbitRecording
import splatlab.Raster
import splatlab.Recording
import java.nio.ByteBuffer
import android.graphics.BitmapFactory

class LibraryRemovalTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun cancelThenRemoveOnlyChosenScanAndModel() {
        val root = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
        val id = "remove-${System.nanoTime()}"
        val scans = root.resolve("scans")
        val recording = Recording("Partial object")
        val sample = orbitRecording().read(0)
        fun plane(w: Int,h: Int) = Raster(ByteBuffer.wrap(ByteArray(w*h) { 127 }),w,1)
        val store = CapturePhotos(root)
        val jpeg = store.save(1,640,480,plane(640,480),plane(320,240),plane(320,240))
        recording.append(sample.copy(frame=sample.frame.copy(fullColor=true,photoSize=listOf(640,480)),originalJpeg=jpeg))
        val scan = try { saveRecording(scans,id,recording) } finally { store.close() }
        val photo = scan.resolve("capture/originals/000001.jpg")
        val bitmap = BitmapFactory.decodeFile(photo.path)
        assertEquals(640,bitmap.width)
        assertEquals(480,bitmap.height)
        bitmap.recycle()
        assertTrue(readScan(scan).frames.single().fullColor)
        val scratch = root.resolve("models/$id/.working/input/cache.bin")
        scratch.parentFile!!.mkdirs()
        scratch.writeBytes(ByteArray(4096))
        val removed = root.resolve("removed-scans")
        val other = saveRecording(scans,"$id-other",orbitRecording())
        val model = root.resolve("models/$id/model-1/best.ply")
        val export = root.resolve("$id.ply")
        val sibling = root.resolve("models/$id-other")
        try {
            model.parentFile!!.mkdirs()
            model.writeText("model")
            export.writeText("export")
            sibling.mkdirs()
            sibling.resolve("keep").writeText("other")
            ui.activityRule.scenario.recreate()
            val trash = ui.onNodeWithContentDescription("Delete Scan $id")
            trash.performScrollTo().performClick()
            ui.onNodeWithText("Delete scan?").assertIsDisplayed()
            ui.onNodeWithText("Cancel").performClick()
            ui.waitForIdle()
            assertTrue(scan.exists() && model.exists() && photo.exists() && scratch.exists())
            trash.performClick()
            ui.onNodeWithText("Delete").performClick()
            ui.waitForIdle()
            trash.assertDoesNotExist()
            assertFalse(scan.exists())
            ui.waitUntil(5000) { removed.listFiles().orEmpty().none { batch ->
                batch.resolve("id").let { runCatching { it.readText() }.getOrNull() } == id ||
                    batch.resolve("capture/capture/originals/000001.jpg").exists() ||
                    batch.resolve("model/.working/input/cache.bin").exists()
            } }
            assertFalse(photo.exists() || scratch.exists())
            assertFalse(root.resolve("models/$id").exists())
            ui.activityRule.scenario.recreate()
            ui.onNodeWithText("Scan $id").assertDoesNotExist()
            ui.onNodeWithText("Scan $id-other").performScrollTo().assertIsDisplayed()
            assertEquals(15,readScan(other).frames.size)
            assertEquals("other",sibling.resolve("keep").readText())
            assertEquals("export",export.readText())
            assertTrue(runCatching { detachScan(root,other.resolve("..")) }.isFailure)
        } finally {
            scan.deleteRecursively()
            other.deleteRecursively()
            sibling.deleteRecursively()
            root.resolve("models/$id").deleteRecursively()
            export.delete()
        }
    }
}
