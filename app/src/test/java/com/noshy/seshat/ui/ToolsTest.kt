package com.noshy.seshat.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tools the model is offered: the nine we mean, and never a delete. */
class ToolsTest {

    @Test
    fun everyToolIsDeclaredAndNothingElse() {
        val d = Tools.declarations()
        for (n in Tools.names) assertTrue("missing declaration for $n", d.contains("\"name\":\"$n\""))
        // الشات نفسه ممنوع يتمسح؛ الجروب مسموح بموافقة المستخدم
        assertFalse("deleting a chat must never be offered to the model", d.contains("delete_chat"))
        assertTrue("the group delete is offered, with the user's approval", d.contains("\"name\":\"delete_group\""))
        assertTrue(d.contains("\"required\":[\"chat\",\"group\"]"))
        assertTrue("the filter tool names its argument", d.contains("\"filter\""))
    }

    @Test
    fun onlyKnownNamesRun() {
        assertTrue(Tools.known("move_chat_to_group"))
        assertFalse(Tools.known("delete_chat"))
        assertFalse(Tools.known(""))
    }
}
