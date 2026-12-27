package splatlab.android

import splatlab.Sample
import kotlin.math.abs

internal fun checkLabel(key: String) = when (key) {
    "saved" -> "Photos saved"
    "cameraUnavailable" -> "Camera image unavailable"
    "cameraBusy" -> "Camera buffers busy"
    "frameExpired" -> "Expired camera frame"
    "timestampMismatch" -> "Photo timestamp missing or out of sync"
    "trackingLost" -> "Tracking paused"
    "trackingStopped" -> "Tracking ended"
    "cameraStalled" -> "Camera stopped delivering new frames"
    "waitingForTilt" -> "Camera aimed too far up or down"
    "captureInterval" -> "Waiting for photo interval"
    "poseJump" -> "Position changed too quickly"
    "selectionBlocked" -> "Selection needs confirmation"
    "selectionMiss" -> "Selection out of view"
    "selectionDepthMissing" -> "No depth for selection"
    "selectionQuality" -> "Selected area clipped or blurry"
    "encoderBusy" -> "Still saving previous photo"
    "storageFull" -> "Storage unavailable"
    "waitingForStability" -> "Waiting for a steadier view"
    "waitingForMovement" -> "Waiting for a new view"
    "tooDark" -> "Too dark"
    "glare" -> "Glare"
    "blur" -> "Blur"
    "insufficientDetail" -> "Too little detail"
    "insufficientOverlap" -> "Too little overlap"
    "photoOverlapVerified" -> "Room overlap confirmed from photos after depth disagreement"
    "roomReconnected" -> "Reconnected through a recent room photo"
    "weakMatches" -> "Too few matching details"
    "cameraError" -> "Camera error"
    else -> key
}

// LATEST_CAMERA_IMAGE may return the same frame repeatedly. Use elapsed
// time for detecting a freeze, and camera time for sampling fresh frames.
internal class FrameClock {
    enum class Tick { CHECK, PREVIEW, STALLED }
    private var lastChecked = 0L
    private var lastUpdateMs: Long? = null
    private var warned = false

    fun reset() {
        lastChecked = 0L
        lastUpdateMs = null
        warned = false
    }

    fun tick(timestamp: Long, nowMs: Long, frequent: Boolean): Tick {
        val interval = if (frequent) 50_000_000L else 150_000_000L
        if (timestamp > lastChecked && (lastChecked == 0L || warned || timestamp-lastChecked >= interval)) {
            lastChecked = timestamp
            lastUpdateMs = nowMs
            warned = false
            return Tick.CHECK
        }
        val start = lastUpdateMs ?: nowMs.also { lastUpdateMs = it }
        if (!warned && nowMs-start >= 3000) {
            warned = true
            return Tick.STALLED
        }
        return Tick.PREVIEW
    }
}

internal sealed interface PhotoAttempt {
    data class Taken(val sample: Sample, val detail: String = "") : PhotoAttempt
    data class Skipped(val key: String, val hint: String, val detail: String = hint,
                       val retryNextFrame: Boolean = false, val recoverView: Boolean = false,
                       val needsMotion: Boolean = false, val evidence: String? = null) : PhotoAttempt
}

// ARCore supplies the image for this frame. Some devices report its time
// close to the pose clock, others close to Android's camera clock. Never
// subtract the clocks from one another or reuse a previous frame's metadata.
internal fun matchesCameraImage(imageNs: Long, cameraNs: Long, frameNs: Long): Boolean =
    imageNs > 0 && (frameNs > 0 && abs(imageNs-frameNs) <= 10_000_000L ||
        cameraNs > 0 && abs(imageNs-cameraNs) <= 10_000_000L)

internal data class SensorTiming(val startNs: Long = 0, val exposureNs: Long = 0)

internal fun checkCameraImage(imageNs: Long, cameraNs: Long, frameNs: Long,
                              sensorTime: () -> SensorTiming): PhotoAttempt.Skipped? {
    if (matchesCameraImage(imageNs,cameraNs,frameNs)) return null
    if (imageNs <= 0) return PhotoAttempt.Skipped("timestampMismatch",
        "Photo timestamp is missing. Retrying…","Missing photo timestamp",retryNextFrame=true)
    val sensor = sensorTime()
    if (imageNs == sensor.startNs) return null
    // Allow a timestamp at mid-exposure as well as exposure start. Only
    // extend the window forward, using this frame's measured exposure.
    val start = sensor.startNs.takeIf { it > 0 } ?: cameraNs
    if (start > 0 && imageNs-start in 0..sensor.exposureNs/2) return null
    fun offset(ns: Long) = if (ns > 0) "${(imageNs-ns)/1000} µs" else "unavailable"
    return PhotoAttempt.Skipped("timestampMismatch","Photo and tracking times don’t match. Retrying…",
        "Photo time difference · Camera ${offset(cameraNs)} · Frame ${offset(frameNs)} · Sensor ${offset(sensor.startNs)}",
        retryNextFrame=true)
}

/** Keep only text and timing between attempts, never rejected camera buffers. */
internal class CaptureProgress(private val room: Boolean = false) {
    private var since: Long? = null
    private var nextAttempt = 0L
    var skipped: PhotoAttempt.Skipped? = null
        private set
    var lastResult = ""
        private set
    // Keep checking even at the exact reference pose. A verified match
    // changes the instruction before a new photo is eligible to save.
    var aligned = false
        private set
    var matchingRoom = false
        private set

    fun canCheck(ready: Boolean, full: Boolean) = !full && (ready || matchingRoom)

    fun early(normal: Boolean, elapsedNs: Long?) =
        (!normal && !matchingRoom) || elapsedNs != null && elapsedNs < 400_000_000L

    fun reset() {
        since = null
        aligned = false
        nextAttempt = 0L
        skipped = null
    }

    fun ready(time: Long, eligible: Boolean): Boolean {
        if (since == null) since = time
        if (!eligible) skipped = null
        return eligible && time >= nextAttempt
    }

    fun record(time: Long, result: PhotoAttempt) {
        skipped = result as? PhotoAttempt.Skipped
        nextAttempt = if (skipped?.retryNextFrame == true) time else time+120_000_000L
        lastResult = when (result) {
            is PhotoAttempt.Taken -> {
                matchingRoom = false
                aligned = false
                since = time
                "Photo saved" + result.detail
            }
            is PhotoAttempt.Skipped -> {
                if (room && result.recoverView) matchingRoom = true
                if (matchingRoom) aligned = result.needsMotion
                checkLabel(result.key) + " · " + result.detail
            }
        }
    }

    fun stalled(time: Long) = time-(since ?: time) >= 3_000_000_000L
}
