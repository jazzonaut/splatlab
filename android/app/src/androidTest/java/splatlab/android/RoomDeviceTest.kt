package splatlab.android

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import splatlab.*
import java.util.zip.ZipFile
import kotlin.math.*

class RoomDeviceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    // Optional real-device fixture. Keep private captures in the app cache.
    @Test fun compareRoomTextureWithSplats() {
        val root = ui.activity.cacheDir.resolve("room-texture-fixture")
        val model = root.resolve("model.ply")
        org.junit.Assume.assumeTrue(model.isFile)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent { SplatViewer(android.net.Uri.fromFile(model),root) {} }
        }
        ui.waitUntil(15000) { ui.onAllNodesWithText("Photo textures").fetchSemanticsNodes().isNotEmpty() }
        val chip = ui.onNodeWithText("Photo textures").assertIsSelected()
        fun move(value: Float) {
            val action = androidx.compose.ui.semantics.SemanticsActions.SetProgress
            ui.onNode(SemanticsMatcher.keyIsDefined(action)).performSemanticsAction(action) { it(value) }
        }
        fun findSurface(v: android.view.View): android.opengl.GLSurfaceView? {
            if (v is android.opengl.GLSurfaceView) return v
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) {
                findSurface(v.getChildAt(i))?.let { return it }
            }
            return null
        }
        fun capture(name: String,previous: Long = 0L): Long {
            ui.waitForIdle()
            ui.onNodeWithContentDescription("3D splat view").assertIsDisplayed()
            // Compose can be idle while the GL surface is still blank or
            // presenting the previous frame on slow software renderers.
            val surface = ui.runOnIdle { checkNotNull(findSurface(ui.activity.window.decorView)) }
            repeat(3) {
                Thread.sleep(300)
                ui.waitForIdle()
                val fence = java.util.concurrent.CountDownLatch(1)
                surface.queueEvent {
                    android.opengl.GLES30.glFinish()
                    fence.countDown()
                }
                assertTrue(fence.await(20,java.util.concurrent.TimeUnit.SECONDS))
            }
            var last = 0L
            var stable = 0
            ui.waitUntil(20000) {
                Thread.sleep(350)
                val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                var detail = 0L
                for (y in image.height/4 until image.height*2/3 step 4) {
                    for (x in image.width/8 until image.width*7/8 step 4) {
                        fun green(at: Int) = android.graphics.Color.green(image.getPixel(at,y))
                        detail += abs(green(x+2)-green(x))
                    }
                }
                stable = if (detail > 0 && detail != previous && detail == last) stable+1 else 0
                last = detail
                if (stable >= 2) root.resolve("$name.png").outputStream().use {
                    assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
                }
                image.recycle()
                stable >= 2
            }
            return last
        }
        val index = (readScan(root).frames.size-6).coerceAtLeast(0).toFloat()
        chip.performClick().assertIsNotSelected()
        move(index)
        val splats = capture("room-splats")
        chip.performClick().assertIsSelected()
        val textured = capture("room-textured",splats)
        assertTrue("Expected more detail with photos ($textured vs $splats)",textured > splats)
        ui.onNodeWithContentDescription("3D splat view").performTouchInput { swipeLeft() }
        ui.onNodeWithText("Reset").performClick()
        assertTrue(capture("room-restored") > splats)
        val file = root.resolve("test-dense.ply")
        try {
            val n = file.outputStream().use { writeDenseRoom(readScan(root),it) }
            assertEquals(gaussianHeader(n).size+56L*n,file.length())
        } finally { file.delete() }
    }

    @Test fun recoveryShowsTheLastSavedPhotoInPortrait() {
        val reference = RoomReference(orbitRecording().read(0),90)
        val cue = CameraCue("Match the last photo.",warning=true,stalled=true,reference=reference)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                androidx.compose.foundation.layout.Column {
                    LastRoomPhoto(reference,androidx.compose.ui.Modifier)
                    ScanCoach(ScanMode.ROOM,2,GuideProgress(),cue,true,false,false,false)
                }
            }
        }
        ui.onNodeWithText("Matching last photo").assertExists()
        ui.onNodeWithText("Match the last photo.").assertExists()
        val photo = ui.onNodeWithContentDescription("Last saved room view").assertIsDisplayed()
        val bounds = photo.fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.height > bounds.width)
    }

    @Test fun matchedViewShowsMovementAndEvidence() {
        val reference = RoomReference(orbitRecording().read(0),90)
        val cue = CameraCue("Move 5–10 cm sideways.",warning=true,reference=reference,aligned=true,
            evidence="98% overlap · 53/65 details matched")
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent { ScanCoach(ScanMode.ROOM,82,GuideProgress(),cue,true,false,false,false) }
        }
        ui.onNodeWithText("View matched").assertIsDisplayed()
        ui.onNodeWithText("Matching last photo").assertDoesNotExist()
        ui.onNodeWithText(cue.evidence!!).assertIsDisplayed()
    }

    @Test fun roomCaptureReplayTrainingAndMesh() {
        val root = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.resolve("room-"+System.nanoTime())
        val recording = Recording("Room",true)
        val lens = Lens(72.0,72.0,47.5,35.5)
        val size = listOf(96,72)
        val map = RoomSurvey()
        try {
            repeat(48) { i ->
                val yaw = i*PI/12
                val pitch = if (i<24) 0.0 else if (i<36) .38 else -.38
                val cy = cos(yaw/2)
                val sy = sin(yaw/2)
                val cp = cos(pitch/2)
                val sp = sin(pitch/2)
                val pose = Pose(listOf(cy*sp,sy*cp,-sy*sp,cy*cp),listOf(sin(yaw)*.55,0.0,.55*cos(yaw)-.55))
                val data = SimulatedDepth.Raster(96,72)
                SimulatedRoom.render(lens,pose,data)
                val time = (500000000L*(i+1)).toString()
                val depth = Depth(time,"capture/depth/$i.u16le","capture/confidence/$i.u8",size,"rear")
                val frame = Frame(i+1,0,time,"rear","TRACKING","capture/rgb/$i.png",size,lens,pose,depth)
                val sample = Sample(frame,data.colors,data.mm,data.confidence)
                recording.append(sample)
                map.add(sample)
            }
            val plan = map.at(recording.frames.last().scanFromCameraGL)
            assertEquals(12,plan.directions)
            assertTrue(plan.upper.countOneBits() > 3 && plan.lower.countOneBits() > 3)
            assertTrue(plan.surfaces.any { it.repeated })
            val saved = readScan(saveRecording(root,"walk",recording))
            assertTrue(saved.isRoom && saved.simulatedDepth)
            val replay = Replay(saved).apply { seek(48) }
            assertTrue(replay.points.size > 1000)
            val model = root.resolve("model.ply")
            val result = trainMobile(saved,true,model,3) {}
            assertEquals(result.count,model.inputStream().use { SplatModel.read(it).count })
            assertTrue(result.bestMse <= result.initialMse)
            ui.activityRule.scenario.onActivity { activity ->
                activity.setContent { SplatViewer(android.net.Uri.fromFile(model),root.resolve("walk")) {} }
            }
            ui.waitUntil(15000) { ui.onAllNodesWithText("Inside room").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Inside room").assertIsSelected()
            ui.onNodeWithContentDescription("3D splat view").performTouchInput { swipeLeft() }
            ui.onNode(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.SetProgress)).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(25f) }
            ui.onNodeWithText("View 26 / 48",substring=true).assertExists()
            ui.onNodeWithText("Inside room").performClick().assertIsNotSelected()
            val file = root.resolve("room.zip")
            val triangles = file.outputStream().use { writeRoomMesh(saved,it) }
            ZipFile(file).use { zip ->
                fun text(name: String) = zip.getInputStream(zip.getEntry(name)).bufferedReader().use { it.readText() }
                val obj = text("room.obj")
                assertTrue(triangles > 1000)
                assertEquals(triangles,obj.lineSequence().count { it.startsWith("f ") })
                assertTrue(obj.contains("mtllib room.mtl"))
                val textures = text("room.mtl").lineSequence().filter { it.startsWith("map_Kd ") }.toList()
                assertTrue(textures.size >= 12)
                for (line in textures) assertTrue(zip.getEntry(line.substringAfter(" ")).size > 0)
            }
            android.util.Log.i("SplatLabTest","Room 48 frames, "+plan.directions+" headings, "+
                replay.points.size+" points, "+result.count+" splats, "+triangles+" triangles")
        } finally { root.deleteRecursively() }
    }
}
