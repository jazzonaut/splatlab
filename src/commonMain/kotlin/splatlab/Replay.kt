package splatlab

import kotlinx.serialization.Serializable
import kotlin.math.*

data class Vec(val x: Double, val y: Double, val z: Double) {
    operator fun plus(b: Vec) = Vec(x+b.x, y+b.y, z+b.z)
    operator fun minus(b: Vec) = Vec(x-b.x, y-b.y, z-b.z)
    operator fun times(k: Double) = Vec(x*k, y*k, z*k)
    fun cross(b: Vec) = Vec(y*b.z-z*b.y, z*b.x-x*b.z, x*b.y-y*b.x)
}

@Serializable
data class Pose(val qxyzw: List<Double>, val tMeters: List<Double>) {
    init {
        require(qxyzw.size == 4 && abs(qxyzw.sumOf { it*it } - 1) < 1e-5)
        require(tMeters.size == 3)
    }
    val center get() = Vec(tMeters[0], tMeters[1], tMeters[2])

    fun rotate(v: Vec, inverse: Boolean = false): Vec {
        val (x,y,z,w) = qxyzw
        val axis = Vec(x,y,z)
        val t = axis.cross(v) * 2.0
        return v + t * (if (inverse) -w else w) + axis.cross(t)
    }
}

@Serializable
data class Lens(val fx: Double, val fy: Double, val cx: Double, val cy: Double) {
    init { require(fx > 0 && fy > 0) }

    fun unproject(u: Int, v: Int, z: Double, pose: Pose): Vec =
        pose.center + pose.rotate(Vec((u-cx)*z/fx, (cy-v)*z/fy, -z))

    fun project(point: Vec, pose: Pose): Pair<Double,Double>? {
        val p = pose.rotate(point - pose.center, inverse = true)
        if (p.z >= 0) return null
        return Pair(cx - fx*p.x/p.z, cy + fy*p.y/p.z)
    }
}

@Serializable
data class Depth(val timestampNs: String, val file: String, val confidence: String,
                 val size: List<Int>, val calibrationId: String, val source: String? = null)

@Serializable
data class Frame(val frameId: Int, val segment: Int, val timestampNs: String,
                 val cameraId: String, val tracking: String, val rgb: String,
                 val imageSize: List<Int>, val intrinsicsPx: Lens,
                 val scanFromCameraGL: Pose, val depth: Depth?, val objectCrop: Boolean = false, val objectCount: Int = 0,
                 val fullColor: Boolean = false,
                 // Normalized JPEG coordinates at the first, top-right and bottom-left grid samples.
                 val photoUv: List<Float> = emptyList(),
                 val photoSize: List<Int> = emptyList())

data class Sample(val frame: Frame, val colors: IntArray, val mm: IntArray, val confidence: ByteArray,
                  val originalJpeg: (() -> ByteArray)? = null)
data class Point(val position: Vec, val rgb: Int)
data class Stats(val accepted: Int, val meanConfidence: Int)

interface FrameSource {
    val isRoom: Boolean get() = false
    val frames: List<Frame>
    fun read(index: Int): Sample
}

private data class Cell(val x: Int, val y: Int, val z: Int)

class Replay(val source: FrameSource, private val maxPoints: Int = 150_000) {
    private val cells = linkedMapOf<Cell,Point>()
    private val seen = mutableSetOf<Long>()
    val points get() = cells.values
    var cursor = 0
        private set
    var stats = Stats(0,0)
        private set
    val current get() = source.frames.getOrNull(cursor-1)
    val finished get() = cursor == source.frames.size
    val delayMs: Long get() = if (cursor == 0 || finished) 0 else
        (source.frames[cursor].timestampNs.toLong() - current!!.timestampNs.toLong()) / 1_000_000

    fun seek(target: Int) {
        require(target in 0..source.frames.size)
        if (target < cursor) {
            cursor = 0
            stats = Stats(0,0)
            cells.clear()
            seen.clear()
        }
        while (cursor < target) step()
    }

    fun step() {
        if (finished) return
        val sample = source.read(cursor)
        val f = sample.frame
        require(f.segment == source.frames.first().segment) { "Unregistered segment at frame ${f.frameId}" }
        val stamp = f.depth?.timestampNs?.toLong()
        var count = 0
        var total = 0
        if (stamp != null && f.tracking == "TRACKING" && seen.add(stamp)) {
            val width = f.imageSize.first()
            for (i in sample.mm.indices) {
                val quality = sample.confidence[i].toInt() and 255
                if (sample.mm[i] == 0 || quality == 0) continue
                count++
                total += quality
                val p = f.intrinsicsPx.unproject(i % width, i / width, sample.mm[i]/1000.0, f.scanFromCameraGL)
                val resolution = if (source.isRoom) 20 else if (f.objectCrop) 250 else 100
                val cell = Cell((p.x*resolution).roundToInt(), (p.y*resolution).roundToInt(), (p.z*resolution).roundToInt())
                if (cells.size < maxPoints) cells.getOrPut(cell) { Point(p, sample.colors[i]) }
            }
        }
        stats = Stats(count, if (count == 0) 0 else total/count)
        cursor++
    }
}
