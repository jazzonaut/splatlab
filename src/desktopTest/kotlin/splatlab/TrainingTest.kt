package splatlab

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.test.*
import java.util.zip.ZipFile
import kotlinx.serialization.json.*

class TrainingTest {
    private val root = Files.createTempDirectory("splatlab-training").toFile()
    @AfterTest fun cleanup() { root.deleteRecursively() }

    @Test fun fixtureAndModelAreReproducible() {
        val scan = ScanFiles(generateF1(root))
        assertEquals("068e841eb831243042d44dc150009c074380a0fa7d1c3220c1cc06d0d74c0185",scan.digest())
        val first = root.resolve("first")
        val run = trainBaseline(scan,first)
        assertEquals(listOf(3,8,13),run.heldOutIds)
        assertEquals((1..15).toList(),(run.trainIds+run.heldOutIds).sorted())
        assertTrue(run.heldOutPsnrDb > run.initialPsnrDb+5)
        assertEquals(2685,run.gaussians)
        val bytes = first.resolve("splats.ply").readBytes()
        val header = bytes.toString(Charsets.ISO_8859_1).substringBefore("end_header\n")
        assertContains(header,"element vertex ${run.gaussians}\n")
        val offset = header.length+"end_header\n".length
        assertEquals(run.gaussians*17*4,bytes.size-offset)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.position(offset)
        repeat(run.gaussians) {
            val row = FloatArray(17) { buffer.float }
            assertTrue(row.all { it.isFinite() })
            assertEquals(1f,row[13])
            assertEquals(kotlin.math.ln(SIGMA).toFloat(),row[10])
        }
        val again = root.resolve("again")
        trainBaseline(scan,again)
        assertContentEquals(bytes,again.resolve("splats.ply").readBytes())
    }

    @Test fun changingHeldOutDepthCannotChangeSeedsOrLearnedColors() {
        val folder = generateF1(root)
        val scan = ScanFiles(folder)
        val first = root.resolve("first")
        val second = root.resolve("second")
        val before = trainBaseline(scan,first)
        val depth = folder.resolve(scan.frames[2].depth!!.file)
        depth.writeBytes(ByteArray(depth.length().toInt()))
        val after = trainBaseline(scan,second)
        assertNotEquals(before.datasetSha256,after.datasetSha256)
        assertNotEquals(before.heldOutPsnrDb,after.heldOutPsnrDb)
        for (file in listOf("seeds.ply","splats.ply")) {
            assertContentEquals(first.resolve(file).readBytes(),second.resolve(file).readBytes())
        }
    }

    @Test fun coverageUsesTheCameraPoseAndBlendsFarToNear() {
        val source = ScanFiles(generateF1(root)).frames[7]
        val pose = elevatedPose(source.scanFromCameraGL, 30.0)
        val frame = source.copy(imageSize=listOf(9,9),intrinsicsPx=Lens(8.0,8.0,4.0,4.0),scanFromCameraGL=pose)
        val header = buildString {
            appendLine("ply")
            appendLine("format binary_little_endian 1.0")
            appendLine("element vertex 2")
            "x y z scale_0 scale_1 scale_2 opacity rot_0 rot_1 rot_2 rot_3 f_dc_0 f_dc_1 f_dc_2"
                .split(" ").forEach { appendLine("property float $it") }
            appendLine("end_header")
        }
        val bytes = ByteBuffer.allocate(112).order(ByteOrder.LITTLE_ENDIAN)
        val buffer = bytes.asFloatBuffer()
        for (depth in listOf(1.0,2.0)) {
            val p = pose.center + pose.rotate(Vec(0.0,0.0,-depth))
            val red = if (depth == 1.0) 2f else -2f
            buffer.put(floatArrayOf(p.x.toFloat(),p.y.toFloat(),p.z.toFloat(),-6f,-6f,-6f,0f,
                1f,0f,0f,0f,red,-2f,-red))
        }
        val model = SplatModel.read((header.toByteArray()+bytes.array()).inputStream())
        val image = renderCoverage(model,frame)
        val center = image[4*9+4]
        assertTrue((center shr 16) in 127..128)
        assertEquals(64,center and 255)
        assertEquals(0,image[0])
    }

