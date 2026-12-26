package splatlab

import kotlin.math.*

/** Relative checks inside a selected crop. Do not penalize a smaller subject
 * just because the user stepped back. */
internal class CaptureQuality {
    private val areas = mutableListOf<Double>()
    private val focus = mutableListOf<Double>()

    fun check(sample: Sample): String? {
        val f = sample.frame
        if (f.depth?.source == "arcore-features") return null
        val w = f.imageSize.first()
        val mm = sample.mm
        var area = 0.0
        var energy = 0.0
        var contrast = 0.0
        var n = 0
        fun green(i: Int) = sample.colors[i] shr 8 and 255
        for (i in mm.indices) {
            if (mm[i] == 0) continue
            area += mm[i].toDouble()*mm[i]
            if (i < w || i >= mm.size-w || i%w == 0 || i%w == w-1 ||
                mm[i-1]*mm[i+1] == 0 || mm[i-w]*mm[i+w] == 0) continue
            val lap = 4*green(i)-green(i-1)-green(i+1)-green(i-w)-green(i+w)
            energy += lap*lap
            // Compare fine detail with local contrast so auto exposure can
            // change without a sharp crop being treated as out of focus.
            val dx = green(i)-green(i-1)
            val dy = green(i)-green(i-w)
            contrast += dx*dx+dy*dy
            n++
        }
        area /= f.intrinsicsPx.fx*f.intrinsicsPx.fy
        if (n < 20 || (areas.size >= 2 && area < .28*areas.sorted()[areas.size/2]))
            return "View clipped · Bring the whole subject into the box"
        val sharpness = energy/max(contrast,16.0*n)
        if (focus.size >= 2 && sharpness < .10*focus.sorted()[focus.size/2])
            return "Soft image · Hold steady and check focus"
        areas.add(area)
        focus.add(sharpness)
        return null
    }
}
