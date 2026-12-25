package com.noshy.seshat.core;

/**
 * The cleaning recipe, implemented to match the reference script exactly.
 *
 * A light grey mark lies over the page as a semi-transparent layer. Its transparency is estimated
 * from how much darker each pixel is than its own local background, and then the blend is undone on
 * every channel separately, so the colour that sat under the mark comes back instead of being
 * painted white:
 *
 *     observed = (1 - a) * underneath + a * 60
 *     underneath = (observed - a * 60) / (1 - a)
 *
 * Pure Java, no Android types: the phone and the harness run the same code.
 */
public final class Unblend2 {

    private static final int WIN_BG = 41;          // background window
    private static final int DARK_MIN = 5;         // a mark is at least this much darker than its paper
    private static final int DARK_MAX = 34;        // and at most this much
    private static final int SAT_MAX = 45;         // a mark is grey
    private static final float ALPHA_CONSIST = 0.03f;
    private static final int DIST_A = 14, DIST_B = 24;
    private static final int LIGHTER_MIN = 2;      // of the eight probes, this many must be lighter
    private static final int DENS_WIN = 11;
    private static final float DENS_MIN = 0.45f;
    private static final int MIN_COMPONENT = 60;
    private static final float ALPHA_MAX = 0.22f;
    private static final float INK_LEVEL = 60f;

