package com.github.noamm9.features.impl.misc

import com.github.noamm9.NoammAddons
import com.github.noamm9.config.ConfigHolder
import com.github.noamm9.config.types.ToggleSetting
import com.github.noamm9.event.EventBus.register
import com.github.noamm9.event.impl.TickEvent
import com.github.noamm9.features.Feature
import com.github.noamm9.features.FeatureManager
import com.github.noamm9.init.types.ISelfInit

/**
 * fork: the strict (legit) build's quiet menu.
 *
 * The strict jar keeps the client-side cheats the owner wants - Box ESP, the cheater map, the glass doors, Hidden
 * Mobs and so on - but none of them should be on screen when he shares his game. So this hides their ClickGui
 * entries and their settings from their own pages, and puts one innocuous toggle for each on the Camera page.
 *
 * Nothing is hidden in the cheat jar: every method here returns immediately when `NoammAddons.isCheat` is true.
 * Settings are found by jsonName through the public `configSettings`, so no feature source has to change to be
 * listed here, and a rename shows up as a missing entry rather than a silent failure.
 */
object QuietMenu: ISelfInit {
    /** Feature class names whose ClickGui entry is hidden. The features themselves still run. */
    private val hiddenFeatures = setOf(
        "AutoGFS", "TrevorHelper", "HiddenMobs", "IHateDoors", "IHateDiorite",
        "LavaToWater", "SnappyTappy", "ZeroPingCamera"
    )

    /**
     * What the Camera page offers instead. `setting` null means the whole feature's on/off switch; otherwise the
     * named setting of that feature, which is hidden from its own page and mirrored here.
     */
    private val entries = listOf(
        Entry("Auto Refill", "AutoGFS", null),
        Entry("Animal Helper", "TrevorHelper", null),
        Entry("Helper Accept", "TrevorHelper", "Auto accept"),
        Entry("Helper Call", "TrevorHelper", "Auto call"),
        Entry("Show Invisible Mobs", "HiddenMobs", null),
        Entry("Glass Doors", "IHateDoors", null),
        Entry("Glass Pillars", "IHateDiorite", null),
        Entry("Clear Lava", "LavaToWater", null),
        Entry("Smooth Keys", "SnappyTappy", null),
        Entry("Camera Prediction", "ZeroPingCamera", null),
        Entry("Box ESP", "StarMobESP", "Box ESP"),
        Entry("Phase Boxes", "Box3D", "Phase"),
        Entry("Full Map", "MapConfig", "Cheater Map"),
        Entry("Split Outline", "MapConfig", "Class Split Highlight"),
        Entry("Chest Highlight", "MapConfig", "Mimic ESP"),
        Entry("Click Through", "PlayerOpacity", "Click Through"),
        Entry("Auto Draft", "ArchitectDraft", "Auto Draft"),
        Entry("Auto Dialogue", "ChatFeatures", "Auto dialogue")
    )

    /**
     * One innocuous master that puts the real settings back on their own pages so they can be edited in game.
     * Leave it off when sharing the screen; the mirrors keep working either way.
     */
    // per-session, never persisted: the jsonName is random and ConfigManager.save() skips the "quiet-menu-" prefix, so
    // a saved `true` can never come back - not on the next launch and not through `/na config load` either
    private val advanced = ToggleSetting("Advanced settings", false)
        .apply { section = "Strict"; jsonName = "quiet-menu-advanced-" + java.util.UUID.randomUUID() }
    private val hiddenHolders = mutableListOf<Pair<ConfigHolder<*>, () -> Boolean>>()

    /** settings hidden with their parent but with no mirror of their own */
    private val hiddenOnly = listOf(
        "StarMobESP" to "Box Style",
        "MapConfig" to "Mimic ESP Color",
        "MapConfig" to "Undiscovered Room Tint",
        "MapConfig" to "Undiscovered Room"
    )

    private var applied = false
    /** bumped whenever [hiddenFeatures] visibility changes, so the category panel can cache its filtered list */
    var generation = 0
        private set

    /** true when [feature]'s ClickGui entry must be skipped. Called from the category panel. */
    fun hides(feature: Feature): Boolean {
        if (NoammAddons.isCheat) return false
        apply()
        return ! advanced.value && feature::class.java.simpleName in hiddenFeatures
    }

