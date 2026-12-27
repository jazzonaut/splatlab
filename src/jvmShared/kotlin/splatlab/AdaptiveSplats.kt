package splatlab

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

private const val ROWS = 64
private fun FloatArray.vector(i: Int) = Vec(this[i].toDouble(),this[i+1].toDouble(),this[i+2].toDouble())
private fun FloatArray.put(i: Int,p: Vec) {
    this[i] = p.x.toFloat()
    this[i+1] = p.y.toFloat()
    this[i+2] = p.z.toFloat()
}
private fun Vec.dotAxis(p: Vec) = x*p.x+y*p.y+z*p.z

/** Same three scaled rotation columns as the Android viewer. Band rendering
 * bounds color, visibility and residual storage independently of image height. */
internal class AdaptiveSplats(model: SplatModel, private val capacity: Int) {
    private val d = model.data.copyOf(16*capacity)
    var count = model.count
        private set
    private val initialCount = model.count
    private val order = LongArray(capacity)
    private val proj = FloatArray(8*capacity)
    private var firstPass = true
    // Three RGB first moments along the local Gaussian axes, plus mass.
    private val moments by lazy { FloatArray(10*capacity) }
    private val grad by lazy { FloatArray(16*capacity) }

    init { require(count <= capacity && capacity <= SplatModel.LIMIT) }

    fun seed(s: Sample,slots: Int,gain: DoubleArray,stats: RefineStats, bounds: Pair<Vec,Vec>? = null) {
        val f = s.frame
        val w = f.imageSize.first()
        val valid = s.mm.count { it > 0 }
        stats.stereo += valid
        if (slots <= 0 || valid == 0) return
        var accumulated = 0
        for (i in s.mm.indices) {
            val z = .001*s.mm[i]
            if (z <= 0 || count == capacity) continue
            accumulated += min(slots,valid)
            if (accumulated < valid) continue
            accumulated -= valid
            val p = f.intrinsicsPx.unproject(i%w,i/w,z,f.scanFromCameraGL)
            if (bounds != null) {
                val (lo,hi) = bounds
                if (p.x !in lo.x..hi.x || p.y !in lo.y..hi.y || p.z !in lo.z..hi.z) continue
            }
            val k = count++*16
            d.put(k,p)
            val sigma = (z/f.intrinsicsPx.fx*.85).toFloat()
            for (c in 0..2) {
                d[k+3+c*4] = sigma
                d[k+12+c] = (((s.colors[i] shr (16-8*c) and 255)*gain[c])/255).coerceIn(0.0,1.0).toFloat()
            }
            d[k+15] = .42f*(s.confidence[i].toInt() and 255)/255
            stats.added++
        }
    }

    private fun project(f: Frame): Int {
        val (w,h) = f.imageSize
        val pose = f.scanFromCameraGL
        val l = f.intrinsicsPx
        val right = pose.rotate(Vec(1.0,0.0,0.0))
        val up = pose.rotate(Vec(0.0,1.0,0.0))
        val back = pose.rotate(Vec(0.0,0.0,1.0))
        val eye = pose.center
        var n = 0
        for (i in 0 until count) {
            val k = 16*i
            val v = d.vector(k)-eye
            val z = -v.dotAxis(back)
            if (z < .1) continue
            val x = v.dotAxis(right)/z
            val y = v.dotAxis(up)/z
            val u = l.cx+l.fx*x
            val t = l.cy-l.fy*y
            if (u < -.25*w || t < -.25*h || u > 1.25*w || t > 1.25*h) continue
            var a = .3
            var b = 0.0
            var c = .3
            for (axis in 0..2) {
                val r = d.vector(k+3+axis*3)
                val depth = r.dotAxis(back)
                val dx = l.fx*(r.dotAxis(right)+x*depth)/z
                val dy = -l.fy*(r.dotAxis(up)+y*depth)/z
                a += dx*dx
                b += dx*dy
                c += dy*dy
            }
            val det = a*c-b*b
            val j = i*8
            proj[j] = u.toFloat()
            proj[j+1] = t.toFloat()
            proj[j+2] = (c/det).toFloat()
            proj[j+3] = (-b/det).toFloat()
            proj[j+4] = (a/det).toFloat()
            proj[j+5] = (3*sqrt(a)).toFloat()
            proj[j+6] = (3*sqrt(c)).toFloat()
            proj[j+7] = z.toFloat()
            order[n++] = (z.toFloat().toBits().toLong() shl 32) or i.toLong()
        }
        java.util.Arrays.sort(order,0,n)
        return n
    }

