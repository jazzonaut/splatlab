package splatlab

import java.io.File
import java.security.MessageDigest
import javax.imageio.ImageIO

class ScanFiles(directory: File) : ScanDirectory(directory, { file,w,h ->
    val image = requireNotNull(ImageIO.read(file))
    require(image.width == w && image.height == h)
    image.getRGB(0,0,w,h,null,0,w)
}) {
    fun digest(): String {
        val sha = MessageDigest.getInstance("SHA-256")
        val files = mutableSetOf("manifest.json","capture/cameras.json","capture/frames.jsonl")
        frames.forEach { f ->
            files.add(f.rgb)
            f.depth?.let { files.add(it.file); files.add(it.confidence) }
        }
        files.sorted().forEach { path ->
            val file = input(path)
            sha.update("$path\n${file.length()}\n".toByteArray())
            file.inputStream().buffered().use { stream ->
                val buf = ByteArray(65536)
                while (true) {
                    val n = stream.read(buf)
                    if (n < 0) break
                    sha.update(buf,0,n)
                }
            }
        }
        return java.util.HexFormat.of().formatHex(sha.digest())
    }
}

fun exportCloud(folder: File, scan: ScanFiles, replay: Replay): File {
    require(replay.points.isNotEmpty())
    require(folder.mkdirs()) { "Choose a new output directory" }
    val ply = folder.resolve("points.ply")
    val simulated = scan.manifest.depthSource == SimulatedDepth.SOURCE
    writePly(ply.outputStream(), replay.points, simulated)
    folder.resolve("provenance.json").writeText("""
        {
          "datasetSha256": "${scan.digest()}",
          "frameId": ${replay.current!!.frameId},
          "simulatedDepth": $simulated,
          "coordinates": "S, right-handed, metres",
          "colorSpace": "sRGB",
          "engine": "cpu-first-v1", "cellMm": 10, "seed": null
        }
    """.trimIndent())
    return ply
}
