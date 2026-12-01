package com.github.noamm9.features.impl.dungeon

import com.github.noamm9.NoammAddons.logger
import com.github.noamm9.compat.Enderman
import com.github.noamm9.config.types.ColorSetting
import com.github.noamm9.config.types.DropdownSetting
import com.github.noamm9.config.types.ToggleSetting
import com.github.noamm9.event.impl.*
import com.github.noamm9.features.Feature
import com.github.noamm9.interfaces.IGlowingEntity
import com.github.noamm9.utils.ColorUtils.withAlpha
import com.github.noamm9.init.DataDownloader
import com.github.noamm9.utils.ChatUtils.formattedText
import com.github.noamm9.utils.ChatUtils.removeFormatting
import com.github.noamm9.utils.dungeons.map.core.RoomState
import com.github.noamm9.utils.dungeons.map.core.UniqueRoom
import com.github.noamm9.utils.dungeons.map.utils.ScanUtils
import com.github.noamm9.utils.equalsOneOf
import com.github.noamm9.utils.location.LocationUtils
import com.github.noamm9.utils.location.LocationUtils.inBoss
import com.github.noamm9.utils.render.RenderHelper.renderBoundingBox
import com.github.noamm9.utils.render.world.Render3D.renderBoxBounds
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket
import net.minecraft.world.entity.*
import net.minecraft.world.entity.ambient.Bat
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import java.awt.Color
import java.util.concurrent.*

