package com.noshy.seshat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** التقرير: قراءة السجل، الأقسام، وتنقية المفتاح */
class ReportTest {

    private val log = """
        10:00:01.000 | net | method=POST | path=... | code=200 | ms=820 | attempt=1 | mem=40/192MB
        10:00:02.000 | net | method=POST | path=... | code=429 | ms=120 | attempt=2 | mem=41/192MB
        10:00:03.000 | tool.call | name=create_group | mem=41/192MB
        10:00:03.400 | tool.ok | name=create_group | mem=41/192MB
        10:00:04.000 | tool.error | name=move_chat_to_group | why=group not found | mem=41/192MB
        10:00:05.000 | analyze.fail | type=IllegalStateException | mem=42/192MB
    """.trimIndent()

    @Test
    fun theLogIsReadBackAsLines() {
        val lines = DiagReport.parse(log)
        assertEquals(6, lines.size)
        assertEquals("net", lines[0].event)
        assertEquals(200, lines[0].int("code"))
        assertEquals("create_group", lines[2].f("name"))
    }

    @Test
    fun theReportHasEverySectionAndTheRealNumbers() {
        val chats = ChatsState(
            sessions = listOf(ChatSession("a", "مذكرة_الجبر", null, 1000, 2000,
                listOf(Msg.User(1, "اعمل جروب"), Msg.Bot(2, "عملت جروب «رياضيات».")), null)),
            groups = emptyList(), currentId = "a"
        )
        val r = DiagReport.build(log, chats, "جوجل", 7, null)
        listOf("## ١. البيانات", "## ٢. ملخص", "## ٣. محاولات المزوّد", "## ٤. الأفعال",
            "## ٥. المحادثات", "## ٦. العقبات").forEach {
            assertTrue("missing section $it", r.contains(it))
        }
        assertTrue(r.contains("طلبات للموديل: 2"))
        assertTrue(r.contains("نجحت: 1"))
        assertTrue(r.contains("أكواد فشل"))
        assertTrue(r.contains("مذكرة_الجبر"))
        assertTrue(r.contains("اعمل جروب"))
        assertTrue(r.contains("tool.error") || r.contains("move_chat_to_group"))
    }

    @Test
    fun aKeyNeverSurvivesInTheLog() {
        val secret = "AIza" + "B".repeat(35)
        val masked = Diag.redact("key=$secret")
        assertFalse(masked.contains(secret))
        assertTrue(masked.contains("***"))
    }
}
