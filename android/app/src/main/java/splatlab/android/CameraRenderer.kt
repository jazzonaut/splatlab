package splatlab.android

import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import com.google.ar.core.*
import splatlab.Recording
import splatlab.keepObjects
import splatlab.ScanGuide
import splatlab.ScanMode
import splatlab.ViewDirection
import splatlab.GuideProgress
import splatlab.ScanCoverage
import splatlab.CoverageStats
import splatlab.SimulatedDepth
import splatlab.Pose as ScanPose
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

internal fun trackingHint(reason: TrackingFailureReason, suggestTorch: Boolean) = when (reason) {
    TrackingFailureReason.INSUFFICIENT_LIGHT -> if (suggestTorch) "Turn on the torch or move to a brighter spot."
        else "Add light or move to a brighter spot."
    TrackingFailureReason.INSUFFICIENT_FEATURES -> "Include nearby textured objects or edges. Move sideways slowly."
    TrackingFailureReason.EXCESSIVE_MOTION -> "Hold still, then move more slowly."
    TrackingFailureReason.CAMERA_UNAVAILABLE -> "Close other camera apps and reopen capture."
    TrackingFailureReason.BAD_STATE -> "Return to a known view. If needed, save and start a new scan."
    else -> "Move slowly across a well-lit, textured surface."
}

