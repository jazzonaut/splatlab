package splatlab

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

internal const val SIGMA = .012
internal const val OPACITY = .8
private const val SH0 = .28209479177387814

/** Isotropic splats with color fitting and optional position and radius refinement. */
internal class GaussianBaseline(val centers: List<Vec>, private val sigma: Double = SIGMA,
                                private val depthSource: String = SimulatedDepth.SOURCE,
                                private val sizes: DoubleArray? = null) {
    private val colors = DoubleArray(3*centers.size) { .5 }

    fun initialize(id: Int, r: Double, g: Double, b: Double) {
        colors[3*id] = r
        colors[3*id+1] = g
        colors[3*id+2] = b
    }

    private data class Projected(val id: Int, val u: Double, val v: Double, val z: Double)

    /** Front-to-back compositing. Each weight is also the derivative of RGB
     * with respect to that Gaussian's color, because opacity and pose are fixed. */
    private inline fun composite(frame: Frame, visit: (Int,Int,Double,Double,Double,Double,Double) -> Unit) {
        val (w,h) = frame.imageSize
        val pose = frame.scanFromCameraGL
        val (fx,fy,cx,cy) = frame.intrinsicsPx
        val visible = centers.mapIndexedNotNull { id, point ->
            val p = pose.rotate(point-pose.center, inverse = true)
            if (p.z >= -.1) null else Projected(id,cx-fx*p.x/p.z,cy+fy*p.y/p.z,-p.z)
        }.sortedBy { it.z }
        val remaining = DoubleArray(w*h) { 1.0 }
        for ((id,u,v,z) in visible) {
            val radius = sizes?.get(id) ?: sigma
            val sx = max(.5,fx*radius/z)
            val sy = max(.5,fy*radius/z)
            val xs = max(0,ceil(u-3*sx).toInt())..min(w-1,floor(u+3*sx).toInt())
            val ys = max(0,ceil(v-3*sy).toInt())..min(h-1,floor(v+3*sy).toInt())
            for (y in ys) for (x in xs) {
                val pixel = y*w+x
                if (remaining[pixel] < .001) continue
                val dx = (x-u)/sx
                val dy = (y-v)/sy
                val alpha = OPACITY*exp(-.5*(dx*dx+dy*dy))
                val weight = remaining[pixel]*alpha
                remaining[pixel] -= weight
                visit(3*pixel,3*id,weight,alpha,dx,dy,radius)
            }
        }
    }

    fun render(frame: Frame): DoubleArray {
        val image = DoubleArray(3*frame.imageSize[0]*frame.imageSize[1])
        composite(frame) { pixel, id, weight, _, _, _, _ ->
            for (c in 0..2) image[pixel+c] += weight*colors[id+c]
        }
        return image
    }

    private val gradient = DoubleArray(colors.size)
    private val mass = DoubleArray(centers.size)

    fun accumulate(frame: Frame, target: DoubleArray) {
        val residual = render(frame)
        for (i in residual.indices) residual[i] = if (target[i].isNaN()) 0.0 else target[i]-residual[i]
        composite(frame) { pixel, id, weight, _, _, _, _ ->
            if (target[pixel].isNaN()) return@composite
            mass[id/3] += weight
            for (c in 0..2) gradient[id+c] += weight*residual[pixel+c]
        }
    }

    fun update() {
        // Normalize by visible contribution, damping nearly occluded seeds.
        for (i in colors.indices) {
            colors[i] = (colors[i]+.7*gradient[i]/max(.1,mass[i/3])).coerceIn(0.0,1.0)
        }
        gradient.fill(0.0)
        mass.fill(0.0)
    }

    fun duplicate() = resized(sizes ?: DoubleArray(centers.size) { sigma })

    private val displacement by lazy { DoubleArray(colors.size) }
    private val radial by lazy { DoubleArray(centers.size) }

    // Differentiate the compositing weights with fixed depth order. The
    // unconsumed RGB behind this splat loses light as its alpha increases.
    fun accumulateGeometry(frame: Frame, target: DoubleArray) {
        val image = render(frame)
        val behind = image.copyOf()
        val right = frame.scanFromCameraGL.rotate(Vec(1.0,0.0,0.0))
        val up = frame.scanFromCameraGL.rotate(Vec(0.0,1.0,0.0))
        composite(frame) { pixel, id, weight, alpha, dx, dy, radius ->
            if (target[pixel].isNaN()) return@composite
            var grad = 0.0
            for (c in 0..2) {
                val rgb = weight*colors[id+c]
                behind[pixel+c] -= rgb
                grad += (target[pixel+c]-image[pixel+c])*(rgb-alpha/(1-alpha)*behind[pixel+c])
            }
            val i = id/3
            val step = grad*radius
            displacement[id] += step*(right.x*dx-up.x*dy)
            displacement[id+1] += step*(right.y*dx-up.y*dy)
            displacement[id+2] += step*(right.z*dx-up.z*dy)
            radial[i] += grad*(dx*dx+dy*dy)
            mass[i] += weight
        }
    }

    fun move(): GaussianBaseline {
        val radii = requireNotNull(sizes).copyOf()
        val points = centers.mapIndexed { i,p ->
            val m = max(.5,mass[i])
            val limit = radii[i]*.25
            radii[i] *= exp((radial[i]/m*.35).coerceIn(-.12,.12))
            fun delta(axis: Int) = (displacement[3*i+axis]/m).coerceIn(-limit,limit)
            p+Vec(delta(0),delta(1),delta(2))
        }
        return GaussianBaseline(points,sigma,depthSource,radii).also { colors.copyInto(it.colors) }
    }

    fun resized(scales: DoubleArray): GaussianBaseline {
        require(scales.size == centers.size)
        return GaussianBaseline(centers,sigma,depthSource,scales).also { colors.copyInto(it.colors) }
    }

    fun snapshot() = SplatModel.isotropic(centers,colors,OPACITY,sizes ?: DoubleArray(centers.size) { sigma })

    fun save(file: File) {
        val fields = "x y z nx ny nz f_dc_0 f_dc_1 f_dc_2 opacity scale_0 scale_1 scale_2 rot_0 rot_1 rot_2 rot_3".split(" ")
        file.outputStream().buffered().use { out ->
            val header = buildString {
                appendLine("ply")
                appendLine("format binary_little_endian 1.0")
                appendLine("comment depth_source $depthSource")
                appendLine("element vertex ${centers.size}")
                fields.forEach { appendLine("property float $it") }
                appendLine("end_header")
            }
            out.write(header.toByteArray())
            val row = ByteBuffer.allocate(4*fields.size).order(ByteOrder.LITTLE_ENDIAN)
            centers.forEachIndexed { id,p ->
                row.clear()
                row.putFloat(p.x.toFloat()).putFloat(p.y.toFloat()).putFloat(p.z.toFloat())
                repeat(3) { row.putFloat(0f) }
                repeat(3) { row.putFloat(((colors[3*id+it]-.5)/SH0).toFloat()) }
                row.putFloat(ln(OPACITY/(1-OPACITY)).toFloat())
                repeat(3) { row.putFloat(ln(sizes?.get(id) ?: sigma).toFloat()) }
                row.putFloat(1f)
                repeat(3) { row.putFloat(0f) }
                out.write(row.array())
            }
        }
    }
}
