package splatlab

import java.io.File
import kotlin.math.*

/** Render exported degree-zero splats with a calibrated camera and a black background.
 * This independent CPU check uses the viewer's projection, not Brush's internal metrics. */
internal fun renderCoverage(model: SplatModel, frame: Frame): IntArray {
    val (w,h) = frame.imageSize
    val (fx,fy,cx,cy) = frame.intrinsicsPx
    val pose = frame.scanFromCameraGL
    val data = model.data
    fun vector(i: Int) = Vec(data[i].toDouble(),data[i+1].toDouble(),data[i+2].toDouble())
    val points = Array(model.count) { pose.rotate(vector(it*SplatModel.STRIDE)-pose.center,inverse=true) }
    val rgb = DoubleArray(w*h*3)
    for (id in points.indices.sortedBy { points[it].z }) {
        val p = points[id]
        val z = -p.z
        if (z < .03) continue
        val base = id*SplatModel.STRIDE
        val u = cx + fx*p.x/z
        val v = cy - fy*p.y/z
        // Project each scaled axis. Add the same 0.3 pixel variance as the GL viewer.
        var xx = .3
        var xy = 0.0
        var yy = .3
        for (i in 1..3) {
            val a = pose.rotate(vector(base+3*i),inverse=true)
            val x = fx*(a.x+p.x*a.z/z)/z
            val y = -fy*(a.y+p.y*a.z/z)/z
            xx += x*x
            xy += x*y
            yy += y*y
        }
        val l11 = sqrt(xx)
        val l21 = xy/l11
        val l22 = sqrt(max(.3,yy-l21*l21))
        val xs = max(0,ceil(u-3*l11).toInt())..min(w-1,floor(u+3*l11).toInt())
        for (x in xs) {
            val dx = (x-u)/l11
            val mid = v+l21*dx
            val ys = max(0,ceil(mid-3*l22).toInt())..min(h-1,floor(mid+3*l22).toInt())
            for (y in ys) {
                val dy = (y-mid)/l22
                val alpha = min(.99,data[base+15]*exp(-.5*(dx*dx+dy*dy)))
                if (alpha < .00392) continue
                val start = 3*(y*w+x)
                for (c in 0..2) {
                    val old = rgb[start+c]
                    rgb[start+c] = old + alpha*(data[base+12+c]-old)
                }
            }
        }
    }
    return IntArray(w*h) { i ->
        var color = 0
        for (c in 0..2) color = (color shl 8) or (255*rgb[3*i+c]).roundToInt()
        color
    }
}

/** Keep the three original level controls out of the unseen-view average. */
internal fun evaluateCoverage(file: File, output: File) {
    val marker = file.absoluteFile.resolveSibling("scene.txt")
    val scene = BrushScene.configured(if (marker.isFile) marker.readText().trim() else null)
    val model = file.inputStream().use { SplatModel.read(it) }
    val scan = ScanFiles(generateF1(File("build/fixtures")))
    val lens = Lens(258.0,258.0,143.5,107.5)
    val raster = SimulatedDepth.Raster(288,216)
    check(output.mkdirs())
    output.resolve("scene.txt").writeText(scene.id)
    val scores = mutableListOf<Double>()
    output.resolve("scores.csv").printWriter().use { csv ->
        csv.println("elevation_deg,yaw_deg,psnr_db")
        val front = listOf(-35,0,35)
        val headings = front + (60..300 step 30)
        for (degrees in listOf(0,20,-20,40,-40)) for (yaw in headings) {
            val source = scan.frames.first()
            val pose = orbitPose(yaw,degrees)
            val frame = source.copy(imageSize=listOf(288,216),intrinsicsPx=lens,scanFromCameraGL=pose,depth=null)
            scene.render(lens,pose,raster)
            val image = renderCoverage(model,frame)
            val name = "view-$degrees-yaw-$yaw"
            saveRgb(output.resolve("$name.png"),frame,image)
            saveRgb(output.resolve("$name-reference.png"),frame,raster.colors)
            var error = 0L
            for (i in image.indices) for (shift in 0..16 step 8) {
                val delta = ((image[i] shr shift) and 255) - ((raster.colors[i] shr shift) and 255)
                error += delta*delta
            }
            val db = 10*log10(255.0*255*3*image.size/error)
            csv.println("$degrees,$yaw,$db")
            if (degrees != 0 || yaw !in front) scores.add(db)
        }
    }
    println("Mean PSNR across ${scores.size} unseen views: ${scores.average()} dB")
    println("Saved ${output.absolutePath}")
}
