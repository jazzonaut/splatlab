package splatlab

import java.io.File
import javax.imageio.ImageIO
import kotlin.test.*

/** Optional private regression fixture. Point SPLATLAB_TEST_SCAN at an unpacked dataset. */
class LocalScanTest {
    @Test fun replayPhoneScans() {
        val root = System.getenv("SPLATLAB_PHONE_SCANS")?.let(::File) ?: return
        val scans = root.listFiles()!!.filter { it.resolve("manifest.json").isFile }
        assertTrue(scans.isNotEmpty())
        for (dir in scans) {
            val scan = ScanDirectory(dir) { file,w,h -> ImageIO.read(file).getRGB(0,0,w,h,null,0,w) }
            val output = File("build/local-scan").apply { mkdirs() }
            val file = output.resolve("${dir.name}.ply")
            val result = trainMobile(scan,false,file,3) {}
            println("${dir.name} $result")
            result.stereo?.let { stats ->
                val held = if (scan.isRoom && scan.frames.size > 40) List(8) { (2*it+1)*scan.frames.size/16 }
                    else mobileHoldout(scan.frames).toList()
                assertFalse(stats.cameras.any { camera -> held.any { scan.frames[it].frameId == camera.frameId } })
                assertTrue(stats.afterPx <= stats.beforePx)
                output.resolve("${dir.name}-poses.csv").writeText(stats.poseCsv())
            }
            val model = file.inputStream().use { SplatModel.read(it) }
            assertEquals(result.count,model.count)
            assertTrue(result.bestMse <= result.initialMse)
            val reference = root.resolve("${scan.manifest.scanId}-model.ply")
            if (reference.isFile) {
                val old = reference.inputStream().use { SplatModel.read(it) }
                val views = if (scan.isRoom && scan.frames.size > 40) List(8) { (2*it+1)*scan.frames.size/16 }
                    else mobileHoldout(scan.frames).toList()
                for (i in views) {
                    val sample = scan.read(i)
                    val (w,h) = sample.frame.imageSize
                    val image = java.awt.image.BufferedImage(w*3,h,java.awt.image.BufferedImage.TYPE_INT_RGB)
                    image.setRGB(0,0,w,h,sample.colors,0,w)
                    for ((col,m) in listOf(old,model).withIndex()) {
                        val d = m.data
                        val points = List(m.count) { j -> Vec(d[16*j].toDouble(),d[16*j+1].toDouble(),d[16*j+2].toDouble()) }
                        val render = GaussianBaseline(points).resized(DoubleArray(m.count) { d[16*it+3].toDouble() })
                        for (j in points.indices) render.initialize(j,d[16*j+12].toDouble(),d[16*j+13].toDouble(),d[16*j+14].toDouble())
                        val rgb = render.render(sample.frame)
                        var error = 0.0
                        for (p in sample.colors.indices) {
                            var color = 0
                            for (c in 0..2) {
                                val value = rgb[3*p+c]
                                val diff = value - (sample.colors[p] shr (16-8*c) and 255)/255.0
                                error += diff*diff
                                color = (color shl 8) or (255*value).toInt().coerceIn(0,255)
                            }
                            image.setRGB((col+1)*w+p%w,p/w,color)
                        }
                        if (scan.isRoom) println("frame=$i model=$col mse=${error/rgb.size}")
                    }
                    ImageIO.write(image,"png",output.resolve("${dir.name}-$i.png"))
                }
            }
            if (scan.isRoom) {
                val faces = output.resolve("${dir.name}.zip").outputStream().use { writeRoomMesh(scan,it) }
                println("faces=$faces")
                assertTrue(faces > 0)
            }
        }
    }

    @Test fun reconstructLocalDataset() {
        val path = System.getenv("SPLATLAB_TEST_SCAN") ?: return
        val scan = ScanDirectory(File(path)) { file,w,h ->
            ImageIO.read(file).getRGB(0,0,w,h,null,0,w)
        }
        val output = File("build/local-scan").apply { mkdirs() }
        val live = LivePhotoDraft()
        val samples = scan.frames.indices.map(scan::read)
        for (n in 5..samples.size) {
            val draft = live.update(samples.take(n)) {}
            if (draft != null) {
                assertTrue(draft.confirmed <= draft.visible && draft.visible <= draft.cells)
                println("draft "+n+" matched="+draft.matched+" revisited="+draft.percent+" spread="+draft.spread+
                    " advice="+draft.advice(ScanMode.PARTIAL,GuideProgress()))
            }
        }
        for (clean in listOf(false,true)) {
            val file = output.resolve(if (clean) "clean.ply" else "box.ply")
            val result = trainMobile(scan,false,file,3,cleanup=clean) {}
            println("cleanup=$clean $result")
            val model = file.inputStream().use { SplatModel.read(it) }
            assertEquals(result.count,model.count)
            assertTrue(result.bestMse <= result.initialMse)
            assertTrue(model.data.all { it.isFinite() })
        }
    }
}
