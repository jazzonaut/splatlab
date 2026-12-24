package splatlab

import kotlin.math.*

internal const val ROOM_FRAMES = 128
internal const val ROOM_SECTORS = 12
internal data class MapPoint(val x: Double, val z: Double)
internal data class RoomCell(val point: MapPoint, val repeated: Boolean)
internal enum class RoomStage { LIMIT, START, EMPTY, STATIONARY, WALLS, DISTANCE, UPPER, LOWER, RETURN, DONE }
internal data class RoomMap(val path: List<MapPoint>, val surfaces: List<RoomCell>,
                            val camera: MapPoint, val heading: Double, val sectors: Int,
                            val upper: Int, val lower: Int) {
    val directions get() = sectors.countOneBits()
    val fromStart get() = path.firstOrNull()?.let { hypot(it.x-camera.x,it.z-camera.z) } ?: 0.0
    fun stage(): RoomStage = when {
        path.size >= ROOM_FRAMES -> RoomStage.LIMIT
        path.size < 4 -> RoomStage.START
        surfaces.isEmpty() -> RoomStage.EMPTY
        path.size >= 6 && path.none { hypot(it.x-path.first().x,it.z-path.first().z) > .3 } -> RoomStage.STATIONARY
        directions < ROOM_SECTORS -> RoomStage.WALLS
        path.none { hypot(it.x-path.first().x,it.z-path.first().z) > .7 } -> RoomStage.DISTANCE
        upper.countOneBits() < 4 -> RoomStage.UPPER
        lower.countOneBits() < 4 -> RoomStage.LOWER
        fromStart > .65 -> RoomStage.RETURN
        else -> RoomStage.DONE
    }
    fun hint(): String = when (stage()) {
        RoomStage.LIMIT -> "Save your room scan."
        RoomStage.START -> "Walk slowly along a wall."
        RoomStage.EMPTY -> "Move sideways past a doorway or furniture."
        RoomStage.STATIONARY -> "Walk sideways along the wall as you turn."
        RoomStage.WALLS -> "Walk toward a new wall and keep it in view."
        RoomStage.DISTANCE -> "Move along the walls for more viewpoints"
        RoomStage.UPPER -> "Tilt up along the walls for upper corners"
        RoomStage.LOWER -> "Tilt down for the floor and furniture"
        RoomStage.RETURN -> "Return toward the white start dot"
        RoomStage.DONE -> "Check the map for gaps, then save."
    }
}

/** Gravity-aligned XZ projection. Each cell needs two different viewpoints,
 * not two pixels of the same depth image, to become green. */
internal class RoomSurvey {
    private val path = mutableListOf<MapPoint>()
    private val first = mutableMapOf<Pair<Int,Int>,MapPoint>()
    private val cells = mutableMapOf<Pair<Int,Int>,RoomCell>()
    private val stamps = mutableSetOf<String>()
    private var snapshot = emptyList<RoomCell>()
    private var sectors = 0
    private var upper = 0
    private var lower = 0

    fun at(pose: Pose): RoomMap {
        val dir = pose.rotate(Vec(0.0,0.0,-1.0))
        return RoomMap(path.toList(),snapshot,MapPoint(pose.center.x,pose.center.z),
            atan2(dir.x,-dir.z),sectors,upper,lower)
    }

    fun add(sample: Sample) {
        val f = sample.frame
        val pose = f.scanFromCameraGL
        val here = MapPoint(pose.center.x,pose.center.z)
        path.add(here)
        val dir = pose.rotate(Vec(0.0,0.0,-1.0))
        val sector = ((atan2(dir.x,-dir.z)*ROOM_SECTORS/(2*PI)).roundToInt()+ROOM_SECTORS)%ROOM_SECTORS
        val bit = 1 shl sector
        if (abs(dir.y) < .57) sectors = sectors or bit
        if (dir.y > .29) upper = upper or bit
        if (dir.y < -.29) lower = lower or bit
        if (!stamps.add(f.depth?.timestampNs ?: return)) return
        val (w,h) = f.imageSize
        val stride = max(1,w/64)
        for (y in 0 until h step stride) for (x in 0 until w step stride) {
            val i = y*w+x
            if (sample.mm[i] !in 250..8000 || (sample.confidence[i].toInt() and 255) < 64) continue
            val p = f.intrinsicsPx.unproject(x,y,sample.mm[i]*.001,pose)
            // Exclude the horizontal floor and ceiling from the plan slice.
            if (p.y !in -1.0..0.8) continue
            val key = (p.x*10).roundToInt() to (p.z*10).roundToInt()
            val old = first[key]
            if (old == null && cells.size < 12000) {
                first[key] = here
                cells[key] = RoomCell(MapPoint(key.first*.1,key.second*.1),false)
            } else if (old != null && !cells.getValue(key).repeated && hypot(here.x-old.x,here.z-old.z) >= .25) {
                cells[key] = cells.getValue(key).copy(repeated=true)
            }
        }
        snapshot = cells.values.toList()
    }
}