    override fun init() {
        if (NoammAddons.isCheat) return
        // features are registered after the self-inits, so the first tick is the earliest the list is complete
        register<TickEvent.Start> { apply(); sync() }
    }

    private fun apply() {
        if (applied) return
        val camera = FeatureManager.features.find { it::class.java.simpleName == "Camera" } ?: return
        val missing = mutableListOf<String>()

        // one switch on the mirror page puts the real settings back on their own pages for editing, and takes them
        // away again when it is turned off
        advanced.changeListener = { _ ->
            hiddenHolders.forEach { (holder, prior) -> holder.visibility = { advanced.value && prior() } }
            generation++
        }
        camera.configSettings.add(advanced)

        for (entry in entries) {
            if (entry.setting == null) {
                val feature = FeatureManager.features.find { it::class.java.simpleName == entry.owner }
                if (feature == null) { missing += "${entry.owner}.${entry.label}"; continue }
                entry.feature = feature

                val mirror = mirror(entry.label, feature.enabled)
                mirror.changeListener = { wanted -> if (feature.enabled != wanted) feature.toggle() }
                camera.configSettings.add(mirror)
                entry.mirror = mirror
                continue
            }

            // the owner's own settings first: several features share a jsonName (`Phase` exists eight times), so a
            // global scan alone would bind whichever feature comes first; MapConfig is a SettingProvider rather than
            // a Feature, so its settings (carried by DungeonMap) need the fallback
            val real = (FeatureManager.features.find { it::class.java.simpleName == entry.owner }
                ?.getSettingByName(entry.setting)
                ?: FeatureManager.features.asSequence().mapNotNull { it.getSettingByName(entry.setting) }.firstOrNull()) as? ToggleSetting
            if (real == null) { missing += "${entry.owner}.${entry.setting}"; continue }
            entry.real = real
            // compose with the setting's own showIf: Split Outline and Box ESP are conditional, and replacing the
            // predicate made them show while their own condition was false
            val prior = real.visibility
            real.visibility = { advanced.value && prior() }
            hiddenHolders += real to prior

            val mirror = mirror(entry.label, real.value)
            mirror.changeListener = { wanted -> if (real.value != wanted) real.value = wanted }
            camera.configSettings.add(mirror)
            entry.mirror = mirror
            entry.real = real
        }

        // a cheat-named setting that only exists as a dependent of a mirrored one has no mirror of its own, but it
        // must not stay visible either - it appeared the moment its parent was switched on. These are not all
        // ToggleSettings (a dropdown, a colour, a slider), so any ConfigHolder will do.
        for ((owner, name) in hiddenOnly) {
            val holder = FeatureManager.features.find { it::class.java.simpleName == owner }?.getSettingByName(name)
                ?: FeatureManager.features.asSequence().mapNotNull { it.getSettingByName(name) }.firstOrNull()
            if (holder == null) { missing += "$owner.$name"; continue }
            val prior = holder.visibility
            holder.visibility = { advanced.value && prior() }
            hiddenHolders += holder to prior
        }

        // a rename upstream would otherwise leave the entry silently unmirrored; the class doc promises a report
        if (missing.isNotEmpty()) NoammAddons.logger.warn("[QuietMenu] no match for ${missing.joinToString()} - a feature or setting was renamed?")
        generation++
        applied = true
    }

    /** the real setting stays authoritative: a config load can never leave a mirror and its target disagreeing */
    private fun sync() {
        for (entry in entries) {
            val mirror = entry.mirror ?: continue
            val current = entry.real?.value ?: entry.feature?.enabled ?: continue
            if (mirror.value != current) mirror.value = current
        }
    }

    /// A mirror is not a source of truth: its jsonName is random every session, so config.json can never load one
    /// back over the setting it mirrors (the reader resolves settings by jsonName).
    private fun mirror(label: String, default: Boolean) =
        ToggleSetting(label, default).apply { section = "Strict"; jsonName = "quiet-menu-" + java.util.UUID.randomUUID() }

    private class Entry(val label: String, val owner: String, val setting: String?) {
        var feature: Feature? = null
        var real: ToggleSetting? = null
        var mirror: ToggleSetting? = null
    }
}
