package splatlab

import java.io.File
import javax.imageio.ImageIO
import kotlin.test.*

/** Optional private regression fixture. Point SPLATLAB_TEST_SCAN at an unpacked dataset. */
class LocalScanTest {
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
