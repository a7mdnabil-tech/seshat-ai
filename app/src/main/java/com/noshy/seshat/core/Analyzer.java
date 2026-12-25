package com.noshy.seshat.core;

import com.tom_roush.pdfbox.contentstream.operator.Operator;
import com.tom_roush.pdfbox.cos.COSArray;
import com.tom_roush.pdfbox.cos.COSBase;
import com.tom_roush.pdfbox.cos.COSDictionary;
import com.tom_roush.pdfbox.cos.COSName;
import com.tom_roush.pdfbox.cos.COSNumber;
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.PDResources;
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle;
import com.tom_roush.pdfbox.pdmodel.graphics.PDXObject;
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject;
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDAction;
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI;
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import com.tom_roush.pdfbox.text.PDFTextStripper;
import com.tom_roush.pdfbox.text.TextPosition;
import com.tom_roush.pdfbox.util.Matrix;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Read-only analysis. Works on the PDF structure only: it never rasterises a page.
 * Simple by design: page facts, text layer facts, margins, and the overlay elements
 * that live in the file (text runs, small repeated images, link annotations, layers).
 */
public final class Analyzer {

    private static final Pattern URL = Pattern.compile("(?i)\\b(https?://|www\\.)\\S+");

    private Analyzer() {}

    public static final class Result {
        public final Report report;
        public final Plan plan;
        public Result(Report report, Plan plan) { this.report = report; this.plan = plan; }
    }

    public static Result analyze(PDDocument doc, long fileSize) {
        Report r = new Report();
        r.fileSize = fileSize;
        r.pages = doc.getNumberOfPages();
        r.encrypted = doc.isEncrypted();
        Plan plan0 = new Plan();
        if (r.pages <= 0) { r.error = "no pages"; return new Result(r, plan0); }

        Plan plan = new Plan();

        // ---- page geometry: the size most pages share, and every page that differs
        List<float[]> pageBoxes = new ArrayList<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (PDPage p : doc.getPages()) {
            PDRectangle b = p.getMediaBox();
            pageBoxes.add(new float[]{b.getWidth(), b.getHeight()});
            String key = sizeLabel(b.getWidth(), b.getHeight());
            Integer n = counts.get(key);
            counts.put(key, n == null ? 1 : n + 1);
        }
        String dominant = "";
        int best = -1;
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            if (e.getValue() > best) { best = e.getValue(); dominant = e.getKey(); }
        }
        r.pageSizeLabel = dominant;
        r.mixedSizes = counts.size() > 1;
        r.a4 = dominant.startsWith("A4 ");
        for (int i = 0; i < pageBoxes.size(); i++) {
            float[] b = pageBoxes.get(i);
            String label = sizeLabel(b[0], b[1]);
            if (!label.equals(dominant)) r.oddPageSizes.add((i + 1) + " · " + label);
        }

        // ---- text layer
        Map<Integer, List<Line>> perPage = new LinkedHashMap<>();
        try {
            Collector c = new Collector(perPage);
            c.getText(doc);
        } catch (Exception e) {
            r.error = "text: " + e.getMessage();
        }
        int words = 0, pagesWithText = 0;
        List<float[]> boxes = new ArrayList<>();
        for (Map.Entry<Integer, List<Line>> e : perPage.entrySet()) {
            List<Line> lines = e.getValue();
            if (lines.isEmpty()) continue;
            pagesWithText++;
            float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -1, y1 = -1;
            for (Line l : lines) {
                words += l.words;
                x0 = Math.min(x0, l.x); y0 = Math.min(y0, l.y);
                x1 = Math.max(x1, l.x + l.w); y1 = Math.max(y1, l.y + l.h);
            }
            PDPage p = doc.getPage(e.getKey() - 1);
            float H = p.getMediaBox().getHeight();
            boxes.add(new float[]{x0, H - y1, p.getMediaBox().getWidth() - x1, y0});
        }
        r.hasTextLayer = pagesWithText > 0;
        r.words = words;
        r.pagesWithText = pagesWithText;
        if (!boxes.isEmpty()) {
            r.marginsKnown = true;
            r.marginLeftMm = median(boxes, 0) * 25.4f / 72f;
            r.marginTopMm = median(boxes, 1) * 25.4f / 72f;
            r.marginRightMm = median(boxes, 2) * 25.4f / 72f;
            r.marginBottomMm = median(boxes, 3) * 25.4f / 72f;
        }