internal class CameraRenderer(
    val session: Session, private val depthMode: Config.DepthMode, val recording: Recording,
    private val rotation: () -> Int, val picker: ObjectPicker, private val report: (String,CoverageStats,GuideProgress) -> Unit
) : GLSurfaceView.Renderer {
    val isRoom = recording.isRoom
    val depth = depthMode != Config.DepthMode.DISABLED
    private val guide = ScanGuide(ScanMode.from(recording.mode))
    private val coverage = if (isRoom) ScanCoverage(3200) else ScanCoverage()
    private var stats = coverage.stats(0)
    private var dots: CoverageRenderer? = null
    @Volatile var showCoverage = true
    private fun status(text: String) = report(text,stats,guide.progress)
    @Volatile var previewSink: ((List<splatlab.Sample>) -> Unit)? = null
    @Volatile var photoDraftFrames = 0
    private var sent = 0
    private var previousSink: ((List<splatlab.Sample>) -> Unit)? = null
    @Volatile var running = false
    @Volatile var suggestTorch = false
    @Volatile var overlay = 0
    // Only the GL thread configures a running session, between frame updates.
    private val pendingConfig = java.util.concurrent.atomic.AtomicReference<((Config) -> Unit)?>(null)

    fun configure(change: (Config) -> Unit) {
        pendingConfig.set(change)
    }

    private val scene by lazy { SimulatedDepth.Raster(160,120) }
    private var rendered: Raw? = null
    private var uploaded: Raw? = null
    private var uploadedMode = -1
    private var anchor: Anchor? = null
    private var lost = false
    @Volatile var failed = false
        private set
    private val quality = splatlab.CaptureQuality()
    private var lastCheck = 0L
    private var exposureCheck = 0L
    private var slowExposure = false
    private val selection = splatlab.SelectionMask()

    private fun updateExposure(frame: Frame) {
        if (recording.simulated || frame.timestamp-exposureCheck < 500_000_000L) return
        exposureCheck = frame.timestamp
        val exposure = try {
            frame.imageMetadata.getLong(ImageMetadata.SENSOR_EXPOSURE_TIME)
        } catch (_: Exception) { 0L }
        // Hysteresis prevents hints flashing on and off as auto exposure settles.
        slowExposure = exposure >= if (slowExposure) 15_000_000L else 22_000_000L
    }
    private var width = 1
    private var height = 1
    private var orientation = -1
    private var program = 0
    private var diagnostic = ByteBuffer.allocateDirect(4)
    private val textures = IntArray(2)
    private val corners = floatArrayOf(-1f,-1f, 1f,-1f, -1f,1f, 1f,1f)
    private val uv = FloatArray(8)
    private val coords = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer()

    private fun shader(type: Int, code: String): Int {
        val id = glCreateShader(type)
        glShaderSource(id,code)
        glCompileShader(id)
        val result = IntArray(1)
        glGetShaderiv(id,GL_COMPILE_STATUS,result,0)
        check(result[0] != 0) { glGetShaderInfoLog(id) }
        return id
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        uploaded = null
        program = glCreateProgram()
        glAttachShader(program,shader(GL_VERTEX_SHADER,"""
            attribute vec2 position;
            attribute vec2 tex;
            varying vec2 uv;
            void main(){ uv=tex; gl_Position=vec4(position,0.,1.); }
        """))
        glAttachShader(program,shader(GL_FRAGMENT_SHADER,"""#extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES rgb;
            uniform sampler2D diagnostic;
            uniform int mode;
            uniform vec2 texel;
            varying vec2 uv;
            void main(){
                vec3 base=texture2D(rgb,uv).rgb;
                vec4 d=texture2D(diagnostic,uv);
                float t=mode==1 ? d.r : d.g;
                vec3 tint=vec3(t,1.-abs(2.*t-1.),1.-t);
                if (mode==4 || mode==5) {
                    if (mode==5 && d.a>0.1) base=d.rgb;
                    if (d.a<0.9) base*=0.42;
                    else {
                        vec2 dx=vec2(texel.x,0.);
                        vec2 dy=vec2(0.,texel.y);
                        float h=min(texture2D(diagnostic,uv+dx).a,texture2D(diagnostic,uv-dx).a);
                        float v=min(texture2D(diagnostic,uv+dy).a,texture2D(diagnostic,uv-dy).a);
                        if(min(h,v)<0.9) base=mix(base,vec3(.19,1.,.79),.88);
                    }
                } else if (mode==3) base=mix(base,d.rgb,d.a);
                else if (mode!=0 && d.a>0.5) base=mix(base,tint,0.72);
                gl_FragColor=vec4(base,1.);
            }
        """))
        glLinkProgram(program)
        glUseProgram(program)
        glGenTextures(2,textures,0)
        for ((i,type) in listOf(GL_TEXTURE_EXTERNAL_OES,GL_TEXTURE_2D).withIndex()) {
            glActiveTexture(GL_TEXTURE0+i)
            glBindTexture(type,textures[i])
            glTexParameteri(type,GL_TEXTURE_MIN_FILTER,GL_NEAREST)
            glTexParameteri(type,GL_TEXTURE_MAG_FILTER,GL_NEAREST)
            glTexParameteri(type,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE)
            glTexParameteri(type,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE)
        }
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA,1,1,0,GL_RGBA,GL_UNSIGNED_BYTE,ByteBuffer.allocateDirect(4))
        glUniform1i(glGetUniformLocation(program,"rgb"),0)
        glUniform1i(glGetUniformLocation(program,"diagnostic"),1)
        dots = try {
            CoverageRenderer(::shader)
        } catch (e: IllegalStateException) {
            android.util.Log.w("SplatLab","Point drawing unavailable",e)
            null
        }
        session.setCameraTextureName(textures[0])
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width=w
        height=h
        orientation = -1
        glViewport(0,0,w,h)
    }

    private fun draw(frame: Frame, raw: Raw?) {
        frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES,
            corners,Coordinates2d.TEXTURE_NORMALIZED,uv)
        glUseProgram(program)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_EXTERNAL_OES,textures[0])
        glActiveTexture(GL_TEXTURE1)
        glBindTexture(GL_TEXTURE_2D,textures[1])
        val mask = !lost && overlay == 0 && picker.boxes.isNotEmpty()
        val mode = if (mask && raw != null) {
            if (raw.simulatedColors != null) 5 else 4
        } else if (raw == null || (raw.automatic && overlay == 2)) 0 else if (raw.simulatedColors != null && overlay == 0) 3 else overlay
        if (raw != null && mode != 0 && (uploaded !== raw || uploadedMode != mode)) {
            uploaded = raw
            uploadedMode = mode
            if (diagnostic.capacity() < raw.mm.size*4) diagnostic = ByteBuffer.allocateDirect(raw.mm.size*4)
            glUniform2f(glGetUniformLocation(program,"texel"),1f/raw.width,1f/raw.height)
            val pixels = diagnostic
            pixels.clear()
            for (i in raw.mm.indices) {
                if (mode == 3 || mode == 5) {
                    val rgb = raw.simulatedColors!![i]
                    pixels.put((rgb shr 16).toByte()).put((rgb shr 8).toByte()).put(rgb.toByte())
                } else {
                    pixels.put((raw.mm[i]/16).coerceAtMost(255).toByte())
                    pixels.put(raw.quality[i]).put(0)
                }
                val alpha: Byte = when {
                    raw.mm[i] == 0 -> 0
                    !mask || selection.kept[i] -> -1
                    else -> 100
                }
                pixels.put(alpha)
            }
            pixels.flip()
            glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA,raw.width,raw.height,0,GL_RGBA,GL_UNSIGNED_BYTE,pixels)
        }
        glUniform1i(glGetUniformLocation(program,"mode"),mode)
        coords.clear()
        coords.put(corners).put(uv)
        for ((i,name) in listOf("position","tex").withIndex()) {
            val loc = glGetAttribLocation(program,name)
            coords.position(8*i)
            glVertexAttribPointer(loc,2,GL_FLOAT,false,0,coords)
            glEnableVertexAttribArray(loc)
        }
        glDrawArrays(GL_TRIANGLE_STRIP,0,4)
        // The coverage pass draws thousands of vertices. An enabled quad
        // attribute can make the emulator read past its four-element buffer.
        glDisableVertexAttribArray(glGetAttribLocation(program,"position"))
        glDisableVertexAttribArray(glGetAttribLocation(program,"tex"))
        if (showCoverage && overlay == 0 && !lost && coverage.points.isNotEmpty()) {
            anchor?.let { dots?.draw(coverage,frame.camera,it,raw,minOf(width,height)) }
        }
    }

    override fun onDrawFrame(gl: GL10?) {
        if (failed) return
        try {
            val angle = rotation()
            if (angle != orientation) {
                lastCheck = 0L
                session.setDisplayGeometry(angle,width,height)
                orientation = angle
            }
            pendingConfig.getAndSet(null)?.invoke(session.config)
            // Snapshot only the immutable samples, never share the mutable recording.
            val sink = previewSink
            if (sink != previousSink) {
                sent = 0
                previousSink = sink
            }
            if (sink != null && sent != recording.frames.size) {
                sent = recording.frames.size
                sink(List(sent,recording::read))
            }
            val frame = session.update()
            if (frame.timestamp == 0L) return
            val tick = frame.timestamp-lastCheck >= (if (picker.active) 50_000_000L else 150_000_000L)
            if (!tick) {
                draw(frame,rendered)
                return
            }
            lastCheck = frame.timestamp
            updateExposure(frame)
            val camera = frame.camera
            if (camera.trackingState != TrackingState.TRACKING ||
                anchor?.trackingState?.let { it != TrackingState.TRACKING } == true) {
                if (picker.active) picker.lost()
                rendered = null
                draw(frame,null)
                if (running && !lost && recording.frames.isNotEmpty()) recording.gaps++
                lost = true
                val reason = camera.trackingFailureReason
                val phase = when {
                    !running -> "Finding position"
                    recording.frames.isEmpty() -> "Waiting to record"
                    else -> "Recording paused"
                }
                status("$phase · ${trackingHint(reason,suggestTorch)}")
                return
            }
            lost = false
            val view = ViewDirection.fromCameraZ(camera.pose.zAxis)
            guide.facing(view)
            if (!recording.simulated) {
                val measured = if (depth) readDepth(frame,depthMode == Config.DepthMode.AUTOMATIC,picker.active) else null
                rendered = measured ?: trackingDepth(frame)
            }
            var missed = false
            var rejection: String? = null
            if (isRoom || picker.active || recording.simulated || (running && !recording.full)) {
                val origin = anchor ?: session.createAnchor(if (isRoom) Pose.makeTranslation(camera.pose.translation) else camera.pose).also { anchor = it }
                val relative = origin.pose.inverse().compose(camera.pose)
                val pose = ScanPose(relative.rotationQuaternion.map { it.toDouble() },
                    relative.translation.map { it.toDouble() })
                if (!recording.roomPoseAllowed(frame.timestamp,pose)) {
                    draw(frame,null)
                    status("Position jumped · Return near the last view or save this section")
                    return
                }
                if (recording.simulated) {
                    if (isRoom) splatlab.SimulatedRoom.render(textureLens(camera,scene.width,scene.height),pose,scene)
                    else SimulatedDepth.render(textureLens(camera,scene.width,scene.height),pose,scene)
                    rendered = Raw(scene.width,scene.height,frame.timestamp,scene.mm,scene.confidence,scene.colors)
                }
                guide.mapRoom(pose)
                if (picker.active) picker.update(frame,origin,pose,rendered,session,recording.frames.isNotEmpty())
                if (picker.boxes.isNotEmpty()) rendered?.let { raw ->
                    selection.update(picker.boxes,pose,textureLens(camera,raw.width,raw.height),
                        raw.width,raw.mm,raw.quality,raw.automatic || recording.simulated)
                }
                if (running && !picker.blocked && recording.accepts(frame.timestamp,pose) &&
                    guide.wants(recording.frames.lastOrNull()?.scanFromCameraGL,pose,view)) {
                    val capture = captureSample(frame,pose,recording.frames.size+1,rendered,
                        if (picker.boxes.isEmpty()) null else selection.kept,
                        room = isRoom, preservePhoto = !recording.simulated && guide.mode in listOf(ScanMode.PARTIAL,ScanMode.FULL))
                    val selected = capture?.keepObjects(picker.boxes)
                    missed = selected == null && picker.boxes.isNotEmpty()
                    if (!recording.simulated && selected?.frame?.objectCrop == true) rejection = quality.check(selected)
                    if (selected != null && rejection == null) {
                        recording.append(selected)
                        guide.captured(view)
                        guide.mapRoom(pose,selected)
                        coverage.add(selected)
                        stats = coverage.stats(coverage.points.size)
                    }
                }
            }
            draw(frame,rendered)
            val hint = when {
                rejection != null -> rejection
                picker.active && overlay == 0 && (rendered == null || selection.count == 0) ->
                    if (recording.frames.isEmpty()) "No selection visible · Tap the subject again" else "Subject out of view · Return to it slowly"
                missed -> "Keep the box in view and move slowly for depth"
                recording.full -> "Frame limit reached · Save scan"
                !running -> "Tracking ready · ${guide.mode.title}"
                showCoverage && overlay == 0 && stats.samples > 0 && dots == null -> "Dot display unavailable on this device"
                photoDraftFrames == stats.frames && stats.frames > 0 -> "Drag the draft to check other sides"
                previewSink != null && guide.mode == ScanMode.PARTIAL && !recording.simulated ->
                    "Keep overlapping views in a steady arc"
                else -> guide.hint(stats,view,showCoverage && overlay == 0 && stats.amber > 0 && stats.multiple*2 < stats.samples)
            }
            val source = when {
                recording.simulated && isRoom -> "Simulated room"
                recording.simulated -> "Simulated depth"
                picker.active && picker.distanceCm in 1..29 -> "About ${picker.distanceCm} cm · Step back for steadier depth"
                slowExposure && suggestTorch -> "Slow exposure · Try the torch or more light"
                slowExposure -> "Slow exposure · Move slowly or add light"
                rendered?.features == true -> "Sparse tracking points · Keep moving sideways"
                !depth -> "RGB only · Move sideways for photo reconstruction"
                rendered == null -> "Waiting for depth · Move sideways slowly"
                rendered?.automatic == true && overlay == 2 -> "No confidence map for automatic depth · Showing RGB"
                rendered?.automatic == true -> "Automatic depth"
                else -> "Raw depth"
            }
            status("$hint\n$source")
        } catch (e: Exception) {
            failed = true
            status("Camera stopped: ${e.javaClass.simpleName}. Save any captured frames.")
        }
    }
}
