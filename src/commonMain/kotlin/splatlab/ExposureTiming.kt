package splatlab

import kotlin.math.*

/** Prefer a short pause during long exposures. The pose is only a prediction
 * of blur, so continuous movement still gets regular image quality checks. */
internal class ExposureTiming(private val objectMode: Boolean) {
    var exposureNs = 0L
        private set
    var slow = false
        private set
    private var previous: Pose? = null
    private var previousNs = 0L
    private var waitingSince: Long? = null

    fun update(ns: Long) {
        exposureNs = ns
        slow = ns >= if (slow) 15_000_000L else 22_000_000L
        if (!slow) reset()
    }

    fun reset() {
        previous = null
        waitingSince = null
    }

    fun defer(time: Long, pose: Pose, eligible: Boolean): Boolean {
        if (!slow) return false
        val last = previous
        val dt = time-previousNs
        previous = pose
        previousNs = time
        if (!eligible || dt !in 1..250_000_000L || last == null) {
            waitingSince = null
            // Sample motion before the first shot, including after tracking resumes.
            return eligible && last == null
        }
        val d = pose.center-last.center
        val dot = pose.qxyzw.indices.sumOf { pose.qxyzw[it]*last.qxyzw[it] }
        val angle = 2*acos(abs(dot).coerceAtMost(1.0))
        // Approximate angular displacement during exposure using typical
        // working distances. A 160-pixel preview spans about one radian.
        val travel = sqrt(d.x*d.x+d.y*d.y+d.z*d.z)/(if (objectMode) .5 else 1.5)
        val smear = (angle+travel)*exposureNs/dt
        val start = waitingSince ?: time
        if (smear < .008 || time-start >= 180_000_000L) {
            waitingSince = null
            return false
        }
        waitingSince = start
        return true
    }
}
