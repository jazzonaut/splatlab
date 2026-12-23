package splatlab

import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

internal const val F1_SHA256 = "068e841eb831243042d44dc150009c074380a0fa7d1c3220c1cc06d0d74c0185"

/** A repeatable horizontal orbit about the large sphere. Never reuse a camera position. */
fun generateF1(root: File): File {
    val recording = orbitRecording()
    val folder = root.resolve("F1")
    writeCaptureContents(folder,"F1",recording,recording.mode,0) { file, sample ->
        saveRgb(file,sample.frame,sample.colors)
    }
    return folder
}

internal fun saveRgb(file: File, frame: Frame, rgb: IntArray) {
    val (w,h) = frame.imageSize
    val image = BufferedImage(w,h,BufferedImage.TYPE_INT_RGB)
    image.setRGB(0,0,w,h,rgb,0,w)
    check(ImageIO.write(image,"png",file))
}
