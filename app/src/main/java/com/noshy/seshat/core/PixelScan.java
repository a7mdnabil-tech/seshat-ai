package com.noshy.seshat.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Pixel-side analysis for scanned pages. No OCR anywhere: everything here is grey-level work on the
 * rendered page, because a scan has no structure to inspect.
 *
 * Ink is measured against a blurred local background, not against a fixed level: a watermark at 248
 * on paper at 255 is ink, and so is a letter at 20. That makes the same code work on a dark scan and
 * on a barely-visible one.
 *
 *  - margins: first/last row and column that carries ink (light ink included)
 *  - header/footer: the strip at the top/bottom, separated from the body by a blank band
 *  - logo: a compact mark inside the header strip
 *  - watermark: the same light shape repeated inside the page
 */
public final class PixelScan {

    public static final class Page {
        public final int w, h;
        public final byte[] gray;
        public final float wPt, hPt;
        public Page(int w, int h, byte[] gray, float wPt, float hPt) {
            this.w = w; this.h = h; this.gray = gray; this.wPt = wPt; this.hPt = hPt;
        }
        int at(int x, int y) { return gray[y * w + x] & 0xFF; }
    }

    public static final class Find {
        public final String kind;      // header | footer | logo | watermark
        public final float x0, y0, x1, y1;
        public final int pages;
        public final float conf;
        public final int count;
        public Find(String kind, float x0, float y0, float x1, float y1, int pages, float conf, int count) {
            this.kind = kind; this.x0 = x0; this.y0 = y0; this.x1 = x1; this.y1 = y1;
            this.pages = pages; this.conf = conf; this.count = count;
        }
        public String label() {
            switch (kind) {
                case "header": return "رأس الصفحة";
                case "footer": return "تذييل الصفحة";
                case "logo": return "لوجو";
                case "watermark": return "علامة مائية";
                default: return "عنصر متكرر";
            }
        }
    }

    public static final class Result {
        public final List<Find> finds = new ArrayList<>();
        public final List<float[]> regions = new ArrayList<>();
        public final List<String> regionKinds = new ArrayList<>();
        public boolean marginsKnown;
        public float leftMm, rightMm, topMm, bottomMm;
        public int pagesCompared;
        public boolean sameSize = true;
        public int watermarkShapes;
        public int watermarkPages;
        public int inkThreshold;
        public int maxInk;              // strongest ink on the page (255 - darkest pixel)
        public float marginWithLightTop, marginWithLightLeft;
        public boolean lowContrast;     // the light elements are close to the paper: say so
    }

    private static final int BLUR = 40;
    private static final int WEAK = 3;          // ink = this much darker than the local paper
    private static final int STRONG = 8;

    public static Result run(List<Page> pages) {
        Result r = new Result();
        if (pages.isEmpty()) return r;
        int w = pages.get(0).w, h = pages.get(0).h;
        for (Page p : pages) if (p.w != w || p.h != h) r.sameSize = false;

        Page first = pages.get(0);
        int[] bg = background(first);
        int[] delta = delta(first, bg);
        int paper = percentile(first, 0.90);
        int maxDelta = (int) percentileOf(delta, 0.995);
        r.maxInk = maxDelta;
        r.inkThreshold = WEAK;

        boolean[] ink = new boolean[w * h];
        boolean[] strong = new boolean[w * h];
        for (int i = 0; i < ink.length; i++) {
            ink[i] = delta[i] >= WEAK;
            strong[i] = delta[i] >= STRONG;
        }
        // how close is the lightest element to the paper? that is what a user needs to know
        r.lowContrast = maxDelta < 60;

        strips(r, pages, ink, w, h);
        watermarkPass(r, pages, delta, maxDelta, w, h);
        int faint = 0;
        for (int i = 0; i < delta.length; i++) if (delta[i] >= 2 && delta[i] <= 10) faint++;
        r.lowContrast = r.watermarkShapes == 0 && faint > delta.length / 200;
        // the document margin ignores the watermark: a watermark near the edge is not layout
        boolean[] withoutWm = strong.clone();
        for (int i = 0; i < r.regions.size(); i++) {
            if (!"watermark".equals(r.regionKinds.get(i))) continue;
            float[] g = r.regions.get(i);
            int x0 = (int) (g[0] * w), x1 = (int) (g[2] * w);
            int y0 = (int) (g[1] * h), y1 = (int) (g[3] * h);
            for (int y = Math.max(0, y0); y < Math.min(h, y1); y++)
                for (int x = Math.max(0, x0); x < Math.min(w, x1); x++) withoutWm[y * w + x] = false;
        }
        margins(r, pages, withoutWm, w, h, first);
        float docTop = r.topMm, docLeft = r.leftMm;
        marginsRaw(r, pages, strong, w, h, first);
        r.marginWithLightTop = r.topMm;
        r.marginWithLightLeft = r.leftMm;
        r.topMm = docTop;
        r.leftMm = docLeft;
        return r;
    }