    @Test fun brushArchiveSeparatesCamerasAndBoundsTraining() {
        val folder = generateF1(root)
        val scan = ScanFiles(folder)
        val out = root.resolve("trial")
        val run = trainBaseline(scan,out)
        writeBrushTrial(scan,run,out)
        ZipFile(out.resolve("brush-f1.zip")).use { zip ->
            fun bytes(path: String) = zip.getInputStream(zip.getEntry(path)).use { it.readBytes() }
            val args = bytes("args.txt").decodeToString()
            assertContains(args,"--total-train-iters 2000 ")
            assertContains(args,"--eval-every 100 --eval-save-to-disk")
            assertContains(args,"--max-splats 16384 ")
            val seeds = bytes("seeds.ply")
            assertContentEquals(out.resolve("brush-seeds.ply").readBytes(),seeds)
            val header = seeds.toString(Charsets.ISO_8859_1).substringBefore("end_header\n")
            assertContains(header,"element vertex 6214\n")
            val points = ByteBuffer.wrap(seeds).order(ByteOrder.LITTLE_ENDIAN)
            val offset = header.length+"end_header\n".length
            assertEquals(offset+6214*15,seeds.size)
            // A depth seed must exist near the rear pole of the center sphere.
            assertTrue((offset until seeds.size step 15).any { i ->
                kotlin.math.abs(points.getFloat(i)) < .04 && kotlin.math.abs(points.getFloat(i+4)) < .04 &&
                    kotlin.math.abs(points.getFloat(i+8)+1.96) < .02
            })
            val paths = mutableSetOf<String>()
            val poses = mutableSetOf<JsonArray>()
            for ((split,ids) in listOf("train" to run.trainIds,"val" to run.heldOutIds)) {
                val json = Json.parseToJsonElement(bytes("transforms_$split.json").decodeToString()).jsonObject
                assertEquals(288,json.getValue("w").jsonPrimitive.int)
                assertEquals(216,json.getValue("h").jsonPrimitive.int)
                assertEquals(144.0,json.getValue("cx").jsonPrimitive.double)
                assertEquals(108.0,json.getValue("cy").jsonPrimitive.double)
                for (key in listOf("fl_x","fl_y")) assertEquals(258.0,json.getValue(key).jsonPrimitive.double)
                val frames = json.getValue("frames").jsonArray
                val bands = if (split == "train") listOf(0,30,-30) else listOf(0)
                assertEquals(if (split == "train") 114 else 6,frames.size)
                val front = bands.flatMap { elevation -> ids.map { id -> (id-8)*7 to elevation } }
                val extra = if (split == "train") bands.flatMap { elevation ->
                    (55..305 step 10).map { yaw -> yaw to elevation }
                } else listOf(80 to 15,170 to -15,260 to 15)
                val angles = front + extra
                assertEquals(angles.size,frames.size)
                frames.forEachIndexed { index,item ->
                    val (yaw,elevation) = angles[index]
                    val path = item.jsonObject.getValue("file_path").jsonPrimitive.content
                    val matrix = item.jsonObject.getValue("transform_matrix").jsonArray
                    assertTrue(paths.add(path))
                    assertTrue(poses.add(matrix))
                    val image = javax.imageio.ImageIO.read(bytes(path).inputStream())
                    assertEquals(288,image.width)
                    assertEquals(216,image.height)
                    val a = Math.toRadians(yaw.toDouble())
                    val e = Math.toRadians(elevation.toDouble())
                    val back = listOf(kotlin.math.sin(a)*kotlin.math.cos(e),kotlin.math.sin(e),
                        kotlin.math.cos(a)*kotlin.math.cos(e))
                    for (axis in 0..2) {
                        val row = matrix[axis].jsonArray
                        assertEquals(back[axis],row[2].jsonPrimitive.double,1e-10)
                        val target = if (axis == 2) -1.6 else 0.0
                        assertEquals(target+1.6*back[axis],row[3].jsonPrimitive.double,1e-10)
                    }
                    if (index >= ids.size) {
                        val raster = SimulatedDepth.Raster(288,216)
                        SimulatedDepth.render(Lens(258.0,258.0,143.5,107.5),orbitPose(yaw,elevation),raster)
                        for (i in raster.colors.indices step 103) {
                            assertEquals(raster.colors[i] and 0xffffff,image.getRGB(i%288,i/288) and 0xffffff)
                        }
                        return@forEachIndexed
                    }
                    val frame = scan.frames[ids[index]-1]
                    assertEquals(frame.rgb,path)
                    // The middle ray in each 3x3 block matches the original pixel.
                    val original = scan.read(frame.frameId-1).colors
                    for (i in original.indices) {
                        assertEquals(original[i],image.getRGB(3*(i%96)+1,3*(i/96)+1))
                    }
                    assertTrue(original.indices.any { i ->
                        original[i] != image.getRGB(3*(i%96),3*(i/96))
                    })
                }
            }
        }
    }

    @Test fun brushBudgetIsConfigurableAndBounded() {
        val folder = generateF1(root)
        val scan = ScanFiles(folder)
        val out = root.resolve("custom")
        val run = trainBaseline(scan,out)
        for (invalid in listOf(0,2001)) {
            assertFailsWith<IllegalArgumentException> { writeBrushTrial(scan,run,out,invalid) }
        }
        writeBrushTrial(scan,run,out,8)
        ZipFile(out.resolve("brush-f1.zip")).use { zip ->
            val args = zip.getInputStream(zip.getEntry("args.txt")).use { it.readBytes().decodeToString() }
            assertContains(args,"--total-train-iters 8 ")
        }
    }

    @Test fun rejectsOrdinaryReplay() {
        generateF0(root)
        assertFailsWith<IllegalArgumentException> { trainBaseline(ScanFiles(root),root.resolve("out")) }
    }
}
