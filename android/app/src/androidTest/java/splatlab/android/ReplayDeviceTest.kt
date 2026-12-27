package splatlab.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import splatlab.*
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

class ReplayDeviceTest {
    @Test fun cameraImageAllowsExposureOffsetButRejectsStaleFrames() {
        assertEquals(true, matchesCameraImage(41400616600L,41395616600L,41400967812L))
        assertEquals(true, matchesCameraImage(50000000L,0L,50000000L))
        assertEquals(false, matchesCameraImage(0L,0L,0L))
        assertEquals(false, matchesCameraImage(100000000L,133333333L,138333333L))
    }

    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun replaySurvivesRecreationAndReopens() {
        ui.onNodeWithText("Open replay").performClick()
        ui.onNodeWithText("Rewind").performClick()
        ui.onNodeWithText("Export PLY").assertIsNotEnabled()
        ui.onNodeWithText("Step").performClick()
        ui.onNodeWithText("Frame 1 ", substring = true).assertExists()
        ui.activityRule.scenario.recreate()
        ui.onNodeWithText("Frame 1 ", substring = true).assertExists()
        ui.onNodeWithText("Step").performClick()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        ui.onNodeWithText("Open replay").performClick()
        ui.onNodeWithText("Frame 2 ", substring = true).assertExists()
        ui.onNodeWithText("Rewind").performClick()
        ui.onNodeWithText("Play").performClick()
        ui.waitUntil(15000) {
            ui.onAllNodesWithText("13896 points").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("Export PLY").assertIsEnabled()
    }

    @Test fun exportMatchesWindowsFixture() {
        val replay = Replay(SyntheticScan())
        replay.seek(replay.source.frames.size)
        val output = ByteArrayOutputStream()
        writePly(output, replay.points)
        val hash = MessageDigest.getInstance("SHA-256").digest(output.toByteArray())
        assertEquals("effecc997f94c9a40584a2fb3650449b595504c2f29016a4dd54c781714dc788",
            hash.joinToString("") { "%02x".format(it) })
    }

    @Test fun recordingReopensAndExportsDataset() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scan = SyntheticScan()
        val recording = Recording("Free")
        scan.frames.indices.forEach { recording.append(scan.read(it)) }
        val folder = saveRecording(context.cacheDir,"test-${System.nanoTime()}",recording)
        try {
            val replay = Replay(readScan(folder))
            replay.seek(10)
            assertEquals(recording.replay.points.toList(),replay.points.toList())
            writeDataset(folder,context.cacheDir.resolve("fixture.zip").outputStream())
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun simulatedScanRetainsDepthAndProvenance() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val recording = Recording("Free", simulated = true)
        val pose = Pose(listOf(.0,.0,.0,1.0), listOf(.0,.0,.0))
        val lens = Lens(140.0,140.0,80.0,60.0)
        val raster = SimulatedDepth.Raster(160,120)
        SimulatedDepth.render(lens,pose,raster)
        val size = listOf(160,120)
        val depth = Depth("100","capture/depth/1.u16le","capture/confidence/1.u8",size,"rear")
        val frame = Frame(1,0,"100","rear","TRACKING","capture/rgb/1.png",size,lens,pose,depth)
        recording.append(Sample(frame,raster.colors,raster.mm,raster.confidence))
        val folder = saveRecording(context.cacheDir,"sim-${System.nanoTime()}",recording)
        try {
            val scan = readScan(folder)
            assertEquals(SimulatedDepth.SOURCE,scan.manifest.depthSource)
            val replay = Replay(scan)
            replay.step()
            assertEquals(recording.replay.points.toList(),replay.points.toList())
            assertEquals(1240,scan.read(0).mm[60*160+80])
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun savedScanOpensFromLibrary() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val recording = Recording("Object")
        val scan = SyntheticScan()
        scan.frames.indices.forEach { recording.append(scan.read(it)) }
        val id = "test-${System.nanoTime()}"
        val folder = saveRecording(context.filesDir.resolve("scans"),id,recording)
        try {
            ui.activityRule.scenario.recreate()
            ui.onNodeWithText("Scan $id").performScrollTo().performClick()
            ui.waitUntil(10000) {
                ui.onAllNodesWithText("Scan tools and exports").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText("Scan tools and exports").performScrollTo().performClick()
            ui.onNodeWithText("Export dataset ZIP").performScrollTo().assertIsEnabled()
            ui.onNodeWithText("View point cloud").performScrollTo().performClick()
            ui.onNodeWithText("13896 points").assertExists()
        } finally {
            folder.deleteRecursively()
        }
    }
}
