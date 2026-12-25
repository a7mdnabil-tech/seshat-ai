package com.noshy.seshat.core;

/**
 * Optional finishing step: make the colour richer. Each pixel keeps its hue and its brightness and
 * only its distance from grey grows, so nothing is repainted and a grey page stays grey.
 *
 * Offered as a choice after the clean; never run on its own.
 */
public final class Sat {

    /** [factor] 1.0 leaves the page alone, 1.3 is "زاهي". */
    public static int[] apply(int[] px, float factor) {
        int[] out = new int[px.length];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
            int lum = (r * 299 + g * 587 + b * 114) / 1000;
            int nr = clamp(Math.round(lum + (r - lum) * factor));
            int ng = clamp(Math.round(lum + (g - lum) * factor));
            int nb = clamp(Math.round(lum + (b - lum) * factor));
            out[i] = 0xFF000000 | (nr << 16) | (ng << 8) | nb;
        }
        return out;
    }

    /** how much of the page actually moved */
    public static float changedPct(int[] before, int[] after) {
        int n = 0;
        for (int i = 0; i < before.length; i++) {
            int b = before[i], a = after[i];
            int d = Math.max(Math.abs(((b >> 16) & 0xFF) - ((a >> 16) & 0xFF)),
                    Math.max(Math.abs(((b >> 8) & 0xFF) - ((a >> 8) & 0xFF)),
                            Math.abs((b & 0xFF) - (a & 0xFF))));
            if (d >= 3) n++;
        }
        return 100f * n / Math.max(1, before.length);
    }

    private static int clamp(long v) { return v < 0 ? 0 : (int) Math.min(255, v); }

    private Sat() {}
}
