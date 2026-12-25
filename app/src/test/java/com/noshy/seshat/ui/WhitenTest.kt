package com.noshy.seshat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** التبييض: الأفتح من العتبة بيبقى أبيض، والحبر الغامق ميتغيّرش */
class WhitenTest {

    private fun px(v: Int): Int = (0xff shl 24) or (v shl 16) or (v shl 8) or v
    private fun grayOf(p: Int): Int = (p shr 16) and 0xff

    @Test
    fun theBackgroundGoesWhiteAndTheInkStays() {
        val src = intArrayOf(px(255), px(240), px(200), px(100), px(30))
        val r = Whiten.apply(src, 160)
        assertEquals(255, grayOf(r.px[0]))
        assertEquals(255, grayOf(r.px[1]))
        assertEquals(255, grayOf(r.px[2]))
        // الحبر: زي ما هو بالحرف، مش أغمق ولا أفتح
        assertEquals(100, grayOf(r.px[3]))
        assertEquals(30, grayOf(r.px[4]))
        assertEquals(0f, r.inkLostPct, 0.01f)
        assertEquals(40f, r.removedPct, 0.01f)  // الأبيض أصلًا مش «اتشال»
    }

    @Test
    fun aLowerThresholdWhitensMore() {
        val src = IntArray(100) { px(150) }
        val strong = Whiten.apply(src, Whiten.threshold(Whiten.STRONG))
        val medium = Whiten.apply(src, Whiten.threshold(Whiten.MEDIUM))
        val light = Whiten.apply(src, Whiten.threshold(Whiten.LIGHT))
        assertEquals(100f, strong.removedPct, 0.01f)
        assertEquals(0f, medium.removedPct, 0.01f)   // ١٥٠ أغمق من عتبة المتوسط ١٦٠
        assertEquals(0f, light.removedPct, 0.01f)   // ١٥٠ أغمق من عتبة الخفيف ١٩٠
        assertTrue(light.px.all { grayOf(it) == 150 })
    }

    @Test
    fun theResultKeepsTheResolution() {
        val w = 40
        val h = 30
        val src = IntArray(w * h) { px(200) }
        val r = Whiten.apply(src, 160)
        assertEquals(w * h, r.px.size)
    }
}
