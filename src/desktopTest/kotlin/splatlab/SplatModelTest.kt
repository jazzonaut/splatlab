package splatlab

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.*

class SplatModelTest {
    private fun ply(count: Int = 1, x: Float = 2f): ByteArray {
        val fields = "x y z f_dc_0 f_dc_1 f_dc_2 opacity scale_0 scale_1 scale_2 rot_0 rot_1 rot_2 rot_3"
        val header = buildString {
            appendLine("ply")
            appendLine("format binary_little_endian 1.0")
            appendLine("element vertex $count")
            fields.split(" ").forEach { appendLine("property float $it") }
            appendLine("end_header")
        }
        val payload = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN)
        payload.asFloatBuffer().put(floatArrayOf(x,1f,-3f,0f,1f,-1f,0f,0f,0f,0f,1f,0f,0f,1f))
        return header.toByteArray() + payload.array()
    }

    @Test fun rotatedAxesAndColor() {
        val model = SplatModel.read(ply().inputStream())
        assertEquals(1,model.count)
        assertContentEquals(floatArrayOf(2f,1f,-3f),model.center)
        assertContentEquals(floatArrayOf(0f,1f,0f,-1f,0f,0f,0f,0f,1f),model.data.copyOfRange(3,12))
        assertEquals(0.5f,model.data[12])
        assertEquals(0.782095f,model.data[13],0.00001f)
        assertEquals(0.5f,model.data[15])
    }

    @Test fun rejectsBrokenOrExcessiveInput() {
        for (bytes in listOf(ply(0),ply(16385),ply(2),ply(x = Float.NaN),ply()+1.toByte(),ByteArray(8193))) {
            assertFails { SplatModel.read(bytes.inputStream()) }
        }
    }
}