        // ---- repeated text runs: header / footer / watermark
        Map<String, Set<Integer>> pagesOf = new LinkedHashMap<>();
        Map<String, List<Object[]>> occ = new LinkedHashMap<>();
        Map<String, Line> sampleOf = new HashMap<>();
        Map<String, Integer> bandVotes = new HashMap<>();
        for (Map.Entry<Integer, List<Line>> e : perPage.entrySet()) {
            for (Line l : e.getValue()) {
                String key = l.text;
                if (key.length() < 2 || key.length() > 90) continue;
                pagesOf.computeIfAbsent(key, k -> new HashSet<>()).add(e.getKey());
                occ.computeIfAbsent(key, k -> new ArrayList<>()).add(new Object[]{e.getKey(), l});
                if (!sampleOf.containsKey(key)) sampleOf.put(key, l);
                int band = l.band;
                Integer v = bandVotes.get(key);
                bandVotes.put(key, v == null ? band : (v == band ? v : -1));
            }
        }
        int threshold = Math.max(3, (int) Math.ceil(r.pages * 0.5));
        int headerPages = 0, footerPages = 0, watermarkPages = 0;
        List<Object[]> headerRects = new ArrayList<>(), footerRects = new ArrayList<>(), wmRects = new ArrayList<>();
        for (Map.Entry<String, Set<Integer>> e : pagesOf.entrySet()) {
            if (e.getValue().size() < threshold) continue;
            int band = bandVotes.getOrDefault(e.getKey(), -1);
            List<Object[]> all = occ.get(e.getKey());
            if (all == null || all.isEmpty()) continue;
            if (band == 0) { headerPages = Math.max(headerPages, e.getValue().size()); headerRects.addAll(all); }
            else if (band == 2) { footerPages = Math.max(footerPages, e.getValue().size()); footerRects.addAll(all); }
            else { watermarkPages = Math.max(watermarkPages, e.getValue().size()); wmRects.addAll(all); }
        }
        // rotated text is a watermark even if it repeats loosely
        int rotatedPages = 0;
        for (Map.Entry<Integer, List<Line>> e : perPage.entrySet()) {
            for (Line l : e.getValue()) if (l.rotated) { rotatedPages++; break; }
        }
        if (rotatedPages > watermarkPages) watermarkPages = rotatedPages;

        // ---- images: repeated small ones are logos, the big one is the scan
        Map<String, Set<Integer>> imgPages = new HashMap<>();
        Map<String, Float> imgArea = new HashMap<>();
        Map<String, List<Object[]>> imgPlace = new HashMap<>();
        for (int i = 0; i < doc.getNumberOfPages(); i++) {
            PDPage page = doc.getPage(i);
            PDRectangle box = page.getMediaBox();
            float pageArea = box.getWidth() * box.getHeight();
            List<Object[]> places;
            try { places = placements(page); } catch (Exception ex) { continue; }
            for (Object[] pl : places) {
                String name = (String) pl[0];
                float w = (Float) pl[3], h = (Float) pl[4];
                PDImageXObject img = imageByName(page, name);
                if (img == null) continue;
                String hash = hash(img);
                if (hash == null) continue;
                imgPages.computeIfAbsent(hash, k -> new HashSet<>()).add(i);
                float ratio = pageArea > 0 ? (w * h) / pageArea : 0f;
                Float cur = imgArea.get(hash);
                imgArea.put(hash, cur == null ? ratio : Math.max(cur, ratio));
                imgPlace.computeIfAbsent(hash, k -> new ArrayList<>()).add(new Object[]{i, name, w * h});
            }
        }
        int logoPages = 0;
        for (Map.Entry<String, Set<Integer>> e : imgPages.entrySet()) {
            float area = imgArea.getOrDefault(e.getKey(), 1f);
            if (e.getValue().size() >= threshold && area < 0.4f) {
                logoPages = Math.max(logoPages, e.getValue().size());
                for (Object[] p : imgPlace.get(e.getKey())) plan.logos.add(new Object[]{p[0], p[1]});
            }
        }

