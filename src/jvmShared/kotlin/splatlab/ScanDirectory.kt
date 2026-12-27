package splatlab

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class Manifest(val schemaVersion: Int, val scanId: String, val frameCount: Int,
                    val units: String, val colorSpace: String, val mode: String = "Replay", val trackingGaps: Int = 0,
                    val depthSource: String? = null, val captureChecks: Map<String,Int> = emptyMap())

@Serializable
data class Calibration(val size: List<Int>, val lens: Lens, val domain: String)

open class ScanDirectory(directory: File, private val decode: (File, Int, Int) -> IntArray) : FrameSource {
    private val root = directory.canonicalFile
    protected fun input(name: String): File {
        val file = root.resolve(name).canonicalFile
        require(file.toPath().startsWith(root.toPath()) && file.isFile) { "Invalid input $name" }
        return file
    }
    private val json = Json { ignoreUnknownKeys = true }
    val manifest = json.decodeFromString<Manifest>(input("manifest.json").readText())
    override val isRoom = manifest.mode == ScanMode.ROOM.title
    val simulatedDepth get() = manifest.depthSource == SimulatedDepth.SOURCE || manifest.depthSource == SimulatedRoom.SOURCE
    private val cameras = json.decodeFromString<Map<String,Calibration>>(input("capture/cameras.json").readText())
    override val frames = input("capture/frames.jsonl").readLines().mapIndexed { i,line ->
        try {
            json.decodeFromString<Frame>(line)
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid frame record ${i+1}",e)
        }
    }

    init {
        require(manifest.schemaVersion == 1 && manifest.units == "m" && manifest.colorSpace == "sRGB")
        require(frames.isNotEmpty() && frames.size == manifest.frameCount)
        frames.forEachIndexed { index,f ->
            val prev = frames.getOrNull(index-1)
            val camera = Calibration(f.imageSize, f.intrinsicsPx,"rectified-registered")
            val valid = f.timestampNs.toLongOrNull()?.let { it >= 0 } == true &&
                (prev == null || (prev.frameId < f.frameId && prev.timestampNs.toLong() < f.timestampNs.toLong())) &&
                f.imageSize.size == 2 && f.imageSize.all { it in 1..8192 } &&
                cameras[f.cameraId] == camera && f.depth?.let {
                    it.size == f.imageSize && cameras[it.calibrationId] == camera &&
                        it.timestampNs.toLongOrNull()?.let { t -> t >= 0 } == true
                } != false
            require(valid) { "Invalid order, timestamp or calibration at frame ${f.frameId}" }
        }
    }

    private fun original(index: Int) = "capture/originals/"+frames[index].frameId.toString().padStart(6,'0')+".jpg"

    internal fun detail(index: Int, sample: Sample, limit: Int = 960): Sample {
        if (!root.resolve(original(index)).isFile) return sample
        val file = input(original(index))
        val (w,h) = jpegSize(file) ?: return sample
        if (w <= 0 || h <= 0 || w.toLong()*h > 100_000_000) return sample
        return decodeOriginal(sample,file,w,h,limit)
    }

    protected open fun decodeOriginal(sample: Sample,file: File,w: Int,h: Int,limit: Int): Sample {
        return registeredDetail(sample,w,h,decode(file,w,h),limit)
    }

    internal fun hasTexture(index: Int): Boolean {
        val uv = frames[index].photoUv
        return uv.size == 6 && uv.all { it.isFinite() } && root.resolve(original(index)).isFile
    }

    internal fun textureFile(index: Int): File? =
        if (hasTexture(index)) input(original(index)) else null

    internal fun copyPhoto(index: Int,output: java.io.OutputStream) {
        input(if (hasTexture(index)) original(index) else frames[index].rgb).inputStream().use { it.copyTo(output) }
    }

    override fun read(index: Int): Sample {
        val f = frames[index]
        try {
            val (w,h) = f.imageSize
            val colors = decode(input(f.rgb),w,h)
            require(colors.size == w*h)
            val d = f.depth ?: return Sample(f,colors,intArrayOf(),byteArrayOf())
            val raw = input(d.file)
            val conf = input(d.confidence)
            require(raw.length() == 2L*w*h && conf.length() == 1L*w*h) { "Incorrect depth or confidence size" }
            val buffer = ByteBuffer.wrap(raw.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            return Sample(f,colors,IntArray(w*h) { buffer.short.toInt() and 65535 },conf.readBytes())
        } catch (e: Exception) {
            throw IllegalArgumentException("Frame ${f.frameId}: ${e.message}",e)
        }
    }

}
