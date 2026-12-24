package splatlab

import kotlin.math.*

internal fun Vec.norm3() = sqrt(x*x+y*y+z*z)
internal data class StereoStats(val tracks: Int, val beforePx: Double, val afterPx: Double,
                                val moved: Int, var pixels: Int = 0, val originals: Int = 0) {
    var cameras: List<Frame> = emptyList()
        internal set

    fun poseCsv() = buildString {
        appendLine("frameId,width,height,fx,fy,cx,cy,tx_m,ty_m,tz_m,qx,qy,qz,qw")
        for (f in cameras) {
            val p = f.scanFromCameraGL
            val k = f.intrinsicsPx
            appendLine((listOf(f.frameId)+f.imageSize+listOf(k.fx,k.fy,k.cx,k.cy)+p.tMeters+p.qxyzw).joinToString(","))
        }
    }
}
internal data class Observation(val camera: Int, val u: Double, val v: Double)
internal class Landmark(val seed: Vec, val views: List<Observation>) {
    var point = seed
}

// Tiny damped normal equations for block coordinate bundle adjustment.
internal class Equations(val n: Int) {
    val a = Array(n) { DoubleArray(n+1) }
    fun prior(i: Int, sigma: Double, residual: Double) {
        val w = 1/(sigma*sigma)
        a[i][i] += w
        a[i][n] += residual*w
    }
    fun add(j: DoubleArray, residual: Double, weight: Double) {
        for (i in j.indices) {
            for (k in j.indices) a[i][k] += j[i]*weight*j[k]
            a[i][n] += weight*residual*j[i]
        }
    }
    fun solve(): DoubleArray {
        for (i in 0 until n) {
            val d = a[i][i]
            for (k in i..n) a[i][k] /= d
            for (r in 0 until n) if (r != i) {
                val m = a[r][i]
                for (k in i..n) a[r][k] -= m*a[i][k]
            }
        }
        return DoubleArray(n) { a[it][n] }
    }
}

internal fun Pose.shift(delta: DoubleArray): Pose {
    val t = Vec(delta[0],delta[1],delta[2])
    val r = Vec(delta[3],delta[4],delta[5])*.5
    val (x,y,z,w) = qxyzw
    val q = Vec(x,y,z)
    val a = q+r*w+r.cross(q)
    val b = w-r.x*x-r.y*y-r.z*z
    val m = sqrt(a.x*a.x+a.y*a.y+a.z*a.z+b*b)
    val p = center+t
    return Pose(listOf(a.x/m,a.y/m,a.z/m,b/m),listOf(p.x,p.y,p.z))
}

/** Simultaneously fit shared world landmarks and six DOF per camera. Anchor
 * the first pose and regularize to metric depth and the tracking trajectory. */