    /** the brightest value of each channel within the window: the paper under the pixel */
    public static int[][] background(int[] px, int w, int h) {
        int[][] out = new int[3][w * h];
        for (int ch = 0; ch < 3; ch++) {
            int shift = ch == 0 ? 16 : ch == 1 ? 8 : 0;
            int[] src = new int[w * h];
            for (int i = 0; i < px.length; i++) src[i] = (px[i] >> shift) & 0xFF;
            int[] tmp = new int[w * h];
            int r = WIN_BG / 2;
            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    int m = 0;
                    int from = Math.max(0, x - r), to = Math.min(w - 1, x + r);
                    for (int k = from; k <= to; k++) if (src[row + k] > m) m = src[row + k];
                    tmp[row + x] = m;
                }
            }
            for (int x = 0; x < w; x++) {
                for (int y = 0; y < h; y++) {
                    int m = 0;
                    int from = Math.max(0, y - r), to = Math.min(h - 1, y + r);
                    for (int k = from; k <= to; k++) if (tmp[k * w + x] > m) m = tmp[k * w + x];
                    out[ch][y * w + x] = m;
                }
            }
        }
        return out;
    }

    /** channel maximum, as the reference script uses for "how bright is this pixel" */
    public static int bright(int c) {
        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
        return Math.max(r, Math.max(g, b));
    }

    public static int luma(int c) {
        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
        return (r * 299 + g * 587 + b * 114) / 1000;
    }

    public static boolean[] candidates(int[] px, int[][] bg, int w, int h) {
        return candidates(px, bg, w, h, DARK_MAX);
    }

    /** [darkMax] is how much darker than its paper a pixel may be and still count as the mark. */
    public static boolean[] candidates(int[] px, int[][] bg, int w, int h, int darkMax) {
        boolean[] mask = new boolean[w * h];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
            int bright = Math.max(r, Math.max(g, b));
            int sat = bright - Math.min(r, Math.min(g, b));
            int bgMax = Math.max(bg[0][i], Math.max(bg[1][i], bg[2][i]));
            int diff = bgMax - bright;
            if (diff < DARK_MIN || diff > darkMax) continue;
            if (sat >= SAT_MAX) continue;
            float ar = (bg[0][i] - r) / Math.max(bg[0][i] - INK_LEVEL, 1f);
            float ag = (bg[1][i] - g) / Math.max(bg[1][i] - INK_LEVEL, 1f);
            float ab = (bg[2][i] - b) / Math.max(bg[2][i] - INK_LEVEL, 1f);
            float spread = Math.max(ar, Math.max(ag, ab)) - Math.min(ar, Math.min(ag, ab));
            if (spread >= ALPHA_CONSIST) continue;
            mask[i] = true;
        }
        return mask;
    }

    /** Keeps the pieces that read as a mark: surrounded by lighter page at 14 and 24 pixels. */
    public static boolean[] letters(boolean[] cand, int[] px, int w, int h) {
        return letters(cand, px, w, h, LIGHTER_MIN);
    }

    /** [lighterMin] of the eight probes must be lighter: a bigger number protects text harder. */
    public static boolean[] letters(boolean[] cand, int[] px, int w, int h, int lighterMin) {
        int[] gray = new int[w * h];
        for (int i = 0; i < px.length; i++) gray[i] = bright(px[i]);
        boolean[] kept = new boolean[w * h];
        int[][] dirs = {{0, -1}, {0, 1}, {-1, 0}, {1, 0}};
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                if (!cand[i]) continue;
                int lighter = 0;
                for (int d : new int[]{DIST_A, DIST_B}) {
                    for (int[] dir : dirs) {
                        int nx = x + dir[0] * d, ny = y + dir[1] * d;
                        int other = (nx < 0 || ny < 0 || nx >= w || ny >= h) ? 999 : gray[ny * w + nx];
                        if (other > gray[i]) lighter++;
                    }
                }
                if (lighter >= lighterMin) { kept[i] = true; continue; }
                // a big, thick glyph: its inside is far from any paper at 14/24 pixels, so the same
                // test is repeated further out — but only on bright, grey paper, where a glyph can
                // sit without being part of a drawing
                if (gray[i] < 200 || satOf(px[i]) > 24) continue;
                int far = 0;
                for (int d : new int[]{24, 44}) {
                    for (int[] dir : dirs) {
                        int nx = x + dir[0] * d, ny = y + dir[1] * d;
                        int other = (nx < 0 || ny < 0 || nx >= w || ny >= h) ? 999 : gray[ny * w + nx];
                        if (other > gray[i]) far++;
                    }
                }
                if (far >= 2) kept[i] = true;
            }
        }
        boolean[] dense = density(kept, w, h);
        return dropSmall(dense, w, h, MIN_COMPONENT);
    }

    private static int satOf(int c) {
        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
        int bright = Math.max(r, Math.max(g, b));
        return bright - Math.min(r, Math.min(g, b));
    }

    private static boolean[] density(boolean[] src, int w, int h) {
        int[] integral = new int[(w + 1) * (h + 1)];
        for (int y = 0; y < h; y++) {
            int rowSum = 0;
            for (int x = 0; x < w; x++) {
                if (src[y * w + x]) rowSum++;
                integral[(y + 1) * (w + 1) + (x + 1)] = integral[y * (w + 1) + (x + 1)] + rowSum;
            }
        }
        boolean[] out = new boolean[w * h];
        int r = DENS_WIN / 2;
        for (int y = 0; y < h; y++) {
            int y0 = Math.max(0, y - r), y1 = Math.min(h, y + r + 1);
            for (int x = 0; x < w; x++) {
                if (!src[y * w + x]) continue;
                int x0 = Math.max(0, x - r), x1 = Math.min(w, x + r + 1);
                int total = integral[y1 * (w + 1) + x1] - integral[y0 * (w + 1) + x1]
                        - integral[y1 * (w + 1) + x0] + integral[y0 * (w + 1) + x0];
                int area = (x1 - x0) * (y1 - y0);
                if (area > 0 && total / (float) area >= DENS_MIN) out[y * w + x] = true;
            }
        }
        return out;
    }

    private static boolean[] dropSmall(boolean[] src, int w, int h, int minSize) {
        boolean[] seen = new boolean[w * h];
        boolean[] out = new boolean[w * h];
        int[] stack = new int[w * h];
        int[] group = new int[w * h];
        for (int start = 0; start < w * h; start++) {
            if (!src[start] || seen[start]) continue;
            int sp = 0, n = 0;
            stack[sp++] = start;
            seen[start] = true;
            while (sp > 0) {
                int p = stack[--sp];
                group[n++] = p;
                int x = p % w, y = p / w;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = x + dx, ny = y + dy;
                        if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                        int q = ny * w + nx;
                        if (src[q] && !seen[q]) { seen[q] = true; stack[sp++] = q; }
                    }
                }
            }
            if (n < minSize) continue;
            for (int k = 0; k < n; k++) out[group[k]] = true;
        }
        return out;
    }

    /** The recovered page. Every channel is divided back out of the blend; nothing is painted. */
    public static int[] apply(int[] px, int[][] bg, boolean[] mask) {
        return apply(px, bg, mask, ALPHA_MAX);
    }

    /** [alphaMax] caps how much of the blend is undone: the user's "قوة الإزالة". */
    public static int[] apply(int[] px, int[][] bg, boolean[] mask, float alphaMax) {
        int[] out = new int[px.length];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            if (mask == null || !mask[i]) { out[i] = c; continue; }
            float ar = (bg[0][i] - ((c >> 16) & 0xFF)) / Math.max(bg[0][i] - INK_LEVEL, 1f);
            float ag = (bg[1][i] - ((c >> 8) & 0xFF)) / Math.max(bg[1][i] - INK_LEVEL, 1f);
            float ab = (bg[2][i] - (c & 0xFF)) / Math.max(bg[2][i] - INK_LEVEL, 1f);
            float a = Math.max(0f, Math.min(alphaMax, (ar + ag + ab) / 3f));
            if (a <= 0f) { out[i] = c; continue; }
            float inv = 1f - a;
            int r = clamp(Math.round((((c >> 16) & 0xFF) - a * INK_LEVEL) / inv));
            int g = clamp(Math.round((((c >> 8) & 0xFF) - a * INK_LEVEL) / inv));
            int b = clamp(Math.round(((c & 0xFF) - a * INK_LEVEL) / inv));
            out[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
        }
        return out;
    }


    /** a box-averaged copy: [s] is the fraction of the page's size the copy keeps */
    public static int[] shrink(int[] px, int w, int h, float s) {
        int sw = Math.max(1, Math.round(w * s)), sh = Math.max(1, Math.round(h * s));
        int[] out = new int[sw * sh];
        int bx = Math.max(1, w / sw), by = Math.max(1, h / sh);
        for (int y = 0; y < sh; y++) {
            int y0 = y * by, y1 = Math.min(h, y0 + by);
            for (int x = 0; x < sw; x++) {
                int x0 = x * bx, x1 = Math.min(w, x0 + bx);
                long r = 0, g = 0, b = 0;
                int n = 0;
                for (int yy = y0; yy < y1; yy++) {
                    int row = yy * w;
                    for (int xx = x0; xx < x1; xx++) {
                        int c = px[row + xx];
                        r += (c >> 16) & 0xFF;
                        g += (c >> 8) & 0xFF;
                        b += c & 0xFF;
                        n++;
                    }
                }
                if (n == 0) n = 1;
                out[y * sw + x] = 0xFF000000 | ((int) (r / n) << 16) | ((int) (g / n) << 8) | (int) (b / n);
            }
        }
        return out;
    }

    /** one channel of a small copy, grown back to the page's own size by nearest */
    private static int[] grow(int[] small, int sw, int sh, int w, int h) {
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            int sy = Math.min(sh - 1, y * sh / h);
            int srow = sy * sw;
            int row = y * w;
            for (int x = 0; x < w; x++) out[row + x] = small[srow + Math.min(sw - 1, x * sw / w)];
        }
        return out;
    }

    /**
     * The whole clean, with the finding done on a small copy (its long side [longSide]) and the
     * blend undone on the page's own pixels: the mark is found once, cheaply, and the paper under it
     * is still measured per pixel where it matters.
     */
    public static int[] clean(int[] px, int w, int h, int darkMax, int lighterMin, float alphaMax, int longSide, float levelStrength) {
        float s = Math.min(1f, longSide / (float) Math.max(w, h));
        boolean[] mask;
        if (s >= 0.999f) {
            int[][] b0 = background(px, w, h);
            mask = letters(candidates(px, b0, w, h, darkMax), px, w, h, lighterMin);
        } else {
            int[] small = shrink(px, w, h, s);
            int sw = Math.max(1, Math.round(w * s)), sh = Math.max(1, Math.round(h * s));
            int[][] sbg = background(small, sw, sh);
            boolean[] ms = letters(candidates(small, sbg, sw, sh, darkMax), small, sw, sh, lighterMin);
            mask = new boolean[w * h];
            int growBy = Math.max(0, Math.round(1f / s));
            for (int y = 0; y < h; y++) {
                int sy = Math.min(sh - 1, y * sh / h);
                for (int x = 0; x < w; x++) {
                    int sx = Math.min(sw - 1, x * sw / w);
                    boolean on = false;
                    for (int dy = 0; dy <= growBy && !on; dy++) {
                        int yy = Math.min(sh - 1, sy + dy) * sw;
                        for (int dx = 0; dx <= growBy && !on; dx++) {
                            if (ms[yy + Math.min(sw - 1, sx + dx)]) on = true;
                        }
                    }
                    mask[y * w + x] = on;
                }
            }
        }
        // the paper under the mark: a half-size copy is plenty, it is a smooth level
        int[] bsmall = shrink(px, w, h, 0.5f);
        int bw = Math.max(1, Math.round(w * 0.5f)), bh = Math.max(1, Math.round(h * 0.5f));
        int[][] sbg = background(bsmall, bw, bh);
        int[][] bg = new int[3][];
        for (int ch = 0; ch < 3; ch++) bg[ch] = grow(sbg[ch], bw, bh, w, h);
        int[] done = apply(px, bg, mask, alphaMax);
        return level(done, bg, levelStrength);
    }


    /**
     * Background levelling: every pixel is divided by the paper measured under it, so an uneven scan
     * comes out even and the ink keeps its own darkness. [strength] 0 leaves the page alone.
     */
    public static int[] level(int[] px, int[][] bg, float strength) {
        if (strength <= 0f) return px;
        int[] out = new int[px.length];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
            int bright = Math.max(r, Math.max(g, b));
            int sat = bright - Math.min(r, Math.min(g, b));
            int bgMax = Math.max(bg[0][i], Math.max(bg[1][i], bg[2][i]));
            // paper only: bright, near grey, and close to the paper under it. Ink, colour and
            // anything drawn on the page keep every pixel they have.
            if (bgMax < 200 || sat > 24 || bgMax - bright > 26) { out[i] = c; continue; }
            int nr = Math.min(255, Math.round(255f * r / Math.max(1, bg[0][i])));
            int ng = Math.min(255, Math.round(255f * g / Math.max(1, bg[1][i])));
            int nb = Math.min(255, Math.round(255f * b / Math.max(1, bg[2][i])));
            nr = Math.max(r - 28, Math.min(r + 28, nr));
            ng = Math.max(g - 28, Math.min(g + 28, ng));
            nb = Math.max(b - 28, Math.min(b + 28, nb));
            out[i] = 0xFF000000
                | (blend(r, nr, strength) << 16)
                | (blend(g, ng, strength) << 8)
                | blend(b, nb, strength);
        }
        return out;
    }

    private static int blend(int a, int b, float t) {
        int v = Math.round(a + (b - a) * t);
        return v < 0 ? 0 : Math.min(255, v);
    }

    private static int clamp(long v) { return v < 0 ? 0 : (int) Math.min(255, v); }

    public static final class Stats {
        public int masked;
        public int changed;
        public float changedPct;
        public float maskPct;
        public float inkBefore = -1;
        public float inkAfter = -1;
    }

    public static Stats stats(int[] before, int[] after, boolean[] mask) {
        Stats s = new Stats();
        long inkB = 0, inkA = 0, n = 0, visible = 0;
        for (int i = 0; i < before.length; i++) {
            if (mask != null && mask[i]) s.masked++;
            if (before[i] != after[i]) {
                s.changed++;
                int b = before[i], a = after[i];
                int d = Math.max(Math.abs(((b >> 16) & 0xFF) - ((a >> 16) & 0xFF)),
                        Math.max(Math.abs(((b >> 8) & 0xFF) - ((a >> 8) & 0xFF)),
                                Math.abs((b & 0xFF) - (a & 0xFF))));
                if (d >= 3) visible++;
            }
            int l = luma(before[i]);
            if (l < 120) { inkB += l; inkA += luma(after[i]); n++; }
        }
        s.changedPct = 100f * visible / Math.max(1, before.length);
        s.maskPct = 100f * s.masked / Math.max(1, before.length);
        if (n > 0) { s.inkBefore = inkB / (float) n; s.inkAfter = inkA / (float) n; }
        return s;
    }

    private Unblend2() {}
}
