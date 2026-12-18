package com.dano.mirrormsg

/** Phone-only history. Token zero is the music page. A page is relative to
 * the exact card the finger was on, even if another message has since arrived. */
internal class CardRing {
    class Entry(val token: Int, val service: String, val chat: String, val name: String,
                val text: String, val photo: ByteArray?)

    private val cards = ArrayList<Entry>()
    private var last = 0

    fun add(service: String, chat: String, name: String, text: String, photo: ByteArray?): Entry {
        last = last % 65535 + 1
        val entry = Entry(last, service, chat, name, text, photo)
        cards.add(0, entry)
        if (cards.size > MapCardRules.MAX_TOKENS) cards.removeAt(cards.lastIndex)
        return entry
    }

    fun find(token: Int) = cards.firstOrNull { it.token == token }

    fun page(token: Int, older: Boolean): ByteArray? {
        if (cards.isEmpty()) return null
        val pos = if (token == 0) cards.size else cards.indexOfFirst { it.token == token }
        if (pos < 0) return null
        val next = (pos + if (older) 1 else cards.size) % (cards.size + 1)
        return if (next == cards.size) byteArrayOf(4, token.toByte(), (token shr 8).toByte())
            else frame(cards[next], anchor = token)
    }

    // Truncate between Unicode scalars, including when substitution is disabled.
    private fun bytes(text: String, max: Int): ByteArray {
        val b = text.replace('\u0000', ' ').toByteArray()
        if (b.size <= max) return b
        var n = max
        while (n > 0 && b[n].toInt() and 0xc0 == 0x80) n--
        return b.copyOf(n)
    }

    // Little-endian token and paging anchor. Only live arrivals carry an alert.
    fun frame(card: Entry, tone: Int = 0, anchor: Int? = null): ByteArray {
        val s = bytes(card.name, 32)
        val t = bytes(card.text, 120)
        val ph = card.photo?.takeIf { it.size == MapCardRules.PHOTO_PX * MapCardRules.PHOTO_PX }
        val a = anchor ?: 0
        return byteArrayOf(if (anchor == null) 2 else 3, card.token.toByte(), (card.token shr 8).toByte(),
            a.toByte(), (a shr 8).toByte(), MapCardRules.colorFor(card.service).toByte(),
            tone.toByte(), cards.size.toByte(), s.size.toByte(), t.size.toByte()) +
            s + t + (ph ?: byteArrayOf())
    }
}
