package com.dano.mirrormsg

/**
 * The sizes a thread push's `forward` event reports (`via` thread, in the
 * backend's trip-review/SPEC.md): what the phone read to build the push, and
 * what it put in the frame. They differ by up to a hundred times: a push
 * reads the whole stored chat and sends one span of it.
 */
internal object ThreadSize {

    /** What one KEY_THREAD_BLOB frame carried. */
    data class Sent(
        /** UTF-8 bytes of the KEY_THREAD_BLOB value ([blobBytes]). */
        val blobBytes: Int,
        /** Message rows packed in it (the frame's KEY_COUNT). */
        val rows: Int,
        /** Rows in the whole thread (KEY_LIST_TOTAL). */
        val threadRows: Int,
    )

    /**
     * UTF-8 bytes of a KEY_THREAD_BLOB value, what it takes of the watch's
     * 4096-byte inbox. Not counted: the string's NUL terminator, the tuple
     * header, the frame's other keys and the Bluetooth framing.
     */
    fun blobBytes(blob: String): Int = blob.toByteArray(Charsets.UTF_8).size

    /**
     * The size fields of a thread push's `forward` event: [storedBytes], the
     * chat's stored file on the phone (what was read and parsed), and what
     * [sent] carried to the watch.
     */
    fun fields(storedBytes: Long, sent: Sent): Array<Pair<String, Any?>> = arrayOf(
        "storedBytes" to storedBytes,
        "blobBytes" to sent.blobBytes,
        "rows" to sent.rows,
        "threadRows" to sent.threadRows,
    )
}
