package com.github.noamm9.features.impl.misc

import com.mojang.blaze3d.platform.InputConstants
//#if CHEAT

import com.github.noamm9.config.types.DropdownSetting
import com.github.noamm9.config.types.KeybindSetting
import com.github.noamm9.config.types.SliderSetting
import com.github.noamm9.event.impl.PacketEvent
import com.github.noamm9.event.impl.RenderWorldEvent
import com.github.noamm9.event.impl.TickEvent
import com.github.noamm9.event.impl.WorldChangeEvent
import com.github.noamm9.features.Feature
import com.github.noamm9.streamer.StreamerMode
import com.github.noamm9.utils.ColorUtils.withAlpha
import com.github.noamm9.utils.render.world.Render3D.renderBox
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket
import net.minecraft.network.protocol.game.ServerboundInteractPacket
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import java.awt.Color
import java.util.concurrent.*

object PvpBlink: Feature("Desyncs your connection to eat knockback or spoof position.") {
    private val mode by DropdownSetting("Mode", 0, listOf("Manual", "Auto", "Pulse")).withDescription("Manual: Hold key. Auto: On Velocity. Pulse: Every 0.3s.")
    private val blinkDuration by SliderSetting("Blink Duration", 300.0, 50.0, 1000.0, 50.0).withDescription("How long to desync (ms).")
    private val key by KeybindSetting("Blink Key", InputConstants.KEY_P).hideIf { mode.value == 1 }

    /// fork: `PacketEvent.Sent` runs on the network thread and writes all of this, while `RenderWorldEvent`
    /// reads it on the render thread (the box is drawn from these coordinates) and the start-of-tick handler
    /// calls `stopBlink()` on the client thread. The flags, the start time and the spoofed position are
    /// volatile so neither thread can miss the other's write; a `double` pair read while the network thread
    /// updates it is what a box in the ground would look like.
    @Volatile private var isBlinking = false
    @Volatile private var isFlushing = false
    @Volatile private var blinkStartTime = 0L
    private val sentQueue = ConcurrentLinkedQueue<Packet<*>>()

    private object ServerPlayer {
        @Volatile var x = 0.0
        @Volatile var y = 0.0
        @Volatile var z = 0.0
        @Volatile var yaw = 0f
        @Volatile var pitch = 0f
    }

    override fun init() {
        register<PacketEvent.Received> {
            if (mc.singleplayerServer != null) return@register
            if (mc.player == null) return@register
            if (mode.value == 1 && event.packet is ClientboundSetEntityMotionPacket) {
                if (event.packet.id == player.id) startBlink()
            }
        }

        register<PacketEvent.Sent> {
            if (mc.singleplayerServer != null) return@register
            if (isFlushing) return@register

            val packet = event.packet

            if (isBlinking) {
                if (packet is ServerboundInteractPacket) {
                    stopBlink()
                    return@register
                }

                sentQueue.add(packet)
                event.isCanceled = true
            }

            if (packet is ServerboundMovePlayerPacket && ! isBlinking) {
                val now = System.currentTimeMillis()
                val shouldStart = when (mode.value) {
                    0 -> key.isDown()
                    2 -> key.isDown() && (now - blinkStartTime > (blinkDuration.value + 100))
                    else -> false
                }
                if (shouldStart) startBlink()
            }

            if (packet is ServerboundMovePlayerPacket && ! event.isCanceled) {
                if (packet.hasPosition()) {
                    ServerPlayer.x = packet.getX(ServerPlayer.x)
                    ServerPlayer.y = packet.getY(ServerPlayer.y)
                    ServerPlayer.z = packet.getZ(ServerPlayer.z)
                }
                if (packet.hasRotation()) {
                    ServerPlayer.yaw = packet.getYRot(ServerPlayer.yaw)
                    ServerPlayer.pitch = packet.getXRot(ServerPlayer.pitch)
                }
            }
        }

        register<RenderWorldEvent> {
            if (mc.singleplayerServer != null) return@register
            if (isBlinking) StreamerMode.divert {
                event.ctx.renderBox(ServerPlayer.x, ServerPlayer.y, ServerPlayer.z, 0.6, 1.8, Color.RED.withAlpha(100))
            }
        }

        register<TickEvent.Start> {
            if (mc.singleplayerServer != null) return@register
            if (mode.value != 0) {
                if (isBlinking && System.currentTimeMillis() - blinkStartTime > blinkDuration.value.toLong()) {
                    stopBlink()
                }
            }
            else if (! key.isDown()) stopBlink()
        }

        register<WorldChangeEvent> {
            isBlinking = false
            sentQueue.clear()
        }
    }

    private fun startBlink() {
        if (isBlinking || isFlushing) return
        blinkStartTime = System.currentTimeMillis()
        isBlinking = true
    }

    private fun stopBlink() {
        // fork: the netty-thread interact path and the client tick can both get here; without claiming the stop both
        // drained sentQueue at once (arbitrary packet order, isFlushing cleared mid-drain)
        synchronized(this) {
            if (! isBlinking) return
            isBlinking = false

            isFlushing = true
            try {
                while (sentQueue.isNotEmpty()) {
                    val p = sentQueue.poll() ?: continue
                    mc.connection?.send(p)
                }
            } finally {
                isFlushing = false
            }
        }
    }

    override fun onDisable() {
        super.onDisable()
        stopBlink()
        sentQueue.clear()
    }
}
//#endif