package splatlab

import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.*

class RoomSurfaceTest {
    private val pose = Pose(listOf(0.0,0.0,0.0,1.0),listOf(0.0,0.0,0.0))
    private val size = listOf(3,2)
    private val frame = Frame(1,0,"0","cam","TRACKING","",size,Lens(2.0,2.0,1.0,.5),pose,
        Depth("0","","",size,"cam"),photoUv=listOf(.1f,.2f,.9f,.2f,.1f,.8f))
    private val sample = Sample(frame,IntArray(6) { 0xff8000 },intArrayOf(1000,1000,2000,1000,1000,2000),
        ByteArray(6) { -1 })

    @Test fun meshUsesSensorCropAndSkipsInvalidOrDiscontinuousDepth() {
        val mesh = assertNotNull(roomSurface(sample))
        assertEquals(12,mesh.indexCount(0.0))
        assertEquals(6,mesh.indexCount(.04))
        assertEquals(6,mesh.indexCount(.2))
        assertEquals(-.5f,mesh.vertices[0])
        assertEquals(-1f,mesh.vertices[2])
        assertEquals(.5f,mesh.vertices[8],.00001f)
        assertEquals(.8f,mesh.vertices.last(),.00001f)
        assertNull(roomSurface(sample.copy(confidence=ByteArray(6))))
        assertNull(roomSurface(sample.copy(frame=frame.copy(photoUv=emptyList()))))
        assertNull(roomSurface(sample.copy(frame=frame.copy(depth=frame.depth!!.copy(source="arcore-features")))))
    }

    @Test fun viewerSelectsLocalCamerasInOrderAndRejectsOppositeViews() {
        val frames = listOf(.5,.4,.1,.0,1.2).map {
            frame.copy(scanFromCameraGL=pose.copy(tMeters=listOf(it,0.0,0.0)))
        }
        val ids = frames.indices.toList()
        assertEquals(listOf(3,2,1),textureViews(frames,ids,pose.center,Vec(0.0,0.0,1.0)))
        assertTrue(textureViews(frames,ids,pose.center,Vec(0.0,0.0,-1.0)).isEmpty())
    }

    @Test fun denseFileRoundTripsAndKeepsOneCopyOfOverlappingSurfaces() {
        val scan = object : FrameSource {
            override val isRoom = true
            override val frames = listOf(frame,frame)
            override fun read(index: Int) = sample
        }
        val bytes = ByteArrayOutputStream()
        assertEquals(24,writeDenseRoom(scan,bytes))
        val model = SplatModel.read(bytes.toByteArray().inputStream())
        assertEquals(24,model.count)
        assertEquals(-1f,model.data[2])
        assertEquals(1f,model.data[12],.001f)
        assertEquals(.502f,model.data[13],.001f)
        assertEquals(0f,model.data[14],.001f)
    }

    @Test fun optionalDenseReplay() {
        val root = System.getenv("SPLATLAB_DENSE_ROOM") ?: return
        val scan = ScanDirectory(File(root)) { file,w,h -> ImageIO.read(file).getRGB(0,0,w,h,null,0,w) }
        val dir = File("build/room-detail").apply { mkdirs() }
        val model = dir.resolve("dense-room.ply")
        val n = model.outputStream().use { writeDenseRoom(scan,it) }
        assertEquals(gaussianHeader(n).size+56L*n,model.length())
    }
}
