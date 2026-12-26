package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeptChatTest {
    private val tok: (String) -> Int = { it.hashCode() }
    private val route = Mirror.SimRoute("1", 1L, 1L)
    private val kept = KeptChat()

    @Test
    fun theChatThatWasUpIsFoundWhenTheAppComesBack() {
        kept.appClosed("a", "net", route, wasOpen = true)
        assertEquals("a", kept.chat("net")?.convoId)
        assertEquals(route, kept.chat("net")?.route)
        // Not in the list on the watch by now (that one is back at its top level).
        assertEquals("a", kept.named(tok("a"), "net", listOf("b", "c"), tok))
    }

    @Test
    fun onlyTheChatTheWatchNamesComesBack() {
        kept.appClosed("a", "net", route, wasOpen = true)
        assertEquals("c", kept.named(tok("c"), "net", listOf("b", "c"), tok))
        assertNull(kept.named(tok("z"), "net", listOf("b", "c"), tok))
    }

    @Test
    fun anotherAccountsChatIsLeftAlone() {
        kept.appClosed("a", "net", route, wasOpen = true)
        assertNull(kept.chat("other"))
        assertNull(kept.named(tok("a"), "other", listOf("b"), tok))
    }

    @Test
    fun nothingIsKeptOnceTheChatWasClosed() {
        kept.appClosed("a", "net", route, wasOpen = true)
        kept.forget()
        assertNull(kept.chat("net"))
        // Or when the app closes at its list.
        kept.appClosed("a", "net", route, wasOpen = true)
        kept.appClosed(null, "net", route, wasOpen = true)
        assertNull(kept.chat("net"))
    }

    @Test
    fun aSecondCloseInARowForgetsNothing() {
        kept.appClosed("a", "net", route, wasOpen = true)
        kept.appClosed(null, "net", route, wasOpen = false)
        assertEquals("a", kept.chat("net")?.convoId)
    }

    @Test
    fun afterThisAppRestartedTheListNamesIt() {
        assertNull(kept.chat("net"))
        assertEquals("b", kept.named(tok("b"), "net", listOf("a", "b"), tok))
    }
}
