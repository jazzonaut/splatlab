package splatlab

import kotlin.math.sqrt

// Two orthogonal views of a stepped block, dimensions in metres.
private data class Block(val x: Double, val y: Double, val z: Double, val rgb: Int)
private val blocks = listOf(
    Block(.60, -.16, .40, 0x20c4ad),
    Block(.26, .18, .24, 0xfcb85b),
    Block(-.08, .50, .08, 0xfa705b)
)

class SyntheticScan : FrameSource {
    val size = listOf(160, 128)
    val lens = Lens(160.0, 180.0, 80.0, 64.0)
    val h = sqrt(.5)
    private val cameras = mapOf(
        "front" to Pose(listOf(.0,.0,.0,1.0), listOf(.0,.0,2.0)),
        "side" to Pose(listOf(.0,h,.0,h), listOf(2.0,.0,.0))
    )
    override val frames = (1..10).map { id ->
        val side = id > 6
        val camera = if (side) "side" else "front"
        val stem = id.toString().padStart(6,'0')
        val time = (id * 500_000_000L).toString()
        val depth = Depth(if (id == 5) "2000000000" else time,
            "capture/depth/$stem.u16le", "capture/confidence/$stem.u8", size, camera)
        Frame(id, 0, time, camera, "TRACKING", "capture/rgb/$stem.png",
            size, lens, cameras.getValue(camera), if (id == 6) null else depth)
    }

    override fun read(index: Int): Sample {
        val f = frames[index]
        val id = f.frameId
        val side = f.cameraId == "side"
        val (w,height) = size
        val colors = IntArray(w*height)
        val mm = IntArray(w*height)
        val confidence = ByteArray(w*height)
        for (v in 0 until height) for (u in 0 until w) {
            // Orthogonal cameras see the positive Z and positive X faces respectively.
            val face = blocks.firstOrNull { b ->
                val z = 2 - if (side) b.x else b.z
                val x = (u-80)*z/160
                val y = (64-v)*z/180
                y in -.5..b.y && if (side) -x in -.4..b.z else x in -.6..b.x
            } ?: continue
            // Slightly darker side lighting makes the two views easy to distinguish.
            colors[v*w+u] = 0xff000000.toInt() or (if (side) face.rgb - 0x18312a else face.rgb)
            if ((u in 84..94 && v in 90..98) || u >= 40 * (if (side) id-6 else id)) continue
            val i = v*w+u
            val value = 2000 - ((if (side) face.x else face.z)*1000).toInt()
            mm[i] = value
            confidence[i] = (200 + v%55).toByte()
        }
        return if (f.depth == null) Sample(f,colors,intArrayOf(),byteArrayOf())
        else Sample(f,colors,mm,confidence)
    }
}
