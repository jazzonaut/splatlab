package splatlab

import java.nio.file.Files
import kotlin.test.*

class ObjectBoxTest {
    private val pose = Pose(listOf(0.0,0.0,0.0,1.0),listOf(0.0,0.0,0.0))
    private val up = Vec(0.0,1.0,0.0)
    private val hit = Vec(0.0,0.0,-1.24)

    @Test fun tapIgnoresHolesAndOutliers() {
        val depth = intArrayOf(0,0,500,502,3300,501,200,0,0)
        val q = ByteArray(9) { -1 }
        q[6] = 12
        assertEquals(502,tapDepth(0,0,3,3,depth,q))
        assertNull(tapDepth(-1,1,3,3,depth,q))
        assertNull(tapDepth(1,1,3,3,depth,ByteArray(9)))
    }

    @Test fun rejectAmbiguousTap() {
        val depth = IntArray(25) { 800 }
        val quality = ByteArray(25) { -1 }
        for (center in listOf(0,320,1300)) {
            depth[12] = center
            assertNull(reliableHitDepth(2,2,5,5,depth,quality))
        }
        depth[12] = 805
        assertEquals(800,reliableHitDepth(2,2,5,5,depth,quality))
    }

    @Test fun denseSelectionSeparatesLayersAndUnionsTaps() {
        val lens = Lens(100.0,100.0,9.5,4.5)
        val depth = IntArray(200) { if (it%20 < 10) 1000 else 1150 }
        val quality = ByteArray(200) { -1 }
        val a = ObjectBox.place(Vec(-.05,0.0,-1.0),pose,up,40,null)
        val b = ObjectBox.place(Vec(.0575,0.0,-1.15),pose,up,40,null)
        val mask = SelectionMask()
        mask.update(listOf(a),pose,lens,20,depth,quality,true)
        assertEquals(100,mask.count)
        assertTrue(mask.kept[0])
        assertFalse(mask.kept[19])
        mask.update(listOf(a,b),pose,lens,20,depth,quality,true)
        assertEquals(200,mask.count)
        mask.update(listOf(a),pose,lens,20,depth,quality,false)
        assertEquals(200,mask.count)
    }

    @Test fun fullPhotoSurvivesDepthSelection() {
        val s = orbitRecording().read(7)
        val rgb = IntArray(s.colors.size) { it+1 }
        val original = rgb.copyOf()
        val shot = s.copy(frame=s.frame.copy(fullColor=true),colors=rgb)
        val box = ObjectBox.place(hit,pose,up,30,null)
        val selected = assertNotNull(shot.keepObjects(listOf(box)))
        assertTrue(selected.mm.any { it == 0 })
        assertContentEquals(original,selected.colors)
    }

    @Test fun supportPlaneAndResize() {
        val box = ObjectBox.place(hit,pose,up,18,-.055)
        assertTrue(box.trimmed)
        val behind = hit+Vec(0.0,0.0,-.12)
        assertTrue(box.contains(behind))
        assertFalse(box.toggleDepth().contains(behind))
        assertTrue(box.toggleDepth().resized(16).contains(hit))
        assertTrue(box.contains(hit))
        assertFalse(box.contains(hit+Vec(0.0,-.055,0.0)))
        val handle = hit+Vec(.11,0.0,0.0)
        assertFalse(box.contains(handle))
        assertTrue(box.resized(24).contains(handle))
        assertEquals(6,box.resized(1).widthCm)
        assertEquals(200,box.resized(400).widthCm)
    }

    @Test fun multipleBoxesAndEmptyFrames() {
        val box = ObjectBox.place(hit,pose,up,30,null)
        val other = ObjectBox.place(Vec(.36,-.2,-1.11),pose,up,28,null)
        val source = orbitRecording()
        val single = source.read(7).keepObjects(listOf(box))!!
        val both = orbitRecording().read(7).keepObjects(listOf(box,other))!!
        assertTrue(both.mm.count { it > 0 } > single.mm.count { it > 0 })
        assertNull(source.read(6).keepObjects(listOf(ObjectBox.place(Vec(8.0,0.0,-2.0),pose,up,20,null))))
        assertSame(single,single.keepObjects(emptyList()))
    }

    @Test fun cropSurvivesChangingPosesAndTraining() {
        val source = orbitRecording()
        val box = ObjectBox.place(hit,pose,up,40,null)
        val scan = Recording("Partial object",true)
        for (i in source.frames.indices) {
            val sample = assertNotNull(source.read(i).keepObjects(listOf(box)))
            assertTrue(sample.frame.objectCrop)
            for (p in sample.mm.indices) if (sample.mm[p] == 0) {
                assertEquals(0,sample.confidence[p].toInt())
                assertEquals(0,sample.colors[p] and 0xffffff)
            }
            scan.append(sample)
        }
        assertTrue(scan.replay.points.size > 100)
        assertTrue(scan.replay.points.all { box.contains(it.position) })
        val file = Files.createTempFile("box",".ply").toFile()
        try {
            val live = assertNotNull(LiveReconstruction().update(List(5,scan::read)) {})
            val result = trainMobile(scan,true,file,1) {}
            val saved = file.inputStream().use { SplatModel.read(it) }
            assertEquals(result.count,saved.count)
            for (model in listOf(live,saved)) for (i in 0 until model.count) {
                val k = i*SplatModel.STRIDE
                assertTrue(box.contains(Vec(model.data[k].toDouble(),model.data[k+1].toDouble(),model.data[k+2].toDouble())))
            }
        } finally { file.delete() }
    }
}
