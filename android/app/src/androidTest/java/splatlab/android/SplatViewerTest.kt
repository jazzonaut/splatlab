package splatlab.android

import android.net.Uri
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Rule
import org.junit.Test

class SplatViewerTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun liveDraftSwitchesToCoverageAndBack() {
        val folder = ui.activity.cacheDir.resolve("object-fixture")
        org.junit.Assume.assumeTrue(folder.resolve("manifest.json").isFile)
        val scan = readScan(folder)
        val samples = scan.frames.indices.map(scan::read)
        val live = splatlab.LivePhotoDraft()
        val draft = (5..samples.size).mapNotNull { n -> live.update(samples.take(n)) {} }
            .lastOrNull { it.latestMatched } ?: error("No photo draft for fixture")
        val mode = splatlab.ScanMode.from(scan.manifest.mode)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                androidx.compose.material3.MaterialTheme(colorScheme=labColors) {
                    androidx.compose.foundation.layout.Column {
                        DraftCard(draft.color,draft,"",androidx.compose.ui.Modifier.width(190.dp))
                        LiveStats(splatlab.CoverageStats(draft.frames,0,0,0,0),splatlab.GuideProgress(),
                            mode,draft,true,androidx.compose.ui.Modifier)
                    }
                }
            }
        }
        ui.onNodeWithText("Gaps").performClick()
        ui.onNodeWithText("visible area revisited",substring=true).assertIsDisplayed()
        ui.onNodeWithContentDescription("3D preview, drag to orbit and pinch to zoom")
            .performTouchInput { swipeLeft() }
        ui.onNodeWithText("Draft").performClick()
    }

    @Test fun pinchAndReset() {
        val file = ui.activity.cacheDir.resolve("viewer-test.ply")
        val fields = "x y z scale_0 scale_1 scale_2 opacity rot_0 rot_1 rot_2 rot_3 f_dc_0 f_dc_1 f_dc_2"
        file.outputStream().use { out ->
            out.write(buildString {
                appendLine("ply")
                appendLine("format binary_little_endian 1.0")
                appendLine("element vertex 1")
                fields.split(" ").forEach { appendLine("property float $it") }
                appendLine("end_header")
            }.toByteArray())
            val row = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN)
            row.asFloatBuffer().put(floatArrayOf(0f,0f,0f,-2f,-2f,-2f,3f,1f,0f,0f,0f,0f,0f,0f))
            out.write(row.array())
        }
        try {
            ui.activityRule.scenario.onActivity { activity ->
                activity.setContent { SplatViewer(Uri.fromFile(file)) {} }
            }
            ui.waitUntil(10000) { ui.onAllNodesWithText("100%").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription("3D splat view").performTouchInput {
                pinch(center * 0.85f,center * 1.15f,center * 0.6f,center * 1.4f)
            }
            ui.onNodeWithText("100%").assertDoesNotExist()
            ui.onNodeWithText("Reset").performClick()
            ui.onNodeWithText("100%").assertExists()
            ui.onNodeWithText("−").performClick()
            ui.onNodeWithText("80%").assertExists()
        } finally {
            file.delete()
        }
    }
}
