package com.noshy.seshat.core;

/**
 * Targeted removal of a light word printed on a scanned page («شيل الظل»).
 *
 * The page is never evened out. The word's own pixels become a mask, and inside that mask only the
 * pixels at or above the threshold turn white. Everything outside the mask is left pixel for pixel
 * as it was, and every pixel that stays keeps its own colour: the maths runs on brightness (luma),
 * but the picture stays in colour. A page that really is greyscale stays greyscale, because nothing
 * is ever converted.
 *
 *   1. brightness of each pixel: luma = 0.299R + 0.587G + 0.114B,
 *   2. the word = light pixels (170..250 luma) that have no dark ink next to them, grown a little
 *      and grouped; long thin strips (a rule or a scan band) and anything on the page edge are left
 *      out, so the mask is the word and not a box around it,
 *   3. inside the mask: luma at or above the threshold becomes white, anything darker is untouched,
 *   4. the mask edge is feathered over a few pixels so no hard cut line appears.
 *
 * Pure Java: the phone and the desktop harness run exactly the same code.
 */
public final class ShadowClean {

    /** a light word sits between the paper and real text */
    private static final int WORD_LO = 170;
    private static final int WORD_HI = 250;
    /** anything darker than this is real text, not a shadow */
    private static final int TEXT_BELOW = 150;
    /** a light pixel this much brighter than the print beside it is the word, not the text edge */
    private static final int LIGHT_MARGIN = 55;
    /** the slider's floor: a stamp darker than this is left alone, because real text lives just below it */
    private static final int TH_FLOOR = 170;
    /** the slider's ceiling: above this the page's own paper starts to go */
    private static final int TH_CEIL = 245;
    /** paper is at or above this: it keeps its own value, so no brighter patch appears around the word */
    private static final int PAPER_ABOVE = 249;

    private static final int WHITE = 0xFFFFFFFF;

    public static int luma(int c) {
        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
        return (r * 299 + g * 587 + b * 114) / 1000;
    }

    /** The area the tool may touch: the word's own pixels, grown a little. A shape, not a box. */
    public static final class Mask {
        public final int w, h;
        public final boolean[] bits;
        public final long area;
        Mask(int w, int h, boolean[] bits, long area) {
            this.w = w; this.h = h; this.bits = bits; this.area = area;
        }
        public boolean isEmpty() { return area == 0; }
        public float sharePct() { return 100f * area / ((float) w * h); }
    }

