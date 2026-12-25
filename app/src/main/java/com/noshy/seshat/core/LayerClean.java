package com.noshy.seshat.core;

import com.tom_roush.pdfbox.cos.COSName;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.PDResources;
import com.tom_roush.pdfbox.pdmodel.graphics.PDXObject;
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject;
import com.tom_roush.pdfbox.pdmodel.common.PDStream;
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation;

import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * تنظيف الطبقات: الصفحة بترجع صورة السكان اللي فيها زي ما هي بالظبط، وكل حاجة فوقها
 * (نص، صور زيادة، تعليقات، لينكات) بتتشال. الصورة نفسها مبتتعادش رسم ولا تتفك ولا تتصغّر.
 */
public final class LayerClean {

    private LayerClean() { }

    /** عدد الصفحات اللي اتغيّرت */
    public static int strip(PDDocument doc) {
        int changed = 0;
        for (int i = 0; i < doc.getNumberOfPages(); i++) {
            PDPage page;
            try { page = doc.getPage(i); } catch (Exception e) { continue; }
            try {
                if (keepOnlyTheScan(doc, page)) changed++;
            } catch (Exception e) {
                // صفحة مش قادر أنضفها بتفضل زي ما هي، والباقي بيكمل
            }
        }
        if (changed > 0) {
            // طبقات المستند (OCG) بتتشال من الكتالوج كمان
            try {
                doc.getDocumentCatalog().getCOSObject().removeItem(COSName.getPDFName("OCProperties"));
            } catch (Exception ignored) { }
        }
        return changed;
    }

    /** الصورة الكبيرة الوحيدة على الصفحة هي الصفحة؛ كل اللي مش هي بيتشال */
    private static boolean keepOnlyTheScan(PDDocument doc, PDPage page) throws Exception {
        float pageArea = page.getMediaBox().getWidth() * page.getMediaBox().getHeight();
        if (pageArea <= 0) return false;

        PDImageXObject best = null;
        float bestRatio = 0f, bx = 0f, by = 0f, bw = 0f, bh = 0f;
        List<Object[]> places = Analyzer.placements(page);
        for (Object[] pl : places) {
            String name = (String) pl[0];
            float x = (Float) pl[1], y = (Float) pl[2], w = (Float) pl[3], h = (Float) pl[4];
            float ratio = (w * h) / pageArea;
            if (ratio < 0.4f || ratio <= bestRatio) continue;
            PDImageXObject img = image(page, name);
            if (img == null) continue;
            best = img; bestRatio = ratio; bx = x; by = y; bw = w; bh = h;
        }
        if (best == null) return false;

        // موارد جديدة فيها الصورة لوحدها
        PDResources res = new PDResources();
        COSName name = res.add(best);
        page.setResources(res);

        // محتوى جديد: الصورة على نفس مكانها ومقاسها، ومفيش أي أمر تاني
        String content = "q\n" + f(bw) + " 0 0 " + f(bh) + " " + f(bx) + " " + f(by) + " cm\n/"
                + name.getName() + " Do\nQ\n";
        PDStream stream = new PDStream(doc);
        try (OutputStream out = stream.createOutputStream()) {
            out.write(content.getBytes("ISO-8859-1"));
        }
        page.setContents(stream);

        // التعليقات واللينكات بتتشال
        List<PDAnnotation> annos = new ArrayList<>(page.getAnnotations());
        for (PDAnnotation a : annos) {
            try { page.getAnnotations().remove(a); } catch (Exception ignored) { }
        }
        return true;
    }

    private static PDImageXObject image(PDPage page, String name) {
        try {
            PDResources res = page.getResources();
            if (res == null) return null;
            PDXObject x = res.getXObject(COSName.getPDFName(name));
            return x instanceof PDImageXObject ? (PDImageXObject) x : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String f(float v) {
        if (Math.abs(v - Math.round(v)) < 0.001f) return String.valueOf(Math.round(v));
        return String.format(java.util.Locale.US, "%.3f", v);
    }
}
