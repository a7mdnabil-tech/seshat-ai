package com.noshy.seshat.core;

/**
 * Removes a light, semi-transparent layer (a grey logo or watermark printed over the page) by
 * inverting the blend instead of painting over it:
 *
 *     observed = (1 - alpha) * underlying + alpha * gray
 *     underlying = (observed - alpha * gray) / (1 - alpha)
 *
 * alpha and gray are estimated from the page itself: the mask says where the layer is, the paper
 * under it gives the light end, the darkest ink under it gives the dark end, and the darkest ink
 * outside it is the reference for "how dark the real text is".
 *
 * Pure Java, no Android types: the same code runs on the phone and in the test harness.
 */
public final class Unblend {

    public static final class Fit {
        public boolean ok;
        public String why = "";
        public float alpha;
        public float gray;
        public float paper;
        public int wLevel, dLevel, tLevel, nPaper, nUnderInk;
        public int changed;
        public long masked;
        public float changedPct;
    }

    private static final int BLUR = 40;

    /** Light, coherent ink: the layer we want to invert. Strong ink is left alone. */
    public static boolean[] lightMask(byte[] gray, int w, int h) {
        int[] bg = background(gray, w, h);
        int[] delta = new int[w * h];
        for (int i = 0; i < delta.length; i++) {
            int v = bg[i] - (gray[i] & 0xFF);
            delta[i] = v < 0 ? 0 : v;
        }
        int maxDelta = (int) percentile(delta, 0.995);
        int limit = Math.max(8, (int) (maxDelta * 0.55f));
        int[] smooth = smooth3(delta, w, h);
        boolean[] mask = new boolean[w * h];
        for (int y = 2; y < h - 2; y++) {
            for (int x = 2; x < w - 2; x++) {
                int i = y * w + x;
                if (smooth[i] < 2 || smooth[i] > limit) continue;
                boolean nearStrong = false;
                for (int dy = -2; dy <= 2 && !nearStrong; dy++)
                    for (int dx = -2; dx <= 2 && !nearStrong; dx++)
                        if (smooth[(y + dy) * w + (x + dx)] > limit) nearStrong = true;
                if (!nearStrong) mask[i] = true;
            }
        }
        return mask;
    }

    public static Fit estimate(byte[] gray, int w, int h, boolean[] mask) {
        Fit f = new Fit();
        int[] bg = background(gray, w, h);
        int[] under = new int[w * h];
        int nUnder = 0;
        int[] outside = new int[w * h];
        int nOutside = 0;
        for (int i = 0; i < mask.length; i++) {
            int v = gray[i] & 0xFF;
            if (mask[i]) { under[nUnder++] = v; f.masked++; }
            else if (v < 200) outside[nOutside++] = v;
        }
        if (f.masked < 200) { f.why = "الماسك صغير جدًا"; return f; }
        if (nOutside < 100) { f.why = "مفيش نص واضح أقيس عليه"; return f; }

        // light end: masked pixels over white paper, taking the covered (darkest) part of them
        int[] overPaper = new int[nUnder];
        int nPaper = 0;
        for (int i = 0; i < mask.length; i++) {
            if (!mask[i]) continue;
            if ((gray[i] & 0xFF) >= 150) overPaper[nPaper++] = gray[i] & 0xFF;
        }
        if (nPaper < 100) { f.why = "مفيش جزء من الطبقة فوق ورق أبيض"; return f; }
        int W = percentileOf(overPaper, nPaper, 0.05);
        // dark end: the layer over real ink, compared with the same ink outside the layer
        int[] underInk = new int[nUnder];
        int nUnderInk = 0;
        for (int i = 0; i < mask.length; i++) {
            if (mask[i] && (gray[i] & 0xFF) < 150) underInk[nUnderInk++] = gray[i] & 0xFF;
        }
        int D = nUnderInk >= 50 ? percentileOf(underInk, nUnderInk, 0.05)
                : percentileOf(under, nUnder, 0.02);
        int T = percentileOf(outside, nOutside, 0.05);
        f.paper = W;
        f.wLevel = W; f.dLevel = D; f.tLevel = T; f.nPaper = nPaper; f.nUnderInk = nUnderInk;

        if (T >= 250) { f.why = "مفيش حبر غامق كفاية للمقارنة"; return f; }
        if (W <= D) { f.why = "الطبقة مش أفتح من اللي تحتها"; return f; }
        float alpha = 1f - (W - D) / (float) (255 - T);
        if (alpha <= 0.02f || alpha >= 0.6f) {
            f.why = String.format("الشفافية المقدرة %.3f خارج المدى الموثوق", alpha);
            return f;
        }
        float g = (W - (1f - alpha) * 255f) / alpha;
        if (g < 0) g = 0;
        if (g > 255) g = 255;
        f.alpha = alpha;
        f.gray = g;
        f.ok = true;
        return f;
    }

