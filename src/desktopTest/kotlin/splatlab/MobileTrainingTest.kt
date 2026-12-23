package splatlab

import java.nio.file.Files
import kotlin.test.*

class MobileTrainingTest {
    @Test fun photosRecoverMetricPlaneWithoutDepth() {
        val scan = Recording("Object")
        val template = orbitRecording()
        val random = kotlin.random.Random(11)
        val texture = IntArray(140*72) { random.nextInt(256)*0x10101 }
        repeat(8) { i ->
            val pose = Pose(listOf(0.0,0.0,0.0,1.0),listOf(i*.04,0.0,0.0))
            val f = template.frames[i].copy(depth=null,scanFromCameraGL=pose,intrinsicsPx=Lens(100.0,100.0,47.5,35.5))
            val colors = IntArray(96*72) { texture[it/96*140+it%96+i*4] }
            scan.append(Sample(f,colors,intArrayOf(),byteArrayOf()))
        }
        val file = Files.createTempFile("photo-scan",".ply").toFile()
        try {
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
            assertTrue(result.count in 32..8192)
            assertTrue(result.bestMse <= result.initialMse)
            assertTrue(result.pass in 0..3)
            assertEquals(result.count,file.inputStream().use { SplatModel.read(it).count })
            assertTrue(file.inputStream().bufferedReader().use { it.readLinesHeader() }.contains("arcore-raw"))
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
