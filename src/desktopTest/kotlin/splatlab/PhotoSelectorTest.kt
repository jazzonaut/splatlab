package splatlab

import java.io.File
import kotlin.math.*
import javax.imageio.ImageIO
import kotlin.test.*

class PhotoSelectorTest {
    @Test fun roomRecoveryCanReconnectWithoutRepeatingAnOlderView() {
        val gate = PhotoSelector(ScanMode.ROOM)
        for (x in listOf(0,40,80)) {
            assertNull(gate.evaluate(sample(x,true)).hint)
            gate.commit()
        }
        assertTrue(gate.evaluate(sample(-12,true)).insufficientOverlap)
        assertNotNull(gate.evaluate(sample(-12,true,seed=52),recovering=true).issue)
        assertEquals(PhotoIssue.MOTION,gate.evaluate(sample(0,true),recovering=true).issue)
        val shifted = sample(0,true)
        shifted.mm.fill(800)
        val automatic = shifted.copy(frame=shifted.frame.copy(depth=shifted.frame.depth!!.copy(source="arcore-automatic")))
        val match = gate.evaluate(automatic,recovering=true)
        assertEquals(PhotoIssue.MOTION,match.issue)
        assertEquals(2,match.earlier)
        assertTrue(match.depthOverlap!! < 65)
        val result = gate.evaluate(sample(-24,true),recovering=true)
        assertEquals(2,result.earlier)
        assertNull(result.issue)
        assertTrue(result.overlap!! >= 65)
        gate.commit()
        assertNull(gate.evaluate(sample(-36,true)).issue)
    }

    @Test fun roomCanVerifyOverlapWhenAutomaticDepthShifts() {
        fun automatic(x: Int, mm: Int, seed: Int = 0): Sample {
            val s = sample(x,true,seed=seed)
            s.mm.fill(mm)
            return s.copy(frame=s.frame.copy(depth=s.frame.depth!!.copy(source="arcore-automatic")))
        }
        val selector = PhotoSelector(ScanMode.ROOM)
        assertNull(selector.evaluate(automatic(0,1000)).issue)
        selector.commit()
        // A newly estimated wall depth must not hide an unrelated image,
        // a duplicate or a real jump across the room.
        assertNotNull(selector.evaluate(automatic(28,800,41)).issue)
        assertNotNull(selector.evaluate(automatic(0,800)).issue)
        assertTrue(selector.evaluate(automatic(80,800)).insufficientOverlap)
        val view = selector.evaluate(automatic(28,800),early=true)
        assertNull(view.hint,view.toString())
        assertFalse(view.waitForMotion)
        assertTrue(view.depthOverlap!! < 65)
        assertTrue(view.overlap!! >= 65)
        selector.commit()
        val next = selector.evaluate(automatic(56,1000))
        assertNull(next.hint,next.toString())
        assertTrue(next.overlap!! >= 65)
        for (mode in ScanMode.entries.filter { it != ScanMode.ROOM }) {
            val other = PhotoSelector(mode)
            other.evaluate(automatic(0,1000))
            other.commit()
            assertTrue(other.evaluate(automatic(28,800)).insufficientOverlap)
        }
    }

    @Test fun neverCommitAReferenceThatCanOnlyMatchInOneRegion() {
        val selector = PhotoSelector(ScanMode.ROOM)
        val concentrated = sample(0,false)
        // Four tiles, but all four belong to the same matching region.
        for (i in concentrated.colors.indices) {
            if (i%160 !in 38..57 || i/160 !in 30..43) concentrated.colors[i] = 0x777777
        }
        assertEquals(PhotoIssue.DETAIL,selector.evaluate(concentrated).issue)
        assertNull(selector.evaluate(sample(0,false)).hint)
        selector.commit()
        assertEquals(PhotoIssue.DETAIL,selector.evaluate(concentrated).issue)
        assertNull(selector.evaluate(sample(10,false)).hint)
    }

    @Test fun isolatedDimPixelsDoNotBecomeAnUnmatchableReference() {
        val s = sample(0,false)
        s.colors.fill(0x505050)
        for (y in 10..90 step 20) for (x in 10..150 step 20) s.colors[y*160+x] = 0x595959
        assertEquals(PhotoIssue.DETAIL,PhotoSelector(ScanMode.ROOM).evaluate(s).issue)
    }

