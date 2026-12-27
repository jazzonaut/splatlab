package splatlab

import kotlin.math.*
import kotlin.test.*

class CameraMovementTest {
    private fun pose(x: Double = 0.0, y: Double = 0.0, z: Double = 0.0, roll: Double = 0.0) =
        Pose(listOf(0.0,0.0,sin(roll/2),cos(roll/2)),listOf(x,y,z))
    private fun frame(p: Pose) = Frame(1,0,"1","cam","TRACKING","",listOf(160,90),
        Lens(100.0,100.0,80.0,45.0),p,null)
    private fun next(mode: ScanMode, poses: List<Pose> = listOf(pose()), screen: Pose = poses.last(),
                     progress: GuideProgress = GuideProgress(), recover: Boolean = false, elevation: Double = 0.0) =
        cameraMovement(mode,poses.map(::frame),screen,progress,ViewDirection(0.0,elevation),recover)

    @Test fun everyModeFollowsTheSweepAndStopsAtTheLimit() {
        for (mode in ScanMode.entries) {
            assertNull(cameraMovement(mode,emptyList(),pose(),GuideProgress(),ViewDirection(0.0,0.0)))
            assertEquals(MoveArrow.RIGHT,next(mode)?.arrow)
            assertEquals(MoveArrow.LEFT,next(mode,screen=pose(-.03))?.arrow)
            assertEquals(MoveArrow.LEFT,next(mode,listOf(pose(),pose(-.07)))?.arrow)
            assertEquals(MoveArrow.LEFT,next(mode,listOf(pose(),pose(y=-.07)),pose(y=-.07,roll=PI/2))?.arrow)
            assertNull(next(mode,List(mode.frameLimit) { pose() }))
        }
    }

    @Test fun overlapRecoveryDistinguishesTranslationFromTurning() {
        for (mode in ScanMode.entries) {
            val move = next(mode,screen=pose(.2),recover=true)!!
            assertTrue(move.returning)
            assertEquals(MoveArrow.LEFT,move.arrow)
            assertEquals(MoveArrow.UP,next(mode,screen=pose(.2,roll=PI/2),recover=true)?.arrow)
            assertEquals(MoveArrow.FARTHER,next(mode,screen=pose(z=-.2),recover=true)?.arrow)
            assertEquals(MoveArrow.NEARER,next(mode,screen=pose(z=.2),recover=true)?.arrow)
            val turn = pose().copy(qxyzw=listOf(0.0,sin(.2),0.0,cos(.2)))
            assertEquals("Aim right",next(mode,screen=turn,recover=true)?.label)
            assertNull(next(mode,recover=true))
        }
    }

    @Test fun surfaceAlternatesRowsAndObjectTargetsMissingSectors() {
        val row = List(6) { pose(.05*it) }
        assertEquals(MoveArrow.DOWN,next(ScanMode.SURFACE,row)?.arrow)
        assertEquals(MoveArrow.LEFT,next(ScanMode.SURFACE,row+pose(.25,-.06))?.arrow)
        val all = (1 shl SECTORS)-1
        val ring = GuideProgress(sectors=all,current=0)
        assertEquals(MoveArrow.LEFT,next(ScanMode.FULL,progress=ring.copy(sectors=all xor (1 shl 23)))?.arrow)
        assertEquals(MoveArrow.UP,next(ScanMode.FULL,progress=ring)?.arrow)
        assertNull(next(ScanMode.FULL,progress=ring.copy(extra=1)))
    }

    @Test fun roomFollowsMapStages() {
        val origin = MapPoint(0.0,0.0)
        val here = MapPoint(1.0,0.0)
        val room = RoomMap(listOf(origin,origin,here,here),listOf(RoomCell(origin,true)),
            here,0.0,4095,0,0)
        fun arrow(map: RoomMap) = next(ScanMode.ROOM,progress=GuideProgress(room=map))?.arrow
        assertEquals(MoveArrow.UP,arrow(room))
        assertEquals(MoveArrow.DOWN,arrow(room.copy(upper=15)))
        assertEquals(MoveArrow.LEFT,arrow(room.copy(upper=15,lower=15)))
        assertNull(arrow(room.copy(upper=15,lower=15,camera=origin)))
        // Missing depth must not lock a photo-only scan into the initial step.
        val rgb = room.copy(surfaces=emptyList())
        assertEquals(MoveArrow.UP,arrow(rgb))
        assertEquals(MoveArrow.DOWN,arrow(rgb.copy(upper=15)))
        assertEquals(RoomStage.DONE,rgb.copy(upper=15,lower=15,camera=origin).stage())
    }

    @Test fun fullObjectCorrectsAnUpwardAndADownwardTiltInOppositeDirections() {
        assertEquals(MoveArrow.DOWN,next(ScanMode.FULL,elevation=-82.0)?.arrow)
        assertEquals(MoveArrow.UP,next(ScanMode.FULL,elevation=82.0)?.arrow)
    }
}