    private inline fun composite(w: Int,start: Int,end: Int,n: Int,remain: FloatArray,
                                 visit: (Int,Int,Float,Float,Float,Float)->Unit) {
        remain.fill(1f)
        for (o in 0 until n) {
            val j = order[o].toInt()*8
            val y = proj[j+1]
            val ry = proj[j+6]
            if (y+ry < start || y-ry >= end) continue
            val x = proj[j]
            val rx = proj[j+5]
            val lo = max(0,ceil(x-rx).toInt())
            val hi = min(w-1,floor(x+rx).toInt())
            val k = j*2
            for (v in max(start,ceil(y-ry).toInt())..min(end-1,floor(y+ry).toInt())) {
                val dy = v-y
                for (u in lo..hi) {
                    val p = (v-start)*w+u
                    if (remain[p] < .001f) continue
                    val dx = u-x
                    val gx = proj[j+2]*dx+proj[j+3]*dy
                    val gy = proj[j+3]*dx+proj[j+4]*dy
                    val r = dx*gx+dy*gy
                    if (r > 9f) continue
                    val alpha = d[k+15]*exp(-.5f*r)
                    val weight = alpha*remain[p]
                    remain[p] -= weight
                    visit(p,k,weight,alpha,gx,gy)
                }
            }
        }
    }

    fun render(f: Frame, target: IntArray? = null, train: Boolean = false,
               tick: ()->Unit = {}, collectTexture: Boolean = false, output: ((Int,FloatArray,FloatArray,FloatArray)->Unit)? = null): Double {
        val (w,h) = f.imageSize
        val n = project(f)
        val remain = FloatArray(w*ROWS)
        val pixel = FloatArray(w*ROWS*3)
        val depth = FloatArray(w*ROWS)
        val residual = FloatArray(pixel.size)
        val pose = f.scanFromCameraGL
        val right = pose.rotate(Vec(1.0,0.0,0.0))
        val up = pose.rotate(Vec(0.0,1.0,0.0))
        val back = pose.rotate(Vec(0.0,0.0,1.0))
        val l = f.intrinsicsPx
        val g = if (train) grad else null
        val detail = if (collectTexture) moments else null
        var error = 0.0
        for (start in 0 until h step ROWS) {
            tick()
            val end = min(start+ROWS,h)
            pixel.fill(0f)
            depth.fill(0f)
            composite(w,start,end,n,remain) { p,k,weight,_,_,_ ->
                for (c in 0..2) pixel[3*p+c] += weight*d[k+12+c]
                depth[p] += weight*proj[k/2+7]
            }
            for (p in 0 until (end-start)*w) {
                output?.invoke(p+start*w,pixel,remain,depth)
                if (target == null) continue
                val rgb = target[p+start*w]
                for (c in 0..2) {
                    val e = (rgb shr (16-c*8) and 255)/255f-pixel[p*3+c]
                    residual[p*3+c] = e
                    error += e*e
                }
            }
            if (detail != null) {
                composite(w,start,end,n,remain) { p,k,weight,_,gx,gy ->
                    val j = k/2
                    val z = proj[j+7]
                    val x = gx*l.fx/z
                    val y = -gy*l.fy/z
                    val t = (gx*(proj[j]-l.cx)+gy*(proj[j+1]-l.cy))/z
                    val dx = (right.x*x+up.x*y+back.x*t).toFloat()
                    val dy = (right.y*x+up.y*y+back.y*t).toFloat()
                    val dz = (right.z*x+up.z*y+back.z*t).toFloat()
                    val base = k/16*10
                    detail[base+9] += weight
                    for (axis in 0..2) {
                        val m = k+3+axis*3
                        val dot = d[m]*dx+d[m+1]*dy+d[m+2]*dz
                        for (c in 0..2) detail[base+axis*3+c] += weight*dot*residual[3*p+c]
                    }
                }
            }
            if (g == null) continue
            composite(w,start,end,n,remain) { p,k,weight,alpha,gx,gy ->
                var a = 0f
                for (c in 0..2) {
                    val rgb = weight*d[k+12+c]
                    val e = residual[3*p+c]
                    pixel[3*p+c] -= rgb
                    a += e*(rgb-alpha/(1-alpha)*pixel[3*p+c])
                    g[k+12+c] += weight*e
                    g[k+10] += weight*abs(e)
                }
                g[k+11] += weight
                g[k+15] += a
                // J^T C^-1 (pixel - projected center), including perspective.
                val j = k/2
                val z = proj[j+7]
                val x = gx*l.fx/z
                val y = -gy*l.fy/z
                val t = (gx*(proj[j]-l.cx)+gy*(proj[j+1]-l.cy))/z
                val dx = (right.x*x+up.x*y+back.x*t).toFloat()
                val dy = (right.y*x+up.y*y+back.y*t).toFloat()
                val dz = (right.z*x+up.z*y+back.z*t).toFloat()
                g[k] += dx*a
                g[k+1] += dy*a
                g[k+2] += dz*a
                // An isotropic seed has zero rotation derivative. The first
                // covariance gradient supplies its principal directions.
                if (firstPass) {
                    val sx = dx*d[k+3]
                    val sy = dy*d[k+7]
                    val sz = dz*d[k+11]
                    g[k+6] += a*sx*sy
                    g[k+7] += a*sy*sz
                    g[k+8] += a*sz*sx
                }
                for (axis in 0..2) {
                    val m = k+3+axis*3
                    val dot = d[m]*dx+d[m+1]*dy+d[m+2]*dz
                    g[k+3+axis] += a*dot*dot
                    if (firstPass) continue
                    val torque = a*dot
                    g[k+6] += torque*(d[m+1]*dz-d[m+2]*dy)
                    g[k+7] += torque*(d[m+2]*dx-d[m]*dz)
                    g[k+8] += torque*(d[m]*dy-d[m+1]*dx)
                }
            }
        }
        return error/(w*h*3)
    }

