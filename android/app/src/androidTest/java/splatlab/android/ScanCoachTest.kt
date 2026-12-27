package splatlab.android

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import splatlab.*

class ScanCoachTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun instructionsRespectInterruptionsAndSeparateAnglesFromPhotoCount() {
        val cue = CameraCue("Walk around the object.")
        val progress = GuideProgress(sectors=3)
        fun state(count: Int, status: CameraCue = cue, running: Boolean = true) =
            guidance(ScanMode.FULL,count,progress,status,running,false,false,false)
        assertTrue(state(3).caption.contains("1 more photo"))
        assertTrue(state(10).caption.contains("2 of 24 angles"))
        assertEquals("Paused",state(5,running=false).state)
        assertEquals("Step back",state(5,CameraCue("Step back",warning=true)).action)
        assertEquals("Waiting for camera",state(5,CameraCue("Move slowly",interrupted=true)).state)
        assertEquals("No new photos",state(8,cue.copy(stalled=true)).state)
        assertTrue(state(32).action.contains("Save"))
        for (mode in ScanMode.entries) {
            val guide = guidance(mode,0,GuideProgress(),cue,false,false,false,false)
            assertTrue(guide.caption.contains("automatically"))
        }
    }

    @Test fun roomShowsChecksAndCanResumeAfterSaveFailure() {
        assumeTrue(emulatorCamera && InstrumentationRegistry.getArguments().getString("virtualCamera") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val existing = app.cacheDir.listFiles()!!.toSet()
        val intent = Intent(app,CaptureActivity::class.java).putExtra("mode","Room")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<CaptureActivity>(intent).use {
            // Separate ARCore tracking startup from the first-photo timeout.
            ui.waitUntil(60000) { ui.onAllNodesWithText("Ready").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Start scanning").performClick()
            ui.waitUntil(30000) { ui.onAllNodesWithText("Save scan").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Pause").performClick()
            ui.onNodeWithText("Options").performClick()
            ui.onNodeWithText("Scan details").performClick()
            ui.onNodeWithText("Photos saved · ",substring=true).assertExists()
            ui.onNodeWithText(" · Photos ",substring=true).assertExists()
            ui.onNodeWithText("Close").performClick()
            // Make only this test recording's staged JPEG unavailable.
            val folder = app.cacheDir.listFiles()!!.single { it !in existing && it.name.startsWith("camera-") }
            val jpeg = folder.resolve("1.jpg")
            val hidden = folder.resolve("1.hidden")
            assertTrue(jpeg.renameTo(hidden))
            try {
                ui.onNodeWithText("Save scan").performClick()
                ui.onNodeWithText("Save anyway").performClick()
                ui.waitUntil(10000) { ui.onAllNodesWithText("Retry save").fetchSemanticsNodes().isNotEmpty() }
            } finally {
                assertTrue(hidden.renameTo(jpeg))
            }
            ui.onNodeWithText("Close").performClick()
            ui.onNodeWithText("Resume").assertIsEnabled().performClick()
            // A live renderer must keep reporting progress even at a fixed pose.
            ui.waitUntil(60000) { ui.onAllNodesWithText("No new photos").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Pause").assertIsDisplayed()
        }
    }

    @Test fun virtualScanStartsPausesAndExplainsEarlySave() {
        assumeTrue(emulatorCamera && InstrumentationRegistry.getArguments().getString("virtualCamera") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(app,CaptureActivity::class.java).putExtra("mode","Full object")
            .putExtra("simulate",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<CaptureActivity>(intent).use {
            fun waitFor(label: String) {
                ui.waitUntil(30000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            }
            fun shot(name: String) {
                if (InstrumentationRegistry.getArguments().getString("screens") != "true") return
                val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                app.cacheDir.resolve("$name.png").outputStream().use { out ->
                    image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out)
                }
                image.recycle()
            }
            waitFor("Start scanning")
            waitFor("Center the object in the camera.")
            shot("ready")
            ui.onNodeWithTag("cameraFeed").performTouchInput {
                val delta = androidx.compose.ui.geometry.Offset(width*.06f,0f)
                pinch(center-delta,center+delta,center-delta*4f,center+delta*4f)
            }
            waitFor("3.0×")
            ui.onNodeWithText("3.0×").performClick()
            ui.onNodeWithText("1.0×").performClick()
            waitFor("1.5×")
            ui.onNodeWithText("Start scanning").performClick()
            waitFor("Save scan")
            ui.onNodeWithText("1.5×").performClick()
            waitFor("2.0×")
            ui.onNodeWithText("2.0×").performClick()
            ui.onNodeWithText("3.0×").performClick()
            waitFor("1.0×")
            ui.onNodeWithText("Pause").assertIsDisplayed()
            ui.waitUntil(20000) { ui.onAllNodesWithText("Building…").fetchSemanticsNodes().isEmpty() }
            ui.waitForIdle()
            // The OpenGL preview draws independently of Compose.
            if (InstrumentationRegistry.getArguments().getString("screens") == "true") Thread.sleep(1800)
            waitFor("Show striped areas from another angle")
            waitFor("Circle right")
            ui.onNodeWithText("Circle right").assertIsDisplayed()
            shot("scan")
            ui.onNodeWithText("Options").performClick()
            ui.onNodeWithText("Hide stripes").performClick()
            ui.onNodeWithText("Show striped areas from another angle").assertDoesNotExist()
            ui.onNodeWithText("Pause").performClick()
            ui.onNodeWithText("Circle right").assertDoesNotExist()
            ui.onNodeWithText("Depth view").assertDoesNotExist()
            ui.onNodeWithText("Options").performClick()
            ui.onNodeWithText("Depth view").assertIsDisplayed()
            ui.onNodeWithText("Scan details").performClick()
            ui.onNodeWithText("Photos saved · ",substring=true).assertExists()
            ui.onNodeWithText("Close").performClick()
            ui.onNodeWithText("Resume").assertIsDisplayed()
            ui.onNodeWithText("Save scan").performClick()
            ui.onNodeWithText("Save anyway").assertIsDisplayed()
            ui.onNodeWithText("Resume scan").performClick()
            ui.onNodeWithText("Pause").assertIsDisplayed()
        }
    }
}
