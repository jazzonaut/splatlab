package splatlab

import java.io.File
import java.nio.file.Files
import kotlin.test.*

class ReplayTest {
    private lateinit var root: File
    private lateinit var scan: ScanFiles

    @BeforeTest fun setup() {
        root = Files.createTempDirectory("splatlab-test").toFile()
        generateF0(root)
        scan = ScanFiles(root)
    }
    @AfterTest fun cleanup() { root.deleteRecursively() }

    @Test fun deferredReplayIncludesEarlierAndLaterFrames() {
        val recording = Recording("Free")
        recording.append(scan.read(0))
        recording.append(scan.read(1))
        val replay = recording.replay
        assertEquals(2,replay.cursor)
        recording.append(scan.read(2))
        val expected = Replay(scan).also { it.seek(3) }
        assertEquals(3,replay.cursor)
        assertEquals(expected.points.toList(),replay.points.toList())
    }

    @Test fun cameraConvention() {
        val pose = Pose(listOf(.0,.0,.0,1.0), listOf(1.0,.0,.0))
        val lens = Lens(900.0,800.0,160.0,320.0)
        val point = lens.unproject(250,400,2.0,pose)
        assertEquals(Vec(1.2,-.2,-2.0),point)
        assertNull(lens.project(Vec(1.0,.0,1.0),pose))
        for (frame in scan.frames) {
            val camera = frame.scanFromCameraGL
            val l = frame.intrinsicsPx
            val p = l.unproject(30,75,1.6,camera)
            val (u,v) = l.project(p,camera)!!
            assertEquals(30.0,u,.1)
            assertEquals(75.0,v,.1)
        }
    }

    @Test fun knownFacesAndMissingRegion() {
        val replay = Replay(scan)
        replay.seek(4)
        fun checkPoint(x: Double,y: Double,z: Double) = assertTrue(replay.points.any {
            val p = it.position
            kotlin.math.abs(p.x-x)<.001 && kotlin.math.abs(p.y-y)<.001 && kotlin.math.abs(p.z-z)<.001
        }, "Missing ($x,$y,$z)")
        checkPoint(-.6,-.32,.4)
        checkPoint(.6,-.32,.4)
        checkPoint(.0,.0,.24)
        assertFalse(replay.points.any { it.position.x in .05.. .13 && it.position.y in -.29..-.25 })
        val before = replay.points.toList()
        repeat(2) {
            replay.step()
            assertEquals(0,replay.stats.accepted)
            assertEquals(before,replay.points.toList())
        }
        replay.seek(10)
        checkPoint(.26,.0,.0)
        assertEquals(6,replay.points.map { it.rgb }.distinct().size)
    }

    @Test fun deterministicReplayAndExport() {
        val replay = Replay(scan)
        val stepped = Replay(scan)
        replay.seek(10)
        stepped.step()
        assertEquals(500L,stepped.delayMs)
        while (!stepped.finished) stepped.step()
        val expected = replay.points.toList()
        assertEquals(expected,stepped.points.toList())
        val first = exportCloud(root.resolve("one"),scan,replay)
        replay.seek(2)
        assertTrue(replay.points.size < expected.size)
        replay.seek(10)
        assertEquals(expected,replay.points.toList())
        val second = exportCloud(root.resolve("two"),scan,replay)
        assertContentEquals(first.readBytes(),second.readBytes())
        assertEquals(scan.digest(),ScanFiles(root).digest())
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun renderStudio() {
        val replay = Replay(scan)
        replay.seek(10)
        val scene = androidx.compose.ui.ImageComposeScene(1060,740) {
            Studio(replay, "F0") { "Test" }
        }
        try {
            scene.render().use { image ->
                val data = checkNotNull(image.encodeToData())
                data.use { File("build/preview.png").writeBytes(it.bytes) }
            }
            val image = javax.imageio.ImageIO.read(File("build/preview.png"))
            assertTrue((200..800).any { x -> (200..500).any { y ->
                image.getRGB(x,y) and 0xffffff == 0x20c4ad
            } })
        } finally {
            scene.close()
        }
    }

    @Test fun androidSourceMatchesDesktopFilesAtEveryFrame() {
        val generated = Replay(SyntheticScan())
        val recorded = Replay(scan)
        repeat(scan.frames.size) {
            generated.step()
            recorded.step()
            assertEquals(recorded.current, generated.current)
            assertEquals(recorded.stats, generated.stats)
            assertEquals(recorded.points.toList(), generated.points.toList())
        }
        val bytes = java.io.ByteArrayOutputStream()
        writePly(bytes, generated.points)
        assertContentEquals(exportCloud(root.resolve("desktop"), scan, recorded).readBytes(), bytes.toByteArray())
    }

    @Test fun truncatedDepthReportsFrame() {
        root.resolve(scan.frames.first().depth!!.file).writeBytes(byteArrayOf(1))
        val replay = Replay(scan)
        assertContains(assertFailsWith<IllegalArgumentException> { replay.step() }.message!!,"Frame 1")
        assertEquals(0,replay.cursor)
    }

    @Test fun stridedCameraPlanes() {
        val buffer = java.nio.ByteBuffer.allocate(32)
        buffer.position(2)
        buffer.put(17,0x34).put(18,0x12)
        val plane = Raster(buffer,12,3)
        assertEquals(0x1234,plane.depth(1,1))
        assertEquals(0x34,plane.byte(1,1))
        assertEquals(2,buffer.position())
    }

    @Test fun recordingKeyframesAndLimits() {
        val recording = Recording("Object")
        val first = scan.read(0)
        recording.append(first)
        val pose = first.frame.scanFromCameraGL
        val moved = pose.copy(tMeters = listOf(.05,.0,2.0))
        assertFalse(recording.accepts(1_000_000_000L,pose))
        assertFalse(recording.accepts(600_000_000L,moved))
        assertTrue(recording.accepts(1_000_000_000L,moved))
        assertFailsWith<IllegalArgumentException> {
            recording.append(first.copy(frame=first.frame.copy(frameId=2,segment=1)))
        }
        val bounded = Replay(scan,100)
        bounded.seek(10)
        assertEquals(100,bounded.points.size)
    }

    @Test fun androidDatasetImport() {
        val path = System.getenv("SPLATLAB_TEST_DATASET") ?: return
        val imported = Replay(ScanFiles(File(path)))
        imported.seek(imported.source.frames.size)
        val reference = Replay(scan)
        reference.seek(10)
        assertEquals(reference.points.toList(),imported.points.toList())
    }
}
