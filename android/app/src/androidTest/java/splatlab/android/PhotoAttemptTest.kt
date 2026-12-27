package splatlab.android

import org.junit.Assert.*
import org.junit.Test
import splatlab.GuideProgress
import splatlab.ScanMode
import splatlab.orbitRecording

class PhotoAttemptTest {
    @Test fun roomKeepsTheSameRecoveryTargetUntilANewPhotoIsTaken() {
        val progress = CaptureProgress(room=true)
        val rejected = PhotoAttempt.Skipped("insufficientOverlap","Go back",recoverView=true)
        val motion = PhotoAttempt.Skipped("waitingForMovement","Step sideways",needsMotion=true)
        assertTrue(progress.early(false,500_000_000))
        progress.record(0,rejected)
        assertFalse(progress.ready(200_000_000,false))
        assertTrue(progress.matchingRoom)
        assertTrue(progress.canCheck(ready=false,full=false))
        assertFalse(progress.canCheck(ready=false,full=true))
        assertFalse(progress.aligned)
        progress.record(350_000_000,motion)
        assertTrue(progress.matchingRoom)
        assertTrue(progress.aligned)
        assertTrue(progress.early(false,350_000_000))
        assertFalse(progress.early(false,500_000_000))
        progress.reset()
        assertTrue(progress.matchingRoom)
        progress.record(550_000_000,PhotoAttempt.Taken(orbitRecording().read(0)))
        assertFalse(progress.matchingRoom)
        assertFalse(progress.aligned)
        assertFalse(progress.canCheck(ready=false,full=false))
        assertTrue(progress.early(false,500_000_000))
        val other = CaptureProgress()
        other.record(0,rejected)
        assertFalse(other.matchingRoom)
    }

    @Test fun referenceFollowsScreenRotationAndCrop() {
        fun angle(x: Float,y: Float) = referenceRotation(floatArrayOf(0f,0f,0f,0f,.5f,.5f,x,y))
        assertEquals(90,angle(.5f,.1f))
        assertEquals(-90,angle(.5f,.9f))
        assertEquals(0,angle(.9f,.5f))
        assertEquals(180,angle(.1f,.5f))
    }

    @Test fun cameraClockReportsMissingAndRepeatedTimestampsOnceThenRecovers() {
        val clock = FrameClock()
        val check = FrameClock.Tick.CHECK
        val preview = FrameClock.Tick.PREVIEW
        val stalled = FrameClock.Tick.STALLED
        assertEquals(preview,clock.tick(0,0,false))
        assertEquals(stalled,clock.tick(0,3000,false))
        assertEquals(preview,clock.tick(0,6000,false))
        assertEquals(check,clock.tick(1,6010,false))
        assertEquals(preview,clock.tick(1,6020,false))
        assertEquals(stalled,clock.tick(1,9010,false))
        assertEquals(preview,clock.tick(1,9020,false))
        assertEquals(check,clock.tick(2,9030,false))
        assertEquals(preview,clock.tick(50_000_002,9080,false))
        assertEquals(check,clock.tick(50_000_002,9081,true))
        clock.reset()
        assertEquals(preview,clock.tick(0,99000,false))
    }

    @Test fun instructionsOnlySuggestActionsAvailableInTheCurrentState() {
        assertTrue(selectionHint(false,true).startsWith("Pause"))
        assertTrue(selectionHint(false,false).startsWith("Tap"))
        assertFalse(selectionHint(true,true).contains("tap",ignoreCase=true))
        val cue = CameraCue("Save your photos.",interrupted=true,problemTitle="Tracking ended")
        for (count in listOf(0,2,32)) {
            val display = guidance(ScanMode.FULL,count,GuideProgress(),cue,false,false,false,false)
            assertEquals("Tracking ended",display.state)
            assertEquals(cue.action,display.action)
        }
    }

    @Test fun matchingFrameOrSensorRecoversWhenCameraTimestampIsOffset() {
        assertNull(checkCameraImage(116_000_000,100_000_000,116_300_000) { error("Unneeded metadata") })
        assertNull(checkCameraImage(116_000_000,100_000_000,500_000_000) { SensorTiming(116_000_000) })
        val stale = checkCameraImage(100_000_000,133_333_333,138_333_333) { SensorTiming(133_333_333) }!!
        assertEquals("timestampMismatch",stale.key)
        assertTrue(stale.detail.contains("-33333 µs"))
        assertTrue(stale.retryNextFrame)
        assertTrue(checkCameraImage(0,0,0) { error("Missing timestamp") }!!.detail.contains("Missing"))
    }

    @Test fun longExposureAllowsAMidpointButNotAnOlderOrNextImage() {
        fun check(time: Long, exposure: Long) = checkCameraImage(time,100_000_000,900_000_000) {
            SensorTiming(100_000_000,exposure)
        }
        assertNull(check(116_000_000,32_000_000))
        assertNotNull(check(116_000_000,12_000_000))
        assertNotNull(check(84_000_000,32_000_000))
        assertNotNull(check(133_333_333,32_000_000))
    }

    @Test fun firstPhotoStallShowsTheFailureAndClearsOnSuccess() {
        val progress = CaptureProgress()
        val start = 80_000_000_000L
        assertTrue(progress.ready(start,true))
        assertFalse(progress.stalled(start))
        val failure = checkCameraImage(100_000_000,133_333_333,138_333_333) { SensorTiming() }!!
        progress.record(start,failure)
        assertTrue(progress.ready(start+50_000_000,true))
        progress.record(start+2_900_000_000,failure)
        val now = start+3_000_000_000
        val cue = CameraCue(progress.skipped!!.hint,warning=true,stalled=progress.stalled(now))
        val display = guidance(ScanMode.ROOM,0,GuideProgress(),cue,true,false,false,false)
        assertEquals("No photos yet",display.state)
        assertTrue(display.action.contains("times"))
        assertTrue(display.caption.contains("Scan details"))
        progress.record(now,PhotoAttempt.Taken(orbitRecording().read(0)))
        assertNull(progress.skipped)
        assertFalse(progress.stalled(now))
        assertEquals("Photo saved",progress.lastResult)
    }

    @Test fun qualityChecksKeepTheirCooldownAndPauseRetainsTheLastReason() {
        val progress = CaptureProgress()
        progress.ready(0,true)
        progress.record(0,PhotoAttempt.Skipped("blur","Hold steady"))
        assertFalse(progress.ready(50_000_000,true))
        assertTrue(progress.ready(120_000_000,true))
        progress.reset()
        assertNull(progress.skipped)
        assertEquals("Blur · Hold steady",progress.lastResult)
        assertTrue(progress.ready(9_000_000_000,true))
        assertFalse(progress.stalled(9_000_000_000))
    }
}