    // Independent sensor noise over a translated low-contrast mosaic.
    private fun dim(dx: Int, amplitude: Int, noise: Int, seed: Int, depth: Boolean = true,
                    brightness: Int = 42): Sample {
        val s = sample(dx,depth)
        val random = kotlin.random.Random(seed)
        val tiles = kotlin.random.Random(35)
        val pattern = IntArray(64*25) { if (tiles.nextBoolean()) amplitude else -amplitude }
        for (i in s.colors.indices) {
            val tile = (i/160/4)*64+(i%160+dx)/4
            val v = brightness+pattern[tile]+random.nextInt(-noise,noise+1)
            s.colors[i] = v*0x10101
        }
        return s
    }

    @Test fun weakEdgesSurviveDimmingButFlatNoiseIsNotDetail() {
        for (depth in listOf(false,true)) {
            val gate = PhotoSelector(ScanMode.PARTIAL)
            assertEquals(PhotoIssue.DETAIL,gate.evaluate(dim(0,0,4,0,depth)).issue)
            assertEquals(PhotoIssue.DETAIL,gate.evaluate(dim(0,0,14,0,depth)).issue)
            assertNull(gate.evaluate(dim(0,40,0,1,depth,brightness=102)).hint)
            gate.commit()
            val dark = gate.evaluate(dim(8,5,1,2,depth))
            assertNull(dark.hint,dark.toString())
            gate.commit()
            assertNull(gate.evaluate(dim(16,5,1,3,depth)).hint)
        }
    }

    @Test fun changingGainPreservesCropFocusAndRealBlurIsStillRejected() {
        val crop = CaptureQuality()
        repeat(2) { assertNull(crop.check(dim(it,40,0,1,brightness=102))) }
        assertNull(crop.check(dim(8,5,0,2)))
        val gate = PhotoSelector(ScanMode.ROOM)
        assertNull(gate.evaluate(sample(0,true)).issue)
        gate.commit()
        assertEquals(PhotoIssue.BLUR,gate.evaluate(sample(8,true,blur=true)).issue)
        assertEquals(PhotoIssue.DETAIL,gate.evaluate(sample(8,true,gain=0.0,bias=100)).issue)
    }

    @Test fun sustainedNoiseCanRecoverWithoutAdvancingPastABadPhoto() {
        val gate = PhotoSelector(ScanMode.PARTIAL)
        assertNull(gate.evaluate(dim(0,12,14,1)).hint)
        gate.commit()
        val first = gate.evaluate(dim(8,12,14,2))
        assertEquals(PhotoIssue.MATCHES,first.issue,first.toString())
        val second = gate.evaluate(dim(9,12,14,3))
        assertTrue(second.recovered,second.toString())
        assertNull(second.hint)
        assertTrue(second.overlap!! >= 65 && second.matches >= max(6,ceil(second.probes*.28).toInt()))
        gate.commit()
        repeat(3) {
            val unrelated = gate.evaluate(sample(20,true,seed=it+51))
            assertEquals(PhotoIssue.MATCHES,unrelated.issue)
            assertEquals(it > 0,unrelated.retrace)
        }
        assertTrue(gate.evaluate(dim(85,12,10,4)).insufficientOverlap)
        assertNull(gate.evaluate(dim(18,12,0,5)).hint)
    }

    @Test fun slowExposureWaitsBrieflyForAPauseAndAlwaysTimesOut() {
        val timing = ExposureTiming(true)
        fun defer(ms: Long, x: Int) = timing.defer(ms*1_000_000L,sample(x,true).frame.scanFromCameraGL,true)
        assertFalse(defer(0,0))
        timing.update(25_000_000L)
        assertTrue(defer(50,0))
        assertTrue(defer(100,2))
        assertFalse(defer(150,2))
        timing.update(18_000_000L)
        assertTrue(defer(200,4))
        assertTrue(defer(300,8))
        assertFalse(defer(400,12))
        timing.update(0)
        assertFalse(defer(450,17))
        timing.update(18_000_000L)
        assertFalse(timing.slow)
        timing.update(30_000_000L)
        val pose = sample(0,false).frame.scanFromCameraGL
        assertFalse(timing.defer(500_000_000L,pose,false))
        val turn = pose.copy(qxyzw=listOf(0.0,sin(.03),0.0,cos(.03)))
        assertTrue(timing.defer(550_000_000L,turn,true))
        assertFalse(timing.defer(600_000_000L,turn,true))
        timing.reset()
        assertTrue(timing.defer(650_000_000L,turn,true))
    }

