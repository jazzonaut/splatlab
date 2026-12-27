package splatlab

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipFile
import javax.imageio.ImageIO
import kotlin.test.*

class OriginalPhotoTest {
    @Test fun saveSnapshotIsIndependentOfLaterCaptureAndReusesOriginals() {
        val source = orbitRecording()
        val live = Recording("Room",true)
        val first = source.read(0).copy(originalJpeg={ byteArrayOf(1,2) })
        live.append(first)
        live.countCheck("saved")
        live.gaps = 1
        val snapshot = live.snapshot()
        live.append(source.read(1))
        live.gaps++
        live.countCheck("saved")
        assertTrue(snapshot.isRoom && snapshot.simulated)
        assertEquals(1,snapshot.frames.size)
        assertSame(first,snapshot.read(0))
        assertEquals(1,snapshot.gaps)
        assertEquals(mapOf("saved" to 1),snapshot.captureChecks)
    }

    @Test fun allModesKeepOriginalsWithDepthTrackingOnlyAndRgbOnly() {
        val root = Files.createTempDirectory("photo-archive").toFile()
        try {
            val width = 3072
            val height = 2048
            val jpeg = ByteArrayOutputStream().also {
                assertTrue(ImageIO.write(BufferedImage(width,height,BufferedImage.TYPE_INT_RGB),"jpg",it))
            }.toByteArray()
            val template = orbitRecording().read(0)
            for (mode in ScanMode.entries) {
                val recording = Recording(mode.title)
                repeat(3) { i ->
                    val depth = when (i) {
                        0 -> template.frame.depth
                        1 -> template.frame.depth!!.copy(source="arcore-features",timestampNs="2")
                        else -> null
                    }
                    val f = template.frame.copy(frameId=i+1,cameraId="rear-$i",timestampNs=(i+1).toString(),
                        rgb="capture/rgb/$i.png",fullColor=true,photoSize=listOf(width,height),
                        photoUv=listOf(0f,0f,.99f,0f,0f,.99f),depth=depth?.copy(
                            file="capture/depth/$i.u16le",confidence="capture/confidence/$i.u8",calibrationId="rear-$i"))
                    recording.append(Sample(f,IntArray(96*72),
                        if (depth == null) intArrayOf() else template.mm,
                        if (depth == null) byteArrayOf() else template.confidence) { jpeg })
                }
                repeat(2) { recording.countCheck("overlapOrMatches") }
                val dir = writeCapture(root,mode.name,recording,mode.title,0) { file,_ ->
                    ImageIO.write(BufferedImage(96,72,BufferedImage.TYPE_INT_RGB),"png",file)
                }
                val zip = root.resolve("${mode.name}.zip")
                zip.outputStream().use { writeDataset(dir,it) }
                val scan = ScanFiles(dir)
                assertEquals(mapOf("overlapOrMatches" to 2),scan.manifest.captureChecks)
                assertEquals(3,scan.frames.size)
                ZipFile(zip).use { archive ->
                    for ((i,f) in scan.frames.withIndex()) {
                        assertEquals(listOf(width,height),f.photoSize)
                        val path = "capture/originals/"+(i+1).toString().padStart(6,'0')+".jpg"
                        assertContentEquals(jpeg,archive.getInputStream(archive.getEntry(path)).use { it.readBytes() })
                        assertEquals(width to height,jpegSize(dir.resolve(path)))
                    }
                }
                val detailed = scan.detail(2,scan.read(2))
                assertEquals(listOf(960,720),detailed.frame.imageSize)
                assertTrue(detailed.mm.isEmpty())
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun completingASaveDoesNotOverwriteANewlyCreatedDestination() {
        val root = Files.createTempDirectory("scan-collision").toFile()
        try {
            val scan = Recording("Room")
            scan.append(orbitRecording().read(0))
            val destination = root.resolve("room")
            assertFailsWith<java.nio.file.FileAlreadyExistsException> {
                writeCapture(root,"room",scan,scan.mode,0) { file,_ ->
                    file.writeBytes(byteArrayOf(1))
                    assertTrue(destination.mkdir())
                }
            }
            assertTrue(destination.listFiles()!!.isEmpty())
            assertFalse(root.resolve(".room.tmp").exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun missingOrResizedPhotoCannotPublishPartialScan() {
        val root = Files.createTempDirectory("photo-failure").toFile()
        try {
            val sample = orbitRecording().read(0)
            val jpeg = ByteArrayOutputStream().also {
                ImageIO.write(BufferedImage(96,72,BufferedImage.TYPE_INT_RGB),"jpg",it)
            }.toByteArray()
            for (missing in listOf(true,false)) {
                val scan = Recording("Free")
                scan.append(sample.copy(frame=sample.frame.copy(photoSize=listOf(1920,1080)),
                    originalJpeg=if (missing) null else ({ jpeg })))
                assertFails { writeCapture(root,"failed",scan,scan.mode,0) { file,_ -> file.writeBytes(byteArrayOf()) } }
                assertTrue(root.listFiles()!!.isEmpty())
            }
        } finally { root.deleteRecursively() }
    }
}
