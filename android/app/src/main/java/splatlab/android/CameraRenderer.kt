package splatlab.android

import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import com.google.ar.core.*
import splatlab.Recording
import splatlab.CameraMovement
import splatlab.ExposureTiming
import splatlab.PhotoIssue
import splatlab.cameraMovement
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
    else -> "Move slowly along a well-lit wall or table."
}

internal data class CameraCue(val action: String, val detail: String = "", val interrupted: Boolean = false,
                             val warning: Boolean = false, val striped: Boolean = false, val stalled: Boolean = false,
                             val movement: CameraMovement? = null)

internal class CameraRenderer(
    val session: Session, private val depthMode: Config.DepthMode, val recording: Recording,
    private val photos: CapturePhotos?, private val rotation: () -> Int, val picker: ObjectPicker, private val report: (CameraCue,CoverageStats,GuideProgress) -> Unit
) : GLSurfaceView.Renderer {
    private val cameraSize = session.cameraConfig.imageSize
    val isRoom = recording.isRoom
    val depth = depthMode != Config.DepthMode.DISABLED
    private val guide = ScanGuide(ScanMode.from(recording.mode))
    private val objectMode = guide.mode == ScanMode.FULL || guide.mode == ScanMode.PARTIAL
    private val gaps = if (objectMode) splatlab.ObjectGaps() else null
    @Volatile var showGaps = true
    private var striped = false
    private val coverage = if (isRoom) ScanCoverage(3200) else ScanCoverage()
    private var stats = coverage.stats(0)
    private var dots: CoverageRenderer? = null
    @Volatile var showCoverage = false
    private fun status(text: String) = report(CameraCue(text,interrupted=true),stats,guide.progress)
    @Volatile var previewSink: ((List<splatlab.Sample>) -> Unit)? = null
    private var sent = 0
    private var previousSink: ((List<splatlab.Sample>) -> Unit)? = null
    @Volatile var running = false
    @Volatile var suggestTorch = false
    @Volatile var zoom = 1f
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
    private val selector = splatlab.PhotoSelector(guide.mode)
    private var lastAttempt = 0L
    private var rejection: String? = null
    private var recoverView = false
    private var needsMotion = false
    private var assessment = ""
    private var lastCheck = 0L
    private var lastPhoto = 0L
    private var exposureCheck = 0L
    private val timing = ExposureTiming(objectMode)
    private val selection = splatlab.SelectionMask()

    private fun updateExposure(frame: Frame) {
        if (recording.simulated || frame.timestamp-exposureCheck < 500_000_000L) return
        exposureCheck = frame.timestamp
        val exposure = try {
            frame.imageMetadata.getLong(ImageMetadata.SENSOR_EXPOSURE_TIME)
        } catch (_: Exception) { 0L }
        timing.update(exposure)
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
            uniform bool highlight;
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
                } else if (mode==3 || mode==7) base=mix(base,d.rgb,step(.1,d.a));
                else if ((mode==1 || mode==2) && d.a>0.5) base=mix(base,tint,0.72);
                if (highlight && d.a>.92 && d.a<.97) {
                    float band = fract((gl_FragCoord.x+gl_FragCoord.y)/24.);
                    base=mix(base,vec3(1.,.69,.06),band<.28 ? .76 : .16);
                }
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

    internal fun draw(frame: Frame, raw: Raw?, stripes: BooleanArray? = if (striped) gaps?.stripes else null) {
        // Magnify RGB, depth, gap stripes and projected points together.
        // Leave ARCore display geometry and the reconstruction rays unchanged.
        val extra = (zoom-1f)*.5f
        val dx = (width*extra).toInt()
        val dy = (height*extra).toInt()
        glViewport(-dx,-dy,width+2*dx,height+2*dy)
        frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES,
            corners,Coordinates2d.TEXTURE_NORMALIZED,uv)
        glUseProgram(program)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_EXTERNAL_OES,textures[0])
        glActiveTexture(GL_TEXTURE1)
        glBindTexture(GL_TEXTURE_2D,textures[1])
        val mask = !lost && overlay == 0 && picker.boxes.isNotEmpty()
        val highlight = stripes != null && !lost && overlay == 0 && !showCoverage && showGaps && raw != null
        glUniform1i(glGetUniformLocation(program,"highlight"),if (highlight) 1 else 0)
        val mode = if (highlight && !mask) {
            if (raw?.simulatedColors != null) 7 else 6
        } else if (mask && raw != null) {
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
                if (mode == 3 || mode == 5 || mode == 7) {
                    val rgb = raw.simulatedColors!![i]
                    pixels.put((rgb shr 16).toByte()).put((rgb shr 8).toByte()).put(rgb.toByte())
                } else {
                    pixels.put((raw.mm[i]/16).coerceAtMost(255).toByte())
                    pixels.put(raw.quality[i]).put(0)
                }
                val alpha: Byte = when {
                    raw.mm[i] == 0 -> 0
                    stripes?.get(i) == true && overlay == 0 -> -16 // 240/255 in the shader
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
            val frequent = picker.active || objectMode && stats.frames > 0 && showGaps || running && timing.slow
            val tick = frame.timestamp-lastCheck >= (if (frequent) 50_000_000L else 150_000_000L)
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
                if (running) recording.countCheck("trackingLost")
                if (running && !lost && recording.frames.isNotEmpty()) recording.gaps++
                lost = true
                lastPhoto = frame.timestamp
                val reason = camera.trackingFailureReason
                timing.reset()
                assessment = ""
                val detail = when {
                    camera.trackingState == TrackingState.TRACKING -> "Waiting for the scan anchor."
                    reason == TrackingFailureReason.NONE -> "Waiting for camera tracking."
                    else -> "Camera tracking paused · ${reason.name.lowercase().replace('_',' ')}"
                }
                report(CameraCue(trackingHint(reason,suggestTorch),detail,interrupted=true),stats,guide.progress)
                return
            }
            lost = false
            val view = ViewDirection.fromCameraZ(camera.pose.zAxis)
            guide.facing(view)
            if (!recording.simulated) {
                val measured = if (depth) readDepth(frame,depthMode == Config.DepthMode.AUTOMATIC,picker.active || objectMode) else null
                rendered = measured ?: trackingDepth(frame)
            }
            var missed = false
            if (!running) rejection = null
            striped = false
            var accepted = false
            var steadying = false
            var movement: CameraMovement? = null
            if (isRoom || picker.active || objectMode && stats.frames > 0 || recording.simulated || (running && !recording.full)) {
                val origin = anchor ?: session.createAnchor(if (isRoom) Pose.makeTranslation(camera.pose.translation) else camera.pose).also { anchor = it }
                val relative = origin.pose.inverse().compose(camera.pose)
                val pose = ScanPose(relative.rotationQuaternion.map { it.toDouble() },
                    relative.translation.map { it.toDouble() })
                if (!recording.roomPoseAllowed(frame.timestamp,pose)) {
                    draw(frame,null)
                    if (running) recording.countCheck("poseJump")
                    status("Point back at the last area you scanned.")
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
                val previous = recording.frames.lastOrNull()
                val normal = guide.wants(previous?.scanFromCameraGL,pose,view)
                val eligible = normal || (previous != null &&
                    guide.canBridge(previous.scanFromCameraGL,pose,view))
                val ready = eligible && recording.accepts(frame.timestamp,pose,allowEarly=true)
                val attempt = running && ready && !picker.blocked && photos?.ready != false &&
                    frame.timestamp-lastAttempt >= 120_000_000L
                steadying = timing.defer(frame.timestamp,pose,attempt)
                if (!ready || frame.timestamp-lastAttempt > 700_000_000L) rejection = null
                if (running && !recording.full) when {
                    !ready -> recording.countCheck("waitingForMovement")
                    picker.blocked -> recording.countCheck("selectionBlocked")
                    photos?.ready == false -> recording.countCheck("encoderBusy")
                    steadying -> recording.countCheck("waitingForStability")
                }
                if (attempt && !steadying) {
                    lastAttempt = frame.timestamp
                    val early = !normal || previous != null && frame.timestamp-previous.timestampNs.toLong() < 400_000_000L
                    var checked = false
                    var reason = "cameraUnavailable"
                    val selected = captureSample(frame,pose,recording.frames.size+1,rendered,
                        if (picker.boxes.isEmpty()) null else selection.kept,
                        room = isRoom, objectMode = objectMode,
                        photos = photos) { capture ->
                        rejection = null
                        recoverView = false
                        needsMotion = false
                        reason = "selectionMiss"
                        val candidate = capture.keepObjects(picker.boxes) ?: return@captureSample null
                        checked = true
                        val decision = selector.evaluate(candidate,early)
                        assessment = (decision.overlap?.let {
                            " · Estimated overlap $it% · ${decision.matches}/${decision.probes} patches matched"
                        } ?: "") + if (decision.recovered) " · Matched after noise reduction" else ""
                        reason = decision.issue?.key ?: if (decision.waitForMotion) "waitingForMovement" else "selectionQuality"
                        if (decision.waitForMotion) return@captureSample null
                        recoverView = decision.insufficientOverlap || decision.retrace
                        needsMotion = decision.issue == PhotoIssue.MOTION
                        rejection = if (decision.retrace) "Too few details match. Move back toward the last photo and pause."
                            else decision.hint
                        if (rejection == null && !recording.simulated && candidate.frame.objectCrop)
                            rejection = quality.check(candidate)
                        rejection?.let { assessment += " · $it" }
                        candidate.takeIf { rejection == null }
                    }
                    recording.countCheck(if (selected == null) reason else "saved")
                    missed = !checked && picker.boxes.isNotEmpty()
                    if (selected != null) {
                        recording.append(selected)
                        selector.commit()
                        accepted = true
                        lastPhoto = frame.timestamp
                        guide.captured(view)
                        guide.mapRoom(pose,selected)
                        coverage.add(selected)
                        stats = coverage.stats(coverage.points.size)
                    }
                }
                if (running && !recording.full && recording.frames.isNotEmpty()) {
                    val display = origin.pose.inverse().compose(camera.displayOrientedPose)
                    val screen = ScanPose(display.rotationQuaternion.map { it.toDouble() },pose.tMeters)
                    movement = cameraMovement(guide.mode,recording.frames,screen,guide.progress,view,
                        recoverView && rejection != null)
                }
                val raw = rendered
                if (gaps != null && stats.frames > 0 && raw != null && !raw.features &&
                    (accepted || showGaps && !showCoverage && overlay == 0)) {
                    striped = gaps.update(pose,textureLens(camera,raw.width,raw.height),raw.width,
                        raw.mm,raw.quality,if (picker.boxes.isEmpty()) null else selection.kept,
                        if (accepted) raw.time else null)
                }
            }
            draw(frame,rendered)
            if (!running) lastPhoto = frame.timestamp
            val stalled = running && stats.frames > 0 && !recording.full && frame.timestamp-lastPhoto > 3_000_000_000L
            val turning = running && isRoom && stats.frames >= 4 && stats.spanCm < 12
            val blocked = photos?.storageFull == true || missed ||
                picker.active && (rendered == null || selection.count == 0)
            if (blocked || rejection != null && !recoverView && !needsMotion) movement = null
            val problem = when {
                photos?.storageFull == true -> "Free up space, then save your scan."
                rejection != null && (!needsMotion || movement == null) -> rejection
                missed || picker.active && (rendered == null || selection.count == 0) ->
                    if (recording.frames.isEmpty()) "Tap the center of the object again." else "Bring the object back into view."
                picker.active && picker.distanceCm in 1..29 -> "Step back so the whole object fits."
                turning ->
                    "Take a step sideways. Keep the same wall in view."
                steadying -> "Pause briefly to keep the photo sharp."
                movement != null -> null
                timing.slow && (stalled || stats.frames == 0) && suggestTorch -> "Try the torch and pause between steps."
                timing.slow && (stalled || stats.frames == 0) -> "Move slowly and pause between steps."
                stalled && guide.mode == ScanMode.FULL && guide.progress.directions < splatlab.SECTORS && view.levelEnough ->
                    "Try a new angle. Walk toward a gap in the ring."
                stalled && guide.mode != ScanMode.FULL -> "Step sideways to take another photo."
                else -> null
            }
            if (problem != null && !turning && movement?.returning != true) movement = null
            val hint = problem ?: when {
                movement != null && guide.mode == ScanMode.SURFACE -> "Keep the phone parallel to the surface."
                movement != null && guide.mode == ScanMode.PARTIAL -> "Keep the object centered as you move around it."
                else -> guide.hint(stats,view,showCoverage && overlay == 0 &&
                    stats.amber > 0 && stats.multiple*2 < stats.samples)
            }

            val source = when {
                recording.simulated && isRoom -> "Simulated room"
                recording.simulated -> "Simulated depth"
                picker.active && picker.distanceCm in 1..29 -> "About ${picker.distanceCm} cm · Step back for steadier depth"
                rendered?.features == true -> "Sparse tracking points · Keep moving sideways"
                !depth -> "RGB only · Move sideways for photo reconstruction"
                rendered == null -> "Waiting for depth · Move sideways slowly"
                rendered?.automatic == true && overlay == 2 -> "No confidence map for automatic depth · Showing RGB"
                rendered?.automatic == true -> "Automatic depth"
                else -> "Raw depth"
            }
            val actual = recording.frames.lastOrNull()?.photoSize
            val photoLabel = when {
                photos == null -> ""
                actual == null -> " · Requested $cameraSize"
                else -> " · Photos ${actual.joinToString("×")}"
            }
            val exposure = if (timing.slow) " · Slow exposure (${timing.exposureNs/1_000_000} ms)" else ""
            report(CameraCue(hint,source+photoLabel+exposure+assessment,interrupted=photos?.storageFull == true,
                warning=problem != null || stalled,striped=striped,stalled=stalled,movement=movement),stats,guide.progress)
        } catch (e: Exception) {
            android.util.Log.e("SplatLab","Camera capture stopped",e)
            recording.countCheck("cameraError")
            failed = true
            status(if (stats.frames > 0) "Camera stopped. Save the photos you have." else "Camera stopped. Reopen the scan to try again.")
        }
    }
}
