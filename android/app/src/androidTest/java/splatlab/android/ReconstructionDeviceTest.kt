package splatlab.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import splatlab.SplatModel
import splatlab.orbitRecording

class ReconstructionDeviceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun savedScanTrainsAndReopensInViewer() {
        assumeTrue("Requires the optional x86_64 trainer",NativeTrainer.available)
        runTraining(false)
    }

    @Test fun mobileCpuReconstructsAndReopens() = runTraining(true)

    private fun runTraining(cpu: Boolean) {
        val root = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
        val id = "test-orbit-${System.nanoTime()}"
        val scan = saveRecording(root.resolve("scans"),id,orbitRecording())
        val models = root.resolve("models/$id")
        try {
            ui.activityRule.scenario.recreate()
            ui.onNodeWithText("Scan $id").performScrollTo().performClick()
            ui.waitUntil(10000) { ui.onAllNodesWithText("Build 3D model").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("3 passes").assertDoesNotExist()
            if (cpu) {
                ui.onNodeWithText("Model options").performScrollTo().performClick()
                ui.onNodeWithText("3 passes").performScrollTo().performClick()
            }
            ui.onNodeWithText("Build 3D model").performScrollTo().performClick()
            ui.waitUntil(180000) {
                ui.onAllNodesWithText("View 3D model").fetchSemanticsNodes().isNotEmpty()
            }
            val model = models.listFiles()!!.single()
            val meta = JSONObject(model.resolve("selection.json").readText())
            if (cpu) {
                assertEquals("cpu",meta.getString("engine"))
                assertEquals(3,meta.getInt("totalSteps"))
                assertTrue(meta.getDouble("bestMse") <= meta.getDouble("fixedMse"))
                assertTrue(meta.getDouble("fixedMse") <= meta.getDouble("initialMse"))
            } else {
                assertEquals(200,meta.getInt("totalSteps"))
                assertTrue(meta.getInt("step") in listOf(100,200))
            }
            val count = model.resolve("best.ply").inputStream().use { SplatModel.read(it).count }
            assertEquals(meta.getInt("splats"),count)
            ui.activityRule.scenario.recreate()
            ui.waitUntil(10000) { ui.onAllNodesWithText("View 3D model").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("View 3D model").performScrollTo().performClick()
            ui.waitUntil(10000) { ui.onAllNodesWithText("$count splats").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Reset").assertIsEnabled()
        } finally {
            scan.deleteRecursively()
            models.deleteRecursively()
        }
    }
}