    private fun sample(dx: Int, depth: Boolean, seed: Int = 0, gain: Double = 1.0,
                       bias: Int = 0, blur: Boolean = false): Sample {
        val w = 160
        val h = 100
        val pose = Pose(listOf(0.0,0.0,0.0,1.0),listOf(dx*.01,0.0,0.0))
        val size = listOf(w,h)
        val frame = Frame(1,0,"1","cam","TRACKING","",size,Lens(100.0,100.0,80.0,50.0),
            pose,if (depth) Depth("1","","",size,"") else null)
        fun texture(x: Int,y: Int): Int {
            val n = (x*17131+y*83177+seed)*1640531527
            return 25+(((n xor (n ushr 11))*1566083941 ushr 16) % 170)
        }
        val colors = IntArray(w*h) {
            val x = it%w+dx
            val y = it/w
            val l = if (blur) (-3..3).sumOf { j -> (-3..3).sumOf { k -> texture(x+k,y+j) } }/49
                else texture(x,y)
            val v = (gain*l+bias).toInt().coerceIn(0,255)
            (255 shl 24) or (v*0x10101)
        }
        val count = if (depth) w*h else 0
        return Sample(frame,colors,IntArray(count) { 1000 },ByteArray(count) { -1 })
    }

    @Test fun allModesKeepTheLastGoodViewAcrossRejectionAndRelighting() {
        for (mode in ScanMode.entries) for (depth in listOf(true,false)) {
            val gate = PhotoSelector(mode)
            assertNotNull(gate.evaluate(sample(0,depth,gain=0.0)).hint)
            assertNotNull(gate.evaluate(sample(0,depth,bias=255)).hint)
            assertNull(gate.evaluate(sample(0,depth)).hint)
            gate.commit()
            assertNotNull(gate.evaluate(sample(0,depth)).hint)
            assertNotNull(gate.evaluate(sample(12,depth,blur=true)).hint)
            assertNotNull(gate.evaluate(sample(20,depth,seed=19)).hint)
            assertTrue(gate.evaluate(sample(80,depth)).insufficientOverlap)
            assertTrue(gate.evaluate(sample(8,depth),early=true).waitForMotion)
            val middle = gate.evaluate(sample(36,depth,gain=.7,bias=30),early=true)
            assertNull(middle.hint,"$mode $depth $middle")
            assertFalse(middle.waitForMotion)
            assertTrue(middle.overlap!! in 72..82)
            gate.commit()
            assertNull(gate.evaluate(sample(72,depth)).hint)
        }
    }

    @Test fun roomAndObjectCanSaveIntermediateViews() {
        val a = sample(0,true).frame.scanFromCameraGL
        val b = sample(5,true).frame.scanFromCameraGL
        for (mode in listOf(ScanMode.ROOM,ScanMode.PARTIAL,ScanMode.FULL)) {
            val guide = ScanGuide(mode)
            guide.captured(ViewDirection(0.0,0.0))
            val v = ViewDirection(if (mode == ScanMode.FULL) 6.0 else 0.0,0.0)
            assertFalse(guide.wants(a,b,v))
            assertTrue(guide.canBridge(a,b,v))
        }
    }

    @Test fun aSmallSelectionMustMatchEvenWithAStableBackground() {
        fun selected(dx: Int, replace: Boolean = false): Sample {
            val s = sample(dx,true)
            val unrelated = sample(dx,true,seed=59)
            for (p in s.mm.indices) {
                if (p%160+dx !in 66..95 || p/160 !in 38..61) s.mm[p] = 0
                else if (replace) s.colors[p] = unrelated.colors[p]
            }
            return s.copy(frame=s.frame.copy(objectCrop=true))
        }
        val gate = PhotoSelector(ScanMode.FULL)
        assertNull(gate.evaluate(selected(0)).hint)
        gate.commit()
        assertNotNull(gate.evaluate(selected(8,true)).hint)
        assertNull(gate.evaluate(selected(8)).hint)
    }

    @Test fun verifyEarlyTimingAndReservedHeadingSlots() {
        val scan = Recording(ScanMode.FULL.title)
        scan.append(sample(0,true))
        val moved = sample(10,true).frame.scanFromCameraGL
        assertFalse(scan.accepts(180_000_000,moved,allowEarly=true))
        assertTrue(scan.accepts(220_000_000,moved,allowEarly=true))
        assertFalse(scan.accepts(220_000_000,moved))
        val guide = ScanGuide(ScanMode.FULL)
        val start = ViewDirection(0.0,0.0)
        val intermediate = ViewDirection(6.0,0.0)
        guide.captured(start)
        repeat(8) { guide.captured(if (it%2 == 0) intermediate else start) }
        val pose = scan.frames.first().scanFromCameraGL
        assertFalse(guide.canBridge(pose,moved,intermediate))
        assertFalse(guide.wants(pose,moved,ViewDirection(0.0,20.0)))
        assertTrue(guide.wants(pose,moved,ViewDirection(15.0,0.0)))
    }

