package splatlab

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

private const val PLY_FIELDS = "x y z scale_0 scale_1 scale_2 opacity rot_0 rot_1 rot_2 rot_3 f_dc_0 f_dc_1 f_dc_2"

internal fun gaussianHeader(count: Int): ByteArray =
    ("ply\nformat binary_little_endian 1.0\nelement vertex $count\n"+
        PLY_FIELDS.split(" ").joinToString("") { "property float $it\n" }+"end_header\n").toByteArray()

/** Interleaved position, three scaled rotation columns and linear alpha with RGB. */
class SplatModel private constructor(val data: FloatArray, val center: FloatArray, val radius: Float) {
    val count get() = data.size / STRIDE

    companion object {
        const val STRIDE = 16
        const val LIMIT = 131072

        // Build an immutable viewer snapshot without writing a temporary PLY.
        internal fun isotropic(points: List<Vec>, colors: DoubleArray, alpha: Double, sizes: DoubleArray): SplatModel {
            require(points.size in 1..LIMIT)
            val data = FloatArray(points.size*STRIDE)
            val lo = FloatArray(3) { Float.POSITIVE_INFINITY }
            val hi = FloatArray(3) { Float.NEGATIVE_INFINITY }
            points.forEachIndexed { id,p ->
                val base = id*STRIDE
                data[base] = p.x.toFloat()
                data[base+1] = p.y.toFloat()
                data[base+2] = p.z.toFloat()
                for (i in 0..2) {
                    lo[i] = min(lo[i],data[base+i])
                    hi[i] = max(hi[i],data[base+i])
                    data[base+3+4*i] = sizes[id].toFloat()
                    data[base+12+i] = colors[3*id+i].toFloat()
                }
                data[base+15] = alpha.toFloat()
            }
            return framed(data,lo,hi)
        }

        fun read(input: InputStream): SplatModel {
            val stream = input.buffered()
            var remaining = 8192
            fun line() = buildString {
                while (true) {
                    require(--remaining >= 0) { "PLY header too long" }
                    val b = stream.read()
                    require(b >= 0) { "Incomplete PLY header" }
                    if (b == 10) break
                    if (b != 13) append(b.toChar())
                }
            }
            require(line() == "ply" && line() == "format binary_little_endian 1.0") {
                "Choose a binary little-endian Gaussian PLY"
            }
            var count = 0
            val fields = mutableListOf<String>()
            while (true) {
                val s = line()
                when {
                    s == "end_header" -> break
                    s.startsWith("comment ") -> continue
                    s.startsWith("element vertex ") && count == 0 -> {
                        count = s.substringAfterLast(' ').toIntOrNull() ?: 0
                        require(count in 1..LIMIT) { "Choose a model with 1 to $LIMIT splats" }
                    }
                    s.startsWith("property float ") && count > 0 -> fields.add(s.removePrefix("property float "))
                    else -> error("Expected a Gaussian PLY with float attributes")
                }
            }
            val names = PLY_FIELDS.split(" ")
            require(count > 0 && fields.size == fields.distinct().size && fields.containsAll(names) &&
                fields.all { it in names || it in listOf("nx","ny","nz") }) { "Expected a degree-zero Gaussian PLY" }
            val offset = names.map { fields.indexOf(it)*4 }
            val row = ByteBuffer.allocate(4*fields.size).order(ByteOrder.LITTLE_ENDIAN)
            fun value(i: Int) = row.getFloat(offset[i]).toDouble().also {
                require(it.isFinite()) { "Invalid splat attribute" }
            }
            val data = FloatArray(count*STRIDE)
            val lo = FloatArray(3) { Float.POSITIVE_INFINITY }
            val hi = FloatArray(3) { Float.NEGATIVE_INFINITY }
            val reader = java.io.DataInputStream(stream)
            repeat(count) { id ->
                reader.readFully(row.array())
                val base = id*STRIDE
                for (i in 0..2) {
                    val p = value(i).toFloat()
                    require(abs(p) < 1e10f) { "Position outside viewer range" }
                    data[base+i] = p
                    lo[i] = min(lo[i],p)
                    hi[i] = max(hi[i],p)
                    data[base+12+i] = (0.5 + 0.28209479177*value(11+i)).coerceIn(0.0,1.0).toFloat()
                }
                data[base+15] = (1.0/(1+exp(-value(6)))).toFloat()
                val w = value(7); val x = value(8); val y = value(9); val z = value(10)
                val norm = w*w+x*x+y*y+z*z
                require(norm > 0) { "Invalid rotation" }
                val k = 2.0/norm
                fun axis(i: Int, a: Double, b: Double, c: Double) {
                    val scale = exp(value(3+i))
                    require(scale in 0.0..1e10) { "Invalid scale" }
                    val j = base+3+i*3
                    data[j] = (a*scale).toFloat()
                    data[j+1] = (b*scale).toFloat()
                    data[j+2] = (c*scale).toFloat()
                }
                axis(0,1-k*(y*y+z*z),k*(x*y+w*z),k*(x*z-w*y))
                axis(1,k*(x*y-w*z),1-k*(x*x+z*z),k*(y*z+w*x))
                axis(2,k*(x*z+w*y),k*(y*z-w*x),1-k*(x*x+y*y))
            }
            require(stream.read() == -1) { "Unexpected data after splats" }
            return framed(data,lo,hi)
        }

        private fun framed(data: FloatArray, lo: FloatArray, hi: FloatArray): SplatModel {
            val center = FloatArray(3) { (lo[it]+hi[it])*0.5f }
            val extent = (0..2).maxOf { hi[it]-lo[it] }
            return SplatModel(data,center,if (extent > 0) extent/2 else 1f)
        }
    }
}
