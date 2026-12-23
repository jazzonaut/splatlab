package splatlab.android

import java.io.File
import java.nio.file.Files
import java.util.UUID

// Detach both folders before refreshing the library. Recreating the demo with
// the same ID cannot race background cleanup of the previous copy.
@Synchronized
internal fun detachScan(files: File, scan: File) {
    val id = scan.name
    require(id.matches(Regex("[a-zA-Z0-9_-]+")))
    val scans = files.resolve("scans")
    val models = files.resolve("models")
    require(scan == scans.resolve(id) && scan.resolve("manifest.json").isFile)
    val model = models.resolve(id)
    val trash = files.resolve("removed-scans")
    for (path in listOf(scans,models,scan,model,trash)) {
        require(!Files.isSymbolicLink(path.toPath()))
    }
    val batch = trash.resolve(UUID.randomUUID().toString())
    check(batch.mkdirs())
    batch.resolve("id").writeText(id)
    val oldModel = batch.resolve("model")
    if (model.exists()) check(model.renameTo(oldModel))
    if (!scan.renameTo(batch.resolve("capture"))) {
        if (oldModel.exists()) check(oldModel.renameTo(model))
        error("Unable to remove scan")
    }
}

// Also retry unfinished cleanup after process death. Never follow symlinks.
@Synchronized
internal fun cleanRemovedScans(files: File) {
    val trash = files.resolve("removed-scans")
    if (Files.isSymbolicLink(trash.toPath())) return
    for (batch in trash.listFiles().orEmpty()) {
        if (runCatching { UUID.fromString(batch.name) }.isFailure) continue
        if (Files.isSymbolicLink(batch.toPath())) continue
        runCatching {
            val model = batch.resolve("model")
            val marker = batch.resolve("id")
            // If interrupted between moves, restore the model to the visible
            // scan. An interrupted purge may have already deleted capture/.
            if (!batch.resolve("capture").exists() && model.exists() && marker.isFile) {
                val id = marker.readText()
                require(id.matches(Regex("[a-zA-Z0-9_-]+")))
                if (files.resolve("scans/$id/manifest.json").isFile) {
                    val original = files.resolve("models/$id")
                    if (!original.exists()) check(model.renameTo(original))
                }
            }
            Files.walk(batch.toPath()).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }.onFailure { android.util.Log.w("SplatLab","Will retry scan cleanup",it) }
    }
}
