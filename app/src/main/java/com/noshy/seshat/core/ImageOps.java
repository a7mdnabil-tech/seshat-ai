package com.noshy.seshat.core;

import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject;

import java.io.IOException;

/** Platform bridge for image work (Bitmap on Android, BufferedImage on the JVM). */
public interface ImageOps {
    byte[] toJpeg(PDImageXObject img, int targetW, int targetH, int quality) throws IOException;
    byte[] whiteJpeg() throws IOException;
}
