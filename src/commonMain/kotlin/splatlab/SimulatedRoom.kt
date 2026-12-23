package splatlab

import kotlin.math.*

/** A 5 x 6 m test room. Distances are relative to the first camera. */
internal object SimulatedRoom {
    const val SOURCE = "simulated-room-v1"

    fun render(lens: Lens, pose: Pose, out: SimulatedDepth.Raster) {
        val o = pose.center
        val right = pose.rotate(Vec(1.0,0.0,0.0))
        val up = pose.rotate(Vec(0.0,1.0,0.0))
        val forward = pose.rotate(Vec(0.0,0.0,-1.0))
        for (v in 0 until out.height) for (u in 0 until out.width) {
            val x = (u-lens.cx)/lens.fx
            val y = (lens.cy-v)/lens.fy
            val dx = forward.x + x*right.x + y*up.x
            val dy = forward.y + x*right.y + y*up.y
            val dz = forward.z + x*right.z + y*up.z
            fun far(p: Double,d: Double,lo: Double,hi: Double) =
                if (abs(d)<1e-8) Double.POSITIVE_INFINITY else ((if (d>0) hi else lo)-p)/d
            val tx = far(o.x,dx,-2.5,2.5)
            val ty = far(o.y,dy,-1.45,1.35)
            val tz = far(o.z,dz,-3.0,3.0)
            var t = minOf(tx,ty,tz)
            val px = o.x+t*dx
            val py = o.y+t*dy
            val pz = o.z+t*dz
            var rgb = when {
                t == ty && dy > 0 -> 0xedece3
                t == ty -> if ((floor(px*2)+floor(pz*2)).toInt() and 1 == 0) 0x916a51 else 0xc49874
                py < -1.32 -> 0x4c4947
                t == tz && dz < 0 && abs(px) < .92 && abs(py-.12) < .53 ->
                    if (abs(px) > .84 || abs(py-.12) > .45) 0x644337 else 0x248e98
                t == tx && dx > 0 && abs(pz) < .55 && py < .73 -> 0x775044
                t == tx -> if (dx > 0) 0xc7d7e5 else 0xb5c9ad
                dz < 0 -> 0xe9d5bd
                else -> 0xc9a394
            }
            // Low cabinet and tall shelving give real depth discontinuities.
            fun cabinet(left: Double, rightEdge: Double, front: Double, top: Double, color: Int) {
                val a = (front-o.z)/dz
                val b = ((if (dx>0) left else rightEdge)-o.x)/dx
                val c = (top-o.y)/dy
                if (a in .15..t && o.x+dx*a in left..rightEdge && o.y+dy*a in -1.45..top) {
                    t = a
                    rgb = if (abs(o.y+dy*a-top+.12)<.025) 0xffc460 else color
                }
                if (b in .15..t && o.z+dz*b in -3.0..front && o.y+dy*b in -1.45..top) {
                    t = b
                    rgb = 0x493934
                }
                if (c in .15..t && o.z+dz*c in -3.0..front && o.x+dx*c in left..rightEdge) {
                    t = c
                    rgb = 0xe0b57f
                }
            }
            cabinet(-1.1,1.1,-2.28,-.61,0x854938)
            cabinet(-2.45,-1.7,-2.42,.84,0x385d67)
            val i = v*out.width+u
            val valid = t in .15..8.0
            out.mm[i] = if (valid) (t*1000).roundToInt() else 0
            out.confidence[i] = if (valid) -1 else 0
            out.colors[i] = if (valid) rgb or (255 shl 24) else 0
        }
    }
}
