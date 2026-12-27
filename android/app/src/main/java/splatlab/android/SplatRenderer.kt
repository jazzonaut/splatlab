package splatlab.android

import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.*
import splatlab.SplatModel

internal data class Orbit(val yaw: Float = 0f, val pitch: Float = 0f, val zoom: Float = 1f,
                          val eye: splatlab.Vec? = null, val focal: Float = 1.13f*.77f,
                          val textures: List<RoomTexture> = emptyList())

internal class SplatRenderer(model: SplatModel, private val failed: () -> Unit) : GLSurfaceView.Renderer {
    @Volatile var model = model
    @Volatile var orbit = Orbit()
    private var program = 0
    private var splatBuffer = 0
    private var textures: RoomTextures? = null
    private var width = 1
    private var height = 1
    private val order = LongArray(SplatModel.LIMIT)
    private val buffer = ByteBuffer.allocateDirect(SplatModel.LIMIT*SplatModel.STRIDE*4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = 0
        fun compile(type: Int, source: String): Int {
            val shader = glCreateShader(type)
            glShaderSource(shader,source)
            glCompileShader(shader)
            val ok = IntArray(1)
            glGetShaderiv(shader,GL_COMPILE_STATUS,ok,0)
            check(ok[0] == GL_TRUE) { glGetShaderInfoLog(shader) }
            return shader
        }
        fun link(v: String,f: String): Int {
            val id = glCreateProgram()
            glAttachShader(id,compile(GL_VERTEX_SHADER,v))
            glAttachShader(id,compile(GL_FRAGMENT_SHADER,f))
            glLinkProgram(id)
            val ok = IntArray(1)
            glGetProgramiv(id,GL_LINK_STATUS,ok,0)
            check(ok[0] == GL_TRUE) { glGetProgramInfoLog(id) }
            return id
        }
        try {
            val id = link(vertex,fragment)
            textures = RoomTextures(link(RoomTextures.VERTEX,RoomTextures.FRAGMENT))
            glUseProgram(id)
            val vbo = IntArray(1)
            glGenBuffers(1,vbo,0)
            splatBuffer = vbo[0]
            glBindBuffer(GL_ARRAY_BUFFER,splatBuffer)
            for (i in 0..4) {
                glEnableVertexAttribArray(i)
                glVertexAttribPointer(i,if (i == 4) 4 else 3,GL_FLOAT,false,SplatModel.STRIDE*4,i*12)
                glVertexAttribDivisor(i,1)
            }
            glEnable(GL_BLEND)
            glBlendFuncSeparate(GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA,GL_ONE,GL_ONE_MINUS_SRC_ALPHA)
            glClearColor(0.035f,0.047f,0.065f,1f)
            program = id
        } catch (e: IllegalStateException) {
            android.util.Log.e("SplatViewer","Shader setup failed",e)
            failed()
        }
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w
        height = h
        glViewport(0,0,w,h)
    }

    override fun onDrawFrame(gl: GL10?) {
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        if (program == 0) return
        glUseProgram(program)
        glBindBuffer(GL_ARRAY_BUFFER,splatBuffer)
        val model = this.model
        val camera = orbit
        val cy = cos(camera.yaw); val sy = sin(camera.yaw)
        val cp = cos(camera.pitch); val sp = sin(camera.pitch)
        val back = floatArrayOf(sy*cp,sp,cy*cp)
        // Sort by camera-space Z, far to near. Pack a sortable float and a stable index.
        val data = model.data
        for (i in 0 until model.count) {
            val j = i*SplatModel.STRIDE
            val bits = (data[j]*back[0]+data[j+1]*back[1]+data[j+2]*back[2]).toBits()
            val key = bits xor ((bits shr 31) and Int.MAX_VALUE)
            order[i] = (key.toLong() shl 32) or i.toLong()
        }
        order.sort(0,model.count)
        buffer.clear()
        for (i in 0 until model.count) buffer.put(data,order[i].toInt()*SplatModel.STRIDE,SplatModel.STRIDE)
        buffer.flip()
        glBufferData(GL_ARRAY_BUFFER,data.size*4,buffer,GL_STREAM_DRAW)
        fun uniform(name: String) = glGetUniformLocation(program,name)
        val eye = camera.eye
        if (eye == null) glUniform3fv(uniform("center"),1,model.center,0)
        else glUniform3f(uniform("center"),eye.x.toFloat(),eye.y.toFloat(),eye.z.toFloat())
        glUniform1f(uniform("lensZoom"),if (eye == null) 1f else camera.zoom*camera.focal/1.13f)
        glUniform3fv(uniform("back"),1,back,0)
        glUniform3f(uniform("rightDir"),cy,0f,-sy)
        glUniform3f(uniform("upDir"),-sy*sp,cp,-cy*sp)
        glUniform2f(uniform("viewport"),width.toFloat(),height.toFloat())
        glUniform1f(uniform("distanceToCenter"),if (eye != null) 0f else model.radius*3.4f/camera.zoom)
        glDrawArraysInstanced(GL_TRIANGLE_STRIP,0,4,model.count)
        textures?.draw(camera.textures,camera,width,height)
        if (glGetError() != GL_NO_ERROR) {
            program = 0
            failed()
        }
    }
}

private const val vertex = """#version 300 es
layout(location=0) in vec3 position;
layout(location=1) in vec3 axisX;
layout(location=2) in vec3 axisY;
layout(location=3) in vec3 axisZ;
layout(location=4) in vec4 color;
uniform vec3 center, rightDir, upDir, back;
uniform vec2 viewport;
uniform float distanceToCenter, lensZoom;
out vec2 uv;
out vec4 tint;
void main() {
    vec3 p = position - center;
    float depth = distanceToCenter - dot(p,back);
    if (depth < (distanceToCenter == 0.0 ? 0.12 : distanceToCenter * 0.02)) {
        gl_Position = vec4(2.,2.,0.,1.);
        return;
    }
    vec2 ray = vec2(dot(p,rightDir),dot(p,upDir)) / depth;
    float focal = lensZoom * 1.13 * min(viewport.x,viewport.y);
    // Project the three scaled axes through the perspective Jacobian.
    mat3 axes = mat3(axisX,axisY,axisZ);
    vec3 x = ((rightDir + ray.x*back) * axes) * (focal/depth);
    vec3 y = ((upDir + ray.y*back) * axes) * (focal/depth);
    // Cholesky factor of the filtered 2D covariance maps a unit Gaussian to its ellipse.
    float a = sqrt(dot(x,x) + 0.3);
    float b = dot(x,y) / a;
    float c = sqrt(max(0.3,dot(y,y) + 0.3 - b*b));
    uv = 3.0 * vec2((gl_VertexID & 1)==0 ? -1. : 1., gl_VertexID<2 ? -1. : 1.);
    vec2 pixel = ray*focal + mat2(a,b,0.,c)*uv;
    gl_Position = vec4(2.*pixel/viewport,0.,1.);
    tint = color;
}
"""

private const val fragment = """#version 300 es
precision highp float;
in vec2 uv;
in vec4 tint;
out vec4 result;
void main() {
    float alpha = tint.a * exp(-0.5*dot(uv,uv));
    if (alpha < 0.00392) discard;
    result = vec4(tint.rgb, min(alpha,0.99));
}
"""
