package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Test

/** A thread push's `forward` sizes: the stored chat read, and the span sent. */
class ThreadSizeTest {

    private val US = "\u001f"
    private val RS = "\u001e"

    // One packed row as streamMessages lays it out (incoming, sender, text, ts):
    // "Zoë" is 3 chars, 4 bytes; "日本 👍" (two CJK
    // characters, a space, a thumbs-up outside the BMP) is 5 chars, 11 bytes.
    private val row = "0" + US + "Zoë" + US + "日本 👍" + US + "1700000000"

    @Test
    fun blobBytesCountsUtf8NotChars() {
        assertEquals(22, row.length)
        assertEquals(29, ThreadSize.blobBytes(row))
        val blob = row + RS + row
        assertEquals(45, blob.length)
        assertEquals(59, ThreadSize.blobBytes(blob))
        assertEquals(0, ThreadSize.blobBytes(""))
    }

    @Test
    fun longHistoryShortSpanReportsBothSizesApart() {
        // A long stored chat (1000 messages), of which a two-row span is sent.
        val stored = StringBuilder("{\"messages\":[")
        for (i in 0 until 1000) {
            if (i > 0) stored.append(',')
            stored.append("{\"messageID\":\"m").append(i).append("\",\"timestamp\":\"").append(1_700_000_000_000_000L + i)
                .append("\",\"text\":\"Zoë 日本 👍\"}")
        }
        stored.append("]}")
        val storedBytes = stored.toString().toByteArray(Charsets.UTF_8).size.toLong()
        val blob = row + RS + row
        val sent = ThreadSize.Sent(ThreadSize.blobBytes(blob), rows = 2, threadRows = 1000)
        val fields = linkedMapOf(*ThreadSize.fields(storedBytes, sent))
        assertEquals(listOf("storedBytes", "blobBytes", "rows", "threadRows"), fields.keys.toList())
        assertEquals(storedBytes, fields["storedBytes"])
        assertEquals(59, fields["blobBytes"])
        assertEquals(2, fields["rows"])
        assertEquals(1000, fields["threadRows"])
        // The old single `bytes` was the stored chat's length: orders of magnitude off the span.
        assertEquals(true, storedBytes > 500L * (fields["blobBytes"] as Int))
    }
}
