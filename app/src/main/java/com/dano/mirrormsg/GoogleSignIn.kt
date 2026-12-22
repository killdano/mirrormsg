package com.dano.mirrormsg

/** Pure checks for the Google sign-in page (MainActivity.startWebViewLogin). */
object GoogleSignIn {

    /**
     * True when url is a page of the Google Messages website itself
     * (messages.google.com, path /web or below), where the sign-in ends and the
     * sign-in cookie check starts. Only the host and the path count: Google's own
     * sign-in pages (accounts.google.com) carry the Messages address in their
     * query (continue=https://messages.google.com/web/config), so matching the
     * whole URL started the check while the user was still signing in.
     */
    fun isMessagesPage(url: String?): Boolean {
        if (url == null || !url.startsWith("https://", ignoreCase = true)) return false
        val rest = url.substring("https://".length)
        val hostEnd = rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it }
        val host = rest.substring(0, hostEnd).substringAfterLast('@').substringBefore(':').lowercase()
        if (host != "messages.google.com") return false
        val tail = rest.substring(hostEnd)
        val path = tail.substring(0, tail.indexOfAny(charArrayOf('?', '#')).let { if (it < 0) tail.length else it })
        return path == "/web" || path.startsWith("/web/")
    }

    /**
     * What to tell the user when Google itself refused the pairing, by the bridge's
     * reason (bridge_pair.go, pairFailReason); null for any other reason.
     */
    fun refusalText(reason: String?): String? = when (reason) {
        "attestation_required" ->
            "Google asked for a security check that MirrorMsg can't do, so it turned this " +
                "sign-in down. Nothing is wrong with your password or your phone."
        "no_permission" ->
            "Google didn't allow this account to pair with Google Messages for web. This can " +
                "happen with work, school and supervised accounts."
        else -> null
    }
}
