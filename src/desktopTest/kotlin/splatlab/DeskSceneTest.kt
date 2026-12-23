package splatlab

import java.nio.file.Files
import java.util.zip.ZipFile
import javax.imageio.ImageIO
import kotlin.test.*
import kotlinx.serialization.json.*

class DeskSceneTest {
    @Test fun depthTracksVisibleSurfacesAndBackgroundClears() {
        val raster = SimulatedDepth.Raster(1,1)
        val front = orbitPose(0,0)
        DeskScene.render(Lens(258.0,258.0,0.0,0.0),front,raster)
        assertEquals(1320,raster.mm.single()) // front edge of the wooden top
        assertNotEquals(0,raster.colors.single())
        DeskScene.render(Lens(1324.0,1324.0,-273.0,-192.0),front,raster)
        assertEquals(1324,raster.mm.single()) // brass handle in front of the drawer
        assertEquals(255,raster.confidence.single().toInt() and 255)
        DeskScene.render(Lens(258.0,258.0,0.0,200.0),front,raster)
        assertEquals(0,raster.mm.single())
        assertEquals(0,raster.confidence.single().toInt())
        assertEquals(0,raster.colors.single())
    }

    @Test fun deskArchiveUsesTheSameCameraSplitAndItsOwnImagesAndSeeds() {
        val root = Files.createTempDirectory("splatlab-desk").toFile()
        try {
            val scan = ScanFiles(generateF1(root))
            val output = root.resolve("desk")
            writeDeskTrial(scan,output,8)
            assertEquals("desk",output.resolve("scene.txt").readText())
            ZipFile(output.resolve("brush-desk.zip")).use { zip ->
                fun bytes(path: String) = zip.getInputStream(zip.getEntry(path)).use { it.readBytes() }
                val args = bytes("args.txt").decodeToString()
                assertContains(args,"--total-train-iters 8 ")
                assertContains(args,"/brush-desk-hd/")
                val header = bytes("seeds.ply").toString(Charsets.ISO_8859_1).substringBefore("end_header")
                assertContains(header,"element vertex 5459\n")
                assertFalse(header.contains(SimulatedDepth.SOURCE))
                fun paths(split: String) = Json.parseToJsonElement(bytes("transforms_$split.json").decodeToString())
                    .jsonObject.getValue("frames").jsonArray.map { it.jsonObject.getValue("file_path").jsonPrimitive.content }
                val training = paths("train")
                val validation = paths("val")
                assertEquals(114,training.size)
                assertEquals(6,validation.size)
                assertEquals(120,(training+validation).distinct().size)
                val image = ImageIO.read(bytes("capture/rgb/8.png").inputStream())
                assertEquals(288,image.width)
                assertEquals(216,image.height)
                val expected = SimulatedDepth.Raster(288,216)
                DeskScene.render(Lens(258.0,258.0,143.5,107.5),orbitPose(0,0),expected)
                for (i in expected.colors.indices step 103) {
                    assertEquals(expected.colors[i] and 0xffffff,image.getRGB(i%288,i/288) and 0xffffff)
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