    /** Inverts the blend under the mask. Returns how many pixels changed. */
    public static int apply(byte[] gray, int w, int h, boolean[] mask, float alpha, float g) {
        if (alpha <= 0.001f || alpha >= 0.99f) return 0;
        float inv = 1f / (1f - alpha);
        int changed = 0;
        for (int i = 0; i < mask.length; i++) {
            if (!mask[i]) continue;
            int v = gray[i] & 0xFF;
            float u = (v - alpha * g) * inv;
            int out = u <= 0 ? 0 : (u >= 255 ? 255 : Math.round(u));
            if (out >= 250) out = 255;          // near paper: snap so faint noise disappears
            if (Math.abs(out - v) >= 3) changed++;
            gray[i] = (byte) out;
        }
        return changed;
    }

    // ---------------- helpers ----------------

    private static int[] background(byte[] gray, int w, int h) {
        long[] tmp = new long[w * h];
        int[] out = new int[w * h];
        int n = BLUR * 2 + 1;
        for (int y = 0; y < h; y++) {
            long sum = 0;
            for (int x = -BLUR; x <= BLUR; x++) sum += at(gray, w, h, Math.min(w - 1, Math.max(0, x)), y);
            for (int x = 0; x < w; x++) {
                tmp[y * w + x] = sum / n;
                sum += at(gray, w, h, Math.min(w - 1, x + BLUR + 1), y) - at(gray, w, h, Math.max(0, x - BLUR), y);
            }
        }
        for (int x = 0; x < w; x++) {
            long sum = 0;
            for (int y = -BLUR; y <= BLUR; y++) sum += tmp[Math.min(h - 1, Math.max(0, y)) * w + x];
            for (int y = 0; y < h; y++) {
                out[y * w + x] = (int) (sum / n);
                sum += tmp[Math.min(h - 1, y + BLUR + 1) * w + x] - tmp[Math.max(0, y - BLUR) * w + x];
            }
        }
        return out;
    }

    private static int at(byte[] g, int w, int h, int x, int y) { return g[y * w + x] & 0xFF; }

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


    /** Most frequent value: the flat area of a uniform layer, ignoring its anti-aliased edges. */
    private static int mode(int[] v, int n) {
        int[] hist = new int[256];
        for (int i = 0; i < n; i++) hist[Math.max(0, Math.min(255, v[i]))]++;
        int best = 0;
        for (int i = 1; i < 256; i++) if (hist[i] > hist[best]) best = i;
        return best;
    }

    private static int median(int[] v, int n) {
        int[] c = java.util.Arrays.copyOf(v, n);
        java.util.Arrays.sort(c);
        return c[n / 2];
    }

    private static int percentileOf(int[] v, int n, double q) {
        int[] c = java.util.Arrays.copyOf(v, n);
        java.util.Arrays.sort(c);
        int i = (int) (q * n);
        return c[Math.max(0, Math.min(n - 1, i))];
    }

    private static double percentile(int[] values, double q) {
        int[] hist = new int[256];
        for (int v : values) hist[Math.min(255, Math.max(0, v))]++;
        long target = (long) (q * values.length), acc = 0;
        for (int i = 0; i < 256; i++) {
            acc += hist[i];
            if (acc >= target) return i;
        }
        return 255;
    }

    private Unblend() {}
}
