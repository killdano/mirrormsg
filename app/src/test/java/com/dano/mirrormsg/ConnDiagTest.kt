package com.dano.mirrormsg

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The diagnostic logs' `conn` events for each network's connection. */
class ConnDiagTest {

    private val events = ArrayList<Map<String, Any?>>()
    private var awake = 50_000L
    private var now = 1_000_000L

    private val recording = object : Diag.Sink {
        override val active = true
        override fun log(t: Long, level: String, tag: String, msg: String) {}
        override fun event(kind: String, fields: Map<String, Any?>, worthy: Boolean, carry: Boolean, at: Long) {
            if (kind == "conn") events += fields
        }
    }

    @Before
    fun record() {
        Diag.sink = recording
        ConnDiag.clock = { now }
        ConnDiag.uptime = { awake }
    }

    @After
    fun stop() {
        Diag.sink = null
    }

    private fun conn(what: String) = events.filter { it["what"] == what }

    @Test
    fun googleAlertNamesItsType() {
        ConnDiag.bridgeEvent("google", "USER_ALERT", """{"alertType": "PUSH_THROTTLE_ENDED"}""")
        val a = conn("google_alert").last()
        assertEquals("PUSH_THROTTLE_ENDED", a["type"])
    }

    @Test
    fun googleListenErrorsChangeTheState() {
        ConnDiag.bridgeEvent("google", "EVENT", """{"goType":"*events.ClientReady","detail":"&{...}"}""")
        now += 600_000
        ConnDiag.bridgeEvent("google", "EVENT", """{"goType":"*events.PingFailed","detail":"&{Error:...}"}""")
        assertEquals("PingFailed", conn("google_listen").last()["state"])
        val s = conn("net_state").last()
        assertEquals("google", s["svc"])
        assertEquals(ConnDiag.RECONNECTING, s["state"])
        assertEquals(600_000L, s["silentMs"])
        // The detail text never goes in an event.
        assertTrue(events.none { e -> e.values.any { it.toString().contains("Error") } })
        ConnDiag.bridgeEvent("google", "EVENT", """{"goType":"*events.ListenRecovered","detail":""}""")
        assertEquals(ConnDiag.CONNECTED, conn("net_state").last()["state"])
    }

    @Test
    fun anUnchangedStateIsNotRepeated() {
        ConnDiag.bridgeEvent("cd-wa", "CONNECTED", "{}")
        val n = conn("net_state").size
        ConnDiag.bridgeEvent("cd-wa", "READY", "{}")
        assertEquals(n, conn("net_state").size)
    }

    @Test
    fun signalShutdownIsDisconnectedOtherDropsReconnect() {
        ConnDiag.bridgeEvent("cd-sig", "DISCONNECTED", """{"error":"read: connection reset"}""")
        assertEquals(ConnDiag.RECONNECTING, conn("net_state").last()["state"])
        ConnDiag.bridgeEvent("cd-sig", "DISCONNECTED", """{"error":"shutdown"}""")
        assertEquals(ConnDiag.DISCONNECTED, conn("net_state").last()["state"])
    }

    @Test
    fun messengerSocketAlerts() {
        ConnDiag.bridgeEvent("cd-fb", "USER_ALERT", """{"alertType":"SOCKET_ERROR","detail":"x"}""")
        assertEquals(ConnDiag.RECONNECTING, conn("net_state").last()["state"])
        ConnDiag.bridgeEvent("cd-fb", "USER_ALERT", """{"alertType":"RECONNECTED"}""")
        assertEquals(ConnDiag.CONNECTED, conn("net_state").last()["state"])
        assertTrue(conn("google_alert").none { it["svc"] == "cd-fb" })
    }

    @Test
    fun socketDropAfterTimeoutKeepsTheLoginAndOnlySafeFields() {
        ConnDiag.bridgeEvent("whatsapp", "CONNECTED", "{}")
        now += 20_000
        awake += 8_000
        ConnDiag.bridgeEvent("whatsapp", "EVENT", """{"goType":"*events.KeepAliveTimeout"}""")
        now += 40_000
        awake += 2_000
        ConnDiag.bridgeEvent("whatsapp", "EVENT",
            """{"goType":"*events.Disconnected","pingsSent":2,"pingsAnswered":1,"closeCode":1001,"reason":"private"}""")
        val drop = conn("net_state").last()
        assertEquals(ConnDiag.RECONNECTING, drop["state"])
        assertEquals(60_000L, drop["sinceLoginMs"])
        assertEquals(10_000L, drop["awakeMs"])
        assertEquals(60_000L, drop["silentMs"])
        assertEquals(2L, drop["pingsSent"])
        assertEquals(1L, drop["pingsAnswered"])
        assertEquals(1001L, drop["closeCode"])
        assertTrue("reason" !in drop && "readError" !in drop)
    }

