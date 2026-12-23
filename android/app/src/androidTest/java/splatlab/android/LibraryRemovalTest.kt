package splatlab.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import splatlab.orbitRecording

class LibraryRemovalTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun cancelThenRemoveOnlyChosenScanAndModel() {
        val root = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
        val id = "remove-${System.nanoTime()}"
        val scans = root.resolve("scans")
        val scan = saveRecording(scans,id,orbitRecording())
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
            assertTrue(scan.exists() && model.exists())
            trash.performClick()
            ui.onNodeWithText("Delete").performClick()
            ui.waitForIdle()
            trash.assertDoesNotExist()
            assertFalse(scan.exists())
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