object StarMobESP: Feature(
    "Highlights all starred mobs in a dungeon.",
    //#if LEGIT name = "Star Mob Highlight",
    jsonName = "Star Mob ESP"
) {
    private val spawnDetection by ToggleSetting("Spawn Detection", false).apply {
        val lines = buildList {
            add("Highlights mobs the moment they spawn on a known starred mob spawn spot.")
            add("this result in a way faster starred mob detection fully getting the all of the mobs without even fully entering the room")
            add("&eHowever this comes at a cost, non starred mob spawning on a starred mob spot stays highlighted until its nametag loads and corrects it.")
        }

        withDescription(lines.joinToString("\n"))
        section("Settings")
    }
    private val espBats by ToggleSetting("Highlight Bats", true).withDescription("Highlights Bats in Dungeons.")
    private val espFels by ToggleSetting("Highlight Fels", false).withDescription("Highlights Fels, even when they are invisible.")

    private val starMobColor by ColorSetting("Star Mob Color", Color.YELLOW, false).section("General Colors").withDescription("Default color for all Starred mobs.")
    private val batColor by ColorSetting("Bat Color", Color.GREEN, false).withDescription("The color used for highlighted bats.").showIf { espBats.value }
    private val felColor by ColorSetting("Fel Color", Color.PINK, false).withDescription("The color used for fels, starred or not.")

    /// fork: OdinClient's way of drawing these. A glow only exists while Minecraft is drawing the entity, so
    /// render distance, EntityCulling and every other renderer that skips a mob took its highlight with it.
    /// This draws a box straight from the mobs this feature already tracks, every frame, through walls.
    private val boxEsp by ToggleSetting("Box ESP", true).section("Render").withDescription("Draws boxes from the tracked mobs directly, so they show through walls at any distance. Off uses glow.")
    private val boxStyle by DropdownSetting("Box Style", 0, listOf("Outline", "Fill", "Filled Outline")).showIf { boxEsp.value }

    /// upstream 383abb19: only the dungeon bat health values, so spirit sceptre bats are not highlighted
    private val fakeMiniRooms = setOf("Duncan", "Balcony", "Wizard", "Pit", "Waterfall", "Atlas", "Chambers", "Layers", "Perch", "Golden Oasis") // thanks clear sim
    private val batHealths = setOf(100f, 200f, 400f, 800f)

    private const val DECOY_TEXTURE = "ewogICJ0aW1lc3RhbXAiIDogMTU5NTAxMjc4ODI0MywKICAicHJvZmlsZUlkIiA6ICI4MmM2MDZjNWM2NTI0Yjc5OGI5MWExMmQzYTYxNjk3NyIsCiAgInByb2ZpbGVOYW1lIiA6ICJOb3ROb3RvcmlvdXNOZW1vIiwKICAic2lnbmF0dXJlUmVxdWlyZWQiIDogdHJ1ZSwKICAidGV4dHVyZXMiIDogewogICAgIlNLSU4iIDogewogICAgICAidXJsIiA6ICJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlL2RiZmUwOThjNzM2NmZmYWJhYzQ4ZjdkNDY1MDI3MjEyZjZhNzdlZGQ3M2FjYWZjYWQyYzA4NzVmMTFhMDMxYjIiCiAgICB9CiAgfQp9"
    private const val SKELETOR_PRIME_TEXTURE = "ewogICJ0aW1lc3RhbXAiIDogMTYwMDc3NTY0NTk5OSwKICAicHJvZmlsZUlkIiA6ICJiZWNkZGIyOGEyYzg0OWI0YTliMDkyMmE1ODA1MTQyMCIsCiAgInByb2ZpbGVOYW1lIiA6ICJTdFR2IiwKICAic2lnbmF0dXJlUmVxdWlyZWQiIDogdHJ1ZSwKICAidGV4dHVyZXMiIDogewogICAgIlNLSU4iIDogewogICAgICAidXJsIiA6ICJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlLzFiZDNhNGY4ZTIyZGIxNWU0ODZhY2FjNWQ0NTZmZjM1ZjM0ZWQ5YWI1YzY0ZWVjMDU3YWZkMjg2NmQ1NTk0MDEiCiAgICB9CiAgfQp9"

    private val starMobs = HashSet<Int>()
    private val checked = HashSet<Int>()

    private val spotMobs = HashSet<Int>()
    private val notStarred = HashSet<Int>()

    // huge thanks to predever (owner of clear.predever.com dungeon sim) for all the spawn locations
    private val mobSpawns by lazy {
        runCatching { DataDownloader.loadJson<Map<String, List<PackData>>>("mobSpawns.jsonc") ?: emptyMap() }.onFailure {
            logger.error("Failed to load mob spawns", it)
        }.getOrDefault(emptyMap())
    }

    private val roomSpawns = ConcurrentHashMap<UniqueRoom, List<Spot>>()

    override fun init() {
        register<DungeonEvent.RoomEvent.RotationFound> {
            val packs = mobSpawns[event.room.name] ?: return@register
            roomSpawns[event.room] = packs.flatMap { data ->
                val pack = Pack(data.count)
                data.spots.map {
                    val (x, y, z) = it.split(",").map(String::toInt)
                    val roomPos = ScanUtils.getRealCoord(BlockPos(x, y, z), event.corner, 360 - event.rotation)
                    Spot(roomPos, pack)
                }
            }

            if (spawnDetection.value) level.entitiesForRendering().forEach(::checkSpawnSpot)
        }

        register<MainThreadPacketReceivedEvent.Post> {
            if (! LocationUtils.inDungeon || inBoss) return@register

            if (spawnDetection.value && event.packet is ClientboundAddEntityPacket) {
                level.getEntity(event.packet.id)?.let(::checkSpawnSpot)
                return@register
            }

            if (event.packet !is ClientboundSetEntityDataPacket) return@register
            val entity = level.getEntity(event.packet.id) ?: return@register

            if (entity is ArmorStand) {
                val name = entity.customName?.formattedText ?: return@register
                if (! name.endsWith("§c❤")) return@register
                if (name.contains("✯")) checkStarMob(entity, name)
                else checkUnstarredMob(entity, name)
            }
            else if (entity is Player) {
                val name = mc.connection?.getPlayerInfo(entity.uuid)?.profile?.name ?: return@register
                if (! name.equalsOneOf("Shadow Assassin", "Lost Adventurer", "Diamond Guy", "King Midas")) return@register
                val roomName = ScanUtils.getRoomFromPos(entity.position())?.name ?: return@register
                if (roomName in fakeMiniRooms) return@register
                if (roomName == "Stairs" && entity.y > 80) return@register

                starMobs.add(entity.id)
            }
        }

        register<EntityUnloadEvent> {
            if (! LocationUtils.inDungeon || inBoss) return@register
            starMobs.remove(event.entity.id)
            checked.remove(event.entity.id)
            notStarred.remove(event.entity.id)
            spotMobs.remove(event.entity.id)
        }

        register<WorldChangeEvent> {
            starMobs.clear()
            checked.clear()
            roomSpawns.clear()
            spotMobs.clear()
            notStarred.clear()
        }

        register<CheckEntityGlowEvent> {
            if (! LocationUtils.inDungeon || inBoss) return@register

            event.color = if (event.entity.id in starMobs) starColor(event.entity) else getColor(event.entity) ?: return@register

            /// fork: with Box ESP on the box below is the highlight, so the glow is still answered - which keeps
            /// EntityCulling from culling the mob and freezing its movement - but cancelled, the same way Box3D
            /// does it: the render thread then draws no outline, and Box3D, which skips cancelled events, draws
            /// no second box. Its flag is cleared in case Box3D lit it before Box ESP was switched on.
            if (boxEsp.value) {
                (event.entity as IGlowingEntity).`noammaddons$isGlowing`(false)
                event.isCanceled = true
            }
        }

        register<RenderWorldEvent> {
            if (! boxEsp.value || ! LocationUtils.inDungeon || inBoss) return@register
            val outline = boxStyle.value.equalsOneOf(0, 2)
            val fill = boxStyle.value.equalsOneOf(1, 2)

            fun draw(entity: Entity, color: Color) {
                if (! entity.isAlive) return
                event.ctx.renderBoxBounds(entity.renderBoundingBox, color, color.withAlpha(60), outline, fill, phase = true, lineWidth = 2.0)
            }

            for (id in starMobs) level.getEntity(id)?.let { draw(it, starColor(it)) }
            // fork: a starred fel is in starMobs and matches getColor too, so it was drawn twice - with Box Style
            // "Fill" the 60-alpha fill blended twice and came out denser than every other box
            if (espBats.value || espFels.value) for (entity in level.entitiesForRendering()) {
                if (entity.id in starMobs) continue
                getColor(entity)?.let { draw(entity, it) }
            }
        }
    }

    /// upstream fd87a324: a starred fel is drawn in the Fel Color instead of the star mob color.
    private fun starColor(entity: Entity): Color = if (entity is Enderman) felColor.value else starMobColor.value

    private fun getColor(entity: Entity): Color? {
        if (entity is Bat) return if (espBats.value && ! entity.isInvisible && ! entity.isPassenger && entity.maxHealth in batHealths) batColor.value else null
        if (entity is Enderman) return if (espFels.value && entity.customName?.string == "Dinnerbone") felColor.value else null
        return null
    }

    private fun checkStarMob(armorStand: Entity, name: String) {
        /// fork: a nametag used to be marked checked before its mob was looked for, so if the mob hadn't
        /// loaded yet on that first metadata packet the nametag was never looked at again. It is only
        /// recorded once a mob has actually been found, so the next health update retries it.
        if (armorStand.id in checked) return
        val id = getMobId(armorStand, name)

        val mob = armorStand.level().getEntity(id)
        if (mob !is ArmorStand && (id !in starMobs || id in spotMobs) && mob != null) {
            spotMobs.remove(id)
            starMobs.add(id)
            checked.add(armorStand.id)
            return
        }

        /// fork: nametag stands are markers, whose hitbox is `EntityDimensions.fixed(0, 0)`, so shifting it
        /// down a block searched a single point - a mob that had moved since its nametag last updated was
        /// missed. The box now reaches from the nametag two blocks down, which still contains that point.
        val possibleEntities = armorStand.level().getEntities(
            armorStand, armorStand.boundingBox.expandTowards(0.0, - 2.0, 0.0)
        ) { it !is ArmorStand && it !is ExperienceOrb }

        possibleEntities.find {
            ! starMobs.contains(it.id) && when (it) {
                is Player -> ! it.isInvisible && it.uuid.version() == 2 && it != player
                is WitherBoss -> false
                is AbstractArrow -> false
                else -> true
            }
        }?.let {
            starMobs.add(it.id)
            checked.add(armorStand.id)
        }
    }

    private fun checkUnstarredMob(armorStand: Entity, name: String) {
        if (! checked.add(armorStand.id)) return
        val id = getMobId(armorStand, name)
        val mob = armorStand.level().getEntity(id)
        if (mob == null || mob is ArmorStand) return

        notStarred.add(id)
        if (spotMobs.remove(id)) starMobs.remove(id)
    }

    private fun checkSpawnSpot(entity: Entity) {
        if (! spawnDetection.value) return
        if (entity is Bat || entity is ArmorStand) return
        if (entity is Player && entity.uuid.version() != 2) return
        if (entity !is Mob && entity !is Player) return
        if (entity.id in starMobs || entity.id in notStarred) return
        if (excludeEntity(entity)) return
        val room = ScanUtils.getRoomFromPos(entity.position()) ?: return
        if (room.mainRoom.state.ordinal <= RoomState.CLEARED.ordinal) return
        val spots = roomSpawns[room] ?: return

        val pos = entity.blockPosition()
        val spot = spots.minByOrNull { it.pos.distSqr(pos) } ?: return
        if (spot.pos.distSqr(pos) > 2) return
        if (entity.id !in spot.pack.mobs && spot.pack.mobs.size >= spot.pack.count) return
        spot.pack.mobs.add(entity.id)
        starMobs.add(entity.id)
        spotMobs.add(entity.id)
    }

    fun excludeEntity(entity: Entity): Boolean {
        if (entity !is Player) return false
        val name = entity.gameProfile.name
        val skin = entity.gameProfile.properties["textures"].firstOrNull()?.value

        // not a typo just the name has a space. thx hypixel
        if (name == "Decoy " && skin == DECOY_TEXTURE) return true
        if (name == "Skeletor Prime" && skin == SKELETOR_PRIME_TEXTURE) return true

        return false
    }

    private fun getMobId(armorStand: Entity, name: String): Int {
        // withermancers are always -3 to real entity the -1 and -2 are the wither skulls that they shoot
        val offset = if (name.removeFormatting().uppercase().contains("WITHERMANCER")) 3 else 1
        return armorStand.id - offset
    }

    private data class Spot(val pos: BlockPos, val pack: Pack)
    private class Pack(val count: Int) {
        val mobs = HashSet<Int>()
    }

    private data class PackData(val count: Int, val spots: List<String>)
}