    fun update(densify: Boolean,stats: RefineStats) {
        val old = count
        val scores = FloatArray(old)
        for (i in 0 until old) {
            val k = i*16
            val m = max(.3f,grad[k+11])
            var size = 0.0
            if (firstPass) {
                val a = (0..2).maxBy { abs(grad[k+6+it]) }
                val b = (a+1)%3
                val cross = grad[k+6+a].toDouble()
                val aa = grad[k+3+a].toDouble()
                val bb = grad[k+3+b].toDouble()
                val angle = .5*atan2(2*cross,aa-bb)
                val theta = when {
                    angle > PI/4 -> angle-PI/2
                    angle < -PI/4 -> angle+PI/2
                    else -> angle
                }
                val c = cos(theta)
                val s = sin(theta)
                val x = d.vector(k+3+a*3)
                val y = d.vector(k+3+b*3)
                d.put(k+3+a*3,x*c+y*s)
                d.put(k+3+b*3,y*c-x*s)
                grad[k+3+a] = (aa*c*c+bb*s*s+2*s*c*cross).toFloat()
                grad[k+3+b] = (aa*s*s+bb*c*c-2*s*c*cross).toFloat()
            }
            val omega = if (firstPass) Vec(0.0,0.0,0.0) else grad.vector(k+6)*(.35/m)
            val angle = min(.12,omega.norm3())
            val axis = omega*(1/max(1e-10,omega.norm3()))
            for (c in 0..2) {
                val j = k+3+c*3
                val v = d.vector(j)
                val rotated = v*cos(angle)+axis.cross(v)*sin(angle)+axis*(axis.dotAxis(v)*(1-cos(angle)))
                d.put(j,rotated*exp((grad[k+3+c]*.32/m).coerceIn(-.14,.14)))
                size += v.norm3()/3
                d[k+12+c] = (d[k+12+c]+.55f*grad[k+12+c]/m).coerceIn(0f,1f)
            }
            for (c in 0..2) d[k+c] += (size*(size*grad[k+c]/m).coerceIn(-.18,.18)).toFloat()
            d[k+15] = (d[k+15]+.23f*grad[k+15]/m).coerceIn(.025f,.97f)
            if (grad[k+11] > 1f) scores[i] = grad[k+10]/m
        }
        if (densify) {
            val threshold = max(.15f,scores.sortedArray()[(old*.94).toInt()])
            for (i in 0 until old) {
                if (count == capacity) break
                if (scores[i] < threshold) continue
                val k = i*16
                val j = count++*16
                d.copyInto(d,j,k,k+16)
                val a = (0..2).maxBy { d.vector(k+3+it*3).norm3() }
                val offset = d.vector(k+3+a*3)*.45
                d.put(k,d.vector(k)-offset)
                d.put(j,d.vector(j)+offset)
                for (c in 0..2) {
                    d[k+3+a*3+c] *= .76f
                    d[j+3+a*3+c] *= .76f
                }
                d[k+15] *= .79f
                d[j+15] = d[k+15]
                stats.split++
            }
            for (i in old-1 downTo 0) {
                val k = i*16
                if (count > 32 && (d[k+15] < .08f || i >= initialCount && grad[k+11] < .0001f)) {
                    count--
                    d.copyInto(d,k,count*16,count*16+16)
                    stats.pruned++
                }
            }
        }
        firstPass = false
        grad.fill(0f)
    }

