package splatlab

import kotlin.math.*

/** A small calibrated recording that uses the same storage path as Android capture. */
fun orbitRecording(scale: Int = 1): Recording {
    require(scale in 1..3)
    val recording = Recording("Synthetic", simulated = true)
    val lens = Lens(86.0*scale,86.0*scale,48.0*scale-.5,36.0*scale-.5)
    val size = listOf(96*scale,72*scale)
    for (id in 1..15) {
        val angle = Math.toRadians((id-8)*7.0)
        val pose = Pose(listOf(0.0,sin(angle/2),0.0,cos(angle/2)),
            listOf(1.6*sin(angle),0.0,1.6*cos(angle)-1.6))
        val data = SimulatedDepth.Raster(size[0],size[1])
        SimulatedDepth.render(lens,pose,data)
        val time = (id * 500_000_000L).toString()
        val depth = Depth(time,"capture/depth/$id.u16le","capture/confidence/$id.u8",size,"orbit")
        val frame = Frame(id,0,time,"orbit","TRACKING","capture/rgb/$id.png",size,lens,pose,depth)
        recording.append(Sample(frame,data.colors,data.mm,data.confidence))
    }
    return recording
}
