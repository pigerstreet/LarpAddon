package com.github.noamm9.streamer

import com.github.noamm9.NoammAddons
import com.github.noamm9.NoammAddons.mc
import com.github.noamm9.features.impl.dungeon.IHateDoors
import com.github.noamm9.features.impl.floor7.IHateDiorite
import com.github.noamm9.features.impl.misc.Streamer
import com.github.noamm9.features.impl.dungeon.map.MapConfig
import com.github.noamm9.utils.ChatUtils
import org.joml.Matrix4f
import org.lwjgl.glfw.GLFWNativeWin32
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Stream Mode: hides the cheat-only visuals from the game window (the window OBS/Discord capture) and draws the ones
 * that must stay visible in a separate, capture-excluded overlay window.
 *
 * It is render-time state only: nothing is written to the config, every feature comes back when [disable] runs, and
 * enabling fails closed if the overlay cannot be created or excluded from capture.
 */
object StreamerMode {
    @JvmField
    @Volatile
    var active = false

    @JvmField
    @Volatile
    var snapshot: OverlaySnapshot? = null

    /** True while the game window must render the legit variant of an `isCheat`-conditioned visual. */
    val cheatVisual: Boolean get() = NoammAddons.isCheat && ! active

    /** The effective Cheater Map flag for the game window: while streaming the map renders as the legit map. */
    @get:JvmStatic
    val mapCheater: Boolean get() = MapConfig.dungeonMapCheater.value && ! active

    /** Java mixins cannot see the Kotlin property without a static accessor; the blocked() check is the one they use. */
    @JvmStatic
    fun blocked(): Boolean = active

    /**
     * The check the features that change the WORLD or the camera use (IHateDoors, IHateDiorite, Camera clip/distance/FOV/blindness/nausea):
     * with "Keep World Features" on, Stream Mode leaves them as they are and only the visuals are routed/hidden.
     */
    @JvmStatic
    fun worldBlocked(): Boolean = active && ! Streamer.keepWorldFeatures.value

    /** "Keep World Features" was flipped while streaming: rebuild the glass doors and the diorite pillars for the new state. */
    fun worldFeaturesChanged() {
        IHateDoors.onStreamerModeChanged()
        IHateDiorite.onStreamerModeChanged()
    }

    /** Runs a feature's world draw with capture routing on; with stream mode off it is a straight call. */
    @JvmStatic
    fun divert(block: () -> Unit) = StreamerCapture.divert(block)

    /// The level projection Minecraft actually renders with: camera projection * view bob. Captured from GameRenderer.
    @JvmField
    @Volatile
    var levelProjection: Matrix4f? = null

    private val hudProviders = CopyOnWriteArrayList<Pair<String, () -> List<String>>>()

    @JvmStatic
    fun captureLevelProjection(matrix: Matrix4f) {
        levelProjection = Matrix4f(matrix)
    }

    /** Cheat-only HUDs register the text the overlay has to keep drawing while the game window hides it. */
    fun registerHud(name: String, provider: () -> List<String>) {
        hudProviders.removeIf { it.first == name }
        hudProviders.add(name to provider)
    }

    fun hudProviderCount() = hudProviders.size

    fun hudProvidersSnapshot(): List<Pair<String, () -> List<String>>> = hudProviders.toList()

    fun toggle() {
        if (active) disable() else enable()
    }

    fun enable() {
        if (active) return

        val handle = mc.window.handle()
        val hwnd = try {
            GLFWNativeWin32.glfwGetWin32Window(handle)
        } catch (t: Throwable) {
            NoammAddons.logger.warn("[stream] could not resolve the game window: {}", t.toString())
            0L
        }
        if (hwnd == 0L) {
            fail("could not resolve the game window")
            return
        }

        val started = try {
            OverlayWindow.start(hwnd, OverlayWindow.Painter { g, w, h -> OverlayRenderer.paint(g, w, h, snapshot) })
        } catch (t: Throwable) {
            NoammAddons.logger.warn("[stream] overlay start threw: {}", t.toString())
            false
        }
        if (!started) {
            fail("the overlay window could not be created or excluded from capture")
            return
        }

        active = true
        // The glass-door map is baked into chunk meshes and the P2 pillars are real block states; rebuild both now.
        IHateDoors.onStreamerModeChanged()
        IHateDiorite.onStreamerModeChanged()
        ChatUtils.modMessage("&7Stream Mode: &aon")
    }

    fun disable() {
        val wasActive = active
        // Hide/destroy the overlay first: the game window restores the cheat visuals only after the window is gone.
        OverlayWindow.stop()
        active = false
        snapshot = null
        if (wasActive) {
            IHateDoors.onStreamerModeChanged()
            IHateDiorite.onStreamerModeChanged()
            ChatUtils.modMessage("&7Stream Mode: &coff")
        }
    }

    fun panic() = disable()

    /** Silent teardown for client shutdown. */
    fun shutdown() {
        OverlayWindow.stop()
        active = false
        snapshot = null
    }

    fun publish(value: OverlaySnapshot?) {
        snapshot = value
    }

    private fun fail(reason: String) {
        NoammAddons.logger.warn("[stream] Stream Mode refused to start: {}", reason)
        ChatUtils.modMessage("&cStream Mode could not start: &f$reason")
    }
}
