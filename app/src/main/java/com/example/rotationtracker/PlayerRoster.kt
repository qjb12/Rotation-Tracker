package com.example.rotationtracker

/** One person on this phone. [colorSlot] stays theirs for good: color follows the player. */
data class Player(val id: Int, val name: String, val colorSlot: Int) {
    /** First character of the name, for the avatar. */
    val initial: String
        get() = if (name.isEmpty()) "?" else String(Character.toChars(name.codePointAt(0))).uppercase()
}

/**
 * Everyone set up on this phone, and who's recording right now. Immutable plain Kotlin
 * so it's unit-testable on the JVM; [Players] is what persists it. Ids are never
 * reused, since each one names a folder of swings.
 */
data class PlayerRoster(val players: List<Player>, val activeId: Int, val nextId: Int) {

    val active: Player get() = players.first { it.id == activeId }
    val isFull: Boolean get() = players.size >= MAX_PLAYERS

    fun withActive(id: Int): PlayerRoster = if (players.any { it.id == id }) copy(activeId = id) else this

    /** Adds a player and makes them active: adding someone means they're about to record. */
    fun added(name: String): PlayerRoster {
        val slot = (0 until MAX_PLAYERS).first { slot -> players.none { it.colorSlot == slot } }
        val player = Player(nextId, cleanName(name), slot)
        return copy(players = players + player, activeId = player.id, nextId = nextId + 1)
    }

    fun renamed(id: Int, name: String): PlayerRoster =
        copy(players = players.map { if (it.id == id) it.copy(name = cleanName(name)) else it })

    /** Removes a player; if they were active, the first remaining player takes over. */
    fun removed(id: Int): PlayerRoster {
        val remaining = players.filterNot { it.id == id }
        return copy(players = remaining, activeId = if (activeId == id) remaining.first().id else activeId)
    }

    /** Why [name] can't be used, or null if it can. [exceptId] is the player being renamed. */
    fun nameProblem(name: String, exceptId: Int? = null): String? {
        val clean = cleanName(name)
        return when {
            clean.isEmpty() -> "Enter a name"
            clean.length > MAX_NAME_LENGTH -> "Keep it to $MAX_NAME_LENGTH characters"
            players.any { it.id != exceptId && it.name.equals(clean, ignoreCase = true) } -> "$clean is already a player"
            else -> null
        }
    }

    /** One header line, then one line per player. The name goes last, so it can hold commas. */
    fun encode(): String = buildString {
        append(activeId).append(',').append(nextId).append('\n')
        players.forEach { append(it.id).append(',').append(it.colorSlot).append(',').append(it.name).append('\n') }
    }

    companion object {
        /** One validated chart color each; see player_1..6 in colors.xml. */
        const val MAX_PLAYERS = 6
        const val MAX_NAME_LENGTH = 16

        fun starting(): PlayerRoster = PlayerRoster(listOf(Player(1, "Player 1", 0)), activeId = 1, nextId = 2)

        fun decode(text: String): PlayerRoster? {
            val lines = text.lines().filter { it.isNotEmpty() }
            val header = lines.firstOrNull()?.split(',') ?: return null
            val activeId = header.getOrNull(0)?.toIntOrNull() ?: return null
            val nextId = header.getOrNull(1)?.toIntOrNull() ?: return null
            val players = lines.drop(1).mapNotNull { line ->
                val parts = line.split(',', limit = 3)
                val id = parts.getOrNull(0)?.toIntOrNull()
                val slot = parts.getOrNull(1)?.toIntOrNull()
                val name = parts.getOrNull(2)
                if (id == null || slot == null || name == null) null else Player(id, name, slot)
            }
            if (players.isEmpty()) return null
            return PlayerRoster(players, if (players.any { it.id == activeId }) activeId else players.first().id, nextId)
        }

        private fun cleanName(name: String) = name.replace(Regex("\\s+"), " ").trim()
    }
}
