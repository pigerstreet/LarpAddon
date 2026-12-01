package com.github.noamm9.features.impl.dungeon

import com.github.noamm9.compat.Enderman
import com.github.noamm9.config.types.ToggleSetting
import com.github.noamm9.event.impl.EntityUnloadEvent
import com.github.noamm9.event.impl.MainThreadPacketReceivedEvent
import com.github.noamm9.event.impl.WorldChangeEvent
import com.github.noamm9.features.Feature
import com.github.noamm9.init.DataDownloader
import com.github.noamm9.streamer.StreamerMode
import com.github.noamm9.utils.location.LocationUtils
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.monster.Giant
import java.util.concurrent.ConcurrentHashMap

object HiddenMobs: Feature("Reveals invisible mobs in dungeons.") {
    private val watcherMobs by lazy { DataDownloader.loadJson<List<String>>("watcherMobsNames.json") ?: emptyList() }

    private val showFels by ToggleSetting("Show Fels", true)
    private val showSa by ToggleSetting("Show Shadow Assassins", true)
    private val showStealthy by ToggleSetting("Show Stealthy", true)

    /// fork: stream mode. The entities this feature un-hid, so the render gate can hide them again without
    /// writing the setting or the entity flag back. Concurrent: written on the client thread, read on the
    /// render thread and EntityCulling's cull thread.
    private val revealed: MutableSet<Entity> = ConcurrentHashMap.newKeySet()

    override fun init() {
        register<MainThreadPacketReceivedEvent.Post> {
            if (! showFels.value && ! showSa.value && ! showStealthy.value) return@register
            if (! LocationUtils.inDungeon) return@register
            val packet = event.packet as? ClientboundSetEntityDataPacket ?: return@register
            val entity = level.getEntity(packet.id)?.takeIf { it.isInvisible } ?: return@register
            val name = entity.displayName.string.trim()

            val isFel = entity is Enderman && showFels.value && name == "Dinnerbone"
            val isSA = entity is AbstractClientPlayer && showSa.value && name.contains("Shadow Assassin")
            val isWatcherMob = entity is AbstractClientPlayer && showStealthy.value && watcherMobs.any { name == it }
            val isGiant = entity is Giant && showStealthy.value && ! entity.getItemBySlot(EquipmentSlot.FEET).isEmpty

            if (! (isFel || isSA || isWatcherMob || isGiant)) return@register
            revealed += entity
            entity.isInvisible = false
        }

        register<EntityUnloadEvent> { revealed.remove(event.entity) }
        register<WorldChangeEvent> { revealed.clear() }
    }

    /// fork: stream mode. Turning the feature off must also put back the mobs it revealed, or they would stay visible
    /// to a stream with nothing left hiding them; the set never outlives its effect.
    override fun onDisable() {
        super.onDisable()
        revealed.forEach { it.isInvisible = true }
        revealed.clear()
    }

    /// fork: stream mode. Called from MixinEntity#isInvisible (render thread and EntityCulling's cull thread).
    /// Deliberately independent of `enabled`, so a mob revealed before the feature was turned off stays hidden.
    @JvmStatic
    fun isStreamerHidden(entity: Entity): Boolean = StreamerMode.active && entity in revealed
}
