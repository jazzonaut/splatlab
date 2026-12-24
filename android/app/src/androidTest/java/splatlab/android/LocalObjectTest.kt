package splatlab.android

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import splatlab.SplatModel
import splatlab.buildModel
import splatlab.BuildQuality

/** Opt in with an unpacked dataset in the debug application's cache. */
class LocalObjectTest {
    @Test fun reconstructPrivateFixture() {
        val root = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val config = InstrumentationRegistry.getArguments()
        val folder = root.resolve(if (config.getString("fixture") == "room") "room-fixture" else "object-fixture")
        assumeTrue(folder.resolve("manifest.json").isFile)
        val scan = readScan(folder)
        val file = root.resolve("fixture-result.ply")
        try {
            val preset = BuildQuality.valueOf(config.getString("quality") ?: "QUICK")
            val result = buildModel(scan,file,preset) {}
            val model = file.inputStream().use { SplatModel.read(it) }
            assertEquals(result.count,model.count)
            assertTrue(result.bestMse <= result.initialMse)
            assertTrue(model.data.all { it.isFinite() })
            android.util.Log.i("SplatLabTest",result.toString())
        } finally { file.delete() }
    }
}
