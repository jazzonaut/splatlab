package splatlab

import kotlin.math.*

enum class ScanMode(val title: String, val description: String) {
    SURFACE("Surface", "Slide across a wall, artwork or tabletop."),
    PARTIAL("Partial object", "Sweep around the visible side of a subject."),
    FULL("Full object", "Circle a stationary subject, then vary your height."),
    ROOM("Room", "Walk around a room and map walls and furniture."),
    FREE("Free", "Explore a scene with overlapping views.");

    val frameLimit get() = if (this == ROOM) ROOM_FRAMES else 32

    companion object {
        fun from(name: String) = entries.find { it.title == name } ?: if (name == "Object") PARTIAL else FREE
    }
}

internal fun zoomCoordinate(value: Float, center: Float, factor: Float) =
    center + (value-center)*factor

internal const val SECTORS = 24

// ARCore's world Y axis is vertical. The back camera looks along local -Z.
// Taking the camera axis rather than screen rotation works in landscape too.
internal data class ViewDirection(val heading: Double, val elevation: Double) {
    val levelEnough get() = abs(elevation) < 75

    // The camera looks along -Z, so a positive Z elevation means aiming down.
    fun levelCorrection() = if (elevation > 0) CameraMovement(MoveArrow.UP,"Aim higher")
        else CameraMovement(MoveArrow.DOWN,"Aim lower")

    companion object {
        fun fromCameraZ(z: FloatArray) = ViewDirection(
            atan2(z[0].toDouble(),z[2].toDouble())*180/PI,
            asin(z[1].toDouble().coerceIn(-1.0,1.0))*180/PI
        )
    }
}

internal data class GuideProgress(val sectors: Int = 0, val angle: Int = 0, val extra: Int = 0, val current: Int = -1,
                                  val room: RoomMap? = null) {
    val directions get() = sectors.countOneBits()
}

/** Direction and movement are measured separately from depth coverage. Only
 * commit a direction when the RGB image was actually saved. */
internal class ScanGuide(val mode: ScanMode) {
    private val survey = if (mode == ScanMode.ROOM) RoomSurvey() else null
    fun mapRoom(pose: Pose, sample: Sample? = null) {
        val map = survey ?: return
        if (sample != null) map.add(sample)
        progress = progress.copy(room=map.at(pose))
    }

    private val views = mutableListOf<ViewDirection>()
    private var start: Double? = null
    private var elevated = 0
    private val elevations = DoubleArray(SECTORS)
    var progress = GuideProgress()
        private set

    private fun sector(view: ViewDirection): Int {
        val delta = view.heading - (start ?: view.heading)
        return (((delta + 360) % 360)*SECTORS/360).roundToInt() % SECTORS
    }

    fun facing(view: ViewDirection) {
        if (mode == ScanMode.FULL && start != null) progress = progress.copy(current=sector(view))
    }

    private fun angle(a: ViewDirection, b: ViewDirection): Double {
        val e = a.elevation*PI/180
        val f = b.elevation*PI/180
        val dot = sin(e)*sin(f)+cos(e)*cos(f)*cos((a.heading-b.heading)*PI/180)
        return acos(dot.coerceIn(-1.0,1.0))*180/PI
    }

    // Recording.accepts also enforces timing and the overall frame budget.
    fun wants(last: Pose?, pose: Pose, view: ViewDirection): Boolean {
        if (mode == ScanMode.FREE) return true
        if (mode == ScanMode.FULL && !view.levelEnough) return false
        if (last == null) return true
        val d = pose.center-last.center
        val distance = sqrt(d.x*d.x+d.y*d.y+d.z*d.z)
        if (mode == ScanMode.ROOM) return distance >= .18 || angle(views.last(),view) >= 14
        if (distance < .03) return false
        return when (mode) {
            ScanMode.SURFACE -> {
                val local = last.rotate(d,inverse=true)
                hypot(local.x,local.y) >= .03
            }
            ScanMode.PARTIAL -> distance >= .06 || angle(views.last(),view) >= 5
            ScanMode.FULL -> {
                val i = sector(view)
                // Reserve 24 frames for the main ring and eight for another height.
                progress.sectors and (1 shl i) == 0 ||
                    (views.size-progress.directions < 8 && elevated and (1 shl (i/3)) == 0 && abs(elevations[i]-view.elevation) >= 12)
            }
            ScanMode.FREE, ScanMode.ROOM -> true
        }
    }

    // Full-object bridges share the eight extra slots with tilted shots.
    // Always leave one slot for each unseen main direction.
    fun canBridge(last: Pose, pose: Pose, view: ViewDirection): Boolean {
        val delta = pose.center-last.center
        val distance = sqrt(delta.x*delta.x+delta.y*delta.y+delta.z*delta.z)
        return when (mode) {
            ScanMode.ROOM -> distance >= .05 || angle(views.last(),view) >= 3
            ScanMode.PARTIAL -> distance >= .03
            ScanMode.FULL -> view.levelEnough && distance >= .03 &&
                views.size-progress.directions < 8 && angle(views.last(),view) >= 5
            else -> false
        }
    }

    fun captured(view: ViewDirection) {
        if (start == null) start = view.heading
        val i = sector(view)
        val bit = 1 shl i
        if (progress.sectors and bit == 0) elevations[i] = view.elevation
        else if (abs(elevations[i]-view.elevation) >= 12) elevated = elevated or (1 shl (i/3))
        val separation = views.maxOfOrNull { angle(it,view) } ?: 0.0
        progress = GuideProgress(progress.sectors or bit,max(progress.angle,separation.roundToInt()),elevated.countOneBits(),i)
        views.add(view)
    }

    fun hint(stats: CoverageStats, view: ViewDirection, amber: Boolean): String = when {
        mode == ScanMode.ROOM -> progress.room?.hint() ?: "Walk slowly along a wall"
        mode == ScanMode.FULL && !view.levelEnough -> "${view.levelCorrection().label} to see the side of the object."
        mode == ScanMode.FULL && progress.directions == SECTORS ->
            if (progress.extra == 0) "Now lift the phone and aim down at the top."
            else "Check the top and bottom, then save."
        mode == ScanMode.FULL && progress.directions >= 18 -> "Walk around to fill the gaps in the ring."
        mode == ScanMode.FULL -> "Walk around the object. Keep it centered."
        mode == ScanMode.SURFACE && stats.lateralCm < 10 -> "Slide sideways while facing the surface."
        mode == ScanMode.SURFACE && amber -> "Move back across the yellow dots."
        mode == ScanMode.SURFACE -> "Move down a little and scan back across."
        mode == ScanMode.PARTIAL && stats.frames < 4 -> "Step sideways. Keep the object centered."
        mode == ScanMode.PARTIAL && amber -> "Show the yellow areas from another angle."
        mode == ScanMode.PARTIAL -> "Check the edges of this side, then save."
        stats.frames >= 4 && stats.lateralCm < 6 -> "Step sideways. Keep the subject in view."
        amber -> "Step sideways to revisit the yellow dots."
        else -> "Move slowly. Keep part of the last view in sight."
    }
}
