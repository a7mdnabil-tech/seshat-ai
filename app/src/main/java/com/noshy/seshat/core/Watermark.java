package com.noshy.seshat.core;

/**
 * A line-by-line port of clean_watermark.py's clean_array — the script the user called "beautiful
 * and working". Same order, same constants, same filters, no additions and no shortcuts:
 *
 *   1) local background: max over a 41x41 window per channel (numpy max_filter with wrap-around)
 *   2) candidate filter: DARK_MIN..DARK_MAX darker than the background, low saturation, and the
 *      three channels agree on the transparency within ALPHA_CONSIST
 *   3) letters: 8 probes at 14 and 24 pixels, at least 2 of them lighter than the pixel
 *   4) density: at least 45% of an 11x11 window
 *   5) components smaller than 60 pixels are dropped
 *   6) alpha = clip(mean channel transparency, 0, 0.22) * mask
 *   7) unmix each channel: (value - a*60) / (1 - a)
 */
public final class Watermark {

    public static final int WIN_BG = 41;
    public static final int DARK_MIN = 5;
    public static final int DARK_MAX = 34;
    public static final int SAT_MAX = 45;
    public static final float ALPHA_CONSIST = 0.03f;
    public static final int DIST_A = 14, DIST_B = 24;
    public static final int LIGHTER_MIN = 2;
    public static final int DENS_WIN = 11;
    public static final float DENS_MIN = 0.45f;
    public static final int MIN_COMPONENT = 60;
    public static final float ALPHA_MAX = 0.22f;
    public static final int INK_LEVEL = 60;

    public static final class Result {
        public int[] px;
        public boolean[] mask;
        public float[] alpha;
        public float maskPct;
    }

    /** [rgb] is packed 0xFFRRGGBB, [w] x [h]; the result has the same shape. */
    public static Result clean(int[] rgb, int w, int h) {
        int n = w * h;
        int[] r = new int[n], g = new int[n], b = new int[n];
        for (int i = 0; i < n; i++) {
            int c = rgb[i];
            r[i] = (c >> 16) & 0xFF;
            g[i] = (c >> 8) & 0xFF;
            b[i] = c & 0xFF;
        }
        int[][] bg = new int[3][];
        bg[0] = maxFilter(r, w, h);
        bg[1] = maxFilter(g, w, h);
        bg[2] = maxFilter(b, w, h);

        int[] gray = new int[n];
        int[] sat = new int[n];
        float[] acons = new float[n];
        float[] alphaMean = new float[n];
        for (int i = 0; i < n; i++) {
            int mx = Math.max(r[i], Math.max(g[i], b[i]));
            int mn = Math.min(r[i], Math.min(g[i], b[i]));
            gray[i] = mx;
            sat[i] = mx - mn;
            int bgMax = Math.max(bg[0][i], Math.max(bg[1][i], bg[2][i]));
            float ar = (bg[0][i] - r[i]) / (float) Math.max(bg[0][i] - INK_LEVEL, 1);
            float ag = (bg[1][i] - g[i]) / (float) Math.max(bg[1][i] - INK_LEVEL, 1);
            float ab = (bg[2][i] - b[i]) / (float) Math.max(bg[2][i] - INK_LEVEL, 1);
            acons[i] = Math.max(ar, Math.max(ag, ab)) - Math.min(ar, Math.min(ag, ab));
            alphaMean[i] = (ar + ag + ab) / 3f;
        }

        boolean[] mask = new boolean[n];
        for (int i = 0; i < n; i++) {
            int bgMax = Math.max(bg[0][i], Math.max(bg[1][i], bg[2][i]));
            int diff = bgMax - gray[i];
            mask[i] = diff >= DARK_MIN && diff <= DARK_MAX && sat[i] < SAT_MAX && acons[i] < ALPHA_CONSIST;
        }

        // letters: eight probes, counted exactly as the script counts them
        int[] lighter = new int[n];
        for (int d : new int[]{DIST_A, DIST_B}) {
            for (int k = 0; k < 4; k++) {
                int dy = k == 0 ? -d : k == 1 ? d : 0;
                int dx = k == 2 ? -d : k == 3 ? d : 0;
                for (int y = 0; y < h; y++) {
                    int ny = y + dy;
                    for (int x = 0; x < w; x++) {
                        int nx = x + dx;
                        int other = (nx < 0 || ny < 0 || nx >= w || ny >= h) ? 999 : gray[ny * w + nx];
                        if (other > gray[y * w + x]) lighter[y * w + x]++;
                    }
                }
            }
        }
        for (int i = 0; i < n; i++) if (lighter[i] < LIGHTER_MIN) mask[i] = false;

        boolean[] dense = boxMeanAtLeast(mask, w, h, DENS_WIN, DENS_MIN);
        for (int i = 0; i < n; i++) if (!dense[i]) mask[i] = false;

        if (anyTrue(mask)) mask = dropSmall(mask, w, h, MIN_COMPONENT);

        float[] alpha = new float[n];
        int masked = 0;
        for (int i = 0; i < n; i++) {
            if (!mask[i]) continue;
            masked++;
            alpha[i] = Math.max(0f, Math.min(ALPHA_MAX, alphaMean[i]));
        }

        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            float a = alpha[i];
            if (a <= 0f) { out[i] = rgb[i]; continue; }
            float inv = Math.max(1f - a, 1e-6f);
            int nr = clamp(Math.round((r[i] - a * INK_LEVEL) / inv));
            int ng = clamp(Math.round((g[i] - a * INK_LEVEL) / inv));
            int nb = clamp(Math.round((b[i] - a * INK_LEVEL) / inv));
            out[i] = 0xFF000000 | (nr << 16) | (ng << 8) | nb;
        }

