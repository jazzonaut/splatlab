package splatlab

import java.nio.file.Files
import kotlin.test.*

class MobileTrainingTest {
    @Test fun photosRecoverMetricPlaneWithoutDepth() = recoverPlane(false)
    @Test fun planeSurvivesExposureWhiteBalanceAndNoise() = recoverPlane(true)

    private fun recoverPlane(perturb: Boolean) {
        val scan = Recording("Object")
        val template = orbitRecording()
        val random = kotlin.random.Random(11)
        val texture = IntArray(140*72) { random.nextInt(256)*0x10101 }
        repeat(8) { i ->
            val pose = Pose(listOf(0.0,0.0,0.0,1.0),listOf(i*.04,0.0,0.0))
            val f = template.frames[i].copy(depth=null,scanFromCameraGL=pose,intrinsicsPx=Lens(100.0,100.0,47.5,35.5))
            val colors = IntArray(96*72) { texture[it/96*140+it%96+i*4] }
            if (perturb) for (p in colors.indices) {
                val gray = colors[p] and 255
                fun channel(gain: Double) = (gray*gain + random.nextInt(-5,6) + i*2).toInt().coerceIn(0,255)
                val exposure = .65 + (i%4)*.16
                colors[p] = (channel(exposure+.1) shl 16) or (channel(exposure) shl 8) or channel(exposure-.1)
            }
            scan.append(Sample(f,colors,intArrayOf(),byteArrayOf()))
        }
        val file = Files.createTempFile("photo-scan",".ply").toFile()
        try {
            val preview = LiveReconstruction()
            assertNull(preview.update(List(3,scan::read)) {})
            assertTrue(assertNotNull(preview.update(List(6,scan::read)) {}).count > 500)
            val result = trainMobile(scan,false,file,1) {}
            assertEquals("multi-view-rgb",result.geometry)
            val model = file.inputStream().use { SplatModel.read(it) }
            assertTrue(model.count > 500)
            val correct = (0 until model.count).count { kotlin.math.abs(model.data[it*SplatModel.STRIDE+2]+1) < .1 }
            assertTrue(correct > model.count*.95,"$correct of ${model.count} points near the plane")
        } finally { file.delete() }
    }

    @Test fun sparseDepthAndRgbOnlyViewsProduceReadableModel() {
        val orbit = orbitRecording(2)
        val mixed = Recording("Object")
        for (i in orbit.frames.indices) {
            val sample = orbit.read(i)
            if (i%3 == 0) {
                mixed.append(sample.copy(frame=sample.frame.copy(depth=null),mm=intArrayOf(),confidence=byteArrayOf()))
            } else {
                for (j in sample.confidence.indices) if (j%5 != 0) sample.confidence[j] = 0
                mixed.append(sample)
            }
        }
        val file = Files.createTempFile("mobile",".ply").toFile()
        try {
            val result = trainMobile(mixed,false,file,3) {}
            assertTrue(result.bestMse <= result.fixedMse)
            assertFalse(result.adaptive)
            assertTrue(result.count in 32..8192)
            assertTrue(result.bestMse <= result.initialMse)
            assertTrue(result.pass in 0..3)
            assertEquals(result.count,file.inputStream().use { SplatModel.read(it).count })
            assertTrue(file.inputStream().bufferedReader().use { it.readLinesHeader() }.contains("arcore-raw"))
        } finally { file.delete() }
    }

    @Test fun liveModelUpdatesWithoutChangingPriorSnapshots() {
        val orbit = orbitRecording()
        val preview = LiveReconstruction()
        val first = assertNotNull(preview.update(List(1,orbit::read)) {})
        val saved = first.data.copyOf()
        val next = assertNotNull(preview.update(List(8,orbit::read)) {})
        assertTrue(next.count > first.count)
        assertContentEquals(saved,first.data)
        assertSame(next,preview.update(List(8,orbit::read)) {})
        assertTrue(next.data.all { it.isFinite() })
        assertTrue((0 until next.count).map { next.data[it*16+3] }.distinct().size > 1)
    }

    @Test fun previewMatchesBestSavedModel() {
        val file = Files.createTempFile("adaptive",".ply").toFile()
        try {
            var best: SplatModel? = null
            val result = trainMobile(orbitRecording(2),true,file,3,preview={ best = it }) {}
            assertTrue(result.adaptive && result.bestMse < result.fixedMse)
            assertTrue(result.bestMse <= result.fixedMse)
            assertEquals(result.adaptive,result.bestMse < result.fixedMse)
            val saved = file.inputStream().use { SplatModel.read(it) }
            val live = assertNotNull(best)
            assertEquals(saved.count,live.count)
            assertTrue(saved.data.indices.all { kotlin.math.abs(saved.data[it]-live.data[it]) < 1e-5f })
        } finally { file.delete() }
    }

    private fun java.io.BufferedReader.readLinesHeader() = lineSequence().take(3).joinToString()

    @Test fun rejectsStationaryPhotosAndTooFewViews() {
        val orbit = orbitRecording()
        val recording = Recording("Free")
        val file = Files.createTempFile("missing",".ply").toFile()
        try {
            for (i in 0..3) {
                val s = orbit.read(i)
                recording.append(s.copy(frame=s.frame.copy(depth=null,scanFromCameraGL=orbit.frames.first().scanFromCameraGL),mm=intArrayOf(),confidence=byteArrayOf()))
                assertFailsWith<IllegalArgumentException> { trainMobile(recording,false,file,3) {} }
            }
            assertEquals(0L,file.length())
        } finally { file.delete() }
    }
}