        // ---- link annotations and printed URLs
        Set<Integer> linkPageSet = new HashSet<>();
        boolean printedUrl = false;
        for (int i = 0; i < doc.getNumberOfPages(); i++) {
            PDPage page = doc.getPage(i);
            try {
                for (PDAnnotation a : page.getAnnotations()) {
                    if (!(a instanceof PDAnnotationLink)) continue;
                    PDAction act = ((PDAnnotationLink) a).getAction();
                    if (act instanceof PDActionURI) { linkPageSet.add(i); break; }
                    if (a.getSubtype() != null && a.getSubtype().equals("Link")) { linkPageSet.add(i); break; }
                }
            } catch (Exception ignored) { }
            List<Line> ls = perPage.get(i + 1);
            if (ls != null) for (Line l : ls) if (URL.matcher(l.text).find()) { printedUrl = true; break; }
        }

        // ---- optional content groups (layers)
        List<String> layers = layers(doc);

        // ---- fill elements
        if (headerPages > 0) r.elements.add(new Report.Element("header", "هيدر", headerPages, "text", true));
        if (footerPages > 0) r.elements.add(new Report.Element("footer", "فوتر", footerPages, "text", true));
        if (watermarkPages > 0) r.elements.add(new Report.Element("watermark", "علامة مائية", watermarkPages, "text", true));
        if (logoPages > 0) r.elements.add(new Report.Element("logo", "لوجو متكرر", logoPages, "image", true));
        if (!linkPageSet.isEmpty() || printedUrl)
            r.elements.add(new Report.Element("link", "لينك", Math.max(linkPageSet.size(), printedUrl ? 1 : 0), "annotation", true));
        if (!layers.isEmpty())
            r.elements.add(new Report.Element("layer", "طبقة (لاير)", layers.size(), "layer", true));

        // ---- fill the plan
        addRects(plan, headerRects, 0);
        addRects(plan, footerRects, 1);
        addRects(plan, wmRects, 2);
        plan.linkPages.addAll(linkPageSet);
        plan.layers.addAll(layers);

