@file:Suppress("UNCHECKED_CAST")

package com.github.noamm9.init

import com.github.noamm9.NoammAddons
import com.github.noamm9.NoammAddons.mc
import com.github.noamm9.commands.CommandBuilder
import com.github.noamm9.config.ConfigManager
import com.github.noamm9.event.EventBus.register
import com.github.noamm9.event.impl.RenderOverlayEvent
import com.github.noamm9.features.Feature
import com.github.noamm9.features.FeatureManager
import com.github.noamm9.init.types.*
import com.github.noamm9.ui.hud.HudEditorScreen
import com.github.noamm9.ui.utils.Resolution
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import io.github.classgraph.*
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import kotlin.system.measureTimeMillis

class ClassGraphInitializer {
    fun initAll() = ClassGraph().enableAllInfo().apply {
        acceptPackages(NoammAddons::class.java.`package`.name)
        // fork: keep the 4.8 overrideClassLoaders contract (6a1f60b0) - only the mod's own
        // classloader is scanned; upstream's rejectPackages comes with it now that the build
        // shades ktor/okhttp3/okio/dfu/kaml under .lib (an un-rejected scan would re-register
        // every shaded class as a duplicate feature/command).
        rejectPackages("${NoammAddons::class.java.`package`.name}.lib")
        overrideClassLoaders(Thread.currentThread().contextClassLoader)
    }.scan().use { scan ->
        val time = measureTimeMillis {
            scan.registerSelfInits()
            scan.registerCustomMenus()
            scan.registerCommands()
            scan.registerFeatures()
        }

        NoammAddons.logger.info("${this::class.simpleName} initialized in $time ms.")
    }

    private fun ScanResult.registerSelfInits() {
        getClassesImplementing(ISelfInit::class.java).forEach { ci ->
            (ci.getInstance<ISelfInit>()).init()
        }
    }

    private fun ScanResult.registerCustomMenus() {
        getClassesImplementing(ICustomMenu::class.java).forEach { ci ->
            ModCompatibility.customMenus.add(ci.getInstance())
        }
    }

    private fun ScanResult.registerCommands() {
        val providers = getClassesImplementing(ICommandProvider::class.java).map { it.getInstance<ICommandProvider>() }

        ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ ->
            CommandBuilder.clear()
            providers.forEach { provider ->
                val commandBuilder = CommandBuilder()
                with(provider) { commandBuilder.command() }

                commandBuilder.build().forEach { root ->
                    dispatcher.register(root as LiteralArgumentBuilder<FabricClientCommandSource>)
                }
            }
        }
    }

    private fun ScanResult.registerFeatures() {
        getSubclasses(Feature::class.java).forEach { classInfo ->
            val feature = classInfo.getInstance<Feature>().apply(Feature::initialize)
            FeatureManager.hudElements.addAll(feature.hudElements)
            FeatureManager.features.add(feature)
        }

        ConfigManager.load()

        register<RenderOverlayEvent> {
            if (mc.gui.screen() is HudEditorScreen) return@register

            // fork: a throwing HUD element must not leave Resolution pushed for the rest of the frame
            Resolution.push(event.context)
            try {
                // fork: an element a config has no saved position for gets its default here, where Resolution's
                // reference space is live (ConfigManager queues them; see its read())
                ConfigManager.applyPendingHudDefaults()
                FeatureManager.hudElements.forEach { if (it.toggle && it.shouldDraw) it.renderElement(event.context, false) }
            } finally {
                Resolution.pop(event.context)
            }
        }
    }

    private fun <T> ClassInfo.getInstance() = Class.forName(name, true, Thread.currentThread().contextClassLoader).getDeclaredField("INSTANCE").get(null) as T
}