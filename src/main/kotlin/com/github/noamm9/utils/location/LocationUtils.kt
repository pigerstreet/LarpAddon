package com.github.noamm9.utils.location

import com.github.noamm9.NoammAddons
import com.github.noamm9.event.EventBus
import com.github.noamm9.event.impl.*
import com.github.noamm9.event.priority.EventPriority
import com.github.noamm9.features.Shortcuts
import com.github.noamm9.features.impl.dev.WebSocketFeature
import com.github.noamm9.init.types.ISelfInit
import com.github.noamm9.mixin.IServerboundMovePlayerPacket
import com.github.noamm9.utils.*
import com.github.noamm9.utils.ChatUtils.removeFormatting
import com.github.noamm9.utils.MathUtils.aabb
import com.github.noamm9.utils.dungeons.DungeonListener
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket
import net.minecraft.network.protocol.common.custom.BrandPayload
import net.minecraft.network.protocol.game.*
import net.minecraft.network.protocol.login.ClientboundLoginFinishedPacket
import kotlin.jvm.optionals.getOrNull

object LocationUtils: ISelfInit, Shortcuts {
    /// fork: `PacketEvent.Received`/`Sent` are posted from the network thread, so `onHypixel` is written there
    /// while the render and tick threads read it; `dungeonFloorNumber`, `inBoss`, `P3Section` and `F7Phase` are
    /// the same shape (`Sent` writes them at 20 Hz off the client thread). Volatile is the whole fix - the
    /// values, and therefore every gate that reads them, are unchanged; only a stale read is no longer possible.
    @JvmField @Volatile var onHypixel = false

    @JvmField var inSkyblock = false
    @JvmField var world: WorldType? = null
    @JvmField var serverId: String? = null
    @JvmField var profileId: String? = null

    inline val inDungeon get() = world == WorldType.Catacombs
    @JvmField var dungeonFloor: String? = null
    @JvmField @Volatile var dungeonFloorNumber: Int? = null
    @JvmStatic val isMasterMode get() = dungeonFloor?.startsWith("M") == true

    @JvmField @Volatile var inBoss = false
    @JvmField @Volatile var P3Section: Int? = null
    @JvmField @Volatile var F7Phase: Int? = null

    override fun init() {
        EventBus.register<PacketEvent.Received>(EventPriority.HIGHEST) {
            if (event.packet is ClientboundCustomPayloadPacket) {
                val payload = event.packet.payload() as? BrandPayload ?: return@register
                onHypixel = payload.brand().lowercase().contains("hypixel")
            }
            else if (event.packet is ClientboundLoginFinishedPacket) onHypixel = false
        }

        EventBus.register<MainThreadPacketReceivedEvent.Post>(EventPriority.HIGHEST) {
            if ("dev" in NoammAddons.debugFlags) return@register setDevModeValues()
            if (! onHypixel) return@register

            if (event.packet is ClientboundSetDefaultSpawnPositionPacket) {
                world = WorldType.entries.find { it.spawnPos == event.packet.respawnData().pos() }
                ChatUtils.debug("spawnpos", "World Spawn: " + event.packet.respawnData().pos())
            }
            else if (event.packet is ClientboundSetPlayerTeamPacket) {
                /// fork: hypixel draws its sidebar with teams, so this arrives many times a second in
                /// every lobby and every dungeon, and it flattened both components to strings, joined
                /// and stripped them and ran the lobby regex over the result every single time - to
                /// reassign a server id it already had. Neither answer can change once it is known:
                /// `serverId` belongs to the server and `dungeonFloor` only goes back to null on a world
                /// change, which resets both. (Not `inDungeon`: that now comes from the spawn position and
                /// is true before the floor line arrives, so stopping on it would skip the floor.)
                /// A blank capture does not count as known, because the
                /// group is `\w{0,6}` and so also matches nothing - the id can come back empty before
                /// the scoreboard has finished rendering, and upstream leant on the next packet to
                /// correct that, so the regex keeps running until it produces something.
                val needServerId = serverId.isNullOrEmpty()
                if (! needServerId && dungeonFloor != null) return@register

                val prams = event.packet.parameters.getOrNull() ?: return@register
                /// fork: the dungeon line is matched on the stripped text, never on the raw join.
                /// This used to short-circuit on `raw.contains("Catacombs")` to skip the strip, on the
                /// assumption that a colour code cannot land inside the word. It can: the raw line then has
                /// no contiguous "Catacombs" while the stripped one still has "The Catacombs (", so the one
                /// packet carrying the dungeon line was dropped and `inDungeon` never came on - the map, the
                /// star-mob ESP, secrets, clear info and the score all went dark with it. A team packet is not
                /// frequent enough for the next one to put that right. Strip first, then test.
                val text = (prams.playerPrefix.string + prams.playerSuffix.string).removeFormatting()
                if (needServerId) lobbyRegex.find(text)?.groupValues?.get(1)?.let { serverId = it }

                if (dungeonFloor == null && text.contains("The Catacombs (") && ! text.contains("Queue")) {
                    dungeonFloor = text.substringAfter("(").substringBefore(")")
                    dungeonFloorNumber = dungeonFloor?.lastOrNull()?.digitToIntOrNull() ?: 0

                    WebSocketFeature.sendDungeonInfo()
                }
            }
            else if (event.packet is ClientboundSetObjectivePacket) {
                if (! inSkyblock) inSkyblock = event.packet.objectiveName == "SBScoreboard"
            }
        }

        EventBus.register<PacketEvent.Sent>(EventPriority.HIGH) {
            if (event.packet !is ServerboundMovePlayerPacket) return@register
            if (! event.packet.hasPosition()) return@register
            val packet = event.packet as IServerboundMovePlayerPacket

            inBoss = isInBossRoom(packet.x, packet.y, packet.z)
            if (inBoss && DungeonListener.bossEntryTime == null) {
                DungeonListener.bossEntryTime = DungeonListener.DualTime(DungeonListener.currentTime)
                EventBus.post(DungeonEvent.BossEnterEvent)
            }
            F7Phase = getPhase(packet.y)
            P3Section = findP3Section(packet.x, packet.y, packet.z)
        }

        EventBus.register<ChatMessageEvent>(EventPriority.HIGHEST) {
            profileIdRegex.matchEntire(event.unformattedText)?.let {
                profileId = it.groupValues[1]
            }
        }

        EventBus.register<WorldChangeEvent>(EventPriority.HIGH) { reset() }
    }

