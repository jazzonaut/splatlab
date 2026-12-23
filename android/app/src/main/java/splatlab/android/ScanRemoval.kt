package splatlab.android

import java.io.File
import java.nio.file.Files
import java.util.UUID

// Detach both folders before refreshing the library. Recreating the demo with
// the same ID cannot race background cleanup of the previous copy.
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
    val oldModel = batch.resolve("model")
    if (model.exists()) check(model.renameTo(oldModel))
    if (!scan.renameTo(batch.resolve("capture"))) {
        if (oldModel.exists()) check(oldModel.renameTo(model))
        error("Unable to remove scan")
    }
}

// Also retry unfinished cleanup after process death. Never follow symlinks.
internal fun cleanRemovedScans(files: File) {
    val trash = files.resolve("removed-scans")
    if (Files.isSymbolicLink(trash.toPath())) return
    for (batch in trash.listFiles().orEmpty()) {
        if (runCatching { UUID.fromString(batch.name) }.isFailure) continue
        if (!batch.resolve("capture").exists()) {
            batch.delete() // Empty batch left after cleanup or a failed move.
            continue
        }
        runCatching {
            Files.walk(batch.toPath()).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }.onFailure { android.util.Log.w("SplatLab","Will retry scan cleanup",it) }
    }
}
