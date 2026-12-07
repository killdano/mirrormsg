package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchSessionTest {
    private val session = WatchSession()

    @Test fun firstPacketRestoresOneOpenEvenIfTheCallbackArrivesLater() {
        assertTrue(session.recoverFromMessage("watch"))
        assertTrue(session.isOpen)
        assertFalse(session.recoverFromMessage("watch"))
        assertFalse(session.opened("watch"))
        assertEquals(1, session.opens)
    }

    @Test fun anExplicitOpenKeepsItsNormalLifecycle() {
        assertTrue(session.opened("watch"))
        assertFalse(session.recoverFromMessage("watch"))
        session.closed()
        assertFalse(session.isOpen)
        assertFalse(session.recoverFromMessage("watch"))
        assertTrue(session.opened("watch"))
        assertEquals(2, session.opens)
        assertEquals(1, session.closes)
    }

    @Test fun closeAsFirstEventPreventsLatePacketsFromReopeningTheWatch() {
        session.closed()
        assertFalse(session.recoverFromMessage("watch"))
        assertFalse(session.isOpen)
        assertEquals(0, session.opens)
    }

    @Test fun aDifferentWatchGetsItsOwnOpenAfterRecovery() {
        assertTrue(session.recoverFromMessage("first"))
        assertTrue(session.opened("second"))
        assertEquals(2, session.opens)
    }

    @Test fun aRealReopenAfterRecoveryTriggersAnotherSync() {
        assertTrue(session.recoverFromMessage("watch"))
        session.closed()
        assertTrue(session.opened("watch"))
        assertEquals(2, session.opens)
    }
}
