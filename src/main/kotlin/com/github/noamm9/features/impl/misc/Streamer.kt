package com.github.noamm9.features.impl.misc

import com.github.noamm9.config.types.ButtonSetting
import com.github.noamm9.config.types.KeybindSetting
import com.github.noamm9.config.types.ToggleSetting
import com.github.noamm9.event.impl.KeyboardEvent
import com.github.noamm9.event.impl.ShutdownEvent
import com.github.noamm9.event.impl.TickEvent
import com.github.noamm9.event.impl.WorldChangeEvent
import com.github.noamm9.event.impl.MouseClickEvent
import com.github.noamm9.features.Feature
import com.github.noamm9.streamer.OverlayWindow
import com.github.noamm9.streamer.StreamerMode
import com.mojang.blaze3d.platform.InputConstants
import org.lwjgl.glfw.GLFW

/**
 * Stream Mode controls. The mode itself lives in [StreamerMode]; this feature only owns the keys and the GUI entry.
 *
 * Default keys: F9 toggles, F10 is the panic key (instantly hides the overlay and restores every visual).
 */
object Streamer: Feature(
    "Hides cheat-only visuals from streams and recordings; they stay visible in a separate, capture-excluded overlay window.",
    toggled = true
) {
    private val streamKey by KeybindSetting("Stream Mode Key", GLFW.GLFW_KEY_F9)
    private val panicKey by KeybindSetting("Panic Key", GLFW.GLFW_KEY_F10)
    /// fork: Stream Mode normally also switches the world/camera cheats off (IHateDoors, IHateDiorite, Camera). With this on it leaves them alone and only changes the visuals (cheater map, star-mob ESP, Mimic ESP, HUDs...).
    val keepWorldFeatures by ToggleSetting("Keep World Features", false).withDescription("While Stream Mode is on, keep the features that change the world or camera (IHateDoors, IHateDiorite, Camera clip/FOV/distance, no blindness/nausea) as they are. Only the visual cheats (cheater map, star mob ESP, Mimic ESP, cheat HUDs) are changed.")
    private var lastKeep = false
    private val toggleButton by ButtonSetting("Toggle Stream Mode") {
        // The mode needs this feature's keys/watchdog/shutdown hook, so it cannot be toggled on while they are gone.
        if (enabled || StreamerMode.active) StreamerMode.toggle()
    }

    override fun init() {
        register<KeyboardEvent.KeyPressed> {
            if (event.action != InputConstants.PRESS) return@register
            if (streamKey.matches(event.keyEvent.key, mouse = false)) {
                StreamerMode.toggle()
                event.isCanceled = true
                return@register
            }
            if (panicKey.matches(event.keyEvent.key, mouse = false)) {
                StreamerMode.panic()
                event.isCanceled = true
            }
        }

        // Watchdog: if the overlay thread dies, Stream Mode must not keep hiding visuals with no overlay to show them.
        register<TickEvent.Start> {
            if (StreamerMode.active && ! OverlayWindow.isRunning()) StreamerMode.disable()
            val keep = keepWorldFeatures.value
            if (keep != lastKeep) {
                lastKeep = keep
                if (StreamerMode.active) StreamerMode.worldFeaturesChanged()
            }
        }

        register<WorldChangeEvent> { StreamerMode.publish(null) }

        register<ShutdownEvent> { StreamerMode.shutdown() }

        register<MouseClickEvent> {
            if (event.action != InputConstants.PRESS) return@register
            if (streamKey.matches(event.button, mouse = true)) {
                StreamerMode.toggle()
                event.isCanceled = true
                return@register
            }
            if (panicKey.matches(event.button, mouse = true)) {
                StreamerMode.panic()
                event.isCanceled = true
            }
        }
    }

    // Disabling the feature unregisters the keys, the watchdog and the shutdown hook, so it must leave the mode too.
    override fun onDisable() {
        StreamerMode.disable()
        super.onDisable()
    }
}
