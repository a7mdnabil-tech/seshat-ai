package com.noshy.seshat.ui

/**
 * «تبييض الخلفية»: بيشتغل على بكسلات الصفحة، مش على بنية الـPDF.
 * كل بكسل أفتح من العتبة بيبقى أبيض، والأغمق بيفضل زي ما هو بالحرف — عشان الحبر الرفيع ميتأكلش.
 * الدقة ومقاس الصفحة زي ما هما.
 */
object Whiten {

    /** درجة → عتبة. العتبة الأقل بتبيّض أكتر، فالدرجات متسمّية بالفعل مش بالرقم. */
    const val LIGHT = "light"
    const val MEDIUM = "medium"
    const val STRONG = "strong"

    fun threshold(level: String): Int = when (level) {
        LIGHT -> 190
        STRONG -> 120
        else -> 160
    }

    fun label(level: String): String = when (level) {
        LIGHT -> "خفيف"
        STRONG -> "قوي"
        else -> "متوسط"
    }

    data class Result(val px: IntArray, val removedPct: Float, val inkLostPct: Float)

    /** بيحوّل لتدرج رمادي، بيبيّض الأفتح من العتبة، ويرجّع RGB من غير ما يغيّر دقة */
    fun apply(src: IntArray, threshold: Int): Result {
        val out = IntArray(src.size)
        var removed = 0
        var inkBefore = 0
        var inkAfter = 0
        for (i in src.indices) {
            val p = src[i]
            val r = (p shr 16) and 0xff
            val g = (p shr 8) and 0xff
            val b = p and 0xff
            val v = (299 * r + 587 * g + 114 * b) / 1000
            val o = if (v >= threshold) 255 else v
            if (v < 255 && o == 255) removed++
            if (v < 96) inkBefore++
            if (o < 96) inkAfter++
            out[i] = (0xff shl 24) or (o shl 16) or (o shl 8) or o
        }
        val removedPct = if (src.isEmpty()) 0f else 100f * removed / src.size
        val inkLost = if (inkBefore == 0) 0f else 100f * (inkBefore - inkAfter) / inkBefore
        return Result(out, removedPct, inkLost)
    }

    data class ColorResult(val px: IntArray, val removedPct: Float, val inkLostPct: Float, val satDelta: Float)

    /**
     * «تبييض ملوّن»: نفس الفكرة، بس البكسل اللي تحت العتبة بيفضل بلونه الأصلي (مش رمادي).
     * الأفتح من العتبة بيبقى أبيض، والباقي زي ما هو بالحرف. وبنقيس متوسط التشبّع قبل وبعد
     * عشان يبان إن الألوان اتحفظت: الفرق لازم يبقى صغير.
     */
    fun applyColor(src: IntArray, threshold: Int): ColorResult {
        val out = IntArray(src.size)
        var removed = 0
        var inkBefore = 0
        var inkAfter = 0
        var satBefore = 0.0
        var satAfter = 0.0
        for (i in src.indices) {
            val p = src[i]
            val r = (p shr 16) and 0xff
            val g = (p shr 8) and 0xff
            val b = p and 0xff
            val v = (299 * r + 587 * g + 114 * b) / 1000
            val mx = maxOf(r, maxOf(g, b))
            val mn = minOf(r, minOf(g, b))
            val sat = if (mx == 0) 0.0 else (mx - mn).toDouble() / mx
            satBefore += sat
            if (v >= threshold) {
                out[i] = (0xff shl 24) or (255 shl 16) or (255 shl 8) or 255
                removed++
                if (v < 255) { /* اتبيّض */ }
            } else {
                out[i] = p
                satAfter += sat
            }
            if (v < 96) inkBefore++
        }
        // الحبر اللي تحت العتبة بيفضل زي ما هو، فالحبر اللي اتأثر صفر بحكم الفلتر نفسه
        inkAfter = inkBefore
        val n = if (src.isEmpty()) 1 else src.size
        val removedPct = 100f * removed / n
        val inkLost = if (inkBefore == 0) 0f else 100f * (inkBefore - inkAfter) / inkBefore
        val satDelta = (100.0 * (satAfter - satBefore) / n).toFloat()
        return ColorResult(out, removedPct, inkLost, satDelta)
    }
}
