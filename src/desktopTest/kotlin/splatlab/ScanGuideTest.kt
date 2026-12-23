package splatlab

import kotlin.test.*

class ScanGuideTest {
    private fun pose(x: Double = 0.0, z: Double = 0.0) =
        Pose(listOf(0.0,0.0,0.0,1.0),listOf(x,0.0,z))
    private fun view(angle: Int, elevation: Int = 0) = ViewDirection(angle.toDouble(),elevation.toDouble())

    @Test fun surfaceNeedsMotionAcrossPlaneAndFreeKeepsOldBehavior() {
        val surface = ScanGuide(ScanMode.SURFACE)
        assertTrue(surface.wants(null,pose(),view(0)))
        surface.captured(view(0))
        assertFalse(surface.wants(pose(),pose(z=.5),view(0)))
        assertFalse(surface.wants(pose(),pose(),view(60)))
        assertTrue(surface.wants(pose(),pose(.04),view(0)))
        assertTrue(ScanGuide(ScanMode.FREE).wants(pose(),pose(),view(60)))
    }

    @Test fun partialUsesShortArcAcrossHeadingWrap() {
        val guide = ScanGuide(ScanMode.PARTIAL)
        guide.captured(view(174))
        assertFalse(guide.wants(pose(),pose(),view(-174)))
        assertFalse(guide.wants(pose(),pose(.04),view(175)))
        assertTrue(guide.wants(pose(),pose(.04),view(-174)))
        guide.captured(view(-174))
        assertEquals(12,guide.progress.angle)
        assertEquals(ScanMode.PARTIAL,ScanMode.from("Object"))
    }

    @Test fun fullRingDoesNotCountPanningOrRevisitingTheSameHeading() {
        val guide = ScanGuide(ScanMode.FULL)
        assertFalse(guide.wants(null,pose(),view(30,85)))
        guide.captured(view(179))
        assertFalse(guide.wants(pose(),pose(.2),view(-179)))
        assertFalse(guide.wants(pose(),pose(),view(-155)))
        assertTrue(guide.wants(pose(),pose(.1),view(-165)))
        guide.facing(view(-165))
        assertEquals(1,guide.progress.current)
        assertEquals(1,guide.progress.directions)
    }

    @Test fun mainAndTiltedViewsFitInFrameBudgetInEitherDirection() {
        for (dir in listOf(-1,1)) {
            val guide = ScanGuide(ScanMode.FULL)
            var captured = 0
            for (height in listOf(0,20,40)) {
                for (i in 0 until 360) {
                    val v = view(i*dir,height)
                    if (guide.wants(pose(),pose(.1),v)) {
                        guide.captured(v)
                        captured++
                    }
                }
            }
            assertEquals(24,guide.progress.directions)
            assertEquals(8,guide.progress.extra)
            assertEquals(32,captured)
        }
    }

    @Test fun cameraAxisGivesHeadingAndElevation() {
        val h = ViewDirection.fromCameraZ(floatArrayOf(1f,0f,0f))
        assertEquals(90.0,h.heading,1e-5)
        assertFalse(ViewDirection.fromCameraZ(floatArrayOf(0f,1f,0f)).levelEnough)
    }
}