internal fun adjustBundle(frames: List<Frame>, tracks: List<Landmark>, tick: () -> Unit):
        Pair<List<Frame>,StereoStats> {
    val poses = frames.map { it.scanFromCameraGL }.toMutableList()
    val support = IntArray(frames.size)
    for (track in tracks) for (o in track.views) support[o.camera]++
    fun rms(): Double {
        var sum = 0.0
        var n = 0
        for (track in tracks) for (o in track.views) {
            val uv = frames[o.camera].intrinsicsPx.project(track.point,poses[o.camera]) ?: return Double.MAX_VALUE
            sum += (uv.first-o.u).pow(2)+(uv.second-o.v).pow(2)
            n++
        }
        return sqrt(sum/max(1,n))
    }
    val before = rms()
    if (tracks.size < 12) return frames to StereoStats(tracks.size,before,before,0)
    // Initialize from the intersection of observed rays. Starting all tracks
    // on a biased depth plane can otherwise push the camera scale toward it.
    for (track in tracks) {
        val rays = Equations(3)
        for (o in track.views) {
            val p = poses[o.camera]
            val k = frames[o.camera].intrinsicsPx
            val v = p.rotate(Vec((o.u-k.cx)/k.fx,(k.cy-o.v)/k.fy,-1.0))
            val d = v*(1/v.norm3())
            val a = doubleArrayOf(d.x,d.y,d.z)
            val t = doubleArrayOf(p.center.x,p.center.y,p.center.z)
            for (i in 0..2) for (j in 0..2) {
                val m = (if (i == j) 1.0 else 0.0)-a[i]*a[j]
                rays.a[i][j] += m
                rays.a[i][3] += m*t[j]
            }
        }
        for (i in 0..2) rays.a[i][i] += 1e-10
        val p = rays.solve()
        val point = Vec(p[0],p[1],p[2])
        if ((point-track.seed).norm3() < .20*(track.seed-poses[track.views.first().camera].center).norm3())
            track.point = point
    }
    val rotations = Array(frames.size) { DoubleArray(3) }
    repeat(10) {
        tick()
        val cameras = List(frames.size) { Equations(6) }
        for (track in tracks) {
            val points = Equations(3)
            val delta = track.seed-track.point
            val sigma = .15*(track.seed-poses[track.views.first().camera].center).norm3()
            points.prior(0,sigma,delta.x)
            points.prior(1,sigma,delta.y)
            points.prior(2,sigma,delta.z)
            fun accumulate(pointStep: Boolean) {
                for (o in track.views) {
                    val pose = poses[o.camera]
                    val lens = frames[o.camera].intrinsicsPx
                    val ray = track.point-pose.center
                    val p = pose.rotate(ray,true)
                    if (p.z >= -.05) continue
                    val du = o.u-lens.cx+lens.fx*p.x/p.z
                    val dv = o.v-lens.cy-lens.fy*p.y/p.z
                    val weight = min(1.0,1.5/max(.01,hypot(du,dv)))
                    fun row(g: Vec, residual: Double) {
                        if (pointStep) points.add(doubleArrayOf(g.x,g.y,g.z),residual,weight)
                        else {
                            val r = g.cross(ray)
                            cameras[o.camera].add(doubleArrayOf(-g.x,-g.y,-g.z,r.x,r.y,r.z),residual,weight)
                        }
                    }
                    row(pose.rotate(Vec(-lens.fx/p.z,0.0,lens.fx*p.x/(p.z*p.z))),du)
                    row(pose.rotate(Vec(0.0,lens.fy/p.z,-lens.fy*p.y/(p.z*p.z))),dv)
                }
            }
            accumulate(true)
            val d = points.solve()
            track.point += Vec(d[0],d[1],d[2])
            accumulate(false)
        }
        for (i in 1 until frames.size) {
            if (support[i] < 12) continue
            val eq = cameras[i]
            val drift = frames[i].scanFromCameraGL.center-poses[i].center
            // Subpixel accuracy is limited on small images. Tighten the
            // tracking prior when the frame provides little angular detail.
            val precision = max(frames[i].intrinsicsPx.fx/400,support[i]/180.0).coerceIn(.25,1.0)
            eq.prior(0,.004*precision,drift.x)
            eq.prior(1,.004*precision,drift.y)
            eq.prior(2,.004*precision,drift.z)
            for (k in 0..2) eq.prior(k+3,.008*precision,-rotations[i][k])
            val d = eq.solve()
            val candidate = poses[i].shift(d)
            if ((candidate.center-frames[i].scanFromCameraGL.center).norm3() > .025 ||
                (0..2).sumOf { (rotations[i][it]+d[3+it]).pow(2) } > .035*.035) continue
            poses[i] = candidate
            for (k in 0..2) rotations[i][k] += d[3+k]
        }
    }
    val after = rms()
    if (after >= before || !after.isFinite()) return frames to StereoStats(tracks.size,before,before,0)
    val result = frames.mapIndexed { i,f -> f.copy(scanFromCameraGL=poses[i]) }
    return result to StereoStats(tracks.size,before,after,frames.indices.count { frames[it] != result[it] })
}
