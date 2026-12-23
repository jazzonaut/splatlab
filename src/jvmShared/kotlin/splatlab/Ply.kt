package splatlab

import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

fun writePly(output: OutputStream, points: Collection<Point>, simulated: Boolean = false, room: Boolean = false) {
    output.buffered().use { out ->
        val source = if (simulated) "comment depth_source ${if (room) SimulatedRoom.SOURCE else SimulatedDepth.SOURCE}\n" else ""
        out.write("""ply
format binary_little_endian 1.0
${source}element vertex ${points.size}
property float x
property float y
property float z
property uchar red
property uchar green
property uchar blue
end_header
""".toByteArray())
        val row = ByteBuffer.allocate(15).order(ByteOrder.LITTLE_ENDIAN)
        for ((p,color) in points) {
            row.clear()
            row.putFloat(p.x.toFloat()).putFloat(p.y.toFloat()).putFloat(p.z.toFloat())
            row.put((color shr 16).toByte()).put((color shr 8).toByte()).put(color.toByte())
            out.write(row.array())
        }
    }
}