        Result res = new Result();
        res.px = out;
        res.mask = mask;
        res.alpha = alpha;
        res.maskPct = 100f * masked / Math.max(1, n);
        return res;
    }

    /** numpy's max_filter as the script builds it: np.roll, so the window wraps at the borders. */
    private static int[] maxFilter(int[] a, int w, int h) {
        int k = WIN_BG / 2;
        int[] cur = a.clone();
        int[] tmp = new int[a.length];
        for (int s = 1; s <= k; s++) {
            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    int right = cur[row + ((x + s) % w)];
                    int left = cur[row + ((x - s) % w + w) % w];
                    int v = Math.max(cur[row + x], Math.max(right, left));
                    tmp[row + x] = v;
                }
            }
            System.arraycopy(tmp, 0, cur, 0, cur.length);
        }
        int[] vert = cur.clone();
        for (int s = 1; s <= k; s++) {
            for (int y = 0; y < h; y++) {
                int up = ((y - s) % h + h) % h;
                int down = (y + s) % h;
                int row = y * w, rowUp = up * w, rowDown = down * w;
                for (int x = 0; x < w; x++) {
                    int v = Math.max(cur[row + x], Math.max(cur[rowUp + x], cur[rowDown + x]));
                    tmp[row + x] = v;
                }
            }
            System.arraycopy(tmp, 0, cur, 0, cur.length);
        }
        return cur;
    }

    /**
     * The script's box_mean: an integral image padded by size/2+1, so the window for (y, x) covers
     * rows and columns [y-pad, y+size-1-pad] — one pixel up and left of centre, exactly as written.
     */
    private static boolean[] boxMeanAtLeast(boolean[] mask, int w, int h, int size, float min) {
        int pad = size / 2 + 1;
        int pw = w + 2 * pad, ph = h + 2 * pad;
        int[] integ = new int[(pw + 1) * (ph + 1)];
        for (int y = 0; y < ph; y++) {
            int acc = 0;
            for (int x = 0; x < pw; x++) {
                int oy = y - pad, ox = x - pad;
                if (oy >= 0 && oy < h && ox >= 0 && ox < w && mask[oy * w + ox]) acc++;
                integ[(y + 1) * (pw + 1) + (x + 1)] = integ[y * (pw + 1) + (x + 1)] + acc;
            }
        }
        boolean[] out = new boolean[w * h];
        float need = min * size * size;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int x2 = x + size, y2 = y + size;
                int total = integ[y2 * (pw + 1) + x2]
                        - integ[y * (pw + 1) + x2]
                        - integ[y2 * (pw + 1) + x]
                        + integ[y * (pw + 1) + x];
                out[y * w + x] = total >= need;
            }
        }
        return out;
    }

    /** eight-connected components smaller than [minPx] are dropped */
    private static boolean[] dropSmall(boolean[] mask, int w, int h, int minPx) {
        boolean[] seen = new boolean[mask.length];
        boolean[] keep = new boolean[mask.length];
        int[] stack = new int[mask.length];
        int[] group = new int[mask.length];
        for (int start = 0; start < mask.length; start++) {
            if (!mask[start] || seen[start]) continue;
            int sp = 0, count = 0;
            stack[sp++] = start;
            seen[start] = true;
            while (sp > 0) {
                int i = stack[--sp];
                group[count++] = i;
                int y = i / w, x = i % w;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dy == 0 && dx == 0) continue;
                        int ny = y + dy, nx = x + dx;
                        if (ny < 0 || nx < 0 || ny >= h || nx >= w) continue;
                        int q = ny * w + nx;
                        if (mask[q] && !seen[q]) { seen[q] = true; stack[sp++] = q; }
                    }
                }
            }
            if (count < minPx) continue;
            for (int k = 0; k < count; k++) keep[group[k]] = true;
        }
        return keep;
    }

    private static boolean anyTrue(boolean[] a) {
        for (boolean b : a) if (b) return true;
        return false;
    }

    private static int clamp(long v) {
        return v < 0 ? 0 : (int) Math.min(255, v);
    }

    private Watermark() {}
}
