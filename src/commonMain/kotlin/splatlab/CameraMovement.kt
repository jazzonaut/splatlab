package splatlab

import kotlin.math.*

internal enum class MoveArrow { LEFT, RIGHT, UP, DOWN, NEARER, FARTHER }
internal data class CameraMovement(val arrow: MoveArrow, val label: String, val returning: Boolean = false)

// All positions are in the same scan coordinates. Screen axes follow display
// rotation, whereas stored camera poses follow the sensor's native orientation.
internal fun cameraMovement(mode: ScanMode, frames: List<Frame>, screen: Pose,
                            progress: GuideProgress, view: ViewDirection,
                            recover: Boolean = false): CameraMovement? {
    if (frames.isEmpty() || frames.size >= mode.frameLimit) return null
    if (mode == ScanMode.FULL && !view.levelEnough) return view.levelCorrection()
    val last = frames.last().scanFromCameraGL
    fun local(delta: Vec) = screen.rotate(delta,inverse=true)
    fun horizontal(sign: Int, verb: String, returning: Boolean = false) =
        if (sign < 0) CameraMovement(MoveArrow.LEFT,"$verb left",returning)
        else CameraMovement(MoveArrow.RIGHT,"$verb right",returning)

    if (recover) {
        val back = local(last.center-screen.center)
        if (abs(back.z) > max(.04,hypot(back.x,back.y))) {
            return if (back.z > 0) CameraMovement(MoveArrow.FARTHER,"Pull phone back",true)
                else CameraMovement(MoveArrow.NEARER,"Move phone closer",true)
        }
        // A turn in place needs a change of aim, not a step in the wrong direction.
        val aim = hypot(back.x,back.y) < .02
        val d = if (aim) local(last.rotate(Vec(0.0,0.0,-1.0))) else back
        if (aim && hypot(d.x,d.y) < .04) return null
        val verb = if (aim) "Aim" else "Move"
        return if (abs(d.x) >= abs(d.y)) horizontal(d.x.sign.toInt(),verb,true)
            else if (d.y > 0) CameraMovement(MoveArrow.UP,"$verb up",true)
            else CameraMovement(MoveArrow.DOWN,"$verb down",true)
    }

    // Follow either sweep direction. Ignore hand tremor and pure rotations.
    var side = 1
    var across = 0
    var changedRow = false
    for (i in frames.lastIndex downTo max(1,frames.lastIndex-7)) {
        val d = local(frames[i].scanFromCameraGL.center-frames[i-1].scanFromCameraGL.center)
        if (mode == ScanMode.SURFACE && abs(d.y) >= .02 && abs(d.y) > abs(d.x)) {
            if (across > 0) break
            changedRow = true
        } else if (abs(d.x) >= .012) {
            if (across == 0) side = d.x.sign.toInt() * (if (changedRow) -1 else 1)
            across++
            if (mode != ScanMode.SURFACE || changedRow) break
        }
    }

    // Pick up a deliberate change of direction before the next shutter event.
    val live = local(screen.center-last.center)
    if (abs(live.x) > max(.022,abs(live.y))) side = live.x.sign.toInt()

    // Prefer continuing around the subject, unless a closer gap lies behind us.
    fun towardGap(mask: Int, current: Int, count: Int): Int {
        fun distance(step: Int) = (1..count).firstOrNull {
            mask and (1 shl ((current+count+it*step)%count)) == 0
        } ?: count
        return if (distance(-side) < distance(side)) -side else side
    }

    return when (mode) {
        ScanMode.FULL -> when {
            progress.directions == SECTORS -> if (progress.extra == 0)
                CameraMovement(MoveArrow.UP,"Lift phone") else null
            else -> horizontal(if (progress.current >= 0 && progress.sectors and (1 shl progress.current) != 0)
                towardGap(progress.sectors,progress.current,SECTORS) else side,"Circle")
        }
        ScanMode.PARTIAL -> horizontal(side,"Move")
        ScanMode.SURFACE -> if (!changedRow && across >= 5) CameraMovement(MoveArrow.DOWN,"Slide down one row")
            else horizontal(side,"Slide")
        ScanMode.FREE -> horizontal(side,"Move")
        ScanMode.ROOM -> {
            val map = progress.room
            if (map == null || map.path.size < 4) return horizontal(side,"Step")
            val sector = ((map.heading*ROOM_SECTORS/(2*PI)).roundToInt()+ROOM_SECTORS)%ROOM_SECTORS
            when (map.stage()) {
                RoomStage.WALLS -> horizontal(towardGap(map.sectors,sector,ROOM_SECTORS),"Step")
                RoomStage.UPPER -> if (view.elevation > -18) CameraMovement(MoveArrow.UP,"Aim higher")
                    else horizontal(towardGap(map.upper,sector,ROOM_SECTORS),"Step")
                RoomStage.LOWER -> if (view.elevation < 18) CameraMovement(MoveArrow.DOWN,"Aim lower")
                    else horizontal(towardGap(map.lower,sector,ROOM_SECTORS),"Step")
                RoomStage.RETURN -> {
                    val start = map.path.first()
                    val d = local(Vec(start.x-map.camera.x,0.0,start.z-map.camera.z))
                    when {
                        abs(d.x) >= .15 -> horizontal(d.x.sign.toInt(),"Start is")
                        d.z < 0 -> CameraMovement(MoveArrow.NEARER,"Start ahead")
                        else -> horizontal(side,"Turn")
                    }
                }
                RoomStage.DONE -> null
                else -> horizontal(side,"Step")
            }
        }
    }
}
