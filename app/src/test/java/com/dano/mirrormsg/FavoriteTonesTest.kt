package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class FavoriteTonesTest {
    private val sounds = NotificationTones().installed(0xfea).select(3)
    private val a = ToneChat("app-a", "1", "Shared name")
    private val b = ToneChat("app-b", "2", "Alias")
    private val c = ToneChat("app-b", "1", "Shared name")
    private val linked = ToneFavorite(listOf(a, b)).choose(8, sounds)
    private val favorites = FavoriteTones().edit(0, linked)!!

    @Test fun matchByAppAndThreadOnly() {
        assertEquals(1, favorites.people.size)
        assertEquals(8, favorites.resolve(sounds, "app-a", "1").active)
        assertEquals(8, favorites.resolve(sounds, "app-b", "2").active)
        assertSame(sounds, favorites.resolve(sounds, "app-b", "1"))
        val both = favorites.edit(1, ToneFavorite(listOf(c)).choose(6, sounds))!!
        assertEquals(6, both.resolve(sounds, "app-b", "1").active)
        assertEquals(3, sounds.active)
    }

    @Test fun fivePeopleAcrossAllAppsAndEditingAtCapacity() {
        var full = favorites
        for (n in 1..4) {
            full = full.edit(n, ToneFavorite(listOf(a.copy(serviceId = "other-$n"))))!!
        }
        assertEquals(5, full.people.size)
        assertNull(full.edit(5, ToneFavorite(listOf(c))))
        val changed = full.edit(0, linked.copy(chats = listOf(a, b, c)))!!
        assertEquals(8, changed.resolve(sounds, "app-b", "1").active)
        val removed = changed.edit(0, null)!!
        assertSame(sounds, removed.resolve(sounds, "app-b", "1"))
        assertEquals(5, removed.edit(4, linked)!!.people.size)
    }

    @Test fun duplicateOrInvalidLinksCannotStealAnotherPersonsTone() {
        assertNull(favorites.edit(1, ToneFavorite(listOf(a.copy(name = "Renamed")))))
        assertNull(favorites.edit(0, ToneFavorite(listOf(a, a))))
        assertNull(favorites.edit(1, ToneFavorite(emptyList())))
        assertNull(favorites.edit(1, ToneFavorite(listOf(a.copy(convoId = "")))))
        assertNull(favorites.edit(2, linked))
        assertNull(favorites.edit(1, null))
    }

    @Test fun offWinsAndDefaultFollowsChanges() {
        val off = sounds.select(0)
        assertSame(off, favorites.resolve(off, "app-a", "1"))
        assertEquals(8, favorites.resolve(off.select(5), "app-a", "1").active)
        val follow = favorites.edit(0, linked.choose(0, sounds))!!
        val other = sounds.select(6)
        assertSame(other, follow.resolve(other, "app-a", "1"))
    }

    @Test fun removingSeasonalTonesRestoresEachPersonsOwnChoice() {
        val seasonal = linked.choose(11, sounds).choose(10, sounds)
        val other = ToneFavorite(listOf(c)).choose(10, sounds)
        val winter = favorites.edit(0, seasonal)!!.edit(1, other)!!
        assertEquals(10, winter.resolve(sounds, "app-b", "2").active)
        val january = sounds.installed(0x3ea)
        val current = winter.installed(january)
        assertEquals(8, current.resolve(january, "app-b", "2").active)
        assertSame(january, current.resolve(january, "app-b", "1"))
        assertEquals(current, current.installed(sounds))
        assertSame(sounds, current.installed(NotificationTones()).resolve(sounds, "app-a", "1"))
    }

    @Test fun disconnectOnlyClearsThatAppAndReclaimsEmptySlots() {
        val both = favorites.edit(1, ToneFavorite(listOf(c)))!!
        val remaining = both.withoutService("app-b")
        assertEquals(listOf(linked.copy(chats = listOf(a))), remaining.people)
        assertEquals(8, remaining.resolve(sounds, "app-a", "1").active)
        assertSame(sounds, remaining.resolve(sounds, "app-b", "2"))
        assertEquals(FavoriteTones(), remaining.withoutService("app-a"))
    }
}
