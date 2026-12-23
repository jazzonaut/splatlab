package splatlab

import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.abs

/** Confined to the producer thread until recording ends. */
class Recording(val mode: String, val simulated: Boolean = false) : FrameSource {
    private val samples = mutableListOf<Sample>()
    override val frames = mutableListOf<Frame>()
    override fun read(index: Int) = samples[index]
    // Camera capture already maintains live coverage. Build the finer replay
    // grid only when a consumer requests it, then keep that instance current.
    private val pointCloud = lazy(LazyThreadSafetyMode.NONE) {
        Replay(this).also { it.seek(frames.size) }
    }
    val replay by pointCloud
    val full get() = frames.size >= 32
    var gaps = 0

    fun accepts(time: Long, pose: Pose): Boolean {
        if (full) return false
        val last = frames.lastOrNull() ?: return true
        if (time - last.timestampNs.toLong() < 400_000_000L) return false
        val delta = last.scanFromCameraGL.center - pose.center
        val dot = pose.qxyzw.indices.sumOf { pose.qxyzw[it] * last.scanFromCameraGL.qxyzw[it] }
        return delta.x*delta.x + delta.y*delta.y + delta.z*delta.z >= .0009 || abs(dot) < .999
    }

    fun append(sample: Sample) {
        require(!full && sample.frame.frameId == frames.size+1)
        require(sample.frame.segment == 0 && sample.frame.tracking == "TRACKING")
        samples.add(sample)
        frames.add(sample.frame)
        if (pointCloud.isInitialized()) replay.step()
    }
}

/** Address a camera plane relative to its buffer position, including row padding. */
class Raster(buffer: ByteBuffer, private val row: Int, private val pixel: Int) {
    private val data = buffer.slice().order(ByteOrder.LITTLE_ENDIAN)
    fun byte(x: Int,y: Int) = data.get(y*row+x*pixel).toInt() and 255
    fun depth(x: Int,y: Int) = data.getShort(y*row+x*pixel).toInt() and 65535
}

fun writeCapture(root: File, id: String, source: FrameSource, mode: String, gaps: Int,
                 encode: (File, Sample) -> Unit): File {
    require(id.matches(Regex("[a-zA-Z0-9_-]+")) && source.frames.isNotEmpty())
    val folder = root.resolve(id)
    require(!folder.exists())
    val stage = root.resolve(".$id.tmp")
    check(stage.mkdirs())
    try {
        writeCaptureContents(stage,id,source,mode,gaps,encode)
        check(stage.renameTo(folder)) { "Could not finalize scan" }
    } finally {
        if (stage.exists()) stage.deleteRecursively()
    }
    return folder
}

internal fun writeCaptureContents(stage: File, id: String, source: FrameSource, mode: String,
                                  gaps: Int, encode: (File, Sample) -> Unit) {
    val cameras = mutableMapOf<String,Calibration>()
    for (name in listOf("rgb","depth","confidence")) stage.resolve("capture/$name").mkdirs()
    source.frames.forEachIndexed { index, f ->
        val sample = source.read(index)
        val calibration = Calibration(f.imageSize, f.intrinsicsPx,"rectified-registered")
        require(cameras.getOrPut(f.cameraId) { calibration } == calibration)
        encode(stage.resolve(f.rgb),sample)
        sample.originalJpeg?.let { jpeg ->
            val photos = stage.resolve("capture/originals")
            check(photos.isDirectory || photos.mkdir())
            photos.resolve(f.frameId.toString().padStart(6,'0')+".jpg").writeBytes(jpeg())
        }
        f.depth?.let {
            val buf = ByteBuffer.allocate(sample.mm.size*2).order(ByteOrder.LITTLE_ENDIAN)
            sample.mm.forEach { value -> buf.putShort(value.toShort()) }
            stage.resolve(it.file).writeBytes(buf.array())
            stage.resolve(it.confidence).writeBytes(sample.confidence)
        }
    }
    stage.resolve("capture/cameras.json").writeText(Json.encodeToString(cameras))
    stage.resolve("capture/frames.jsonl").writeText(source.frames.joinToString("\n") { Json.encodeToString(it) })
    val simulation = (source as? Recording)?.simulated == true
    val manifest = Manifest(1,id,source.frames.size,"m","sRGB",mode,gaps,
        if (simulation) SimulatedDepth.SOURCE else null)
    stage.resolve("manifest.json").writeText(Json.encodeToString(manifest))
}

fun writeDataset(folder: File, output: OutputStream) {
    ZipOutputStream(output.buffered()).use { zip ->
        // COLMAP world-to-camera = rotate 180 degrees about X after inverting
        // the GL camera pose. Image observations are intentionally empty.
        val cameras = StringBuilder()
        val images = StringBuilder()
        folder.resolve("capture/frames.jsonl").forEachLine { line ->
            val frame = Json.decodeFromString<Frame>(line)
            val id = frame.frameId
            val (w,h) = frame.imageSize
            val (fx,fy,cx,cy) = frame.intrinsicsPx
            cameras.append("$id PINHOLE $w $h $fx $fy ${cx+.5} ${cy+.5}\n")
            val pose = frame.scanFromCameraGL
            val (qx,qy,qz,qw) = pose.qxyzw
            val center = pose.rotate(pose.center, inverse = true)
            images.append("$id $qx $qw $qz ${-qy} ${-center.x} ${center.y} ${center.z} $id ${frame.rgb.substringAfterLast('/')}\n\n")
        }
        fun text(path: String, value: String) {
            zip.putNextEntry(ZipEntry(path))
            zip.write(value.toByteArray())
            zip.closeEntry()
        }
        text("sparse/0/cameras.txt",cameras.toString())
        text("sparse/0/images.txt",images.toString())
        text("sparse/0/points3D.txt","# Pose-only export. No tracks.\n")
        val metadata = Json.decodeFromString<Manifest>(folder.resolve("manifest.json").readText())
        val note = if (metadata.depthSource == SimulatedDepth.SOURCE)
            "Simulated depth and composited RGB. Only the virtual spheres have depth.\n" else ""
        val originals = if (folder.resolve("capture/originals").isDirectory)
            "Original camera JPEGs (uncropped, including background): capture/originals. Use capture/rgb for registered poses.\n" else ""
        text("README.txt",note+originals+"Pose-only COLMAP model: sparse/0\nImage folder: capture/rgb\nNo feature tracks or triangulated points.\n")
        folder.walkTopDown().filter { it.isFile }.forEach { file ->
            zip.putNextEntry(ZipEntry(file.relativeTo(folder).invariantSeparatorsPath))
            file.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }
}
