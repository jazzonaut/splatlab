package splatlab

import java.io.File
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import kotlin.math.*
import kotlin.test.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class QualityReplayTest {
    private fun open(dir: File) = ScanDirectory(dir) { file,w,h -> ImageIO.read(file).getRGB(0,0,w,h,null,0,w) }

    @Test fun compareRoomBuild() {
        val root = System.getenv("SPLATLAB_ROOM_SCAN")?.let(::File) ?: return
        val scan = open(root)
        val out = File("build/room-detail").apply { mkdirs() }
        val log = out.resolve("timing.txt")
        log.writeText("")
        val start = System.nanoTime()
        fun time() = (System.nanoTime()-start)/1_000_000_000.0
        val file = out.resolve("check.ply")
        var last = 0.0
        val meter = BuildMeter { p ->
            if (p.done == 0) log.appendText("${time()} $p\n")
            assertTrue(p.fraction+1e-10 >= last)
            last = p.fraction
        }
        val result = buildModel(scan,file,BuildQuality.HIGH,meter=meter) {}
        assertEquals(1.0,last,1e-8)
        log.appendText("${time()} count=${result.count} ${result.refinement}\n")
        assertTrue(result.bestMse <= result.initialMse)
        val previous = System.getenv("SPLATLAB_ROOM_MODEL")?.let(::File) ?: return
        for (ply in listOf(previous,file)) {
            val saved = ply.inputStream().use(SplatModel::read)
            val model = AdaptiveSplats(saved,saved.count)
            val errors = validationIds(scan).map { id ->
                val s = scan.detail(id,scan.read(id),1280)
                model.render(s.frame,s.colors)
            }
            log.appendText("count=${saved.count} error=${errors.average()}\n")
        }
    }

    @Test fun completeArchives() {
        val root = System.getenv("SPLATLAB_QUALITY_SCANS")?.let(::File) ?: return
        val out = File("build/quality-full").apply { mkdirs() }
        val log = out.resolve("models.txt")
        log.writeText("")
        for (dir in root.listFiles()!!.filter { it.resolve("manifest.json").isFile }) {
            val scan = open(dir)
            val label = if (scan.isRoom) "room" else "apple"
            val quick = out.resolve("$label-QUICK.ply")
            val base = buildModel(scan,quick,BuildQuality.QUICK) {}
            for (quality in BuildQuality.entries) {
                val file = out.resolve("$label-$quality.ply")
                val result = if (quality == BuildQuality.QUICK) base else {
                    quick.copyTo(file,overwrite=true)
                    refineModel(scan,file,quality,base) {}
                }
                val model = file.inputStream().use(SplatModel::read)
                assertEquals(result.count,model.count)
                assertTrue(model.data.all { it.isFinite() })
                log.appendText("$label $quality count=${model.count} ${result.refinement}\n")
            }
        }
    }

    @Test fun renderSavedModels() {
        val root = System.getenv("SPLATLAB_RENDER_SCANS")?.let(::File) ?: return
        val out = File("build/quality-full")
        for (dir in root.listFiles()!!.filter { it.resolve("manifest.json").isFile }) {
            val scan = open(dir)
            val label = if (scan.isRoom) "room" else "apple"
            val models = BuildQuality.entries.map {
                val model = out.resolve("$label-$it.ply").inputStream().use(SplatModel::read)
                AdaptiveSplats(model,model.count)
            }
            for (i in scan.frames.indices) {
                val s = scan.detail(i,scan.read(i))
                val (w,h) = s.frame.imageSize
                val image = BufferedImage(w*4,h,BufferedImage.TYPE_INT_RGB)
                image.setRGB(0,0,w,h,s.colors,0,w)
                for ((col,model) in models.withIndex()) {
                    val rgb = IntArray(w*h)
                    model.render(s.frame) { p,color,remaining,_ ->
                        val j = p%remaining.size
                        for (c in 0..2) rgb[p] = (rgb[p] shl 8) or
                            (255*color[3*j+c]).roundToInt().coerceIn(0,255)
                    }
                    image.setRGB((col+1)*w,0,w,h,rgb,0,w)
                }
                ImageIO.write(image,"png",out.resolve("$label-${s.frame.frameId}.png"))
            }
        }
    }

    @Test fun developmentReplay() = replay(false)
    @Test fun independentReplay() = replay(true)

    private fun replay(finalFold: Boolean) {
        val root = System.getenv("SPLATLAB_QUALITY_SCANS")?.let(::File) ?: return
        val out = File(if (finalFold) "build/quality-final" else "build/quality-replay").apply { mkdirs() }
        val csv = out.resolve("metrics.csv")
        csv.writeText("scan,quality,frame,mse,psnr,gradient_mae,coverage,depth_mae_m,depth_samples\n")
        val log = out.resolve("models.txt")
        log.writeText("")
        val scans = root.listFiles()!!.filter { it.resolve("manifest.json").isFile }
        assertTrue(scans.isNotEmpty())
        for (dir in scans) {
            val original = open(dir)
            val label = if (original.isRoom) "room" else "apple"
            val test = if (original.isRoom) ((if (finalFold) 1 else 4) until original.frames.size step 9).toList()
                else listOf(original.frames.size/(if (finalFold) 3 else 2))
            val keep = original.frames.filterIndexed { i,_ -> i !in test }
            val temp = java.nio.file.Files.createTempDirectory("quality-fold").toFile()
            try {
                dir.resolve("capture").copyRecursively(temp.resolve("capture"))
                temp.resolve("manifest.json").writeText(Json.encodeToString(original.manifest.copy(frameCount=keep.size)))
                temp.resolve("capture/frames.jsonl").writeText(keep.joinToString("\n") { Json.encodeToString(it) })
                val training = open(temp)
                assertTrue(training.frames.none { it.frameId in test.map { j -> original.frames[j].frameId } })
                val images = test.associateWith { i ->
                    val s = original.read(i)
                    val (w,h) = s.frame.imageSize
                    BufferedImage(w*4,h,BufferedImage.TYPE_INT_RGB).also { it.setRGB(0,0,w,h,s.colors,0,w) }
                }
                val quick = out.resolve("$label-QUICK.ply")
                val base = buildModel(training,quick,BuildQuality.QUICK) {}
                for (quality in BuildQuality.entries) {
                    val file = out.resolve("$label-$quality.ply")
                    val result = if (quality == BuildQuality.QUICK) base else {
                        quick.copyTo(file,overwrite=true)
                        refineModel(training,file,quality,base) {}
                    }
                    val saved = file.inputStream().use(SplatModel::read)
                    assertEquals(result.count,saved.count)
                    assertTrue(saved.data.all { it.isFinite() })
                    assertTrue(result.bestMse <= result.initialMse)
                    log.appendText("$label $quality count=${saved.count} ${result.refinement}\n")
                    val model = AdaptiveSplats(saved,saved.count)
                    for (i in test) {
                        val s = original.read(i)
                        val (w,h) = s.frame.imageSize
                        val mask = if (original.isRoom) null else requireNotNull(objectMask(s))
                        val image = images.getValue(i)
                        val rgb = IntArray(w*h)
                        val diff = DoubleArray(w*h)
                        var mse = 0.0
                        var count = 0
                        var covered = 0
                        var depthError = 0.0
                        var depths = 0
                        model.render(s.frame) { p,color,remaining,depth ->
                            val j = p%remaining.size
                            var value = 0
                            val valid = mask == null || mask[p]
                            for (c in 0..2) {
                                val v = color[3*j+c].toDouble()
                                val e = v-(s.colors[p] shr (16-8*c) and 255)/255.0
                                value = (value shl 8) or (255*v).roundToInt().coerceIn(0,255)
                                if (valid) { mse += e*e; diff[p] += e/3 }
                            }
                            rgb[p] = value
                            if (valid) {
                                count++
                                if (remaining[j] < .5f) {
                                    covered++
                                    if (s.mm.isNotEmpty() && s.mm[p] in 150..8000 && (s.confidence[p].toInt() and 255) >= 64) {
                                        depthError += abs(depth[j]/(1-remaining[j])-s.mm[p]*.001)
                                        depths++
                                    }
                                }
                            }
                        }
                        var edge = 0.0
                        var pairs = 0
                        for (p in w until w*h) if (p%w != 0 && (mask == null || mask[p] && mask[p-w] && mask[p-1])) {
                            edge += abs(diff[p]-diff[p-1])+abs(diff[p]-diff[p-w])
                            pairs += 2
                        }
                        mse /= count*3
                        csv.appendText(listOf(label,quality,s.frame.frameId,mse,-10*log10(mse),edge/max(1,pairs),
                            covered.toDouble()/count,if (depths > 0) depthError/depths else "",depths).joinToString(",")+"\n")
                        image.setRGB((quality.ordinal+1)*w,0,w,h,rgb,0,w)
                        ImageIO.write(image,"png",out.resolve("$label-${i+1}.png"))
                    }
                }
            } finally { temp.deleteRecursively() }
        }
    }
}
