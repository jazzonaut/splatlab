package splatlab

import java.io.File
import kotlin.math.*
import kotlin.test.*

class QualityModelTest {
    private val lens = Lens(100.0,100.0,47.5,35.5)
    private fun scene(depth: Boolean, drift: Boolean = false): List<Sample> {
        val random = kotlin.random.Random(247)
        val texture = IntArray(180*72) { random.nextInt(45,180) }
        return listOf(0,6,12,18,24,30,2).mapIndexed { i,dx ->
            val t = dx/100.0 + if (drift && i == 6) .018 else 0.0
            val pose = Pose(listOf(0.0,0.0,0.0,1.0),listOf(t,0.0,0.0))
            val size = listOf(96,72)
            val f = Frame(i+1,0,"$i","cam","TRACKING","",size,lens,pose,
                if (depth) Depth("$i","","",size,"") else null)
            val rgb = IntArray(96*72) { p ->
                val v = texture[p/96*180+p%96+dx]
                if (i == 6) ((v*.8).roundToInt() shl 16) or (v shl 8) or (v*1.1).roundToInt()
                else v*0x10101
            }
            val n = if (depth) rgb.size else 0
            Sample(f,rgb,IntArray(n) { 1000 },ByteArray(n) { -1 })
        }
    }

    @Test fun stageProgressCountsActualWorkAndNeverRegresses() {
        val updates = mutableListOf<BuildProgress>()
        val meter = BuildMeter { updates.add(it) }
        meter.begin("Depth",2,.4)
        meter.advance()
        meter.advance()
        meter.advance()
        meter.begin("Validation",1,1.0)
        meter.advance()
        assertEquals(listOf(0.0,.2,.4,.4,1.0),updates.map { it.fraction })
        assertEquals(listOf(0,1,2,0,1),updates.map { it.done })
    }

    @Test fun revisitsReduceDriftAndCorrectColorChannels() {
        val samples = scene(true,true)
        val stats = RefineStats()
        val graph = ReconstructionGraph(samples.map { it.frame },stats)
        val poses = graph.solve({ Photo(samples[it]) }) {}
        assertTrue(stats.loops > 0,stats.toString())
        assertEquals(samples.first().frame,poses.first())
        assertTrue(abs(poses.last().scanFromCameraGL.center.x-.02) < .012)
        val gains = graph.gains.last()
        assertTrue(gains[0] > 1.1 && gains[2] < .97 && abs(gains[1]-1)<.01,gains.toList().toString())
    }

    @Test fun reconstructsTexturedPlaneWithoutSensorDepth() {
        val samples = scene(false)
        val stereo = WideStereo(samples.map { it.frame },BuildQuality.HIGH,{ i,_ -> samples[i] }) {}
        stereo.prepare()
        val result = stereo.depth(2)
        val valid = result.mm.filter { it > 0 }
        assertTrue(valid.size > 1200,valid.size.toString())
        assertTrue(valid.count { abs(it-1000) < 70 } > .9*valid.size)
        assertTrue(samples.all { it.mm.isEmpty() })
    }

    @Test fun textureSplitFitsAColorBoundaryWithinBudget() {
        val f = scene(false).first().frame
        val initial = SplatModel.isotropic(listOf(Vec(0.0,0.0,-1.0)),doubleArrayOf(.5,.5,.5),.8,doubleArrayOf(.08))
        val model = AdaptiveSplats(initial,2)
        val target = IntArray(96*72)
        model.render(f) { p,_,remain,_ ->
            val alpha = 1-remain[p%remain.size]
            val bright = (alpha*220).roundToInt()
            val dark = (alpha*35).roundToInt()
            target[p] = if (p%96 < 48) (bright shl 16) or (dark shl 8) or dark
                else (dark shl 16) or (bright shl 8) or bright
        }
        val before = model.render(f,target,true,collectTexture=true)
        assertEquals(1,model.splitTexture())
        assertEquals(2,model.count)
        assertTrue(model.render(f,target) < before*.7)
    }

    @Test fun anisotropicUpdateAndPlyRoundTrip() {
        val f = scene(false).first().frame
        val initial = SplatModel.isotropic(listOf(Vec(0.0,0.0,-1.0)),doubleArrayOf(.7,.5,.5),.8,doubleArrayOf(.08))
        val model = AdaptiveSplats(initial,20)
        val target = IntArray(96*72) {
            val x = it%96-48
            val y = it/96-36
            if (abs(x+y)<5 && abs(x-y)<22) 0xf0b099 else 0
        }
        val before = model.render(f,target)
        repeat(4) {
            model.render(f,target,true)
            model.update(false,RefineStats())
        }
        val after = model.render(f,target)
        assertTrue(after < before)
        val file = File.createTempFile("quality",".ply")
        try {
            model.save(file)
            val saved = file.inputStream().use(SplatModel::read)
            assertTrue(saved.data[15] != .8f)
            assertTrue(abs(saved.data[4]) > 1e-8f || abs(saved.data[6]) > 1e-8f)
            assertTrue(abs(AdaptiveSplats(saved,20).render(f,target)-after) < 1e-6)
        } finally { file.delete() }
    }

    @Test fun highResolutionRegistrationKeepsCrop() {
        val f = scene(false).first()
        val s = f.copy(colors=IntArray(96*72) { 0x808080 })
        val original = IntArray(1920*1440) { 0x808080 }
        val full = registeredDetail(s,1920,1440,original,1920)
        assertEquals(listOf(1920,1440),full.frame.imageSize)
        assertEquals(2000.0,full.frame.intrinsicsPx.fx)
        assertEquals(listOf(960,720),registeredDetail(s,1920,1440,original).frame.imageSize)
    }
}