    /** Groups of light ink large enough to be a printed word, and not the soft edge of text. */
    public static Mask findMask(int[] px, int w, int h) {
        byte[] lum = new byte[px.length];
        for (int i = 0; i < px.length; i++) lum[i] = (byte) luma(px[i]);

        boolean[] dark = new boolean[w * h];
        for (int i = 0; i < lum.length; i++) if ((lum[i] & 0xFF) < TEXT_BELOW) dark[i] = true;
        boolean[] nearText = dilate(dark, w, h, Math.max(3, w / 200));
        boolean[] cand = new boolean[w * h];
        for (int i = 0; i < lum.length; i++) {
            int v = lum[i] & 0xFF;
            cand[i] = v >= WORD_LO && v <= WORD_HI && !nearText[i];
        }
        boolean[] grown = dilate(cand, w, h, Math.max(3, w / 250));
        int minBoxArea = Math.max(300, (w * h) / 5000);
        int minWord = 80;

        boolean[] seen = new boolean[w * h];
        java.util.List<int[]> boxes = new java.util.ArrayList<>();
        int[] stack = new int[w * h];
        int[] keep = new int[w * h];
        boolean[] bits = new boolean[w * h];
        long area = 0;
        for (int start = 0; start < w * h; start++) {
            if (!grown[start] || seen[start]) continue;
            int sp = 0;
            int kn = 0;
            stack[sp++] = start;
            seen[start] = true;
            int bx0 = w, by0 = h, bx1 = -1, by1 = -1;
            long wordCount = 0, sum = 0;
            while (sp > 0) {
                int p = stack[--sp];
                keep[kn++] = p;
                int x = p % w, y = p / w;
                if (x < bx0) bx0 = x;
                if (y < by0) by0 = y;
                if (x > bx1) bx1 = x;
                if (y > by1) by1 = y;
                if (cand[p]) { wordCount++; sum += lum[p] & 0xFF; }
                if (x > 0 && grown[p - 1] && !seen[p - 1]) { seen[p - 1] = true; stack[sp++] = p - 1; }
                if (x + 1 < w && grown[p + 1] && !seen[p + 1]) { seen[p + 1] = true; stack[sp++] = p + 1; }
                if (y > 0 && grown[p - w] && !seen[p - w]) { seen[p - w] = true; stack[sp++] = p - w; }
                if (y + 1 < h && grown[p + w] && !seen[p + w]) { seen[p + w] = true; stack[sp++] = p + w; }
            }
            long boxArea = (long) (bx1 - bx0 + 1) * (by1 - by0 + 1);
            if (boxArea < minBoxArea) continue;
            if (wordCount < minWord) continue;
            if (sum / (float) wordCount < 190f) continue;
            // a scan border strip runs along the page edge; a printed word sits inside
            if (bx0 <= 2 || by0 <= 2 || bx1 >= w - 3 || by1 >= h - 3) continue;
            // a rule or a scan band is a long thin strip; a printed word is not
            int bw = bx1 - bx0 + 1, bh = by1 - by0 + 1;
            if (bw > 12 * bh && bh < h / 40) continue;
            if (bh > 12 * bw && bw < w / 40) continue;
            for (int k = 0; k < kn; k++) {
                int p = keep[k];
                if (!bits[p]) { bits[p] = true; area++; }
            }
            // Only a word-shaped component may carry a fill box: inside the page, a size a word has,
            // and not a long band. Anything else (a grey panel, a light strip) never gets one.
            double share = boxArea / (double) (w * h);
            double aspect = bw >= bh ? bw / (double) bh : bh / (double) bw;
            if (share >= 0.0005 && share <= 0.05 && aspect <= 8.0) {
                boxes.add(new int[]{bx0, by0, bx1, by1});
            }
        }
        // The word also runs across the text, and there those pixels were never candidates, so they
        // came back as a ghost. They are taken now, but only inside the box of a word-shaped
        // component (plus a tenth). Outside those boxes nothing changes at all, and a pixel only
        // joins when it is grey and clearly lighter than the print next to it.
        if (!boxes.isEmpty()) {
            int[] inkNear = minFilter(lum, w, h, Math.max(4, w / 150));
            boolean[] grey = new boolean[w * h];
            for (int[] box : boxes) {
                int padX = Math.max(6, (box[2] - box[0] + 1) / 10);
                int padY = Math.max(6, (box[3] - box[1] + 1) / 10);
                int x0 = Math.max(0, box[0] - padX), x1 = Math.min(w - 1, box[2] + padX);
                int y0 = Math.max(0, box[1] - padY), y1 = Math.min(h - 1, box[3] + padY);
                for (int y = y0; y <= y1; y++) {
                    for (int x = x0; x <= x1; x++) {
                        int i = y * w + x;
                        int v = lum[i] & 0xFF;
                        if (v >= WORD_LO && v <= 246 && v - inkNear[i] >= LIGHT_MARGIN) bits[i] = true;
                        if (v >= 150 && v <= 244) grey[i] = true;
                    }
                }
            }
            bits = grow(bits, grey, w, h, Math.max(4, w / 220));
        }
        // the extra ring keeps the letter edges covered
        bits = dilate(bits, w, h, Math.max(1, w / 400));
        area = 0;
        for (boolean b : bits) if (b) area++;
        return new Mask(w, h, bits, area);
    }

    /**
     * The default threshold, taken from the word itself: the darker tenth of the light ink inside the
     * mask. That value sits under the word's own pixels, so the word goes and the dark text below it
     * (which is far darker) is never reached. -1 means there is no light word here, use the fallback.
     */
    public static int suggestThreshold(int[] px, Mask mask) {
        if (mask == null || mask.isEmpty()) return -1;
        int[] vals = new int[(int) Math.min(mask.area, px.length)];
        int n = 0;
        for (int i = 0; i < px.length && n < vals.length; i++) {
            if (!mask.bits[i]) continue;
            int v = luma(px[i]);
            if (v >= WORD_LO && v <= 248) vals[n++] = v;
        }
        if (n < 60) return -1;
        java.util.Arrays.sort(vals, 0, n);
        // the darker 2% of the word's ink: the part that keeps a stamp visible if it is left
        int p2 = vals[Math.max(0, (int) Math.round(n * 0.02) - 1)];
        int darkest = vals[0];
        int t = p2;
        // if the mask reaches real print, never put the threshold right on that print; the step is
        // only taken when the darkest ink is genuine print, because a light word is uniform and
        // stepping above its own ink would leave it untouched
        if (darkest < WORD_LO + 5 && t - darkest < 5) t = darkest + 8;
        t = Math.max(TH_FLOOR, Math.min(TH_CEIL, t));
        return t;
    }

