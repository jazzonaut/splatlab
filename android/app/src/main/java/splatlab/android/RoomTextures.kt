package splatlab.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30.*
import android.opengl.GLUtils
import splatlab.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

internal class RoomTexture(val surface: RoomSurface, val image: Bitmap,val center: Vec)

// Decode away from both the UI and GL threads. Retain at most the current
// working set so returning from the background can recreate the GL objects.
internal fun loadTexture(scan: ScanDirectory, id: Int): RoomTexture? {
    val file = scan.textureFile(id) ?: return null
    val mesh = roomSurface(scan.read(id)) ?: return null
    val (w,h) = jpegSize(file) ?: return null
    val opts = BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inSampleSize = 1
        while (max(w,h) > 2048*inSampleSize) inSampleSize *= 2
    }
    val image = BitmapFactory.decodeFile(file.path,opts) ?: return null
    return RoomTexture(mesh,image,scan.frames[id].scanFromCameraGL.center)
}

private class UploadedTexture(val source: RoomTexture) {
    private val buffers = IntArray(2)
    private val vao = IntArray(1)
    private val tex = IntArray(1)

    init {
        glGenVertexArrays(1,vao,0)
        glBindVertexArray(vao[0])
        glGenBuffers(2,buffers,0)
        val mesh = source.surface
        fun bytes(n: Int) = ByteBuffer.allocateDirect(n*4).order(ByteOrder.nativeOrder())
        val vertices = bytes(mesh.vertices.size).asFloatBuffer().put(mesh.vertices)
        vertices.rewind()
        glBindBuffer(GL_ARRAY_BUFFER,buffers[0])
        glBufferData(GL_ARRAY_BUFFER,mesh.vertices.size*4,vertices,GL_STATIC_DRAW)
        for (i in 0..1) {
            glEnableVertexAttribArray(i)
            glVertexAttribPointer(i,3-i,GL_FLOAT,false,20,i*12)
        }
        val indices = bytes(mesh.triangles.size).asIntBuffer().put(mesh.triangles)
        indices.rewind()
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,buffers[1])
        glBufferData(GL_ELEMENT_ARRAY_BUFFER,mesh.triangles.size*4,indices,GL_STATIC_DRAW)
        glGenTextures(1,tex,0)
        glBindTexture(GL_TEXTURE_2D,tex[0])
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR_MIPMAP_LINEAR)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GL_TEXTURE_2D,0,source.image,0)
        glGenerateMipmap(GL_TEXTURE_2D)
    }

    fun draw(eye: Vec) {
        glBindVertexArray(vao[0])
        glBindTexture(GL_TEXTURE_2D,tex[0])
        glDrawElements(GL_TRIANGLES,source.surface.indexCount((source.center-eye).norm3()),GL_UNSIGNED_INT,0)
    }

    fun release() {
        glDeleteTextures(1,tex,0)
        glDeleteBuffers(2,buffers,0)
        glDeleteVertexArrays(1,vao,0)
    }
}

internal class RoomTextures(private val program: Int) {
    private val loaded = mutableMapOf<RoomTexture,UploadedTexture>()

    fun draw(photos: List<RoomTexture>, camera: Orbit, w: Int, h: Int) {
        loaded.keys.filter { it !in photos }.forEach { loaded.remove(it)?.release() }
        val eye = camera.eye ?: return
        if (photos.isEmpty()) return
        val cy = cos(camera.yaw); val sy = sin(camera.yaw)
        val cp = cos(camera.pitch); val sp = sin(camera.pitch)
        glUseProgram(program)
        glEnable(GL_DEPTH_TEST)
        glDisable(GL_BLEND)
        fun loc(name: String) = glGetUniformLocation(program,name)
        glUniform3f(loc("eye"),eye.x.toFloat(),eye.y.toFloat(),eye.z.toFloat())
        glUniform3f(loc("rightDir"),cy,0f,-sy)
        glUniform3f(loc("upDir"),-sy*sp,cp,-cy*sp)
        glUniform3f(loc("back"),sy*cp,sp,cy*cp)
        val focal = camera.focal*camera.zoom*min(w,h)
        glUniform2f(loc("scale"),2*focal/w,2*focal/h)
        glActiveTexture(GL_TEXTURE0)
        glUniform1i(loc("photo"),0)
        for ((rank,photo) in photos.withIndex()) {
            // Each view gets a separate depth interval. Secondary views
            // can only fill uncovered pixels, even if sensor depths disagree.
            glDepthRangef(rank.toFloat()/photos.size,(rank+1f)/photos.size)
            loaded.getOrPut(photo) { UploadedTexture(photo) }.draw(eye)
        }
        glDepthRangef(0f,1f)
        glBindVertexArray(0)
        glDisable(GL_DEPTH_TEST)
        glEnable(GL_BLEND)
    }

    companion object {
        const val VERTEX = """#version 300 es
layout(location=0) in vec3 position;
layout(location=1) in vec2 uv;
uniform vec3 eye,rightDir,upDir,back;
uniform vec2 scale;
out vec2 coord;
void main() {
    vec3 p = position-eye;
    float z = -dot(back,p);
    vec2 screen = vec2(dot(rightDir,p),dot(upDir,p))*scale;
    gl_Position = vec4(screen,1.012*z-0.24,z);
    coord = uv;
}
"""
        const val FRAGMENT = """#version 300 es
precision highp float;
uniform sampler2D photo;
in vec2 coord;
out vec4 result;
void main() {
    result = texture(photo,coord);
}
"""
    }
}
