package com.noshy.seshat.core;

/**
 * A levels curve per colour channel, the way a scanner app cleans a page: the paper goes pure white,
 * the ink goes darker, and everything between is stretched. A light word printed on the page sits
 * above the paper point, so it goes white with the paper.
 *
 * Nothing is converted to grey: each channel gets its own curve, measured on the page itself, so a
 * colour page stays colour and a grey page stays grey.
 */
public final class Levels {

    /** what the page's own paper and ink are, per channel */
    public static final class Points {
        public final int[] ink = new int[3];
        public final int[] paper = new int[3];
        public Points(int ri, int gi, int bi, int rp, int gp, int bp) {
            ink[0] = ri; ink[1] = gi; ink[2] = bi;
            paper[0] = rp; paper[1] = gp; paper[2] = bp;
        }
    }

    public static int luma(int c) {
        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
        return (r * 299 + g * 587 + b * 114) / 1000;
    }

    /**
     * Paper is the value most of the page's bright end sits on (its mode, not its maximum, so one
     * white speck cannot decide it); ink is the darkest 1% of that channel.
     */
    public static Points measure(int[] px) {
        int[] ri = new int[3], pa = new int[3];
        if (px == null || px.length == 0) {
            return new Points(40, 40, 40, 240, 240, 240);
        }
        int[][] h = new int[3][256];
        for (int c : px) {
            h[0][(c >> 16) & 0xFF]++;
            h[1][(c >> 8) & 0xFF]++;
            h[2][c & 0xFF]++;
        }
        int n = px.length;
        for (int ch = 0; ch < 3; ch++) {
            int acc = 0, ink = 0;
            for (int v = 0; v < 256; v++) { acc += h[ch][v]; if (acc >= n * 0.01) { ink = v; break; } }
            int best = 240, bestCount = -1;
            for (int v = 200; v < 256; v++) {
                if (h[ch][v] > bestCount) { bestCount = h[ch][v]; best = v; }
            }
            ri[ch] = ink;
            pa[ch] = best;
        }
        return new Points(ri[0], ri[1], ri[2], pa[0], pa[1], pa[2]);
    }

    /**
     * {black, white} for one channel. The white point sits below the paper by the strength, which is
     * what takes the light word out; the black point sits above the ink.
     */
    public static int[] curve(int ink, int paper, int strength) {
        int s = Math.max(0, Math.min(2, strength));
        int white = paper - (s == 0 ? 25 : s == 1 ? 45 : 65);
        int black = ink + (s == 0 ? 0 : s == 1 ? 8 : 16);
        if (black < 0) black = 0;
        if (white > 254) white = 254;
        if (white - black < 40) white = Math.min(254, black + 40);
        return new int[]{black, white};
    }

    public static int[] lut(int black, int white) {
        int[] t = new int[256];
        int span = Math.max(1, white - black);
        for (int v = 0; v < 256; v++) {
            int o = (int) Math.round((v - black) * 255.0 / span);
            t[v] = o < 0 ? 0 : Math.min(255, o);
        }
        return t;
    }

    /** Each channel through its own table: colour is kept because nothing is mixed into a grey. */
    public static int[] apply(int[] px, int[] lr, int[] lg, int[] lb) {
        int[] out = new int[px.length];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            int r = lr[(c >> 16) & 0xFF];
            int g = lg[(c >> 8) & 0xFF];
            int b = lb[c & 0xFF];
            out[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
        }
        return out;
    }

    /** the three tables for a page and a strength */
    public static int[][] tables(Points p, int strength) {
        int[] rc = curve(p.ink[0], p.paper[0], strength);
        int[] gc = curve(p.ink[1], p.paper[1], strength);
        int[] bc = curve(p.ink[2], p.paper[2], strength);
        return new int[][]{lut(rc[0], rc[1]), lut(gc[0], gc[1]), lut(bc[0], bc[1])};
    }

    /** How many pixels the curve visibly moves. */
    public static float changedPct(int[] before, int[] after) {
        int n = 0;
        for (int i = 0; i < before.length; i++) {
            int b = before[i], a = after[i];
            int dr = Math.abs(((b >> 16) & 0xFF) - ((a >> 16) & 0xFF));
            int dg = Math.abs(((b >> 8) & 0xFF) - ((a >> 8) & 0xFF));
            int db = Math.abs((b & 0xFF) - (a & 0xFF));
            if (Math.max(dr, Math.max(dg, db)) >= 3) n++;
        }
        return 100f * n / Math.max(1, before.length);
    }

    private Levels() {}
}