        return new Result(r, plan);
    }

    /**
     * ما يقوله التحليل للمستخدم: عدد الصفحات، وهل فيه طبقة زيادة فوق صورة الصفحة.
     * مفيش هوامش، مفيش كشف علامة مائية، ومفيش حكم على الطبقة المدمجة.
     */
    public static final class Brief {
        public final int pages;
        public final List<String> layers = new ArrayList<>();
        public Brief(int pages) { this.pages = pages; }
    }

    public static Brief brief(PDDocument doc, long fileSize) {
        Brief b = new Brief(doc.getNumberOfPages());
        if (b.pages <= 0) return b;

        // نص في الملف؟ (طبقة نص فوق صورة مسح)
        Map<Integer, List<Line>> perPage = new LinkedHashMap<>();
        try {
            Collector c = new Collector(perPage);
            c.getText(doc);
        } catch (Exception ignored) { }
        int withText = 0;
        for (Map.Entry<Integer, List<Line>> e : perPage.entrySet()) {
            if (e.getValue() != null && !e.getValue().isEmpty()) withText++;
        }

        int scanPages = 0, extraImagePages = 0, annoPages = 0;
        for (int i = 0; i < b.pages; i++) {
            PDPage page;
            try { page = doc.getPage(i); } catch (Exception ex) { continue; }
            PDRectangle box = page.getMediaBox();
            float pageArea = box.getWidth() * box.getHeight();
            int big = 0, small = 0;
            try {
                for (Object[] pl : placements(page)) {
                    float w = (Float) pl[3], h = (Float) pl[4];
                    float ratio = pageArea > 0 ? (w * h) / pageArea : 0f;
                    if (ratio >= 0.4f) big++;
                    else if (ratio >= 0.02f) small++;
                }
            } catch (Exception ignored) { }
            if (big >= 1) scanPages++;
            if (big > 1 || (big == 1 && small > 0)) extraImagePages++;
            try { if (!page.getAnnotations().isEmpty()) annoPages++; } catch (Exception ignored) { }
        }

        // ملف مسح نضيف = صورة واحدة لكل صفحة، ومفيش نص ولا تعليقات: مفيش طبقات
        if (withText > 0 && scanPages > 0) b.layers.add("طبقة نص فوق صورة السكان");
        if (extraImagePages > 0) b.layers.add("صور زيادة فوق صورة الصفحة");
        if (annoPages > 0) b.layers.add("تعليقات");
        if (!layers(doc).isEmpty()) b.layers.add("طبقات (لاير)");
        return b;
    }

    private static void addRects(Plan plan, List<Object[]> src, int code) {
        for (Object[] o : src) {
            Integer page = (Integer) o[0];
            Line l = (Line) o[1];
            plan.rects.add(new float[]{page - 1, l.x - 1.5f, l.y - 1.5f, l.w + 3f, l.h + 3f, code});
        }
    }

    private static float median(List<float[]> v, int i) {
        List<Float> a = new ArrayList<>();
        for (float[] f : v) a.add(f[i]);
        Collections.sort(a);
        return a.get(a.size() / 2);
    }

    private static String sizeLabel(float wPt, float hPt) {
        float wmm = wPt * 25.4f / 72f, hmm = hPt * 25.4f / 72f;
        float lo = Math.min(wmm, hmm), hi = Math.max(wmm, hmm);
        String name = "";
        if (Math.abs(lo - 210f) < 4f && Math.abs(hi - 297f) < 4f) name = "A4";
        else if (Math.abs(lo - 148f) < 4f && Math.abs(hi - 210f) < 4f) name = "A5";
        else if (Math.abs(lo - 297f) < 5f && Math.abs(hi - 420f) < 5f) name = "A3";
        else if (Math.abs(lo - 216f) < 5f && Math.abs(hi - 279f) < 5f) name = "Letter";
        return (name.isEmpty() ? "" : name + " ") + Math.round(wmm) + "×" + Math.round(hmm) + " مم";
    }

    private static List<String> layers(PDDocument doc) {
        List<String> out = new ArrayList<>();
        try {
            COSDictionary ocp = (COSDictionary) doc.getDocumentCatalog().getCOSObject()
                    .getDictionaryObject(COSName.getPDFName("OCProperties"));
            if (ocp == null) return out;
            COSBase ocgs = ocp.getDictionaryObject(COSName.getPDFName("OCGs"));
            if (!(ocgs instanceof COSArray)) return out;
            for (COSBase b : (COSArray) ocgs) {
                if (b instanceof COSDictionary) {
                    String n = ((COSDictionary) b).getString(COSName.getPDFName("Name"));
                    out.add(n == null ? "طبقة" : n);
                }
            }
        } catch (Exception ignored) { }
        return out;
    }

    private static PDImageXObject imageByName(PDPage page, String name) {
        try {
            PDResources res = page.getResources();
            if (res == null) return null;
            PDXObject x = res.getXObject(COSName.getPDFName(name));
            if (x instanceof PDImageXObject) return (PDImageXObject) x;
        } catch (Exception ignored) { }
        return null;
    }

    private static String hash(PDImageXObject img) {
        try (InputStream in = img.getCOSObject().createInputStream()) {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** Image draw placements on a page: {name, x, y, w, h} in PDF user space. */
    static List<Object[]> placements(PDPage page) throws IOException {
        List<Object[]> out = new ArrayList<>();
        PDFStreamParser parser = new PDFStreamParser(page);
        parser.parse();
        List<Object> ops = parser.getTokens();
        Matrix ctm = new Matrix();
        ArrayList<Matrix> stack = new ArrayList<>();
        for (int i = 0; i < ops.size(); i++) {
            Object tok = ops.get(i);
            if (!(tok instanceof Operator)) continue;
            String op = ((Operator) tok).getName();
            if ("q".equals(op)) {
                stack.add(copy(ctm));
            } else if ("Q".equals(op)) {
                if (!stack.isEmpty()) ctm = stack.remove(stack.size() - 1);
            } else if ("cm".equals(op)) {
                float[] m = numbersBefore(ops, i, 6);
                if (m != null) ctm = ctm.multiply(new Matrix(m[0], m[1], m[2], m[3], m[4], m[5]));
            } else if ("Do".equals(op)) {
                COSName nm = nameBefore(ops, i);
                if (nm == null) continue;
                float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
                float[][] pts = {{0, 0}, {1, 0}, {0, 1}, {1, 1}};
                for (float[] p : pts) {
                    float[] q = transform(ctm, p[0], p[1]);
                    x0 = Math.min(x0, q[0]); y0 = Math.min(y0, q[1]);
                    x1 = Math.max(x1, q[0]); y1 = Math.max(y1, q[1]);
                }
                out.add(new Object[]{nm.getName(), x0, y0, x1 - x0, y1 - y0});
            }
        }
        return out;
    }

    private static float[] transform(Matrix m, float x, float y) {
        return new float[]{m.getScaleX() * x + m.getShearX() * y + m.getTranslateX(),
                m.getShearY() * x + m.getScaleY() * y + m.getTranslateY()};
    }

    private static Matrix copy(Matrix m) {
        return new Matrix(m.getScaleX(), m.getShearY(), m.getShearX(), m.getScaleY(),
                m.getTranslateX(), m.getTranslateY());
    }

    private static float[] numbersBefore(List<Object> ops, int at, int n) {
        if (at < n) return null;
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            Object o = ops.get(at - n + i);
            // PDFBox numeric operands are COSNumber (a COSBase), not java.lang.Number
            if (o instanceof COSNumber) out[i] = ((COSNumber) o).floatValue();
            else if (o instanceof Number) out[i] = ((Number) o).floatValue();
            else return null;
        }
        return out;
    }

    private static COSName nameBefore(List<Object> ops, int at) {
        for (int i = at - 1; i >= 0 && i >= at - 3; i--) {
            Object o = ops.get(i);
            if (o instanceof COSName) return (COSName) o;
            if (o instanceof Operator) return null;
        }
        return null;
    }

    /** One extracted text line. */
    static final class Line {
        String text;
        float x, y, w, h;
        int words;
        int band; // 0 top, 1 middle, 2 bottom
        boolean rotated;
    }

    static final class Collector extends PDFTextStripper {
        private final Map<Integer, List<Line>> out;

        Collector(Map<Integer, List<Line>> out) throws IOException {
            super();
            this.out = out;
            setSortByPosition(true);
        }

        @Override
        protected void startPage(PDPage page) throws IOException {
            pageHeight = page.getCropBox().getHeight();
            super.startPage(page);
        }

        @Override
        protected void writeString(String text, List<TextPosition> tps) throws IOException {
            if (text == null || tps == null || tps.isEmpty()) return;
            String t = text.replaceAll("\\s+", " ").trim();
            if (t.isEmpty()) return;
            float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -1, y1 = -1, dir = 0;
            for (TextPosition p : tps) {
                x0 = Math.min(x0, p.getXDirAdj());
                y0 = Math.min(y0, p.getYDirAdj());
                x1 = Math.max(x1, p.getXDirAdj() + p.getWidthDirAdj());
                y1 = Math.max(y1, p.getYDirAdj() + p.getHeightDir());
                dir = p.getDir();
            }
            Line l = new Line();
            l.text = t;
            l.x = x0; l.y = y0; l.w = Math.max(1f, x1 - x0); l.h = Math.max(1f, y1 - y0);
            l.words = t.split(" ").length;
            l.rotated = Math.abs(dir % 180f) > 1f;
            int page = getCurrentPageNo();
            float H = pageHeight;
            l.band = y0 < 0.12f * H ? 0 : (y0 > 0.85f * H ? 2 : 1);
            out.computeIfAbsent(page, k -> new ArrayList<>()).add(l);
            super.writeString(text, tps);
        }
    }

    private static float pageHeight = 842f;
}
