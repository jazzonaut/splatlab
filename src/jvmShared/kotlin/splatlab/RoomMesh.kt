package splatlab

import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.*

/** Reuse the calibrated patch matcher only for a small, well supported
 * translation on return to the start. Never rewrite the capture poses. */
internal fun roomCorrection(source: FrameSource, excluded: Set<Int>, tick: () -> Unit): Vec? {
    if (!source.isRoom || source.frames.size < 12) return null
    val frames = source.frames
    val poses = frames.map { it.scanFromCameraGL }
    fun Vec.length() = sqrt(x*x+y*y+z*z)
    if (poses.none { (it.center-poses.first().center).length() > .8 }) return null
    val dense = frames.indices.filter { i -> i !in excluded &&
        frames[i].depth?.let { it.source != "arcore-features" } == true }
    val start = dense.filter { it < frames.size/3 }.take(8)
    val end = dense.filter { it >= frames.size*2/3 }.takeLast(8)
    val used = mutableSetOf<Int>()
    val offsets = mutableListOf<Vec>()
    for (j in end.reversed()) {
        tick()
        val i = start.filter { it !in used }.minByOrNull {
            (poses[it].center-poses[j].center).length()+
                (poses[it].rotate(Vec(0.0,0.0,1.0))-poses[j].rotate(Vec(0.0,0.0,1.0))).length()
        } ?: break
        if ((poses[i].center-poses[j].center).length() > .6) continue
        val dot = poses[i].qxyzw.indices.sumOf { poses[i].qxyzw[it]*poses[j].qxyzw[it] }
        if (abs(dot) < .98) continue
        val delta = translation(Photo(source.read(j)),Photo(source.read(i))) ?: continue
        offsets.add(delta*(frames.lastIndex.toDouble()/(j-i)))
        used.add(i)
    }
    val group = offsets.map { a -> offsets.filter { (it-a).length() < .012 } }.maxByOrNull { it.size } ?: return null
    if (group.size < max(3,offsets.size/2+1)) return null
    return (group.reduce(Vec::plus)*(1.0/group.size)).takeIf { it.length() in .004..0.045 }
}

internal fun Sample.corrected(offset: Vec?, index: Int, last: Int): Sample {
    if (offset == null) return this
    val pose = frame.scanFromCameraGL
    val p = pose.center+offset*(index.toDouble()/last)
    return copy(frame=frame.copy(scanFromCameraGL=pose.copy(tMeters=listOf(p.x,p.y,p.z))))
}

/** Stream UV-mapped, camera-facing depth patches to an OBJ bundle. Never
 * bridge a missing corner or a strong depth discontinuity. */
internal fun writeRoomMesh(scan: ScanDirectory, output: OutputStream): Int {
    require(scan.isRoom)
    val correction = roomCorrection(scan,emptySet()) {}
    val stereo = if (scan.simulatedDepth) null else SceneStereo(scan,emptySet(),correction) {}
    fun texture(i: Int) = "view$i." + if (scan.hasTexture(i)) "jpg" else "png"
    val used = mutableListOf<Int>()
    var count = 0
    var vertices = 0
    val stamps = mutableSetOf<String>()
    val fusion = RoomFusion()
    val occupied = mutableMapOf<Long,Int>()
    fun key(p: Vec): Long {
        fun grid(x: Double) = floor(x/.025).toLong() and 0x1fffffL
        return (grid(p.x) shl 42) or (grid(p.y) shl 21) or grid(p.z)
    }
    ZipOutputStream(output.buffered()).use { zip ->
        fun entry(name: String) = zip.putNextEntry(ZipEntry(name))
        entry("room.obj")
        val writer = zip.bufferedWriter()
        writer.write("# SplatLab room in metres, Y up\nmtllib room.mtl\n")
        for (index in scan.frames.indices) {
            val depth = scan.frames[index].depth ?: continue
            if (depth.source == "arcore-features" || !stamps.add(depth.timestampNs)) continue
            val raw = stereo?.read(index) ?: scan.read(index).corrected(correction,index,scan.frames.lastIndex)
            val s = if (scan.simulatedDepth) raw else fusion.accept(raw,balance=false)
            val f = s.frame
            val (w,h) = f.imageSize
            val step = max(1,(max(w,h)+159)/160)
            val uv = f.photoUv.takeIf { scan.hasTexture(index) }
            val ids = IntArray(w*h)
            val before = count
            fun point(i: Int) = f.intrinsicsPx.unproject(i%w,i/w,s.mm[i]*.001,f.scanFromCameraGL)
            fun vertex(i: Int,p: Vec): Int {
                if (ids[i] == 0) {
                    ids[i] = ++vertices
                    writer.write("v ${p.x.toFloat()} ${p.y.toFloat()} ${p.z.toFloat()}\n")
                    if (uv == null) writer.write("vt ${(i%w+.5f)/w} ${1-(i/w+.5f)/h}\n")
                    else {
                        val (ow,oh) = scan.frames[index].imageSize
                        val x = (i%w).toFloat()*ow/w/(ow-1)
                        val y = (i/w).toFloat()*oh/h/(oh-1)
                        fun axis(k: Int) = uv[k]+x*(uv[k+2]-uv[k])+y*(uv[k+4]-uv[k])
                        writer.write("vt ${axis(0)} ${1-axis(1)}\n")
                    }
                }
                return ids[i]
            }
            fun triangle(a: Int,b: Int,c: Int) {
                val lo = minOf(s.mm[a],s.mm[b],s.mm[c])
                val hi = maxOf(s.mm[a],s.mm[b],s.mm[c])
                if (lo < 250 || hi > 8000 || hi-lo > max(75,lo/9)) return
                if ((s.confidence[a].toInt() and 255) < 64 || (s.confidence[b].toInt() and 255) < 64 ||
                    (s.confidence[c].toInt() and 255) < 64) return
                val x = point(a); val y = point(b); val z = point(c)
                val cell = key((x+y+z)*(1.0/3))
                if (occupied.getOrPut(cell) { index } != index) return
                if (before == count) {
                    used.add(index)
                    writer.write("usemtl view$index\n")
                }
                val i = vertex(a,x); val j = vertex(b,y); val k = vertex(c,z)
                writer.write("f $i/$i $j/$j $k/$k\n")
                count++
            }
            for (row in 0 until h-step step step) for (x in 0 until w-step step step) {
                val i = row*w+x
                triangle(i,i+w*step,i+step)
                triangle(i+step,i+w*step,i+(w+1)*step)
            }
        }
        require(count > 0) { "No connected depth surfaces in this scan." }
        writer.flush()
        zip.closeEntry()
        entry("room.mtl")
        for (i in used) writer.write("newmtl view$i\nKd 1 1 1\nmap_Kd ${texture(i)}\n")
        writer.flush()
        zip.closeEntry()
        for (i in used) {
            entry(texture(i))
            scan.copyPhoto(i,zip)
            zip.closeEntry()
        }
    }
    return count
}
