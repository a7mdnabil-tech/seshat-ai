package com.noshy.seshat.core;

import com.tom_roush.pdfbox.cos.COSArray;
import com.tom_roush.pdfbox.cos.COSBase;
import com.tom_roush.pdfbox.cos.COSDictionary;
import com.tom_roush.pdfbox.cos.COSName;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream;
import com.tom_roush.pdfbox.pdmodel.PDResources;
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle;
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory;
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject;
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Build-1 cleaner: works on objects that live in the PDF file.
 * Text overlays are covered with the paper colour, repeated small images are replaced by a
 * 1x1 white image under the same resource name, link annotations are dropped, layers are
 * switched off by default. Nothing burned into the scan image itself is touched.
 */
public final class Cleaner {

    private Cleaner() {}

    public static int apply(PDDocument doc, Plan plan, Set<String> kinds, ImageOps ops) throws IOException {
        return apply(doc, plan, kinds, ops, null);
    }

    /**
     * [layerNames] limits the layer step to the layers the user named; null or empty turns them all off.
     */
    public static int apply(PDDocument doc, Plan plan, Set<String> kinds, ImageOps ops,
                            Set<String> layerNames) throws IOException {
        int actions = 0;

        if (kinds.contains("header") || kinds.contains("footer") || kinds.contains("watermark")) {
            Map<Integer, List<float[]>> byPage = new HashMap<>();
            for (float[] r : plan.rects) {
                int page = (int) r[0];
                String kind = r[5] == 0 ? "header" : (r[5] == 1 ? "footer" : "watermark");
                if (!kinds.contains(kind)) continue;
                byPage.computeIfAbsent(page, k -> new ArrayList<>()).add(r);
            }
            for (Map.Entry<Integer, List<float[]>> e : byPage.entrySet()) {
                PDPage page = doc.getPage(e.getKey());
                PDRectangle box = page.getMediaBox();
                try (PDPageContentStream cs = new PDPageContentStream(doc, page,
                        PDPageContentStream.AppendMode.APPEND, true, true)) {
                    cs.setNonStrokingColor(1f, 1f, 1f);
                    for (float[] r : e.getValue()) {
                        float x = r[1];
                        float w = r[3];
                        float h = r[4];
                        float yTop = r[2];
                        float y = box.getHeight() - yTop - h;
                        cs.addRect(x, y, w, h);
                        cs.fill();
                        actions++;
                    }
                }
            }
        }

        if (kinds.contains("logo") && ops != null && !plan.logos.isEmpty()) {
            byte[] white = ops.whiteJpeg();
            Map<String, Boolean> done = new HashMap<>();
            for (Object[] l : plan.logos) {
                int pageIndex = (Integer) l[0];
                String name = (String) l[1];
                String key = pageIndex + "/" + name;
                if (done.containsKey(key)) continue;
                done.put(key, true);
                try {
                    PDPage page = doc.getPage(pageIndex);
                    PDResources res = page.getResources();
                    if (res == null) continue;
                    PDImageXObject whiteImg = JPEGFactory.createFromStream(doc, new ByteArrayInputStream(white));
                    res.put(COSName.getPDFName(name), whiteImg);
                    actions++;
                } catch (Exception ignored) { }
            }
        }

        if (kinds.contains("link") && !plan.linkPages.isEmpty()) {
            for (Integer idx : plan.linkPages) {
                try {
                    PDPage page = doc.getPage(idx);
                    List<PDAnnotation> keep = new ArrayList<>();
                    for (PDAnnotation a : page.getAnnotations()) {
                        if (a instanceof PDAnnotationLink) { actions++; continue; }
                        keep.add(a);
                    }
                    page.setAnnotations(keep);
                } catch (Exception ignored) { }
            }
        }

        if (kinds.contains("layer") && !plan.layers.isEmpty()) {
            // not "switch it off": the layer's drawing comes out of the page stream and the layer
            // object leaves the catalogue, so no reader can turn it back on
            try {
                Layers.Result r = Layers.delete(doc, layerNames);
                actions += r.ocgs + r.blocks;
            } catch (Exception ignored) { }
        }

        return actions;
    }
}