    @Test
    fun aRestoredPingDoesNotStartANewLoginAndUnknownErrorsAreDropped() {
        ConnDiag.bridgeEvent("whatsapp", "CONNECTED", "{}")
        now += 3_000
        ConnDiag.bridgeEvent("whatsapp", "EVENT", """{"goType":"*events.KeepAliveTimeout"}""")
        ConnDiag.bridgeEvent("whatsapp", "EVENT", """{"goType":"*events.KeepAliveRestored"}""")
        now += 2_000
        val closed = """{"goType":"*events.Disconnected","readError":"private","pingsSent":"private"}"""
        ConnDiag.bridgeEvent("whatsapp", "EVENT", closed)
        val drop = conn("net_state").last()
        assertEquals(5_000L, drop["sinceLoginMs"])
        assertEquals(2_000L, drop["silentMs"])
        assertEquals("unknown", drop["readError"])
        assertEquals(-1L, drop["pingsSent"])
        ConnDiag.bridgeEvent("whatsapp", "EVENT", closed)
        assertEquals(-1L, conn("net_state").last()["sinceLoginMs"])
        assertTrue(events.none { "private" in it.toString() })
    }

    @Test
    fun messengerEncryptedSocketIsSeparateFromMainSocket() {
        ConnDiag.bridgeEvent("facebook", "READY", "{}")
        now += 1_000
        ConnDiag.bridgeEvent("facebook", "FBE2EE", """{"step":"event","type":"Connected"}""")
        val login = conn("net_state").last()
        assertEquals("facebook_e2ee", login["svc"])
        assertEquals(ConnDiag.CONNECTED, login["state"])
        now += 5_000
        ConnDiag.bridgeEvent("facebook", "FBE2EE", """{"step":"MESSAGE"}""")
        now += 3_000
        ConnDiag.bridgeEvent("facebook", "FBE2EE",
            """{"step":"event","type":"*events.Disconnected","pingsSent":0,"pingsAnswered":0,"readError":"eof"}""")
        val drop = conn("net_state").last()
        assertEquals("facebook_e2ee", drop["svc"])
        assertEquals(ConnDiag.RECONNECTING, drop["state"])
        assertEquals("eof", drop["readError"])
        assertEquals(8_000L, drop["sinceLoginMs"])
        assertEquals(3_000L, drop["silentMs"])
        assertEquals(0L, drop["pingsSent"])
        ConnDiag.bridgeEvent("facebook", "USER_ALERT", """{"alertType":"SOCKET_ERROR"}""")
        assertEquals(9_000L, conn("net_state").last()["silentMs"])
        ConnDiag.bridgeEvent("facebook", "FBE2EE", """{"step":"teardown"}""")
        assertEquals(ConnDiag.DISCONNECTED, conn("net_state").last()["state"])
        assertTrue("facebook_e2ee" in ConnDiag.WORDS && "eof" in ConnDiag.WORDS)
    }

    @Test
    fun lastDataMsIsTheSilenceBeforeTheBurst() {
        assertEquals(-1L, ConnDiag.lastDataMs("cd-none"))
        ConnDiag.heard("cd-tg")
        now += 3_000_000          // 50 minutes with nothing
        ConnDiag.bridgeEvent("cd-tg", "CONVERSATION", "{}")
        now += 200
        ConnDiag.bridgeEvent("cd-tg", "MESSAGE", "{}")
        ConnDiag.heard("cd-tg")
        assertEquals(3_000_000L, ConnDiag.lastDataMs("cd-tg"))
        // Data kept flowing since (every second for two minutes): no silence to report.
        repeat(120) {
            now += 1_000
            ConnDiag.heard("cd-tg")
        }
        assertEquals(0L, ConnDiag.lastDataMs("cd-tg"))
    }

    @Test
    fun bridgeLogLinesAreNotData() {
        ConnDiag.heard("cd-dc")
        now += 30_000
        ConnDiag.bridgeEvent("cd-dc", "DIAG", "gateway heartbeat")
        assertEquals(30_000L, ConnDiag.lastDataMs("cd-dc"))
    }

    @Test
    fun nothingWithoutRecording() {
        Diag.sink = null
        ConnDiag.bridgeEvent("cd-off", "CONNECTED", "{}")
        assertTrue(events.isEmpty())
    }

    @Test
    fun everyValueWordIsListed() {
        val words = ConnDiag.WORDS.toSet()
        assertTrue(words.containsAll(listOf("PUSH_THROTTLE_ENDED", "PingFailed", "ListenTemporaryError",
            "NoDataReceived", "PhoneNotResponding", "connected", "reconnecting", "disconnected")))
    }
}