    fun restore(winner: SplatModel) {
        require(winner.count <= capacity)
        winner.data.copyInto(d)
        count = winner.count
    }

    // A broad single-color splat can straddle two different surface colors.
    // Split where the signed residual consistently changes across the splat
    // in the training views. Opposite observations cancel rather than imprint
    // an edge from a single misregistered camera.
    fun splitTexture(): Int {
        val old = count
        val scores = LongArray(old)
        val axes = IntArray(old)
        var n = 0
        for (i in 0 until old) {
            val j = i*10
            val mass = moments[j+9]
            if (mass < 4f) continue
            var best = 0f
            for (axis in 0..2) {
                var score = 0f
                for (c in 0..2) {
                    val delta = moments[j+axis*3+c]/mass
                    score += delta*delta
                }
                if (score > best) { best = score; axes[i] = axis }
            }
            if (best < .0004f) continue
            val priority = best*min(256f,mass)
            scores[n++] = (priority.toBits().toLong() shl 32) or i.toLong()
        }
        java.util.Arrays.sort(scores,0,n)
        for (index in n-1 downTo 0) {
            if (count == capacity) break
            val i = scores[index].toInt()
            val axis = axes[i]
            val k = 16*i
            val j = 16*count++
            d.copyInto(d,j,k,k+16)
            val offset = d.vector(k+3+axis*3)*.65
            d.put(k,d.vector(k)-offset)
            d.put(j,d.vector(j)+offset)
            for (c in 0..2) {
                val m = 3+axis*3+c
                d[k+m] *= .74f
                d[j+m] = d[k+m]
                val delta = (2.2f*moments[i*10+axis*3+c]/moments[i*10+9]).coerceIn(-.32f,.32f)
                d[k+12+c] = (d[k+12+c]-delta).coerceIn(0f,1f)
                d[j+12+c] = (d[j+12+c]+delta).coerceIn(0f,1f)
            }
            val alpha = d[k+15]
            // The two narrower footprints still overlap. Reduce each
            // opacity to avoid darkening the surface by compositing twice.
            d[k+15] = alpha*(.63f+.15f*alpha)
            d[j+15] = d[k+15]
        }
        return count-old
    }

    fun save(file: File) {
        file.outputStream().buffered().use { out ->
            val names = "x y z scale_0 scale_1 scale_2 opacity rot_0 rot_1 rot_2 rot_3 f_dc_0 f_dc_1 f_dc_2"
            val header = "ply\nformat binary_little_endian 1.0\nelement vertex $count\n"+
                names.split(" ").joinToString("") { "property float $it\n" }+"end_header\n"
            out.write(header.toByteArray())
            val row = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until count) {
                val k = i*16
                row.clear()
                for (c in 0..2) row.putFloat(d[k+c])
                fun axis(c: Int): Vec {
                    val v = d.vector(k+3+3*c)
                    val size = v.norm3()
                    row.putFloat(ln(size).toFloat())
                    return v*(1/size)
                }
                val x = axis(0)
                val y = axis(1)
                val z = axis(2)
                row.putFloat(ln(d[k+15]/(1-d[k+15])))
                // Refinement starts at identity and takes bounded rotation steps.
                val w = sqrt(max(1e-10,1+x.x+y.y+z.z))*.5
                row.putFloat(w.toFloat())
                for (v in listOf(y.z-z.y,z.x-x.z,x.y-y.x)) row.putFloat((v/(4*w)).toFloat())
                for (c in 0..2) row.putFloat(((d[k+12+c]-.5)/.28209479177).toFloat())
                out.write(row.array())
            }
        }
    }
}
