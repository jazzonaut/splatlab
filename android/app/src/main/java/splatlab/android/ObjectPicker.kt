package splatlab.android

import com.google.ar.core.*
import splatlab.ObjectBox
import splatlab.Vec
import splatlab.reliableHitDepth
import splatlab.Pose as ScanPose
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.*

internal data class BoxView(val outlines: List<FloatArray> = emptyList(), val count: Int = 0,
    val adding: Boolean = false,
    val widthCm: Int = 0, val trimmed: Boolean = false, val shallow: Boolean = false, val warning: String? = null)

internal class ObjectPicker(private val publish: (BoxView) -> Unit) {
    private val pending = ConcurrentLinkedQueue<Pair<Float,Float>>()
    private var adding = false
    fun toggleAdd() { pending.add(-5f to 0f) }
    var distanceCm = 0
        private set
    val boxes = mutableListOf<ObjectBox>()
    @Volatile private var warning: String? = null
    fun tap(x: Float,y: Float) { pending.add(x to y) }
    fun resize(delta: Int) { pending.add(-1f to delta.toFloat()) }
    fun toggleDepth() { pending.add(-4f to 0f) }
    fun undo() { pending.add(-2f to 0f) }
    val active get() = boxes.isNotEmpty() || pending.isNotEmpty()
    val blocked get() = warning != null

    fun lost() {
        if (pending.isNotEmpty()) {
            pending.clear()
            warning = "Wait for tracking, then tap again"
        }
        publish(state(emptyList()))
    }

    private fun state(lines: List<FloatArray>) = BoxView(lines,boxes.size,adding,
        boxes.lastOrNull()?.widthCm ?: 0,boxes.lastOrNull()?.trimmed == true,boxes.lastOrNull()?.shallow == true,warning)

    fun update(frame: Frame, origin: Anchor, pose: ScanPose, raw: Raw?, session: Session, locked: Boolean) {
        while (true) {
            val (x,y) = pending.poll() ?: break
            if (locked) continue
            warning = null
            when {
                x == -5f -> adding = !adding
                x == -4f -> boxes.lastOrNull()?.let { boxes[boxes.lastIndex] = it.toggleDepth() }
                x == -3f -> adding = false
                x == -2f -> { boxes.removeLastOrNull(); adding = false }
                x == -1f -> boxes.lastOrNull()?.let { boxes[boxes.lastIndex] = it.resized(it.widthCm+y.toInt()) }
                adding && boxes.size == 4 -> warning = "Four boxes max. Undo or keep these."
                else -> {
                    val box = raw?.let { place(frame,origin,pose,it,session,x,y) }
                    if (box == null) warning = "No reliable depth here. Move sideways and tap again."
                    else {
                        if (adding || boxes.isEmpty()) boxes.add(box)
                        else boxes[boxes.lastIndex] = box.resized(boxes.last().widthCm).let {
                            if (boxes.last().shallow) it.toggleDepth() else it
                        }
                        adding = false
                    }
                }
            }
        }
        distanceCm = boxes.lastOrNull()?.let { box ->
            val center = box.corners().reduce(Vec::plus)*.125
            val d = center-pose.center
            (100*sqrt(d.x*d.x+d.y*d.y+d.z*d.z)).roundToInt()
        } ?: 0
        val lens = textureLens(frame.camera,1000,1000)
        val lines = boxes.mapNotNull { box ->
            val texture = FloatArray(18)
            for ((i,p) in (box.corners()+box.hit).withIndex()) {
                val (u,v) = lens.project(p,pose) ?: return@mapNotNull null
                texture[2*i] = (u/1000).toFloat()
                texture[2*i+1] = (v/1000).toFloat()
            }
            FloatArray(18).also {
                frame.transformCoordinates2d(Coordinates2d.TEXTURE_NORMALIZED,texture,Coordinates2d.VIEW,it)
            }
        }
        publish(state(lines))
    }

    fun dismiss() { pending.add(-3f to 0f) }

    private fun place(frame: Frame, origin: Anchor, pose: ScanPose, raw: Raw, session: Session,
                      x: Float, y: Float): ObjectBox? {
        val uv = FloatArray(2)
        frame.transformCoordinates2d(Coordinates2d.VIEW,floatArrayOf(x,y),Coordinates2d.TEXTURE_NORMALIZED,uv)
        val u = floor(uv[0]*raw.width).toInt()
        val v = floor(uv[1]*raw.height).toInt()
        val z = reliableHitDepth(u,v,raw.width,raw.height,raw.mm,raw.quality) ?: return null
        val lens = textureLens(frame.camera,raw.width,raw.height)
        // Use the exact tap ray. The integer pixel is only for the depth lookup.
        val range = z/1000.0
        val hit = pose.center + pose.rotate(Vec((uv[0]*raw.width-lens.cx)*range/lens.fx,
            (lens.cy-uv[1]*raw.height)*range/lens.fy,-range))
        val base = origin.pose
        val up = base.inverse().rotateVector(floatArrayOf(0f,1f,0f))
        val world = base.transformPoint(floatArrayOf(hit.x.toFloat(),hit.y.toFloat(),hit.z.toFloat()))
        val table = if (raw.simulatedColors != null) null else session.getAllTrackables(Plane::class.java)
            .asSequence().filter { it.trackingState == TrackingState.TRACKING && it.subsumedBy == null &&
                it.type == Plane.Type.HORIZONTAL_UPWARD_FACING && it.centerPose.ty() < world[1]-.01f &&
                it.isPoseInPolygon(Pose.makeTranslation(world[0],it.centerPose.ty(),world[2])) }
            .maxOfOrNull { (it.centerPose.ty()-world[1]).toDouble() }
        val cm = (z*.045).roundToInt().coerceIn(14,100)
        return ObjectBox.place(hit,pose,Vec(up[0].toDouble(),up[1].toDouble(),up[2].toDouble()),cm,table)
    }
}
