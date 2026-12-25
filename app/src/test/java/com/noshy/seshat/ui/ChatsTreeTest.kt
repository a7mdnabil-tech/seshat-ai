package com.noshy.seshat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** شجرة الجروبات: الأب، العمق، ومنع الدايرة — من غير أندرويد */
class ChatsTreeTest {

    private fun state(): ChatsState {
        val g1 = ChatGroup("g1", "ابتدائي", null, 0)
        val g2 = ChatGroup("g2", "رياضيات", "g1", 0)
        val g3 = ChatGroup("g3", "جبر", "g2", 0)
        val g4 = ChatGroup("g4", "إعدادي", null, 1)
        val c1 = ChatSession("c1", "مذكرة", "g3", 0, 0)
        val c2 = ChatSession("c2", "شات حر", null, 0, 0)
        return ChatsState(sessions = listOf(c1, c2), groups = listOf(g1, g2, g3, g4), currentId = "c1")
    }

    @Test
    fun childrenAndDepth() {
        val s = state()
        assertEquals(listOf("g1", "g4"), s.childrenOf(null).map { it.id })
        assertEquals(listOf("g2"), s.childrenOf("g1").map { it.id })
        assertEquals(0, s.depthOf(s.groupById("g1")!!))
        assertEquals(2, s.depthOf(s.groupById("g3")!!))
        assertEquals(listOf("g1", "g2", "g3"), s.pathTo("g3").map { it.id })
        assertEquals(1, s.inGroup("g3").size)
        assertEquals(1, s.inGroup(null).size)
    }

    @Test
    fun aGroupIsNeverInsideItself() {
        val s = state()
        assertTrue(s.isInside("g3", "g1"))
        assertFalse(s.isInside("g1", "g3"))
        // النقل بيتمنع لو الهدف جوه الجروب نفسه
        assertTrue(s.isInside("g3", "g2"))
        assertFalse(s.isInside(null, "g1"))
    }

    @Test
    fun theOldFileLoadsWithEveryGroupAtTheRoot() {
        // ملف من غير «parent» ولا «order»: كل جروب في الجذر، ومفيش فقدان
        val g = ChatGroup("x", "قديم")
        assertEquals(null, g.parentGroupId)
        assertEquals(0, g.order)
    }
}
