package splatlab

import java.io.ByteArrayOutputStream
import kotlin.math.*
import kotlin.test.*

class SimulatedDepthTest {
    private val lens = Lens(140.0,135.0,80.0,60.0)
    private val pose = Pose(listOf(.0,.0,.0,1.0),listOf(.0,.0,.0))
    private val raster = SimulatedDepth.Raster(160,120)

    @Test fun depthIsMetricAndOcclusionIsResolved() {
        SimulatedDepth.render(lens,pose,raster)
        val center = 60*160 + 80
        assertEquals(1240,raster.mm[center])
        assertEquals(255,raster.confidence[center].toInt() and 255)
        // The small red sphere occludes the central teal sphere on this ray.
        val overlap = 75*160+107
        assertTrue(raster.mm[overlap] in 1100..1270)
        assertTrue((raster.colors[overlap] shr 16 and 255) > (raster.colors[overlap] shr 8 and 255))
        SimulatedDepth.render(lens,Pose(listOf(.0,1.0,.0,.0),pose.tMeters),raster)
        assertTrue(raster.mm.all { it == 0 })
        assertTrue(raster.colors.all { it == 0 })
        assertTrue(raster.confidence.all { it.toInt() == 0 })
    }

    @Test fun movingCameraReconstructsFixedSurfaces() {
        val recording = Recording("Object", simulated = true)
        val size = listOf(160,120)
        for (i in 1..3) {
            val angle = (i-2)*.12
            val camera = Pose(listOf(.0,sin(angle/2),.0,cos(angle/2)),listOf((i-2)*.3,.0,.0))
            SimulatedDepth.render(lens,camera,raster)
            val stamp = (i*500000000L).toString()
            val depth = Depth(stamp,"depth","confidence",size,"rear")
            val frame = Frame(i,0,stamp,"rear","TRACKING","rgb",size,lens,camera,depth)
            recording.append(Sample(frame,raster.colors.copyOf(),raster.mm.copyOf(),raster.confidence.copyOf()))
        }
        val points = recording.replay.points
        assertTrue(points.size > 4000)
        for ((p,_) in points) {
            fun error(x: Double,y: Double,z: Double,r: Double) =
                abs(sqrt((p.x-x).pow(2)+(p.y-y).pow(2)+(p.z-z).pow(2))-r)
            val distance = minOf(error(.0,.0,-1.6,.36),error(-.48,.24,-1.9,.26),error(.36,-.20,-1.28,.17))
            assertTrue(distance < .0007,"Point off surface by $distance m")
        }
        val output = ByteArrayOutputStream()
        writePly(output,points,simulated = true)
        assertContains(output.toByteArray().decodeToString(0,160),"comment depth_source simulated-spheres-v1")
    }
}
