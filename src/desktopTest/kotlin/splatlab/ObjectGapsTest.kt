package splatlab

import kotlin.test.*

class ObjectGapsTest {
    private val lens = Lens(100.0,100.0,40.0,30.0)
    private val depth = IntArray(80*60) { 1000 }
    private val confidence = ByteArray(depth.size) { -1 }
    private val gaps = ObjectGaps()
    private val mask = BooleanArray(depth.size) { true }
    private val center = 30*80+40
    private fun observe(x: Double, stamp: Long?, selected: BooleanArray? = mask) =
        gaps.update(Pose(listOf(0.0,0.0,0.0,1.0),listOf(x,0.0,0.0)),
            lens,80,depth,confidence,selected,stamp)

    @Test fun onlyIndependentAcceptedAnglesClearTheVisibleSurface() {
        assertTrue(observe(0.0,1))
        observe(.15,null)
        observe(.15,1)
        observe(.02,2)
        assertTrue(gaps.stripes[center])
        observe(.15,3)
        assertFalse(gaps.stripes[center])
        assertTrue(gaps.stripes[center+35])
        depth.fill(800)
        assertTrue(observe(.15,null))
        assertTrue(gaps.stripes[center])
    }

    @Test fun movingAroundASphereClearsOverlapAndKeepsNewEdgesStriped() {
        val raster = SimulatedDepth.Raster(160,120)
        val k = Lens(140.0,140.0,80.0,60.0)
        fun tick(x: Double, stamp: Long?) {
            val p = Pose(listOf(0.0,0.0,0.0,1.0),listOf(x,0.0,0.0))
            SimulatedDepth.render(k,p,raster)
            gaps.update(p,k,raster.width,raster.mm,raster.confidence,null,stamp)
        }
        tick(0.0,1)
        val first = gaps.stripes.count { it }
        assertTrue(first > 1000)
        tick(.18,null)
        assertTrue(gaps.stripes.count { it } > first*.8)
        tick(.18,2)
        assertFalse(gaps.stripes[60*160+60])
        assertTrue(gaps.stripes.count { it } in 12 until first/2)
        assertFalse(gaps.stripes.indices.any { gaps.stripes[it] && raster.mm[it] == 0 })
    }

    @Test fun ignoresBackgroundWeakAndMissingDepth() {
        assertFalse(observe(0.0,1,null))
        for (i in depth.indices) if (i%80 in 30..50 && i/80 in 20..40) depth[i] = 550
        confidence[center+1] = 20
        depth[center-1] = 0
        assertTrue(observe(0.0,2,null))
        assertTrue(gaps.stripes[center])
        for (i in listOf(center-1,center+1,center+20)) assertFalse(gaps.stripes[i])
        mask[center] = false
        observe(0.0,3)
        assertFalse(gaps.stripes[center])
    }
}
