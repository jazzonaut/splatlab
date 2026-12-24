package splatlab

import java.io.DataInputStream
import java.io.File
import kotlin.math.*

// Both platform decoders require dimensions up front. Read SOF before allocating.
internal fun jpegSize(file: File): Pair<Int,Int>? = DataInputStream(file.inputStream().buffered()).use { input ->
    if (input.readUnsignedShort() != 0xffd8) return null
    while (input.available() >= 4) {
        if (input.readUnsignedByte() != 255) return null
        val marker = input.readUnsignedByte()
        val n = input.readUnsignedShort()-2
        if (n < 0 || n > input.available()) return null
        if (marker in 0xc0..0xc2 && n >= 5) {
            input.readUnsignedByte()
            val h = input.readUnsignedShort()
            return input.readUnsignedShort() to h
        }
        if (input.skipBytes(n) != n) return null
    }
    null
}

// ARCore records the first, last horizontal and last vertical sample centers.
// Older object scans only have the registered PNG. Verify the centered crop
// against the PNG before trusting it. Preserve its integer pixel convention.
internal fun registeredDetail(s: Sample, iw: Int, ih: Int, rgb: IntArray, limit: Int = 960): Sample {
    val f = s.frame
    val (w,h) = f.imageSize
    if (w < 2 || h < 2 || rgb.size != iw*ih) return s
    val scale = minOf(iw.toDouble()/w,ih.toDouble()/h,limit.toDouble()/w,limit*.75/h)
    if (scale < 1.05) return s
    val width = (w*scale).roundToInt()
    val height = (h*scale).roundToInt()
    val sx = width.toDouble()/w
    val sy = height.toDouble()/h
    val uv = f.photoUv
    fun index(x: Double,y: Double): Int {
        val u: Double
        val v: Double
        if (uv.size == 6) {
            fun a(k: Int) = uv[k]+(uv[k+2]-uv[k])*x/(w-1)+(uv[k+4]-uv[k])*y/(h-1)
            u = a(0)*iw-.5
            v = a(1)*ih-.5
        } else {
            val r = min(iw.toDouble()/w,ih.toDouble()/h)
            u = (iw-w*r)*.5+r*x
            v = (ih-h*r)*.5+r*y
        }
        return v.roundToInt().coerceIn(0,ih-1)*iw+u.roundToInt().coerceIn(0,iw-1)
    }
    var error = 0L
    var count = 0
    for (y in 0 until h step 5) for (x in 0 until w step 5) {
        val a = rgb[index(x.toDouble(),y.toDouble())]
        val b = s.colors[y*w+x]
        for (c in 0..2) error += abs((a shr (8*c) and 255)-(b shr (8*c) and 255))
        count++
    }
    if (error > count*3L*16) return s
    val colors = IntArray(width*height)
    val mm = IntArray(if (s.mm.isEmpty()) 0 else colors.size)
    val confidence = ByteArray(mm.size)
    for (i in colors.indices) {
        val x = i%width/sx
        val y = i/width/sy
        colors[i] = rgb[index(x,y)]
        if (mm.isNotEmpty()) {
            val j = y.roundToInt().coerceAtMost(h-1)*w+x.roundToInt().coerceAtMost(w-1)
            mm[i] = s.mm[j]
            confidence[i] = s.confidence[j]
        }
    }
    val k = f.intrinsicsPx
    val size = listOf(width,height)
    return Sample(f.copy(imageSize=size,intrinsicsPx=Lens(k.fx*sx,k.fy*sy,k.cx*sx,k.cy*sy),
        depth=f.depth?.copy(size=size)),colors,mm,confidence)
}
