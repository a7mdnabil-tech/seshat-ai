package com.noshy.seshat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** ذاكرة سشات: التطبيع، الاختيار، الدمج، السقف، والمراجعة — من غير أندرويد */
class MemoryTest {

    private val now = 1_700_000_000_000L

    private fun n(text: String, uses: Int = 0, at: Long = now) =
        Memory.Note("id-" + text.hashCode(), text, "تفضيل", at, uses, 0L, "")

    @Test
    fun arabicIsNormalisedBeforeComparing() {
        assertEquals(Memory.norm("إنجليزي"), Memory.norm("انجليزي"))
        assertEquals(Memory.norm("مذكرة"), Memory.norm("مذكره"))
        assertEquals(Memory.norm("مُصطفى"), Memory.norm("مصطفي"))
    }

    @Test
    fun onlyTheNearLinesComeBack() {
        val notes = listOf(
            n("بيفضّل الجروبات بأسماء المواد"),
            n("بيشتغل على ملفات PDF للصف السادس"),
            n("اسمه أحمد")
        )
        val hit = Memory.relevant(notes, "اعمل جروب رياضيات")
        assertEquals(1, hit.size)
        assertTrue(hit.first().text.contains("الجروبات"))
        assertTrue(Memory.relevant(notes, "حاجة ملهاش علاقة").isEmpty())
    }

    @Test
    fun aRepeatedFactIsNotStoredTwiceAndANewerOneWins() {
        val old = listOf(n("بيفضّل الجروبات بأسماء المواد"))
        val same = Memory.merge(old, listOf(n("بيفضل الجروبات باسماء المواد")), now + 1)
        assertEquals(1, same.size)
        // حقيقة مختلفة بتتضاف، والتعارض الحقيقي بتحسمه المراجعة مش الدمج
        val other = Memory.merge(old, listOf(n("بيشتغل على ملفات الصف السادس")), now + 2)
        assertEquals(2, other.size)
    }

    @Test
    fun theCapKeepsTheMostUsed() {
        val many = (1..Memory.CAP + 20).map { n("سطر رقم $it", uses = it) }
        val after = Memory.merge(emptyList(), many, now)
        assertEquals(Memory.CAP, after.size) // السقف ٢٠٠ سطر
        assertTrue(after.any { it.text == "سطر رقم ${Memory.CAP + 20}" })
        assertTrue(after.none { it.text == "سطر رقم 1" })
    }

    @Test
    fun aLineUnusedForThreeMonthsIsDroppedInReview() {
        val old = n("حاجة قديمة", at = now - Memory.STALE_MS - 1000)
        val fresh = n("حاجة جديدة")
        val used = n("حاجة مستخدمة", uses = 3, at = now - Memory.STALE_MS - 1000)
        val stale = Memory.stale(listOf(old, fresh, used), now).map { it.text }
        assertEquals(listOf("حاجة قديمة"), stale)
    }

    @Test
    fun reviewKeepsTheLinesTheModelKept() {
        val old = listOf(n("اسمه أحمد"), n("بيحب الاختصار"))
        val after = Memory.afterReview(old, listOf("اسمه أحمد"), now)
        assertEquals(1, after.size)
        assertEquals("اسمه أحمد", after.first().text)
        // السطر اللي فضل بيحتفظ بعدّ استخدامه
        assertEquals(old.first().id, after.first().id)
    }
}
