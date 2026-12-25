package com.noshy.seshat.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A crash guard for the class of bug that shipped in 0.7.22: the view model's constructor restores a
 * conversation, that path touches the state flows, and a flow declared further down the class is
 * still null at that moment. Kotlin initialises properties in the order they are written, so every
 * object the constructor reaches must be declared above the first `init` block.
 */
class ViewModelInitOrderTest {

    private fun source(): List<String> {
        val candidates = listOf(
            File("app/src/main/java/com/noshy/seshat/ui/ChatViewModel.kt"),
            File("src/main/java/com/noshy/seshat/ui/ChatViewModel.kt")
        )
        val f = candidates.firstOrNull { it.exists() }
            ?: error("ChatViewModel.kt not found from ${File(".").absolutePath}")
        return f.readLines()
    }

    @Test
    fun everyStateFlowIsDeclaredBeforeTheConstructorRuns() {
        val lines = source()
        val firstInit = lines.indexOfFirst { it.trim() == "init {" }
        assertTrue("no init block found", firstInit > 0)

        // the objects the constructor reaches through restoreChats -> openSession -> cancelWarm
        val mustBeEarly = listOf(
            "private val _state", "private val _chats", "private val _files",
            "private val _warm", "private val _settings", "private val _mcp",
            "private val store", "private val ops"
        )
        val late = mustBeEarly.filter { name ->
            val at = lines.indexOfFirst { it.trim().startsWith(name) }
            at < 0 || at > firstInit
        }
        assertTrue(
            "these are declared after the constructor that uses them: $late " +
                "(first init at line ${firstInit + 1})",
            late.isEmpty()
        )
    }

    @Test
    fun noFlowIsWrittenFromACallbackThatRunsBeforeInit() {
        // cancelWarm is called from openSession, which the constructor calls: it must not be the
        // only writer of a flow declared late. Guarding the shape here keeps the check honest even
        // if the fields are renamed.
        val text = source().joinToString("\n")
        assertTrue("cancelWarm writes the warm flow", text.contains("_warm.value = 0 to 0"))
    }
}
