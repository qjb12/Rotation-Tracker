package com.example.rotationtracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerRosterTest {

    @Test
    fun `a new player becomes active with the next free color`() {
        val roster = PlayerRoster.starting().added("Sam")

        assertEquals("Sam", roster.active.name)
        assertEquals(1, roster.active.colorSlot)
    }

    @Test
    fun `everyone keeps their color and id when someone is removed`() {
        val roster = PlayerRoster.starting().added("Sam").added("Alex")
        val alex = roster.active

        val after = roster.removed(roster.players[1].id)

        assertEquals(alex, after.players.last())
        // The freed color goes to the next player, but the id doesn't: it named Sam's swings.
        val next = after.added("Jo").active
        assertEquals(1, next.colorSlot)
        assertTrue(next.id > alex.id)
    }

    @Test
    fun `removing the active player hands over to the first remaining`() {
        val roster = PlayerRoster.starting().added("Sam")

        assertEquals("Player 1", roster.removed(roster.activeId).active.name)
    }

    @Test
    fun `removing someone else leaves the active player alone`() {
        val roster = PlayerRoster.starting().added("Sam")

        assertEquals("Sam", roster.removed(1).active.name)
    }

    @Test
    fun `fills up at one player per color`() {
        var roster = PlayerRoster.starting()
        repeat(PlayerRoster.MAX_PLAYERS - 1) { roster = roster.added("Player ${it + 2}") }

        assertTrue(roster.isFull)
        assertEquals((0 until PlayerRoster.MAX_PLAYERS).toList(), roster.players.map { it.colorSlot })
    }

    @Test
    fun `survives saving, even with a comma in a name`() {
        val roster = PlayerRoster.starting().added("Smith, Jo").added("Alex").withActive(2)

        assertEquals(roster, PlayerRoster.decode(roster.encode()))
    }

    @Test
    fun `unreadable saved data isn't a roster`() {
        assertNull(PlayerRoster.decode(""))
        assertNull(PlayerRoster.decode("nonsense"))
        assertNull(PlayerRoster.decode("1,2\n"))
    }

    @Test
    fun `a saved active id that's gone falls back to the first player`() {
        assertEquals(1, PlayerRoster.decode("9,3\n1,0,Sam\n")!!.activeId)
    }

    @Test
    fun `names are tidied and checked`() {
        val roster = PlayerRoster.starting().added("  Sam   Lee ")

        assertEquals("Sam Lee", roster.active.name)
        assertNotNull(roster.nameProblem("   "))
        assertNotNull(roster.nameProblem("sam lee"))
        assertNotNull(roster.nameProblem("a".repeat(PlayerRoster.MAX_NAME_LENGTH + 1)))
        assertNull(roster.nameProblem("Alex"))
    }

    @Test
    fun `renaming a player to their own name is fine`() {
        val roster = PlayerRoster.starting().added("Sam")

        assertNull(roster.nameProblem("SAM", exceptId = roster.activeId))
        assertEquals("Samuel", roster.renamed(roster.activeId, "Samuel").active.name)
    }

    @Test
    fun `the avatar shows the first character`() {
        assertEquals("S", Player(1, "sam", 0).initial)
    }
}
