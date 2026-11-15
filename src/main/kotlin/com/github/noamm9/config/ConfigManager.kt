package com.github.noamm9.config

import com.github.noamm9.NoammAddons
import com.github.noamm9.features.FeatureManager
import com.github.noamm9.init.types.ISelfInit
import com.github.noamm9.ui.hud.HudElement
import com.github.noamm9.utils.*
import com.github.noamm9.utils.GsonUtils.gsonArray
import com.github.noamm9.utils.GsonUtils.gsonObject
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.fabricmc.loader.api.FabricLoader
import java.io.File
import java.util.concurrent.*

object ConfigManager: ISelfInit {
    private val configRegex = Regex("^[A-Za-z0-9_-]{1,32}$")
    private val configPath = FabricLoader.getInstance().configDir.resolve(NoammAddons.MOD_NAME)
    private val configsDir = configPath.resolve("configs").toFile()
    private val defaultConfigFile = File(configPath.toFile(), "config.json")
    private val selectedConfig = PogObject<String>("currentConfig", "default")
    private var configFile = FileHandler(getConfigs()[selectedConfig.get()] ?: defaultConfigFile)
    private const val VERSION = 1

    /** The HUD elements upstream's F7 title split created; a saved (20, 20) for one means "never moved", see read(). */
    private val SPLIT_TITLE_HUDS = setOf("Crystal Titles", "Wither Titles", "Lightning Timer", "Lightning Ended")

    override fun init() {
        ThreadUtils.addShutdownHook(::save)
        ThreadUtils.setTimeout(TimeUnit.MINUTES.toMillis(5)) {
            ThreadUtils.loop(TimeUnit.MINUTES.toMillis(5), block = ::save)
        }
    }

    fun getConfigs(): Map<String, File> {
        val named = configsDir.listFiles()
            ?.filter { it.name.endsWith(".json") && configRegex.matches(it.nameWithoutExtension) }
            ?.associateBy { it.nameWithoutExtension } ?: emptyMap()
        return named + ("default" to defaultConfigFile)
    }

    fun createConfig(configName: String): Boolean {
        val newFile = run {
            if (! configRegex.matches(configName)) return@run null
            val file = File(configsDir, "$configName.json").canonicalFile
            if (file.parentFile != configsDir.canonicalFile) return@run null
            return@run file
        } ?: run {
            ChatUtils.modMessage("&cInvalid config name \"$configName\". Use 1-32 characters: A-Z, 0-9, _ or -.")
            return false
        }

        if (configName in getConfigs().keys) {
            ChatUtils.modMessage("&cThere is already a config named \"$configName\".")
            return false
        }

        configsDir.mkdirs()
        configFile.file.copyTo(newFile)
        configFile = FileHandler(newFile)
        selectedConfig.set(configName)
        ChatUtils.modMessage("&aSuccessfully created config \"$configName\".")
        return true
    }

    fun changeConfig(configName: String) {
        if (! configRegex.matches(configName)) return ChatUtils.modMessage("&cInvalid config name \"$configName\".")
        val newConfigFile = getConfigs()[configName] ?: return ChatUtils.modMessage("&cNo config named \"$configName\" was found.")
        if (! newConfigFile.exists()) return ChatUtils.modMessage("&cNo config file found for \"$configName\".")
        configFile = FileHandler(newConfigFile)
        selectedConfig.set(configName)
        load()
        ChatUtils.modMessage("&aSuccessfully loaded config \"$configName\".")
    }

    fun deleteConfig(configName: String): Boolean {
        if (configName == "default") {
            ChatUtils.modMessage("&cYou cannot delete the default config.")
            return false
        }

        if (! configRegex.matches(configName)) {
            ChatUtils.modMessage("&cInvalid config name \"$configName\".")
            return false
        }

        val file = getConfigs()[configName] ?: run {
            ChatUtils.modMessage("&cNo config found with the name \"$configName\".")
            return false
        }

        file.delete()
        ChatUtils.modMessage("&aSuccessfully deleted the config \"$configName\".")
        if (configName == selectedConfig.get()) changeConfig("default")
        return true
    }

