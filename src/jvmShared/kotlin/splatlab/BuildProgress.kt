package splatlab

/** Fraction is an estimate across stages. Counts within a stage are completed
 * work, never inferred from a timer or the pass that won validation. */
internal data class BuildProgress(val stage: String, val fraction: Double, val done: Int, val total: Int)

internal class BuildMeter(private val report: (BuildProgress) -> Unit) {
    private var start = 0.0
    private var end = 0.0
    private var stage = ""
    private var total = 0
    private var done = 0

    fun begin(name: String, units: Int, until: Double) {
        require(units > 0 && until in 0.0..1.0)
        start = end
        end = maxOf(start,until)
        stage = name
        total = units
        done = 0
        emit()
    }

    fun advance() {
        if (done >= total) return
        done++
        emit()
    }

    private fun emit() = report(BuildProgress(stage,start+(end-start)*done/total,done,total))
}
