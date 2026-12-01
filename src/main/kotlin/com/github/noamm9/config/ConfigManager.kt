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

    /** The one HUD those four were split out of; its saved position is where the owner had them. */
    private const val LEGACY_TITLE_HUD = "F7 Titles"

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
                    // fork: a snapshot, because save() runs on a timer thread while QuietMenu still adds its holders
                    for (setting in feature.configSettings.toList()) {
                        if (setting !is Savable) continue
                        // fork: QuietMenu's Camera-page mirrors are per-session UI state with a random jsonName; saved,
                        // they wrote 19 `quiet-menu-*` keys that a later `/na config load` applied back over the real
                        // settings (the mirrors are not a source of truth, and would fight sync())
                        if (setting.jsonName.startsWith("quiet-menu-")) continue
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
            // fork: the settings are applied BEFORE the feature is toggled. `onEnable` builds state from its settings
            // (IHateDoors builds its glass map) and the change listeners stay silent until isLoaded, so toggling first
            // meant a feature was enabled against constructor defaults and only self-healed on a later world change
            featureElement.getAsJsonObject("configSettings").entrySet().forEach { (name, value) ->
                // fork: one unreadable value (old shape, hand edit) threw out of load and crashed every launch; keep its default
                runCatching { (feature.getSettingByName(name) as? Savable)?.read(value) }
                    .onFailure { NoammAddons.logger.warn("[ConfigManager] bad value for ${feature.name}.$name, skipped it", it) }
            }
            if (featureElement.get("enabled")?.asBoolean != feature.enabled) feature.toggle()
        }

        val savedHuds = mutableSetOf<String>()
        var legacyTitlePos: Triple<Float, Float, Float>? = null
        root.getAsJsonArray("hud")?.forEach { hudElement ->
            val hudObj = hudElement.asJsonObject
            val name = hudObj.get("name")?.asString ?: return@forEach
            savedHuds.add(name)
            // fork: the F7 title split (upstream 43f2e5cf) renamed one HUD into four; where it was saved is where the
            // owner had it, and the split has to put them back there rather than on some formula of ours.
            if (name == LEGACY_TITLE_HUD) {
                val x = hudObj.get("x")?.asFloat
                val y = hudObj.get("y")?.asFloat
                val scale = hudObj.get("scale")?.asFloat
                if (x != null && y != null && scale != null) legacyTitlePos = Triple(x, y, scale)
                return@forEach
            }
            val hud = FeatureManager.getHudByName(name) ?: return@forEach
            hudObj.get("x")?.asFloat?.let { hud.x = it }
            hudObj.get("y")?.asFloat?.let { hud.y = it }
            hudObj.get("scale")?.asFloat?.let { hud.scale = it }
        }
        // fork: a HUD element an update adds has no entry in an older config, and used to start at (20, 20) until the
        // editor's Reset was pressed - which moves every other element too. Give a new element its own default instead.
        // A config saved between the split and this build also carries the four new titles at that (20, 20) companion
        // default, which is not a position the owner chose - and a saved "F7 Titles" position wins over any default,
        // because that is literally where they were before the split.
        // Deferred to the first frame the HUDs are drawn (applyPendingHudDefaults): a default is in Resolution's
        // reference space, which is only refreshed when that space is pushed, so computing it here put a title at
        // height * 0.51 of 540 on a 16:10 screen whose reference is 600 - 31 px above where Reset would have put it.
        pendingHudDefaults.clear()
        for (hud in FeatureManager.hudElements) {
            val missing = hud.name !in savedHuds
            val untouchedSplit = hud.name in SPLIT_TITLE_HUDS && hud.x == HudElement.defaultX && hud.y == HudElement.defaultY && hud.scale == HudElement.defaultScale
            if (!missing && !untouchedSplit) continue
            val legacy = legacyTitlePos?.takeIf { hud.name in SPLIT_TITLE_HUDS }
            pendingHudDefaults += hud to
                if (legacy == null) ({ h: HudElement -> h.defaults.invoke(h) })
                else ({ h: HudElement -> h.x = legacy.first; h.y = legacy.second; h.scale = legacy.third })
        }
    }

    /** A queued position: the element, and where it goes (its own defaults, or where the old combined title was). */
    private val pendingHudDefaults = mutableListOf<Pair<HudElement, (HudElement) -> Unit>>()

    /** Applies the positions queued by [read], once Resolution's reference space is live (the HUD draw path). */
    fun applyPendingHudDefaults() {
        if (pendingHudDefaults.isEmpty()) return
        val pending = pendingHudDefaults.toList()
        pendingHudDefaults.clear()
        pending.forEach { (hud, apply) -> apply(hud) }
    }
}