    @Test fun continuousRoomTurnTakesEarlierViewsOnTheShortImageAxis() {
        val selector = PhotoSelector(ScanMode.ROOM)
        val guide = ScanGuide(ScanMode.ROOM)
        val scan = Recording("Room")
        val lens = Lens(118.0,118.0,80.0,45.0)
        val accepted = mutableListOf<Int>()
        for (degrees in 0..36 step 2) {
            val angle = degrees*PI/180
            // Yaw around the room with the phone rolled 90 degrees (portrait).
            val s = sin(angle/2)/sqrt(2.0)
            val c = cos(angle/2)/sqrt(2.0)
            val pose = Pose(listOf(s,s,c,c),listOf(0.0,0.0,0.0))
            val time = degrees*50_000_000L
            if (!scan.accepts(time,pose,allowEarly=true)) continue
            val view = ViewDirection(degrees.toDouble(),0.0)
            val last = scan.frames.lastOrNull()?.scanFromCameraGL
            val normal = guide.wants(last,pose,view)
            if (!normal && !guide.canBridge(last!!,pose,view)) continue
            val raster = SimulatedDepth.Raster(160,90)
            SimulatedRoom.render(lens,pose,raster)
            val size = listOf(160,90)
            val frame = Frame(scan.frames.size+1,0,time.toString(),"cam","TRACKING","",size,lens,pose,
                Depth(time.toString(),"","",size,""))
            val candidate = Sample(frame,raster.colors,raster.mm,raster.confidence)
            val result = selector.evaluate(candidate,!normal)
            if (result.hint != null || result.waitForMotion) continue
            if (last != null) assertTrue(result.overlap!! >= 65)
            scan.append(candidate)
            guide.captured(view)
            selector.commit()
            accepted.add(degrees)
        }
        assertTrue(accepted.last() >= 28,"Saved at $accepted")
        assertTrue(accepted.zipWithNext().all { (a,b) -> b-a < 14 },"Saved at $accepted")
    }

    @Test fun zoomedTapRoundTripsInPortraitAndLandscape() {
        for (extent in listOf(1080,1920,943)) for (zoom in listOf(1f,1.5f,2.38f,3f)) {
            val center = extent/2f
            for (tap in listOf(0f,31f,center,extent-1f)) {
                val source = zoomCoordinate(tap,center,1f/zoom)
                assertTrue(source in 0f..extent.toFloat())
                assertEquals(tap,zoomCoordinate(source,center,zoom),.001f)
            }
        }
    }

    @Test fun roomChecksShortTurnsBeforeLosingOverlap() {
        val scan = Recording("Room")
        val start = sample(0,true)
        scan.append(start)
        val half = 1.75*PI/180
        val pose = start.frame.scanFromCameraGL.copy(qxyzw=listOf(0.0,sin(half),0.0,cos(half)))
        val guide = ScanGuide(ScanMode.ROOM)
        guide.captured(ViewDirection(0.0,0.0))
        assertTrue(scan.accepts(300_000_000L,pose,allowEarly=true))
        assertTrue(guide.canBridge(start.frame.scanFromCameraGL,pose,ViewDirection(3.5,0.0)))
        assertFalse(scan.accepts(300_000_000L,pose))
    }

    @Test fun archivedPairs() {
        val root = System.getenv("SPLATLAB_OVERLAP_SCANS")?.let(::File) ?: return
        for (dir in root.listFiles()!!.filter { it.resolve("manifest.json").isFile }) {
            val scan = ScanDirectory(dir) { file,w,h -> ImageIO.read(file).getRGB(0,0,w,h,null,0,w) }
            val mode = ScanMode.from(scan.manifest.mode)
            val samples = scan.frames.indices.map(scan::read)
            val report = File("build/overlap-${scan.manifest.scanId}.csv")
            val rows = mutableListOf("previous,current,estimated_overlap_percent,matched_patches,probes,decision")
            for (i in 1 until samples.size) {
                val selector = PhotoSelector(mode)
                val first = selector.evaluate(samples[i-1])
                if (first.hint != null) {
                    rows.add("$i,${i+1},,,,Reference rejected")
                    continue
                }
                selector.commit()
                val result = selector.evaluate(samples[i])
                val verdict = result.hint ?: "Accept"
                rows.add("$i,${i+1},${result.overlap ?: ""},${result.matches},${result.probes},\"$verdict\"")
                if (result.hint == null) {
                    assertTrue(result.overlap!! >= 65)
                    assertTrue(result.matches >= 4)
                }
            }
            report.writeText(rows.joinToString("\n"))
        }
    }
}
