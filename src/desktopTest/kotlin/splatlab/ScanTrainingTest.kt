package splatlab

import java.nio.file.Files
import kotlinx.serialization.json.*
import kotlin.test.*

class ScanTrainingTest {
    @Test fun mobileDatasetPreservesCalibrationAndSeparatesValidationDepth() {
        val root = Files.createTempDirectory("mobile-training").toFile()
        try {
            val scan = ScanFiles(generateF1(root))
            fun prepare(name: String) {
                val input = root.resolve(name)
                val count = prepareTraining(scan,input,root.resolve("$name-output"),200) { file,sample ->
                    saveRgb(file,sample.frame,sample.colors)
                }
                assertTrue(count in 32..16384)
                assertContains(input.resolve("args.txt").readText(),"--total-train-iters 200 ")
                for (split in listOf("train","val")) {
                    val frames = Json.parseToJsonElement(input.resolve("transforms_$split.json").readText())
                        .jsonObject.getValue("frames").jsonArray
                    val expected = scan.frames.filterIndexed { i,_ -> (i%5==2) == (split=="val") }
                    assertEquals(expected.size,frames.size)
                    frames.forEachIndexed { index,item ->
                        val frame = expected[index]
                        val json = item.jsonObject
                        val path = json.getValue("file_path").jsonPrimitive.content
                        assertEquals("images/${frame.frameId}.png",path)
                        assertTrue(input.resolve(path).isFile)
                        assertEquals(48.0,json.getValue("cx").jsonPrimitive.double)
                        assertEquals(86.0,json.getValue("fl_y").jsonPrimitive.double)
                        val rows = json.getValue("transform_matrix").jsonArray
                        assertEquals(frame.scanFromCameraGL.tMeters,rows.take(3).map { it.jsonArray[3].jsonPrimitive.double })
                    }
                }
            }
            prepare("original")
            val file = root.resolve("F1").resolve(scan.frames[2].depth!!.file)
            file.writeBytes(ByteArray(file.length().toInt()))
            prepare("changed")
            assertContentEquals(root.resolve("original/seeds.ply").readBytes(),root.resolve("changed/seeds.ply").readBytes())
        } finally {
            root.deleteRecursively()
        }
    }
}
