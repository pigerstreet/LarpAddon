package com.github.noamm9.features.impl.misc

import com.github.noamm9.config.types.ToggleSetting
import com.github.noamm9.event.impl.TickEvent
import com.github.noamm9.features.Feature
import com.github.noamm9.features.FeatureManager
import com.github.noamm9.ui.notification.NotificationManager

/**
 * fork: Legit Mode - one switch for "nothing automatic".
 *
 * The boundary is the build's own split, not a judgement call: what the LEGIT jar ships stays, and of the rest only
 * what the server cannot observe stays too (ESP, maps, HUDs, tooltips, camera and input tweaks, chat and command
 * automation - a command packet is indistinguishable from a typed one). What goes off is every automated action the
 * server can see: clicks, item uses, swings, rotations, and packet rewriting.
 *
 * Two mechanisms, because the mod is built that way:
 * - [automated] - whole features that only the cheat build ships, and that act for you. They are disabled.
 * - [cheatSettings] - features the LEGIT jar ships too, with their server-visible part inside `//#if CHEAT` (a
 *   triggerbot setting). The feature stays and only that setting is forced off, so ESP, HUDs and menus survive.
 *
 * Enforcement is threefold: turning the switch on applies the list, [blocks] refuses to re-enable a whole feature
 * from the ClickGui, and a tick guard re-applies everything if a config load, a keybind or the user sets one back.
 * Anything the switch turned off or switched over is restored when it is switched off.
 */
object LegitMode: Feature(
    "Turns off everything automated that the server can see (triggerbots, autoclickers, packet rewriting). Render-only and chat features stay: ESP, maps, HUDs, menus you click yourself, /gfs and party commands."
) {
    /**
     * Features only the cheat build has, whose whole point is acting for you. Matched by class name, so a renamed
     * ClickGui entry cannot silently fall off the list.
     */
    private val automated: Set<String> = setOf(
        //#if CHEAT
        "AutoTerminal",     // clicks terminal slots for you
        "TermAutoClicker",  // clicks while right click is held
        "AutoI4",           // leaps, aims and clicks the I4 device
        "PvpBlink",         // holds back and replays movement and interact packets
        "AutoBlazeDagger",  // swaps to a dagger and uses it
        "DebuffHelper"      // releases and re-pulls the bow for you
        //#endif
    )

    /**
     * Features the LEGIT jar also ships: only the listed setting is cheat-gated (it lives inside a `//#if CHEAT`
     * block), so only that setting is forced off. Matched on the setting's name or its jsonName.
     */
    private val cheatSettings: Map<String, Set<String>> = mapOf(
        //#if CHEAT
        "Etherwarp" to setOf("Left-Click Etherwarp"),
        "Abilities" to setOf("Auto Use Ultimate"),
        "Secrets" to setOf("Secrets Triggerbot"),
        "BloodCamp" to setOf("Blood Mobs Triggerbot"),
        "M7Relics" to setOf("Relic Look", "Relic Triggerbot", "Relic Place Triggerbot"),
        "SimonSays" to setOf("Triggerbot", "Auto Start")
        //#endif
    )

    private val turnedOff = mutableListOf<Feature>()
    private val switched = mutableListOf<ToggleSetting>()
    private val missing = mutableSetOf<String>()

    /** true while the switch is on and [feature] is one it owns whole. */
    fun blocks(feature: Feature) = enabled && feature::class.java.simpleName in automated

    override fun init() {
        register<TickEvent.Start> { if (enabled) enforce() }
    }

    override fun onEnable() {
        super.onEnable()
        enforce()
    }

    override fun onDisable() {
        restore()
        super.onDisable()
    }

    private fun enforce() {
        var changed = 0

        for (feature in FeatureManager.features) {
            if (feature === this) continue
            val id = feature::class.java.simpleName

            if (id in automated) {
                if (! feature.enabled) continue
                feature.enabled = false
                feature.onDisable()
                if (feature !in turnedOff) turnedOff += feature
                changed ++
                continue
            }

            val names = cheatSettings[id] ?: continue
            for (settingName in names) {
                val setting = feature.configSettings.find { it.name == settingName || it.jsonName == settingName } as? ToggleSetting
                if (setting == null) {
                    // never fail quietly: a renamed setting would otherwise leave the triggerbot armed.
                    // Reported once per session, because the tick guard runs this every tick.
                    val key = "$id > $settingName"
                    if (missing.add(key)) NotificationManager.push(name, "&cSetting not found: $key. Turn it off by hand.")
                    continue
                }
                if (! setting.value) continue
                if (setting !in switched) switched += setting
                setting.value = false
                changed ++
            }
        }

        if (changed > 0) NotificationManager.push(name, "&c$changed automation setting(s) off.")
    }

    private fun restore() {
        var changed = 0

        for (feature in turnedOff) {
            if (feature.enabled) continue
            feature.enabled = true
            feature.onEnable()
            changed ++
        }
        turnedOff.clear()

        for (setting in switched) {
            if (setting.value) continue
            setting.value = true
            changed ++
        }
        switched.clear()

        if (changed > 0) NotificationManager.push(name, "&a$changed setting(s) back on.")
    }
}