    fun load() {
        val fileContent = configFile.read().takeUnless(String::isEmpty) ?: return
        val root = JsonParser.parseString(fileContent).asJsonObject
        val originalVersion = root.get("version")?.asInt ?: 0

        val migrated = ConfigMigrator.migrate(root, originalVersion)
        if (migrated.get("version")?.asInt != VERSION) error("[ConfigManager] unsupported config version $originalVersion")

        if (originalVersion != VERSION) {
            configFile.write(GsonUtils.gson.toJson(migrated))
            NoammAddons.logger.info("[ConfigManager] migrated config from version $originalVersion to $VERSION")
        }

        read(migrated)
    }

    fun save() = configFile.write(GsonUtils.gson.toJson(gsonObject {
        addProperty("version", VERSION)
        add("config", gsonArray {
            for (feature in FeatureManager.features) add(gsonObject {
                addProperty("name", feature.jsonName)
                addProperty("enabled", feature.enabled)
                add("configSettings", gsonObject {
                    for (setting in feature.configSettings) {
                        if (setting !is Savable) continue
                        add(setting.jsonName, setting.write())
                    }
                })
            })
        })
        add("hud", gsonArray {
            for (hud in FeatureManager.hudElements) add(gsonObject {
                addProperty("name", hud.name)
                addProperty("x", hud.x)
                addProperty("y", hud.y)
                addProperty("scale", hud.scale)
            })
        })
    }))

    private fun read(root: JsonObject) {
        root.getAsJsonArray("config").map { it.asJsonObject }.forEach { featureElement ->
            val feature = FeatureManager.getFeatureByName(featureElement.get("name")?.asString ?: return@forEach) ?: return@forEach
            if (featureElement.get("enabled")?.asBoolean != feature.enabled) feature.toggle()
            featureElement.getAsJsonObject("configSettings").entrySet().forEach { (name, value) ->
                // fork: one unreadable value (old shape, hand edit) threw out of load and crashed every launch; keep its default
                runCatching { (feature.getSettingByName(name) as? Savable)?.read(value) }
                    .onFailure { NoammAddons.logger.warn("[ConfigManager] bad value for ${feature.name}.$name, skipped it", it) }
            }
        }

        val savedHuds = mutableSetOf<String>()
        root.getAsJsonArray("hud")?.forEach { hudElement ->
            val hudObj = hudElement.asJsonObject
            val name = hudObj.get("name")?.asString ?: return@forEach
            savedHuds.add(name)
            val hud = FeatureManager.getHudByName(name) ?: return@forEach
            hudObj.get("x")?.asFloat?.let { hud.x = it }
            hudObj.get("y")?.asFloat?.let { hud.y = it }
            hudObj.get("scale")?.asFloat?.let { hud.scale = it }
        }
        // fork: a HUD element an update adds has no entry in an older config, and used to start at (20, 20) until the
        // editor's Reset was pressed - which moves every other element too. Give a new element its own default instead.
        // And the F7 title split (upstream 43f2e5cf) turned one element into five: a config saved between the split and
        // this build carries the new ones at that (20, 20) companion default, which is not a position the owner chose -
        // put those back on their own default too, so the split moves nothing he had.
        // Deferred to the first frame the HUDs are drawn (applyPendingHudDefaults): a default is in Resolution's
        // reference space, which is only refreshed when that space is pushed, so computing it here put a title at
        // height * 0.51 of 540 on a 16:10 screen whose reference is 600 - 31 px above where Reset would have put it.
        pendingHudDefaults.clear()
        pendingHudDefaults += FeatureManager.hudElements.filter { hud ->
            hud.name !in savedHuds ||
                (hud.name in SPLIT_TITLE_HUDS && hud.x == HudElement.defaultX && hud.y == HudElement.defaultY && hud.scale == HudElement.defaultScale)
        }
    }

    private val pendingHudDefaults = mutableListOf<HudElement>()

    /** Applies the defaults queued by [read], once Resolution's reference space is live (the HUD draw path). */
    fun applyPendingHudDefaults() {
        if (pendingHudDefaults.isEmpty()) return
        val pending = pendingHudDefaults.toList()
        pendingHudDefaults.clear()
        pending.forEach { it.defaults.invoke(it) }
    }
}