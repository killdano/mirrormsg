package com.dano.mirrormsg

/**
 * The chat that was on the watch app's screen when the app closed.
 *
 * A watch can keep the app as it was behind another one and bring it back with the same
 * chat up. Here that is a close and an open, like those of an app that quit, and no chat
 * is open after them. So the chat is kept: once the watch says that it's up again
 * (KEY_THREAD_BACK) it's the open one, and until then a picture or a reply asked for from
 * it still finds it. An app that did quit starts at its list and asks for neither.
 */
internal class KeptChat {
    class Chat(val convoId: String, val serviceId: String, val route: Mirror.SimRoute?)

    @Volatile private var kept: Chat? = null

    /**
     * The app closed with chat [open] on its screen (null: none). [wasOpen]: this is the
     * close of an open the phone saw; a second one in a row says nothing new.
     */
    fun appClosed(open: String?, serviceId: String, route: Mirror.SimRoute?, wasOpen: Boolean) {
        if (open != null) kept = Chat(open, serviceId, route)
        else if (wasOpen) kept = null
    }

    /** The chat's window closed on the watch, or another chat is being opened there. */
    fun forget() { kept = null }

    /** The chat kept, if it's one of account [serviceId], the active one. */
    fun chat(serviceId: String): Chat? = kept?.takeIf { it.serviceId == serviceId }

    /**
     * The chat the watch says is up again, by its [token]: the one kept, else one in the
     * list on the watch ([listed]; this app may have restarted meanwhile). Null: neither.
     */
    fun named(token: Int, serviceId: String, listed: List<String>, tokenOf: (String) -> Int): String? =
        chat(serviceId)?.convoId?.takeIf { tokenOf(it) == token }
            ?: listed.firstOrNull { tokenOf(it) == token }
}
