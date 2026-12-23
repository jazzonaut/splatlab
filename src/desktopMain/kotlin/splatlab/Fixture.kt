package splatlab

import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

fun generateF0(root: File) {
    val source = SyntheticScan()
    val (w,h) = source.size
    writeCaptureContents(root,"F0",source,"Synthetic", 0) { file, sample ->
        val image = BufferedImage(w,h,BufferedImage.TYPE_INT_RGB)
        image.setRGB(0,0,w,h,sample.colors,0,w)
        check(ImageIO.write(image,"png",file))
    }
}
