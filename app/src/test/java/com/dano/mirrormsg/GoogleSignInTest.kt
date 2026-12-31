package com.dano.mirrormsg

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleSignInTest {

    private fun messages(url: String?) = GoogleSignIn.isMessagesPage(url)

    // ---- Google's sign-in pages: never the Messages site -----------------------

    @Test fun signInPagesCarryingTheContinueAddressDontCount() {
        // The address the app opens, and the pages Google sends it through.
        assertFalse(messages("https://accounts.google.com/AccountChooser?continue=https://messages.google.com/web/config"))
        assertFalse(messages("https://accounts.google.com/v3/signin/identifier?continue=https://messages.google.com/web/config&flowName=GlifWebSignIn"))
        assertFalse(messages("https://accounts.google.com/v3/signin/identifier?continue=https%3A%2F%2Fmessages.google.com%2Fweb%2Fconfig"))
        assertFalse(messages("https://accounts.google.com/v3/signin/challenge/pwd?continue=https://messages.google.com/web/config"))
        assertFalse(messages("https://accounts.google.com/v3/signin/challenge/dp?continue=https://messages.google.com/web/config"))
        assertFalse(messages("https://accounts.google.com/CheckCookie?continue=https://messages.google.com/web/config"))
        assertFalse(messages("https://www.google.com/url?q=https://messages.google.com/web/"))
    }

    // ---- The Messages site ------------------------------------------------------

    @Test fun messagesWebPagesCount() {
        assertTrue(messages("https://messages.google.com/web/config"))
        assertTrue(messages("https://messages.google.com/web/conversations"))
        assertTrue(messages("https://messages.google.com/web"))
        assertTrue(messages("https://messages.google.com/web/"))
        assertTrue(messages("https://messages.google.com/web/authentication?redirected=true"))
        assertTrue(messages("https://messages.google.com/web#x"))
        assertTrue(messages("HTTPS://Messages.Google.com/web/config"))
    }

    @Test fun otherPagesDontCount() {
        assertFalse(messages(null))
        assertFalse(messages(""))
        assertFalse(messages("https://messages.google.com/"))
        assertFalse(messages("https://messages.google.com"))
        assertFalse(messages("https://messages.google.com/webx"))
        assertFalse(messages("https://messages.google.com?continue=/web"))
        assertFalse(messages("https://messages.google.com.example.com/web/config"))
        assertFalse(messages("https://example.com/messages.google.com/web"))
        assertFalse(messages("http://messages.google.com/web/config"))
        assertFalse(messages("about:blank"))
    }

    // ---- Google refusing the pairing ---------------------------------------------

    @Test fun onlyGooglesRefusalsHaveTheirOwnText() {
        val check = GoogleSignIn.refusalText("attestation_required")
        val account = GoogleSignIn.refusalText("no_permission")
        assertTrue(check!!.contains("security check"))
        assertTrue(account!!.contains("account"))
        for (r in listOf("no_devices", "phone_not_responding", "wrong_emoji", "expired", "other", "", null))
            assertNull(GoogleSignIn.refusalText(r))
    }
}
