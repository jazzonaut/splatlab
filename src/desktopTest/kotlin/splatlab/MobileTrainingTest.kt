package splatlab

import java.nio.file.Files
import kotlin.test.*

class MobileTrainingTest {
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

    @Test fun rejectsMissingDepthAndTooFewViews() {
        val orbit = orbitRecording()
        val recording = Recording("Free")
        val file = Files.createTempFile("missing",".ply").toFile()
        try {
            for (i in 0..3) {
                val s = orbit.read(i)
                recording.append(s.copy(frame=s.frame.copy(depth=null),mm=intArrayOf(),confidence=byteArrayOf()))
                assertFailsWith<IllegalArgumentException> { trainMobile(recording,false,file,3) {} }
            }
            assertEquals(0L,file.length())
        } finally { file.delete() }
    }
}
