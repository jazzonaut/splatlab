package splatlab

import java.nio.file.Files
import kotlin.test.*

class ObjectRefinementTest {
    private val source = orbitRecording()
    private fun view(index: Int, radius: Int = 20, gray: Boolean = false): Sample {
        val template = source.read(index)
        val f = template.frame.copy(objectCrop=true,objectCount=1,scanFromCameraGL=source.frames[7].scanFromCameraGL)
        val colors = IntArray(96*72) { i ->
            val x = i%96-48
            val y = i/96-36
            when {
                gray -> 0x777777
                x*x+y*y < 9 -> 0xffffff
                x*x+y*y < radius*radius -> if (i%2 == 0) 0xf01250 else 0xe05530
                else -> 0x787777
            }
        }
        return Sample(f,colors,IntArray(colors.size) { 500 },ByteArray(colors.size) { -1 })
    }

    @Test fun photoSelectionUsesColorDespiteMissingDepthAndRejectsLatePoseJump() {
        val scan = Recording("Full object")
        for (i in 0 until 15) {
            val sample = view(i)
            val camera = source.frames[i].scanFromCameraGL
            val pose = if (i == 14) camera.copy(tMeters=listOf(1.0,1.0,0.0)) else camera
            scan.append(sample.copy(frame=sample.frame.copy(scanFromCameraGL=pose,fullColor=true),
                mm=IntArray(sample.mm.size),confidence=ByteArray(sample.mm.size)))
        }
        val builder = LivePhotoDraft()
        assertNull(builder.update(List(4,scan::read)) {})
        val draft = assertNotNull(builder.update(List(14,scan::read)) {})
        assertEquals(14,draft.frames)
        assertTrue(draft.confirmed in 1..draft.visible)
        assertTrue(draft.visible < draft.cells)
        assertEquals(draft.cells,draft.coverage.count)
        assertTrue(draft.color.data.all { it.isFinite() })
        assertTrue(draft.advice(ScanMode.FULL,GuideProgress()).contains("ring"))
        val jumped = assertNotNull(builder.update(List(15,scan::read)) {})
        assertFalse(jumped.latestMatched)
        assertTrue(jumped.advice(ScanMode.PARTIAL,GuideProgress()).contains("Recenter"))
        val model = Files.createTempFile("photo-fit",".ply").toFile()
        try {
            val fit = trainMobile(scan,false,model,1,pick=PhotoPick(1,.6,.5)) {}
            assertEquals("photo-silhouettes",fit.geometry)
            assertTrue(15 in fit.omitted)
            assertEquals(fit.count,model.inputStream().use { SplatModel.read(it).count })
            assertFailsWith<IllegalArgumentException> {
                trainMobile(scan,false,model,1,pick=PhotoPick(1,.02,.02)) {}
            }
        } finally { model.delete() }
    }

    @Test fun cleanupPreservesOriginalAndEnclosedDetails() {
        val scan = Recording("Full object")
        repeat(7) { scan.append(view(it,if (it == 6) 6 else 20)) }
        val fit = assertNotNull(refineObjects(scan,setOf(2)) {})
        assertFalse(6 in fit.samples)
        assertEquals(0,fit.samples.getValue(0).mm[0])
        assertEquals(500,fit.samples.getValue(0).mm[36*96+48])
        assertEquals(500,scan.read(0).mm[0])
        assertEquals(scan.frames[2],fit.samples.getValue(2).frame)
    }

    @Test fun lowContrastAndMultipleObjectsKeepBox() {
        val plain = Recording("Full object")
        val multi = Recording("Full object")
        repeat(5) {
            plain.append(view(it,gray=true))
            val input = view(it)
            multi.append(input.copy(frame=input.frame.copy(objectCount=2)))
        }
        assertNull(refineObjects(plain,setOf(1)) {})
        val file = Files.createTempFile("multi",".ply").toFile()
        try {
            val result = trainMobile(multi,false,file,1) {}
            assertFalse(result.segmented)
            assertTrue(result.bestMse <= result.fixedMse)
        } finally { file.delete() }
    }

    @Test fun highResolutionCropTrainsAndExports() {
        val scan = Recording("Partial object")
        val w = 480
        val h = 270
        repeat(5) { index ->
            val base = view(index).frame
            val frame = base.copy(imageSize=listOf(w,h),intrinsicsPx=Lens(350.0,350.0,239.5,134.5),
                depth=base.depth!!.copy(size=listOf(w,h)))
            val colors = IntArray(w*h) {
                val x = it%w-240
                val y = it/w-135
                if (x*x+y*y < 6400) 0xf05e22 else 0xaaaaaa
            }
            scan.append(Sample(frame,colors,IntArray(w*h) { 400 },ByteArray(w*h) { -1 }))
        }
        val file = Files.createTempFile("detail",".ply").toFile()
        try {
            val result = trainMobile(scan,false,file,1) {}
            assertTrue(result.segmented)
            assertTrue(result.bestMse <= result.initialMse)
            assertEquals(result.count,file.inputStream().use { SplatModel.read(it).count })
        } finally { file.delete() }
    }

    @Test fun captureSkipsClippedAndBlurredViews() {
        val gate = CaptureQuality()
        assertNull(gate.check(view(0)))
        assertNull(gate.check(view(1)))
        assertTrue(gate.check(view(2,gray=true))!!.contains("Soft"))
        val clipped = view(3)
        clipped.mm.fill(0,600)
        assertTrue(gate.check(clipped)!!.contains("clipped"))
        assertNull(gate.check(view(4)))
    }
}
