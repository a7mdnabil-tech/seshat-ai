package com.noshy.seshat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The provider list and the two shapes of the same nine actions, checked on a plain JVM. */
class ProvidersTest {

    @Test
    fun providersAreDistinctAndGoogleIsFirst() {
        val ids = Providers.all.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals("gemini", Providers.all.first().id)
        assertEquals(Providers.GEMINI, Providers.byId(null))
        assertEquals(Providers.GEMINI, Providers.byId("nonsense"))
        assertTrue(Providers.all.all { it.base.startsWith("https://") })
        assertTrue(Providers.all.all { !it.base.endsWith("/") })
        assertEquals(1, Providers.all.count { it.kind == Providers.Kind.GEMINI })
        assertTrue(Providers.GROQ.audio)
        assertFalse(Providers.CEREBRAS.audio)
    }

    @Test
    fun everyActionIsDeclaredOnceInBothShapes() {
        val google = Tools.declarations()
        val openAi = Tools.openAi()
        Tools.names.forEach { n ->
            assertEquals(n, 1, Regex("\"name\":\"$n\"").findAll(google).count())
            assertEquals(n, 1, Regex("\"name\":\"$n\"").findAll(openAi).count())
        }
        assertEquals(Tools.names.size, Regex("\"type\":\"function\"").findAll(openAi).count())
    }

    @Test
    fun argumentsKeepTheirRequiredFlag() {
        val openAi = Tools.openAi()
        // list_files may be asked about one group, but the group is not required
        val listFiles = openAi.substringAfter("\"name\":\"list_files\"").substringBefore("\"name\":\"search_files\"")
        assertTrue(listFiles.contains("\"group\""))
        assertFalse(listFiles.contains("\"required\""))
        // moving a chat needs both names
        val move = openAi.substringAfter("\"name\":\"move_chat_to_group\"").substringBefore("\"name\":\"rename_chat\"")
        assertTrue(move.contains("\"required\":[\"chat\",\"group\"]"))
        // the OpenAI shape uses lower-case types, the Google one upper-case
        assertTrue(openAi.contains("\"type\":\"object\""))
        assertTrue(Tools.declarations().contains("\"type\":\"OBJECT\""))
    }

    @Test
    fun aKeyIsRecognisedByItsShape() {
        // ٣٩ حرف، يبدأ بـAIza
        assertTrue(Providers.looksLikeGeminiKey("AIza" + "B".repeat(35)))
        assertFalse(Providers.looksLikeGeminiKey("AIza" + "B".repeat(30)))
        assertFalse(Providers.looksLikeGeminiKey("sk-" + "B".repeat(36)))
        assertTrue(Providers.looksLikeGroqKey("gsk_" + "a1".repeat(20)))
        assertFalse(Providers.looksLikeGroqKey("AIza" + "B".repeat(35)))
        // المفتاح كامل مبيتعرضش: آخر ٤ حروف بس
        assertEquals("…WXYZ", Providers.tail("AIzaSECRETSECRETWXYZ"))
    }
}
