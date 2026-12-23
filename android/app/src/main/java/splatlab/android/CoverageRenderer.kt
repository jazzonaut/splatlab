package splatlab.android

import android.opengl.GLES20.*
import android.opengl.Matrix
import com.google.ar.core.Anchor
import com.google.ar.core.Camera
import com.google.ar.core.TrackingState
import splatlab.MAX_DOTS
import splatlab.ScanCoverage
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** GL-thread resources. Recreated on each EGL context creation. */
internal class CoverageRenderer(shader: (Int,String) -> Int) {
    private val program = glCreateProgram()
    private val vertices = ByteBuffer.allocateDirect(MAX_DOTS*16).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val model = FloatArray(16)
    private val view = FloatArray(16)
    private val projection = FloatArray(16)
    private val modelView = FloatArray(16)
    private val mvp = FloatArray(16)
    private val depthPose = FloatArray(16)
    private val intrinsics = FloatArray(4)
    private val textures = IntArray(1)
    private var depth = ByteBuffer.allocateDirect(2)
    private var uploaded: Raw? = null
    private var revision = -1
    private val point: Int

    init {
        glAttachShader(program,shader(GL_VERTEX_SHADER,"""
            attribute vec4 point;
            uniform mat4 mvp;
            uniform float diameter;
            uniform mat4 depthPose;
            uniform vec4 intrinsics;
            uniform sampler2D depthMap;
            uniform bool useDepth;
            varying lowp vec3 color;
            void main() {
                vec4 clip = mvp * vec4(point.xyz, 1.);
                gl_Position = clip;
                gl_PointSize = diameter;
                color = point.w > 1.5 ? vec3(.16,1.,.51) :
                        point.w > .5 ? vec3(1.,.76,.17) : vec3(1.,.28,.32);
                if (useDepth && clip.w > .0) {
                    vec3 p = (depthPose * vec4(point.xyz,1.)).xyz;
                    vec2 uv = intrinsics.zw + intrinsics.xy * p.xy / max(.001,-p.z);
                    vec2 bytes = texture2D(depthMap,uv).ra;
                    float z = dot(bytes,vec2(.255,65.28));
                    if (all(greaterThanEqual(uv,vec2(0.))) && all(lessThanEqual(uv,vec2(1.))) &&
                        z > .0 && -p.z > z + max(.07,z*.05))
                        gl_Position = vec4(2.,2.,2.,1.);
                }
            }
        """))
        glAttachShader(program,shader(GL_FRAGMENT_SHADER,"""
            precision mediump float;
            varying lowp vec3 color;
            void main() {
                float r = length(gl_PointCoord - .5);
                if (r > .5) discard;
                gl_FragColor = vec4(mix(color,vec3(.035,.08,.1),smoothstep(.31,.44,r)),.86);
            }
        """))
        glLinkProgram(program)
        val linked = IntArray(1)
        glGetProgramiv(program,GL_LINK_STATUS,linked,0)
        check(linked[0] != 0) { glGetProgramInfoLog(program) }
        point = glGetAttribLocation(program,"point")
        glGenTextures(1,textures,0)
        glActiveTexture(GL_TEXTURE2)
        glBindTexture(GL_TEXTURE_2D,textures[0])
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE)
        glTexImage2D(GL_TEXTURE_2D,0,GL_LUMINANCE_ALPHA,1,1,0,GL_LUMINANCE_ALPHA,GL_UNSIGNED_BYTE,depth)
    }

    private fun uniform(name: String) = glGetUniformLocation(program,name)

    fun draw(coverage: ScanCoverage, camera: Camera, anchor: Anchor, raw: Raw?, side: Int) {
        if (coverage.points.isEmpty() || camera.trackingState != TrackingState.TRACKING ||
            anchor.trackingState != TrackingState.TRACKING) return
        if (revision != coverage.revision) {
            vertices.clear()
            for (p in coverage.points) {
                val v = p.position
                vertices.put(v.x.toFloat()).put(v.y.toFloat()).put(v.z.toFloat()).put(p.support.ordinal.toFloat())
            }
            vertices.flip()
            revision = coverage.revision
        }
        // Simulated RGB is drawn from the last depth raster. Pin its dots to
        // that same pose between ticks. Real camera RGB moves on every frame.
        if (raw?.simulatedColors == null || raw !== uploaded) {
            anchor.pose.toMatrix(model,0)
            camera.getViewMatrix(view,0)
            camera.getProjectionMatrix(projection,0,.05f,30f)
            Matrix.multiplyMM(modelView,0,view,0,model,0)
            Matrix.multiplyMM(mvp,0,projection,0,modelView,0)
        }
        glUseProgram(program)
        glUniformMatrix4fv(uniform("mvp"),1,false,mvp,0)
        glUniform1f(uniform("diameter"),(side*.008f).coerceIn(4f,14f))
        glActiveTexture(GL_TEXTURE2)
        glBindTexture(GL_TEXTURE_2D,textures[0])
        if (raw != null && raw !== uploaded) {
            // Test occlusion in the camera that measured depth, even as the
            // live display camera moves between successive depth frames.
            camera.pose.inverse().compose(anchor.pose).toMatrix(depthPose,0)
            val k = textureLens(camera,raw.width,raw.height)
            intrinsics[0] = (k.fx/raw.width).toFloat()
            intrinsics[1] = (-k.fy/raw.height).toFloat()
            intrinsics[2] = (k.cx/raw.width).toFloat()
            intrinsics[3] = (k.cy/raw.height).toFloat()
            if (depth.capacity() < 2*raw.mm.size) depth = ByteBuffer.allocateDirect(2*raw.mm.size)
            depth.clear()
            for (d in raw.mm) depth.put(d.toByte()).put((d ushr 8).toByte())
            depth.flip()
            glPixelStorei(GL_UNPACK_ALIGNMENT,1)
            glTexImage2D(GL_TEXTURE_2D,0,GL_LUMINANCE_ALPHA,raw.width,raw.height,0,GL_LUMINANCE_ALPHA,GL_UNSIGNED_BYTE,depth)
            glPixelStorei(GL_UNPACK_ALIGNMENT,4)
        }
        uploaded = raw
        glUniform1i(uniform("depthMap"),2)
        glUniform1i(uniform("useDepth"),if (raw != null) 1 else 0)
        glUniformMatrix4fv(uniform("depthPose"),1,false,depthPose,0)
        glUniform4fv(uniform("intrinsics"),1,intrinsics,0)
        glClear(GL_DEPTH_BUFFER_BIT)
        glEnable(GL_DEPTH_TEST)
        glEnable(GL_BLEND)
        glBlendFunc(GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA)
        glEnableVertexAttribArray(point)
        glVertexAttribPointer(point,4,GL_FLOAT,false,16,vertices)
        glDrawArrays(GL_POINTS,0,coverage.points.size)
        glDisableVertexAttribArray(point)
        glDisable(GL_BLEND)
        glDisable(GL_DEPTH_TEST)
    }
}
