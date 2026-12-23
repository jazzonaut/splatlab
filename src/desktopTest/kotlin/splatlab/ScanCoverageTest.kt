package splatlab

import kotlin.test.*

class ScanCoverageTest {
    private val scene = orbitRecording()

    @Test fun weakAndRepeatedMeasurementsCannotEarnMultiAngleCoverage() {
        val p = CoveragePoint(Vec(0.0,0.0,-1.0))
        val origin = Vec(0.0,0.0,0.0)
        p.observe(origin,40)
        assertEquals(Support.WEAK,p.support)
        p.observe(origin,255)
        p.observe(origin,255)
        p.observe(Vec(.03,0.0,0.0),255)
        p.observe(Vec(.3,0.0,0.0),30)
        assertEquals(Support.SINGLE,p.support)
        p.observe(Vec(.1,0.0,0.0),200)
        assertEquals(Support.MULTIPLE,p.support)
    }

    @Test fun onlyIndependentDepthFramesContribute() {
        val coverage = ScanCoverage()
        val first = scene.read(0)
        coverage.add(first)
        val count = coverage.points.size
        assertTrue(count > 0)
        assertEquals(0,coverage.stats(0).percent)
        val next = scene.read(1)
        coverage.add(next.copy(frame=next.frame.copy(depth=first.frame.depth)))
        assertEquals(count,coverage.points.size)
        assertEquals(0,coverage.stats(0).percent)
        coverage.add(next)
        assertTrue(coverage.stats(0).multiple > 0)
    }

    @Test fun photoOnlyHasSpanButNoCoverageEstimate() {
        val coverage = ScanCoverage()
        for (i in 0..1) {
            val s = scene.read(i)
            coverage.add(s.copy(frame=s.frame.copy(depth=null),mm=intArrayOf(),confidence=byteArrayOf()))
        }
        val stats = coverage.stats(0)
        assertNull(stats.percent)
        assertEquals(2,stats.frames)
        assertTrue(stats.spanCm in 18..21)
    }

    @Test fun forwardTravelDoesNotCountAsSidewaysMotion() {
        val coverage = ScanCoverage()
        for ((i,p) in listOf(listOf(0.0,0.0,0.0),listOf(0.0,0.0,.2),listOf(.1,0.0,.2)).withIndex()) {
            val s = scene.read(i)
            val pose = Pose(listOf(0.0,0.0,0.0,1.0),p)
            coverage.add(s.copy(frame=s.frame.copy(depth=null,scanFromCameraGL=pose)))
            assertEquals(if (i == 2) 10 else 0,coverage.stats(0).lateralCm)
        }
    }

    @Test fun boundedPreviewDoesNotChangeCapturedGeometry() {
        val coverage = ScanCoverage(150)
        for (i in scene.frames.indices) {
            coverage.add(scene.read(i))
            assertTrue(coverage.points.size in 1..150)
        }
        val stats = coverage.stats(scene.replay.points.size)
        assertTrue(stats.multiple > 0)
        assertTrue(stats.points > stats.samples)
        assertEquals(scene.frames.size,stats.frames)
    }
}
