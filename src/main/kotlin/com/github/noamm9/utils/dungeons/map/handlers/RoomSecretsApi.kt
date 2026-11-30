package com.github.noamm9.utils.dungeons.map.handlers

import com.github.noamm9.NoammAddons.mc

/**
 * fork: lets another mod hand this map a teammate's secret count for a room, from its own socket, without patching the map.
 * engineerClient (Odin's room sync) and devonian (its party websocket) call [offer] by reflection, so only JDK types cross it
 * and nothing public here can be renamed without changing them too. Same rule as [com.github.noamm9.websocket.packets.S2CPacketRoomSecrets]:
 * a count only ever goes up.
 *
 * Room names differ a little between the mods' room lists (devonian puts zero-width spaces inside some names, Odin writes
 * "Criss-Cross", and five rooms are called something else), so a name is compared without spaces, hyphens and zero-width
 * characters, and through [ALIASES].
 */
object RoomSecretsApi {
    private val NOISE = Regex("[\u200b\\s-]")
    private fun norm(s: String) = NOISE.replace(s, "").lowercase()

    /** devonian's name -> this map's name(s), for the rooms the two lists name differently. "Blaze" is the one room under either of two names here. */
    private val ALIASES = mapOf(
        "silverssword" to listOf("silversword"),
        "pillars" to listOf("rarepillars"),
        "minirailtrack" to listOf("railtrack"),
        "blaze" to listOf("higherblaze", "lowerblaze"),
    )

    /** Raises the found-secrets count of the room called [room] to [secrets], on the client thread (it is called from socket threads). */
    @JvmStatic
    fun offer(room: String, secrets: Int) {
        if (secrets <= 0) return
        val key = norm(room)
        val wanted = setOf(key) + ALIASES[key].orEmpty()
        mc.execute {
            for ((name, unique) in DungeonScanner.uniqueRooms.entries.toList()) {
                if (norm(name) in wanted && unique.foundSecrets < secrets) unique.foundSecrets = secrets
            }
        }
    }
}
