package splatlab

import java.nio.file.Files
import kotlin.math.*
import kotlin.test.*

class RoomTest {
    private val lens = Lens(70.0,70.0,47.5,35.5)
    private fun sample(i: Int, yaw: Double, x: Double, z: Double): Sample {
        val pose = Pose(listOf(0.0,sin(yaw/2),0.0,cos(yaw/2)),listOf(x,0.0,z))
        val data = SimulatedDepth.Raster(96,72)
        SimulatedRoom.render(lens,pose,data)
        val f = orbit.read(i%15).frame
        return Sample(f.copy(frameId=i+1,timestampNs=(i*500000000L).toString(),scanFromCameraGL=pose,
            depth=f.depth!!.copy(timestampNs=(i*500000000L).toString())),data.colors,data.mm,data.confidence)
    }
    private val orbit = orbitRecording()

    @Test fun revisitsNeedTranslationAndDirectionsNeedSavedViews() {
        val guide = ScanGuide(ScanMode.ROOM)
        val first = sample(0,0.0,0.0,0.0)
        val pose = first.frame.scanFromCameraGL
        guide.captured(ViewDirection(0.0,0.0))
        guide.mapRoom(pose,first)
        assertFalse(guide.wants(pose,pose,ViewDirection(5.0,0.0)))
        assertTrue(guide.wants(pose,pose,ViewDirection(16.0,0.0)))
        guide.mapRoom(pose,first)
        val map = guide.progress.room!!
        assertEquals(1,map.directions)
        assertTrue(map.surfaces.isNotEmpty())
        assertFalse(map.surfaces.any { it.repeated })
        val second = sample(1,0.0,.4,0.0)
        guide.mapRoom(second.frame.scanFromCameraGL,second)
        assertTrue(guide.progress.room!!.surfaces.any { it.repeated })
    }

    @Test fun refuseTrackingJumpsAndResumeNearPreviousView() {
        val scan = Recording("Room")
        scan.append(sample(0,0.0,0.0,0.0))
        fun at(x: Double) = scan.frames.first().scanFromCameraGL.copy(tMeters=listOf(x,0.0,0.0))
        assertFalse(scan.accepts(500000000L,at(2.0)))
        assertFalse(scan.accepts(8000000000L,at(32.0)))
        assertTrue(scan.accepts(9000000000L,at(.4)))
    }

    @Test fun consistentReturnDriftCanBeCorrectedWithoutChangingCapture() {
        val scan = Recording("Room")
        val template = sample(0,0.0,0.0,0.0)
        val noise = kotlin.random.Random(16)
        val colors = IntArray(96*72) { noise.nextInt(0x1000000) }
        repeat(18) { i ->
            val x = if (i in 6..11) 1.0 else i*.02/17
            val frame = sample(i,0.0,x,0.0).frame
            scan.append(template.copy(frame=frame,colors=colors,mm=IntArray(colors.size) { 2000 }))
        }
        val correction = assertNotNull(roomCorrection(scan,emptySet()) {})
        assertEquals(-.02,correction.x,.001)
        assertEquals(.02,scan.frames.last().scanFromCameraGL.center.x,.001)
        assertEquals(0.0,scan.read(17).corrected(correction,17,17).frame.scanFromCameraGL.center.x,.001)
        assertNull(roomCorrection(scan,(12..17).toSet()) {})
    }

    @Test fun fullWalkFitsRoomBudgetAndKeepsEveryDirection() {
        val scan = Recording("Room",true)
        val survey = RoomSurvey()
        repeat(ROOM_FRAMES) { i ->
            val t = (i%32)*PI/16
            val s = sample(i,t,sin(t),cos(t)-1)
            scan.append(s)
            survey.add(s)
        }
        assertTrue(scan.full)
        assertEquals(32,Recording("Free").limit)
        assertEquals(12,survey.at(scan.frames.last().scanFromCameraGL).directions)
        assertNotNull(LiveReconstruction(true).update(List(scan.frames.size,scan::read)) {})
        val file = Files.createTempFile("room",".ply").toFile()
        try {
            val result = trainMobile(scan,true,file,1) {}
            assertEquals(SimulatedRoom.SOURCE,result.geometry)
            assertTrue(result.count in 100..SplatModel.LIMIT)
            assertEquals(result.count,file.inputStream().use { SplatModel.read(it).count })
            assertTrue(result.bestMse <= result.initialMse)
        } finally { file.delete() }
    }
}
