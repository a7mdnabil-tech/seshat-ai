package com.noshy.seshat.ui

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * كل جسم طلب لازم يكون JSON صالح: أقواس متوازنة، ونصوص مقفولة، ومفيش حاجة زيادة في الآخر.
 * (الاختبار ده هو اللي كان هيمسك الجسم اللي كان بيرجع ٤٠٠ من جوجل.)
 */
class RouterBodyTest {

    /** فاحص بسيط: بيتأكد إن كل قوس مقفول صح وإن كل نص مقفول ومتهرّب */
    private fun valid(body: String): Boolean {
        var depth = 0
        var inString = false
        var escaped = false
        var arrayDepth = 0
        for (c in body) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                    c.code < 0x20 -> return false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> { depth--; if (depth < 0) return false }
                '[' -> arrayDepth++
                ']' -> { arrayDepth--; if (arrayDepth < 0) return false }
            }
        }
        return !inString && depth == 0 && arrayDepth == 0
    }

    private val tricky = "قال \"كده\"\nوسطر تاني\tوباكلسلاش \\ وأقواس }]} ونقطة"

    @Test
    fun everyRequestBodyIsValidJson() {
        val bodies = mapOf(
            "body" to Router.body("sys \"x\"", tricky),
            "structured" to Router.bodyStructured("sys", tricky),
            "tools" to Router.bodyWithTools("sys", tricky, Tools.declarations()),
            "toolResult" to Router.bodyWithToolResult(
                "sys", tricky, Tools.declarations(), "create_group",
                "{\"group\":\"رياضيات\"}", "{\"ok\":true}"
            ),
            "audio" to Router.bodyAudio("sys", tricky, "audio/wav", "QUJDRA==")
        )
        bodies.forEach { (name, body) ->
            assertTrue("$name is not valid json: ${body.takeLast(60)}", valid(body))
            // مفيش قوس زيادة في الآخر
            assertTrue("$name has trailing junk", body.trimEnd().endsWith("}"))
        }
    }

    @Test
    fun anArabicQuoteSurvives() {
        val body = Router.body("sys", "اسمه \"أحمد\" وفيه سطر\nجديد")
        assertTrue(valid(body))
        assertTrue(body.contains("\\\"أحمد\\\""))
        assertTrue(body.contains("\\n"))
    }
}