    // ---------------- local background and ink ----------------

    /** Box blur, separable: the paper level around each pixel. */
    private static int[] background(Page p) {
        int w = p.w, h = p.h;
        long[] tmp = new long[w * h];
        int[] out = new int[w * h];
        int n = BLUR * 2 + 1;
        for (int y = 0; y < h; y++) {
            long sum = 0;
            for (int x = -BLUR; x <= BLUR; x++) sum += p.at(Math.min(w - 1, Math.max(0, x)), y);
            for (int x = 0; x < w; x++) {
                tmp[y * w + x] = sum / n;
                int add = Math.min(w - 1, x + BLUR + 1), sub = Math.max(0, x - BLUR);
                sum += p.at(add, y) - p.at(sub, y);
            }
        }
        for (int x = 0; x < w; x++) {
            long sum = 0;
            for (int y = -BLUR; y <= BLUR; y++) sum += tmp[Math.min(h - 1, Math.max(0, y)) * w + x];
            for (int y = 0; y < h; y++) {
                out[y * w + x] = (int) (sum / n);
                int add = Math.min(h - 1, y + BLUR + 1), sub = Math.max(0, y - BLUR);
                sum += tmp[add * w + x] - tmp[sub * w + x];
            }
        }
        return out;
    }

    private static int[] delta(Page p, int[] bg) {
        int[] d = new int[p.gray.length];
        for (int i = 0; i < d.length; i++) {
            int v = bg[i] - (p.gray[i] & 0xFF);
            d[i] = v < 0 ? 0 : v;
        }
        return d;
    }

    // ---------------- margins ----------------

