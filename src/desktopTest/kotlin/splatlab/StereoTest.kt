package splatlab

import kotlin.math.*
import kotlin.test.*

class StereoTest {
    private val lens = Lens(100.0,100.0,47.5,35.5)
    private val base = orbitRecording().read(0)
    private fun pose(x: Double) = Pose(listOf(0.0,0.0,0.0,1.0),listOf(x,0.0,0.0))

    @Test fun bundleFitsOnePerturbedPoseAndSharedGeometry() {
        val truth = List(5) { pose(it*.055) }
        val frames = truth.mapIndexed { i,p ->
            val bad = if (i == 2) Pose(listOf(0.0,sin(.006),0.0,cos(.006)),listOf(.117,.004,0.0)) else p
            base.frame.copy(intrinsicsPx=lens,scanFromCameraGL=bad)
        }
        val tracks = List(180) { j ->
            val p = Vec((j%15-7)*.035,(j/15-6)*.035,-.85-.15*(j%4))
            Landmark(p+Vec(.001,0.0,.003),truth.mapIndexed { i,t ->
                val (x,y) = lens.project(p,t)!!
                Observation(i,x,y)
            })
        }
        val (adjusted,stats) = adjustBundle(frames,tracks) {}
        assertEquals(frames.first(),adjusted.first())
        assertTrue(stats.afterPx < .2*stats.beforePx,stats.toString())
        assertTrue((adjusted[2].scanFromCameraGL.center-truth[2].center).norm3() < .008,adjusted[2].scanFromCameraGL.toString())
        assertEquals(.117,frames[2].scanFromCameraGL.center.x)
    }

    @Test fun stereoCorrectsBiasedDepthAndPreservesUntexturedPixels() {
        val random = kotlin.random.Random(91)
        val texture = IntArray(180*72) { random.nextInt(35,210) }
        val views = List(5) { i ->
            val f = base.frame.copy(intrinsicsPx=lens,scanFromCameraGL=pose(i*.12))
            val rgb = IntArray(96*72) { p ->
                val c = if (p/96 < 15) 110 else texture[p/96*180+p%96+i*12]
                ((c*(.8+.05*i)).roundToInt()+i)*0x10101
            }
            Sample(f,rgb,IntArray(rgb.size) { 1100 },ByteArray(rgb.size) { -1 })
        }
        val stereo = DenseStereo(views.map { it.frame },views::get) {}
        val refined = stereo.refine(2)
        assertTrue(stereo.stats.pixels > 1500,stereo.stats.toString())
        assertTrue(refined.mm.count { abs(it-1000) < 60 } > 1500)
        assertEquals(1100,refined.mm[7*96+30])
        assertTrue(views[2].mm.all { it == 1100 })
    }

    @Test fun calibratedOriginalUsesTheRecordedCropOrFallsBack() {
        val w = 192
        val h = 180
        val rgb = IntArray(w*h) { (it/w)*0x10101 }
        val registered = IntArray(96*72) { rgb[(it/96*2+30)*w+it%96*2] }
        val corners = listOf(.5f/w,30.5f/h,190.5f/w,30.5f/h,.5f/w,172.5f/h)
        val frame = base.frame.copy(intrinsicsPx=lens,photoUv=corners)
        val sample = base.copy(frame=frame,colors=registered)
        val result = registeredDetail(sample,w,h,rgb)
        assertEquals(listOf(192,144),result.frame.imageSize)
        assertEquals(lens.fx*2,result.frame.intrinsicsPx.fx)
        assertEquals(registered[96],result.colors[2*w])
        assertEquals(result.colors.size,result.mm.size)
        assertSame(sample,registeredDetail(sample,w,h,IntArray(w*h)))
    }

    @Test fun missingBaselinePreservesSensorDepth() {
        val frames = List(3) { base.frame }
        val stereo = DenseStereo(frames,{ base }) {}
        assertContentEquals(base.mm,stereo.refine(1).mm)
        assertEquals(0,stereo.stats.pixels)
        assertEquals(0,stereo.stats.moved)
    }
}