    private fun reset() {
        inSkyblock = false
        dungeonFloor = null
        dungeonFloorNumber = null
        inBoss = false
        P3Section = null
        F7Phase = null
        world = null
        serverId = null
    }

    private fun setDevModeValues() {
        if (mc.level == null || mc.player == null) return
        onHypixel = true
        world = WorldType.Catacombs
        inSkyblock = true
        dungeonFloor = "M7"
        dungeonFloorNumber = 7
        F7Phase = getPhase(player.y)
        P3Section = findP3Section(player.x, player.y, player.z)
        inBoss = isInBossRoom(player.x, player.y, player.z)
    }

    fun getPhase(y: Double): Int? {
        if (dungeonFloorNumber != 7 || ! inBoss) return null

        return when {
            y > 210 -> 1
            y > 155 -> 2
            y > 100 -> 3
            y > 45 -> 4
            else -> 5
        }
    }

    fun findP3Section(x: Double, y: Double, z: Double): Int? {
        if (F7Phase != 3) return null

        for (i in p3Sections.indices) {
            if (p3Sections[i].contains(x, y, z)) {
                return i + 1
            }
        }

        return null
    }

    fun isInBossRoom(x: Double, y: Double, z: Double): Boolean {
        val floor = dungeonFloorNumber?.takeIf { it in 1 .. 7 } ?: return false
        return bossRoomBounds[floor - 1].contains(x, y, z)
    }

    private val lobbyRegex = Regex("\\d\\d/\\d\\d/\\d\\d (\\w{0,6}) *")
    private val profileIdRegex = Regex("Profile ID: ([\\w-]+)")

    private val p3Sections = arrayOf(
        aabb(90, 158, 123, 111, 105, 32),
        aabb(16, 158, 122, 111, 105, 143),
        aabb(19, 158, 48, - 3, 106, 142),
        aabb(91, 158, 50, - 3, 106, 30)
    )

    private val bossRoomBounds = arrayOf(
        aabb(- 14, 55, 49, - 72, 146, - 40),
        aabb(- 40, 99, - 40, 24, 54, 59),
        aabb(- 40, 118, - 40, 42, 64, 37),
        aabb(- 40, 112, - 40, 50, 53, 47),
        aabb(- 40, 112, - 8, 50, 53, 118),
        aabb(- 40, 51, - 8, 22, 110, 134),
        aabb(- 8, 0, - 8, 134, 254, 147)
    )
}