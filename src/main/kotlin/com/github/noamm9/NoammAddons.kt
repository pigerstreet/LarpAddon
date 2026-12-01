package com.github.noamm9

import com.github.noamm9.init.ClassGraphInitializer
import com.github.noamm9.utils.render.ItemRenderer
import kotlinx.coroutines.*
import me.owdding.dfu.item.MeowddingItemDfu
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.rendering.v1.PictureInPictureRendererRegistry
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

object NoammAddons: ClientModInitializer {
    const val MOD_ID = "@MOD_ID@"
    const val MOD_NAME = "@MOD_NAME@"
    const val MOD_VERSION = "@MOD_VERSION@"
    /// fork: blank, so nothing the mod prints announces itself - including any new upstream use.
    /// Kept as a Component rather than deleted so upstream's `PREFIX.copy().append(..)` call sites
    /// still compile untouched if one of them comes back in a sync. A fresh one each time, not a
    /// shared instance: `Component.empty()` is a `MutableComponent`, and the whole point of this is
    /// to be handed to code the fork has not read yet - one `PREFIX.append(..)` without the `copy()`
    /// would append to the singleton and every message after it would carry the ones before.
    val PREFIX: Component get() = Component.empty()

    // fork: a launched job that fails (a Ktor request timeout cancels its caller even when the call is runCatching'd)
    // used to reach the thread's uncaught handler as an ERROR stack; it is one warning line now
    val scope = CoroutineScope(Dispatchers.Default + SupervisorJob() + CoroutineName(MOD_NAME) +
        CoroutineExceptionHandler { _, e -> logger.warn("[$MOD_NAME] background task failed: $e") })

    @JvmField val logger = LoggerFactory.getLogger(MOD_NAME)
    @JvmStatic val mc by lazy { Minecraft.getInstance() }
    @JvmField var isLoaded = false

    @JvmField
    var isCheat = run {
        //#if CHEAT
        true
        //#else
        //!false
        //#endif
    }

    /// fork: `debugFlags.contains` below adds to this on every call, and callers reach it from more than
    /// one thread - `Event.isCanceled` consults it on every cancellation, and the autoclicker, chat
    /// helpers and puzzle solvers all read flags from coroutines on `Dispatchers.Default`. Concurrent
    /// `add` on a plain `LinkedHashSet` can corrupt its table and leave a later read spinning. The one
    /// reader is `/na debug`'s tab completion, which iterates it, so this wants a set that is safe to
    /// walk while another thread is adding rather than a synchronized wrapper (whose iterator still
    /// throws). The only thing given up is insertion order in the completion list, which was the order
    /// flags happened to first be asked about.
    val availableDebugFlags: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /// fork: the side-channel above made the *listing* concurrent, but the set a flag is toggled in is still this one,
    /// and `contains` is called from the network thread (`Event.isCanceled`) and from coroutines while `/na debug` can
    /// add or remove a flag on the client thread. A resize during that read is the classic lost-node/spin hazard, so
    /// every operation that touches the table holds this set's monitor.
    val debugFlags = object: LinkedHashSet<String>() {
        override fun contains(o: String): Boolean = synchronized(this) {
            availableDebugFlags.add(o)
            super.contains(o)
        }

        override fun add(element: String): Boolean = synchronized(this) { super.add(element) }
        override fun remove(element: String): Boolean = synchronized(this) { super.remove(element) }
    }

    override fun onInitializeClient() {
        PictureInPictureRendererRegistry.register { ItemRenderer() }
        MeowddingItemDfu.load()

        ClassGraphInitializer().initAll()

        isLoaded = true
    }
}