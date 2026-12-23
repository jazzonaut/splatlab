package splatlab

import kotlin.math.*

internal enum class BrushScene(val id: String) {
    SPHERES("f1"), DESK("desk");

    fun render(lens: Lens, pose: Pose, raster: SimulatedDepth.Raster) = when (this) {
        SPHERES -> SimulatedDepth.render(lens,pose,raster)
        DESK -> DeskScene.render(lens,pose,raster)
    }

    companion object {
        fun configured(recorded: String? = null): BrushScene {
            val name = recorded ?: System.getenv("SPLATLAB_BRUSH_SCENE") ?: "f1"
            return entries.singleOrNull { it.id.equals(name,true) }
                ?: error("Choose f1 or desk for SPLATLAB_BRUSH_SCENE")
        }
    }
}

/** Miniature desk. Coordinates are relative to the center of the camera orbit. */
internal object DeskScene {
    private const val WOOD = 0xc27e4b
    private const val BRASS = 0xffc45b
    private const val TEAL = 0x239d9b
    private const val PAPER = 0xffedc4
    private const val INK = 0x283953
    private class Solid(val center: Vec, val half: Vec, val color: Int, val round: Boolean) {
        val inv = Vec(1/half.x,1/half.y,1/half.z)
    }
    private val solids = buildList {
        fun shape(x: Double,y: Double,z: Double,w: Double,h: Double,d: Double,color: Int,round: Boolean=false) {
            add(Solid(Vec(x,y,z),Vec(w/2,h/2,d/2),color,round))
        }
        // Walnut top, four legs and a low stretcher.
        shape(.0,.0,.0,1.04,.064,.56,WOOD)
        for (x in listOf(-.435,.435)) for (z in listOf(-.205,.205)) {
            shape(x,-.25,z,.066,.44,.066,WOOD)
            shape(x,-.46,z,.068,.046,.068,BRASS)
        }
        shape(.0,-.335,-.205,.87,.05,.044,WOOD)
        shape(-.16,-.075,.0,.48,.08,.42,INK)
        // Three inset drawers and projecting handles.
        shape(.273,-.193,.0,.324,.325,.425,0x114956)
        for (y in listOf(-.087,-.192,-.297)) {
            shape(.273,y,.226,.298,.092,.032,TEAL)
            shape(.273,y,.258,.1,.024,.036,BRASS)
        }
        // Staggered cloth bindings and page blocks.
        for ((i,color) in listOf(0xe14e37,0x30558a,0xf2ab33).withIndex()) {
            val x = .18+.03*i
            val y = .065+.066*i
            val z = .062-.03*i
            val width = .35-.04*i
            for (dy in listOf(-.027,.027)) shape(x,y+dy,z,width,.012,.245,color)
            shape(x,y,z,width-.022,.042,.216,PAPER)
            shape(x-width/2+.011,y,z,.022,.05,.245,color)
        }
        // Brass reading lamp with a red shade, cream rim and globe.
        shape(-.31,.055,-.065,.219,.046,.203,INK,true)
        shape(-.31,.227,-.065,.031,.335,.031,BRASS)
        shape(-.263,.396,-.065,.123,.028,.028,BRASS)
        shape(-.20,.376,-.065,.31,.215,.31,0xec5334,true)
        shape(-.20,.318,-.065,.27,.03,.27,PAPER,true)
        shape(-.20,.274,-.065,.095,.104,.095,0xffdb72,true)
    }

    private val light = Vec(-.48,.8,.36)
    private fun dot(a: Vec,b: Vec) = a.x*b.x+a.y*b.y+a.z*b.z

    // The incoming camera direction is not normalized, so t is optical depth.
    private fun hit(s: Solid, origin: Vec, dir: Vec, invDir: Vec): Double {
        val x = s.center.x-origin.x
        val y = s.center.y-origin.y
        val z = s.center.z-origin.z
        val a = x*invDir.x
        val b = y*invDir.y
        val c = z*invDir.z
        val dx = abs(invDir.x)*s.half.x
        val dy = abs(invDir.y)*s.half.y
        val dz = abs(invDir.z)*s.half.z
        val near = maxOf(a-dx,b-dy,c-dz)
        if (near <= 0.0 || near > minOf(a+dx,b+dy,c+dz)) return Double.POSITIVE_INFINITY
        if (!s.round) return near
        val u = dir.x*s.inv.x
        val v = dir.y*s.inv.y
        val w = dir.z*s.inv.z
        val i = x*s.inv.x
        val j = y*s.inv.y
        val k = z*s.inv.z
        val aa = u*u+v*v+w*w
        val bb = u*i+v*j+w*k
        val disc = bb*bb-aa*(i*i+j*j+k*k-1)
        return if (disc > 0) (bb-sqrt(disc))/aa else Double.POSITIVE_INFINITY
    }

    private fun inverse(v: Vec): Vec {
        fun inv(d: Double) = if (abs(d)<1e-12) 1e12 else 1/d
        return Vec(inv(v.x),inv(v.y),inv(v.z))
    }

    private fun normal(s: Solid,p: Vec): Vec {
        val d = p-s.center
        val x = d.x*s.inv.x
        val y = d.y*s.inv.y
        val z = d.z*s.inv.z
        if (s.round) {
            val n = Vec(x*s.inv.x,y*s.inv.y,z*s.inv.z)
            return n*(1/sqrt(dot(n,n)))
        }
        return when (maxOf(abs(x),abs(y),abs(z))) {
            abs(x) -> Vec(sign(x),.0,.0)
            abs(y) -> Vec(.0,sign(y),.0)
            else -> Vec(.0,.0,sign(z))
        }
    }

    fun render(lens: Lens, pose: Pose, out: SimulatedDepth.Raster) {
        val origin = pose.center + Vec(.0,.0,1.6)
        val right = pose.rotate(Vec(1.0,.0,.0))
        val up = pose.rotate(Vec(.0,1.0,.0))
        val forward = pose.rotate(Vec(.0,.0,-1.0))
        val invLight = inverse(light)
        out.colors.fill(0)
        out.mm.fill(0)
        out.confidence.fill(0)
        for (v in 0 until out.height) for (u in 0 until out.width) {
            val dir = forward + right*((u-lens.cx)/lens.fx) + up*((lens.cy-v)/lens.fy)
            val invDir = inverse(dir)
            var depth = 8.0
            var surface: Solid? = null
            for (s in solids) {
                val t = hit(s,origin,dir,invDir)
                if (t in .15..depth) {
                    surface = s
                    depth = t
                }
            }
            val s = surface ?: continue
            val p = origin + dir*depth
            val n = normal(s,p)
            val start = p + n*.00001
            val direct = max(0.0,dot(n,light))
            val shadow = direct > 0 && solids.any {
                it !== s && hit(it,start,light,invLight).isFinite()
            }
            val grain = when (s.color) {
                WOOD -> {
                    val along = if (s.half.y > s.half.x) p.y else p.x
                    val across = if (abs(n.z) > .5) p.y+p.x*.15 else p.z
                    val phase = across*195+2*sin(13*along+across*25)
                    1+.115*sin(phase)+.055*cos(phase*2.7)
                }
                PAPER -> 1+.065*cos(530*p.y)
                else -> 1.0
            }
            val shade = grain*(.47+.09*n.y+if (shadow) .0 else .49*direct)
            fun channel(shift: Int) = (((s.color shr shift) and 255)*shade).roundToInt().coerceIn(0,255)
            val i = v*out.width+u
            out.colors[i] = 0xff000000.toInt() or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
            out.mm[i] = (depth*1000).roundToInt()
            out.confidence[i] = 255.toByte()
        }
    }
}