    /**
     * Inside the mask only, a pixel at or above the threshold becomes white; every other pixel keeps
     * its own colour exactly. The mask edge fades over a few pixels.
     */
    public static int[] apply(int[] px, int w, int h, Mask mask, int threshold, int feather) {
        int[] out = new int[px.length];
        System.arraycopy(px, 0, out, 0, px.length);
        if (mask == null || mask.isEmpty()) return out;
        boolean[] inside = mask.bits;
        float[] alpha = feather(inside, w, h, feather);
        for (int i = 0; i < out.length; i++) {
            if (!inside[i]) continue;
            int c = px[i];
            int lum = luma(c);
            if (lum < threshold || lum > PAPER_ABOVE) continue;
            float a = alpha[i];
            if (a >= 1f) { out[i] = WHITE; continue; }
            int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
            int nr = (int) (r + a * (255 - r));
            int ng = (int) (g + a * (255 - g));
            int nb = (int) (b + a * (255 - b));
            out[i] = 0xFF000000 | (nr << 16) | (ng << 8) | nb;
        }
        return out;
    }

    /** 1 inside, falling to 0 over `feather` pixels at the mask edge: no hard cut line. */
    private static float[] feather(boolean[] inside, int w, int h, int feather) {
        float[] a = new float[w * h];
        if (feather <= 0) {
            for (int i = 0; i < a.length; i++) a[i] = inside[i] ? 1f : 0f;
            return a;
        }
        int[] dist = new int[w * h];
        int big = feather + 1;
        for (int i = 0; i < dist.length; i++) dist[i] = inside[i] ? big : 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                if (dist[i] == 0) continue;
                int m = dist[i];
                if (x > 0 && dist[i - 1] + 1 < m) m = dist[i - 1] + 1;
                if (y > 0 && dist[i - w] + 1 < m) m = dist[i - w] + 1;
                if (x > 0 && y > 0 && dist[i - w - 1] + 1 < m) m = dist[i - w - 1] + 1;
                if (x + 1 < w && y > 0 && dist[i - w + 1] + 1 < m) m = dist[i - w + 1] + 1;
                dist[i] = m;
            }
        }
        for (int y = h - 1; y >= 0; y--) {
            for (int x = w - 1; x >= 0; x--) {
                int i = y * w + x;
                if (dist[i] == 0) continue;
                int m = dist[i];
                if (x + 1 < w && dist[i + 1] + 1 < m) m = dist[i + 1] + 1;
                if (y + 1 < h && dist[i + w] + 1 < m) m = dist[i + w] + 1;
                if (x + 1 < w && y + 1 < h && dist[i + w + 1] + 1 < m) m = dist[i + w + 1] + 1;
                if (x > 0 && y + 1 < h && dist[i + w - 1] + 1 < m) m = dist[i + w - 1] + 1;
                dist[i] = m;
            }
        }
        for (int i = 0; i < a.length; i++) {
            if (!inside[i]) { a[i] = 0f; continue; }
            a[i] = Math.min(1f, dist[i] / (float) feather);
        }
        return a;
    }

    /** The darkest value within [r] pixels: the local print level, to tell word from text edge. */
    private static int[] minFilter(byte[] lum, int w, int h, int r) {
        int[] tmp = new int[w * h];
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int m = 255;
                int from = Math.max(0, x - r);
                int to = Math.min(w - 1, x + r);
                for (int k = from; k <= to; k++) {
                    int v = lum[row + k] & 0xFF;
                    if (v < m) m = v;
                }
                tmp[row + x] = m;
            }
        }
        for (int x = 0; x < w; x++) {
            for (int y = 0; y < h; y++) {
                int m = 255;
                int from = Math.max(0, y - r);
                int to = Math.min(h - 1, y + r);
                for (int k = from; k <= to; k++) {
                    int v = tmp[k * w + x];
                    if (v < m) m = v;
                }
                out[y * w + x] = m;
            }
        }
        return out;
    }

    /** Grows [inside] by up to [r] pixels through pixels marked in [allowed]; anything else stops it. */
    private static boolean[] grow(boolean[] inside, boolean[] allowed, int w, int h, int r) {
        int[] dist = new int[w * h];
        int big = r + 1;
        for (int i = 0; i < dist.length; i++) dist[i] = inside[i] ? 0 : big;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                if (dist[i] == 0 || !allowed[i]) continue;
                int m = dist[i];
                if (x > 0 && dist[i - 1] + 1 < m) m = dist[i - 1] + 1;
                if (y > 0 && dist[i - w] + 1 < m) m = dist[i - w] + 1;
                if (x > 0 && y > 0 && dist[i - w - 1] + 1 < m) m = dist[i - w - 1] + 1;
                if (x + 1 < w && y > 0 && dist[i - w + 1] + 1 < m) m = dist[i - w + 1] + 1;
                dist[i] = m;
            }
        }
        for (int y = h - 1; y >= 0; y--) {
            for (int x = w - 1; x >= 0; x--) {
                int i = y * w + x;
                if (dist[i] == 0 || !allowed[i]) continue;
                int m = dist[i];
                if (x + 1 < w && dist[i + 1] + 1 < m) m = dist[i + 1] + 1;
                if (y + 1 < h && dist[i + w] + 1 < m) m = dist[i + w] + 1;
                if (x + 1 < w && y + 1 < h && dist[i + w + 1] + 1 < m) m = dist[i + w + 1] + 1;
                if (x > 0 && y + 1 < h && dist[i + w - 1] + 1 < m) m = dist[i + w - 1] + 1;
                dist[i] = m;
            }
        }
        boolean[] out = new boolean[w * h];
        for (int i = 0; i < out.length; i++) out[i] = inside[i] || (allowed[i] && dist[i] <= r);
        return out;
    }

    private static boolean[] dilate(boolean[] src, int w, int h, int r) {
        boolean[] tmp = new boolean[w * h];
        boolean[] out = new boolean[w * h];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int count = 0;
            for (int x = 0; x < w; x++) {
                int add = x + r;
                if (add < w && src[row + add]) count++;
                int drop = x - r - 1;
                if (drop >= 0 && src[row + drop]) count--;
                tmp[row + x] = count > 0;
            }
        }
        for (int x = 0; x < w; x++) {
            int count = 0;
            for (int y = 0; y < h; y++) {
                int add = y + r;
                if (add < h && tmp[add * w + x]) count++;
                int drop = y - r - 1;
                if (drop >= 0 && tmp[drop * w + x]) count--;
                out[y * w + x] = count > 0;
            }
        }
        return out;
    }

    /** The numbers the report shows: how much of the page the mask covers and what changed. */
    public static final class Stats {
        public float maskPct;
        public int changed;
        public float changedPct;
        public int outsideChanged;
        /** pixels that changed enough to see (3 levels or more in any channel) */
        public int visibleChanged;
        public float visibleChangedPct;
        public float inkBefore = -1;
        public float inkAfter = -1;
        /** light ink inside the mask (the word), and how much of it the threshold actually removed */
        public int wordPixels;
        public int removedPixels;
        public float removalPct;
        /** ink inside the mask darker than the word's own range: real text, never touched, never counted as the word */
        public int darkPixels;
    }

    public static Stats stats(int[] before, int[] after, Mask mask, int inkBelow) {
        return stats(before, after, mask, inkBelow, -1);
    }

    public static Stats stats(int[] before, int[] after, Mask mask, int inkBelow, int threshold) {
        Stats s = new Stats();
        long changed = 0, outside = 0, visible = 0;
        long inkB = 0, inkA = 0, nInk = 0;
        boolean[] inside = mask == null ? new boolean[before.length] : mask.bits;
        long word = 0, removed = 0, dark = 0;
        for (int i = 0; i < before.length; i++) {
            int b = before[i], a = after[i];
            if (inside[i]) {
                int lb0 = luma(b);
                if (lb0 >= WORD_LO && lb0 <= 248) {
                    word++;
                    if (threshold > 0 && lb0 >= threshold) removed++;
                } else if (lb0 < WORD_LO) {
                    dark++;
                }
            }
            if (b != a) {
                changed++;
                if (!inside[i]) outside++;
                int dr = Math.abs(((b >> 16) & 0xFF) - ((a >> 16) & 0xFF));
                int dg = Math.abs(((b >> 8) & 0xFF) - ((a >> 8) & 0xFF));
                int db = Math.abs((b & 0xFF) - (a & 0xFF));
                if (Math.max(dr, Math.max(dg, db)) >= 3) visible++;
            }
            int lb = luma(b);
            if (lb < inkBelow) { inkB += lb; inkA += luma(a); nInk++; }
        }
        s.changed = (int) changed;
        s.changedPct = 100f * changed / before.length;
        s.visibleChanged = (int) visible;
        s.visibleChangedPct = 100f * visible / before.length;
        s.maskPct = mask == null ? 0f : mask.sharePct();
        if (nInk > 0) { s.inkBefore = inkB / (float) nInk; s.inkAfter = inkA / (float) nInk; }
        s.outsideChanged = (int) outside;
        s.wordPixels = (int) word;
        s.removedPixels = (int) removed;
        s.removalPct = word > 0 ? 100f * removed / word : 0f;
        s.darkPixels = (int) dark;
        return s;
    }

    private ShadowClean() {}
}
