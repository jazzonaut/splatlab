package splatlab

import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Known geometry in scan coordinates, fixed to the first tracked camera. */
object SimulatedDepth {
    const val SOURCE = "simulated-spheres-v1"
    private data class Sphere(val center: Vec, val radius: Double, val rgb: Int)
    private val objects = listOf(
        Sphere(Vec(0.0, 0.0, -1.6), .36, 0x38d6bd),
        Sphere(Vec(-.48, .24, -1.9), .26, 0xffb747),
        Sphere(Vec(.36, -.20, -1.28), .17, 0xff7562)
    )

    class Raster(val width: Int, val height: Int) {
        val mm = IntArray(width * height)
        val confidence = ByteArray(mm.size)
        val colors = IntArray(mm.size)
    }

    /** Solve |origin + t * ray - center|² = radius². The unnormalized
     * camera ray has Z = -1, so t is optical-axis depth in metres. */
    fun render(lens: Lens, pose: Pose, out: Raster) {
        val origin = pose.center
        val right = pose.rotate(Vec(1.0,0.0,0.0))
        val up = pose.rotate(Vec(0.0,1.0,0.0))
        val forward = pose.rotate(Vec(0.0,0.0,-1.0))
        val centers = objects.map { it.center - origin }
        out.mm.fill(0)
        out.confidence.fill(0)
        out.colors.fill(0)
        for (v in 0 until out.height) for (u in 0 until out.width) {
            val x = (u - lens.cx) / lens.fx
            val y = (lens.cy - v) / lens.fy
            val dx = forward.x + x*right.x + y*up.x
            val dy = forward.y + x*right.y + y*up.y
            val dz = forward.z + x*right.z + y*up.z
            val a = dx*dx + dy*dy + dz*dz
            val i = v*out.width + u
            var closest = 8.0
            for (j in objects.indices) {
                val sphere = objects[j]
                val c = centers[j]
                val b = dx*c.x + dy*c.y + dz*c.z
                val discriminant = b*b - a*(c.x*c.x+c.y*c.y+c.z*c.z-sphere.radius*sphere.radius)
                if (discriminant <= 0) continue
                val root = sqrt(discriminant)
                val t = (b-root)/a
                if (t < .15 || t >= closest) continue
                closest = t
                out.mm[i] = (t*1000).roundToInt()
                val incidence = (root / (sphere.radius*sqrt(a))).coerceIn(0.0,1.0)
                out.confidence[i] = (40 + 215*incidence).roundToInt().toByte()
                // Fixed light in scan space keeps color stable across views.
                val light = ((-.4*(dx*t-c.x)+.5*(dy*t-c.y)+.76*(dz*t-c.z))/sphere.radius)
                    .coerceIn(0.0,1.0)
                val shade = .42 + .58*light
                val rgb = sphere.rgb
                val r = ((rgb shr 16)*shade).roundToInt()
                val g = (((rgb shr 8) and 255)*shade).roundToInt()
                val blue = ((rgb and 255)*shade).roundToInt()
                out.colors[i] = 0xff000000.toInt() or (r shl 16) or (g shl 8) or blue
            }
        }
    }
}