    private static void margins(Result r, List<Page> pages, boolean[] ink, int w, int h, Page first) {
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y++) {
            int c = 0;
            for (int x = 0; x < w; x++) if (ink[y * w + x]) c++;
            if (c >= 8) { if (y < minY) minY = y; if (y > maxY) maxY = y; }
        }
        for (int x = 0; x < w; x++) {
            int c = 0;
            for (int y = 0; y < h; y++) if (ink[y * w + x]) c++;
            if (c >= 8) { if (x < minX) minX = x; if (x > maxX) maxX = x; }
        }
        if (maxX < 0 || maxY < 0) return;
        float mmPerPxX = (first.wPt / 72f * 25.4f) / w;
        float mmPerPxY = (first.hPt / 72f * 25.4f) / h;
        r.marginsKnown = true;
        r.leftMm = minX * mmPerPxX;
        r.rightMm = (w - 1 - maxX) * mmPerPxX;
        r.topMm = minY * mmPerPxY;
        r.bottomMm = (h - 1 - maxY) * mmPerPxY;
    }

    // ---------------- header and footer ----------------

    private static void strips(Result r, List<Page> pages, boolean[] ink, int w, int h) {
        int[] rows = new int[h];
        for (int y = 0; y < h; y++) {
            int c = 0;
            for (int x = 0; x < w; x++) if (ink[y * w + x]) c++;
            rows[y] = c;
        }
        int topLimit = (int) (h * 0.18f);
        int bottomLimit = (int) (h * 0.86f);
        int minGap = Math.max(3, (int) (h * 0.008f));

        int first = -1, last = -1;
        for (int y = 0; y < topLimit; y++) if (rows[y] >= 5) { if (first < 0) first = y; last = y; }
        if (first >= 0) {
            int bigGap = Math.max(minGap, (int) (h * 0.012f));
            int gap = 0, end = last;
            for (int y = first; y <= last; y++) {
                if (rows[y] < 5) {
                    gap++;
                    if (gap >= bigGap) { end = y - gap; break; }
                } else gap = 0;
            }
            if (end - first >= 4) addStrip(r, ink, w, h, first, end, "header", pages);
        }

        int fFirst = -1, fLast = -1;
        for (int y = bottomLimit; y < h; y++) if (rows[y] >= 5) { if (fFirst < 0) fFirst = y; fLast = y; }
        if (fLast >= 0) {
            int bigGap = Math.max(minGap, (int) (h * 0.012f));
            int gap = 0, begin = fFirst;
            for (int y = fLast; y >= fFirst; y--) {
                if (rows[y] < 5) {
                    gap++;
                    if (gap >= bigGap) { begin = y + gap; break; }
                } else gap = 0;
            }
            if (fLast - begin >= 4) addStrip(r, ink, w, h, begin, fLast, "footer", pages);
        }
    }


    /** On how many pages does this strip actually carry ink? */
    private static int stripPages(List<Page> pages, boolean[] ink, int w, int h, int y0, int y1) {
        int n = 0;
        for (Page p : pages) {
            boolean any = false;
            for (int y = y0; y <= y1 && !any; y++)
                for (int x = 0; x < w; x++) if (ink[y * w + x]) { any = true; break; }
            if (any) n++;
        }
        return Math.max(1, n);
    }

    private static void addStrip(Result r, boolean[] ink, int w, int h, int y0, int y1, String kind, List<Page> pages) {
        int CELL = 4;
        int cw = w / CELL, ch = Math.max(1, (y1 - y0 + 1) / CELL + 1);
        boolean[][] cells = new boolean[ch][cw];
        for (int cy = 0; cy < ch; cy++) {
            int ya = y0 + cy * CELL, yb = Math.min(y1 + 1, ya + CELL);
            for (int cx = 0; cx < cw; cx++) {
                int xa = cx * CELL, xb = Math.min(w, xa + CELL);
                int c = 0;
                for (int y = ya; y < yb; y++)
                    for (int x = xa; x < xb; x++) if (ink[y * w + x]) c++;
                cells[cy][cx] = c >= 1;
            }
        }
        List<int[]> parts = boxes(cells, ch, cw, 0, ch);
        List<int[]> logos = new ArrayList<>();
        List<int[]> rest = new ArrayList<>();
        for (int[] b : parts) {
            int bw = (b[2] - b[0] + 1) * CELL, bh = (b[3] - b[1] + 1) * CELL;
            if (bw < w * 0.02f) continue;
            float aspect = bw / (float) Math.max(1, bh);
            boolean square = aspect >= 0.65f && aspect <= 1.55f;
            if ("header".equals(kind) && square && bw >= w * 0.03f && bw <= w * 0.18f
                    && bh <= (y1 - y0 + 1) * 0.85f) logos.add(b);
            else rest.add(b);
        }
        int pageCount = stripPages(pages, ink, w, h, y0, y1);
        if (!rest.isEmpty()) {
            int x0 = Integer.MAX_VALUE, x1 = -1;
            for (int[] b : rest) { x0 = Math.min(x0, b[0]); x1 = Math.max(x1, b[2]); }
            float nx0 = x0 * CELL / (float) w, nx1 = Math.min(w, (x1 + 1) * CELL) / (float) w;
            r.finds.add(new Find(kind, nx0, y0 / (float) h, nx1, (y1 + 1) / (float) h, pageCount, 0.8f, 0));
            r.regions.add(new float[]{nx0, y0 / (float) h, nx1, (y1 + 1) / (float) h});
            r.regionKinds.add(kind);
        }
        int n = 0;
        for (int[] b : logos) {
            if (n++ >= 2) break;
            float nx0 = b[0] * CELL / (float) w;
            float nx1 = Math.min(w, (b[2] + 1) * CELL) / (float) w;
            float ny0 = (y0 + b[1] * CELL) / (float) h;
            float ny1 = (y0 + (b[3] + 1) * CELL) / (float) h;
            r.finds.add(new Find("logo", nx0, ny0, nx1, ny1, pageCount, 0.8f, 0));
            r.regions.add(new float[]{nx0, ny0, nx1, ny1});
            r.regionKinds.add("logo");
        }
    }

    // ---------------- watermark ----------------

    /**
     * Light shapes repeated inside a page. "Light" is relative to the strongest ink on that page, so
     * the same rule works for a grey watermark and for one that is only three levels under the paper.
     */
    private static void watermarkPass(Result r, List<Page> pages, int[] deltaIn, int maxDelta, int w, int h) {
        int lightLimit = Math.max(20, (int) (maxDelta * 0.45f));
        int[] delta = smooth3(deltaIn, w, h);
        int wmFloor = 3;
        List<float[]> unions = new ArrayList<>();
        List<Integer> counts = new ArrayList<>();
        List<List<float[]>> members = new ArrayList<>();

        for (Page p : pages) {
            boolean[] lightMask = new boolean[w * h];
            for (int y = 2; y < h - 2; y++) {
                for (int x = 2; x < w - 2; x++) {
                    int i = y * w + x;
                    int d = delta[i];
                    if (d < wmFloor || d > lightLimit) continue;
                    // a light shape floats in the paper: if strong ink is right next to it, it is a
                    // text edge, not a watermark
                    boolean nearStrong = false;
                    for (int dy = -2; dy <= 2 && !nearStrong; dy++)
                        for (int dx = -2; dx <= 2 && !nearStrong; dx++)
                            if (delta[(y + dy) * w + (x + dx)] > lightLimit) nearStrong = true;
                    if (!nearStrong) lightMask[i] = true;
                }
            }
            List<int[]> light = componentsOf(lightMask, w, h);
            boolean[] used = new boolean[light.size()];
            for (int i = 0; i < light.size(); i++) {
                if (used[i]) continue;
                int[] a = light.get(i);
                int aw = a[2] - a[0], ah = a[3] - a[1];
                float acy = (a[1] + ah / 2f) / h;
                if (acy < 0.10f || acy > 0.90f) continue;
                List<Integer> group = new ArrayList<>();
                group.add(i);
                for (int j = i + 1; j < light.size(); j++) {
                    if (used[j]) continue;
                    int[] b = light.get(j);
                    int bw = b[2] - b[0], bh = b[3] - b[1];
                    if (Math.abs(bw - aw) > aw * 0.25f || Math.abs(bh - ah) > ah * 0.28f) continue;
                    float cy = (b[1] + bh / 2f) / h;
                    if (cy < 0.10f || cy > 0.90f) continue;
                    group.add(j);
                }
                if (group.size() < 3) continue;
                java.util.HashSet<Integer> cols = new java.util.HashSet<>();
                java.util.HashSet<Integer> rows = new java.util.HashSet<>();
                for (int k : group) {
                    cols.add(light.get(k)[0] / Math.max(1, w / 8));
                    rows.add(light.get(k)[1] / Math.max(1, h / 12));
                }
                if (cols.size() < 2 || cols.size() + rows.size() < 4) continue;
                for (int k : group) used[k] = true;
                float ux0 = 1f, uy0 = 1f, ux1 = 0f, uy1 = 0f;
                List<float[]> boxes = new ArrayList<>();
                for (int k : group) {
                    int[] c = light.get(k);
                    float x0 = c[0] / (float) w, y0 = c[1] / (float) h;
                    float x1 = (c[2] + 1) / (float) w, y1 = (c[3] + 1) / (float) h;
                    ux0 = Math.min(ux0, x0); uy0 = Math.min(uy0, y0);
                    ux1 = Math.max(ux1, x1); uy1 = Math.max(uy1, y1);
                    boxes.add(new float[]{x0, y0, x1, y1});
                }
                unions.add(new float[]{ux0, uy0, ux1, uy1});
                counts.add(group.size());
                members.add(boxes);
            }
        }
        if (unions.isEmpty()) return;

        boolean[] merged = new boolean[unions.size()];
        for (int i = 0; i < unions.size(); i++) {
            if (merged[i]) continue;
            float[] u = unions.get(i);
            int pagesSeen = 1;
            merged[i] = true;
            for (int j = i + 1; j < unions.size(); j++) {
                if (merged[j]) continue;
                if (close(u, unions.get(j))) { merged[j] = true; pagesSeen++; }
            }
            int shapes = members.get(i).size();
            float conf = Math.min(1f, 0.35f + shapes / 10f);
            r.finds.add(new Find("watermark", u[0], u[1], u[2], u[3],
                    Math.min(pages.size(), pagesSeen), conf, shapes));
            for (float[] m : members.get(i)) {
                r.regions.add(m);
                r.regionKinds.add("watermark");
            }
            r.watermarkShapes = Math.max(r.watermarkShapes, shapes);
            r.watermarkPages = Math.max(r.watermarkPages, pagesSeen);
        }
    }



    /** 3x3 average: lifts a coherent light patch, averages single-pixel scan noise away. */
    private static int[] smooth3(int[] d, int w, int h) {
        int[] out = new int[d.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int sum = 0, n = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= h) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= w) continue;
                        sum += d[yy * w + xx];
                        n++;
                    }
                }
                out[y * w + x] = n == 0 ? 0 : sum / n;
            }
        }
        return out;
    }

    /** 5x5 average: keeps a solid light watermark, averages scan speckle away. */
    private static int[] smooth(int[] d, int w, int h) {
        int[] out = new int[d.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int sum = 0, n = 0;
                for (int dy = -2; dy <= 2; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= h) continue;
                    for (int dx = -2; dx <= 2; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= w) continue;
                        sum += d[yy * w + xx];
                        n++;
                    }
                }
                out[y * w + x] = n == 0 ? 0 : sum / n;
            }
        }
        return out;
    }


    /** Same as margins(), used once with everything and once without the watermark. */
    private static void marginsRaw(Result r, List<Page> pages, boolean[] ink, int w, int h, Page first) {
        margins(r, pages, ink, w, h, first);
    }

    /** Components of a boolean mask, merged when they nearly touch, filtered by size. */
    private static List<int[]> componentsOf(boolean[] mask, int w, int h) {
        boolean[] seen = new boolean[w * h];
        int[] stack = new int[w * h];
        List<int[]> raw = new ArrayList<>();
        for (int i = 0; i < mask.length; i++) {
            if (!mask[i] || seen[i]) continue;
            int sp = 0;
            stack[sp++] = i;
            seen[i] = true;
            int minX = w, maxX = -1, minY = h, maxY = -1, count = 0;
            while (sp > 0) {
                int idx = stack[--sp];
                int x = idx % w, y = idx / w;
                count++;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
                for (int dy = -1; dy <= 1; dy++)
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = x + dx, ny = y + dy;
                        if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                        int ni = ny * w + nx;
                        if (mask[ni] && !seen[ni]) { seen[ni] = true; stack[sp++] = ni; }
                    }
            }
            if (count < 30) continue;
            raw.add(new int[]{minX, minY, maxX, maxY});
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 0; i < raw.size(); i++) {
                for (int j = i + 1; j < raw.size(); j++) {
                    int[] a = raw.get(i), b = raw.get(j);
                    if (near(a, b, 7)) {
                        raw.set(i, new int[]{Math.min(a[0], b[0]), Math.min(a[1], b[1]),
                                Math.max(a[2], b[2]), Math.max(a[3], b[3])});
                        raw.remove(j);
                        changed = true;
                        break;
                    }
                }
                if (changed) break;
            }
        }
        List<int[]> out = new ArrayList<>();
        int minW = (int) (w * 0.04f), minH = (int) (h * 0.008f);
        int maxW = (int) (w * 0.75f), maxH = (int) (h * 0.30f);
        for (int[] b : raw) {
            int bw = b[2] - b[0] + 1, bh = b[3] - b[1] + 1;
            if (bw < minW || bh < minH || bw > maxW || bh > maxH) continue;
            out.add(b);
        }
        return out;
    }

    /** Ink blobs at pixel level, merged when they nearly touch, filtered by size. */
    private static List<int[]> components(Page p, int[] delta, int w, int h) {
        boolean[] seen = new boolean[w * h];
        int[] stack = new int[w * h];
        List<int[]> raw = new ArrayList<>();
        for (int i = 0; i < delta.length; i++) {
            if (delta[i] < WEAK || seen[i]) continue;
            int sp = 0;
            stack[sp++] = i;
            seen[i] = true;
            int minX = w, maxX = -1, minY = h, maxY = -1, count = 0;
            while (sp > 0) {
                int idx = stack[--sp];
                int x = idx % w, y = idx / w;
                count++;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
                for (int dy = -1; dy <= 1; dy++)
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = x + dx, ny = y + dy;
                        if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                        int ni = ny * w + nx;
                        if (delta[ni] >= WEAK && !seen[ni]) { seen[ni] = true; stack[sp++] = ni; }
                    }
            }
            if (count < 30) continue;
            raw.add(new int[]{minX, minY, maxX, maxY});
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 0; i < raw.size(); i++) {
                for (int j = i + 1; j < raw.size(); j++) {
                    int[] a = raw.get(i), b = raw.get(j);
                    if (near(a, b, 7)) {
                        raw.set(i, new int[]{Math.min(a[0], b[0]), Math.min(a[1], b[1]),
                                Math.max(a[2], b[2]), Math.max(a[3], b[3])});
                        raw.remove(j);
                        changed = true;
                        break;
                    }
                }
                if (changed) break;
            }
        }
        List<int[]> out = new ArrayList<>();
        int minW = (int) (w * 0.04f), minH = (int) (h * 0.008f);
        int maxW = (int) (w * 0.75f), maxH = (int) (h * 0.30f);
        for (int[] b : raw) {
            int bw = b[2] - b[0] + 1, bh = b[3] - b[1] + 1;
            if (bw < minW || bh < minH || bw > maxW || bh > maxH) continue;
            out.add(b);
        }
        return out;
    }

    private static boolean near(int[] a, int[] b, int gap) {
        return a[0] - gap <= b[2] && b[0] - gap <= a[2] && a[1] - gap <= b[3] && b[1] - gap <= a[3];
    }

    private static float meanDelta(int[] delta, int w, int[] b) {
        long sum = 0;
        int n = 0;
        for (int y = b[1]; y <= b[3]; y++)
            for (int x = b[0]; x <= b[2]; x++) {
                int d = delta[y * w + x];
                if (d >= WEAK) { sum += d; n++; }
            }
        return n == 0 ? 0f : sum / (float) n;
    }

    private static boolean close(float[] a, float[] b) {
        float tol = 0.03f;
        return Math.abs(a[0] - b[0]) < tol && Math.abs(a[1] - b[1]) < tol
                && Math.abs(a[2] - b[2]) < tol && Math.abs(a[3] - b[3]) < tol;
    }

    // ---------------- helpers ----------------

    private static List<int[]> boxes(boolean[][] m, int rows, int cols, int rowFrom, int rowTo) {
        boolean[][] seen = new boolean[rows][cols];
        List<int[]> out = new ArrayList<>();
        for (int y = rowFrom; y < rowTo && y < rows; y++) {
            for (int x = 0; x < cols; x++) {
                if (!m[y][x] || seen[y][x]) continue;
                int minX = x, maxX = x, minY = y, maxY = y;
                ArrayList<int[]> stack = new ArrayList<>();
                stack.add(new int[]{x, y});
                seen[y][x] = true;
                while (!stack.isEmpty()) {
                    int[] c = stack.remove(stack.size() - 1);
                    if (c[0] < minX) minX = c[0];
                    if (c[0] > maxX) maxX = c[0];
                    if (c[1] < minY) minY = c[1];
                    if (c[1] > maxY) maxY = c[1];
                    for (int dy = -1; dy <= 1; dy++)
                        for (int dx = -1; dx <= 1; dx++) {
                            int nx = c[0] + dx, ny = c[1] + dy;
                            if (nx < 0 || ny < rowFrom || nx >= cols || ny >= rowTo) continue;
                            if (m[ny][nx] && !seen[ny][nx]) { seen[ny][nx] = true; stack.add(new int[]{nx, ny}); }
                        }
                }
                out.add(new int[]{minX, minY, maxX, maxY});
            }
        }
        return out;
    }

    private static int percentile(Page p, double q) {
        int[] hist = new int[256];
        for (byte b : p.gray) hist[b & 0xFF]++;
        long target = (long) (q * p.gray.length);
        long acc = 0;
        for (int i = 0; i < 256; i++) {
            acc += hist[i];
            if (acc >= target) return i;
        }
        return 255;
    }

    private static double percentileOf(int[] values, double q) {
        int[] hist = new int[256];
        for (int v : values) hist[Math.min(255, Math.max(0, v))]++;
        long target = (long) (q * values.length);
        long acc = 0;
        for (int i = 0; i < 256; i++) {
            acc += hist[i];
            if (acc >= target) return i;
        }
        return 255;
    }


    private PixelScan() {}
}
