package com.github.noamm9.features.impl.general

import com.github.noamm9.config.types.TextInputSetting
import com.github.noamm9.config.types.ToggleSetting
import com.github.noamm9.features.Feature
import net.minecraft.client.Minecraft

/// fork: while nicked on Hypixel the tab list, chat and the dungeon roster carry the nick, but every mod compares them
/// with the Minecraft account name, so "is this me" fails everywhere. This returns the nick as the account name once a
/// world is loaded (see MixinUser), which fixes LarpAddon and every other mod that reads it.
object Nick: Feature("Counts your nick as you, in LarpAddon and in every other mod that compares names with your Minecraft name. Detected from your in-game player name, or typed in below.", toggled = true) {
    private val auto by ToggleSetting("Auto Detect", true).withDescription("Uses the name your player has in the world when it is not your account name (what a Hypixel nick does).")
    private val nick by TextInputSetting("Nick", "").withDescription("Your nick, exactly as it shows in the tab list. Used instead of the detected one; empty = use Auto Detect.")

    override fun toggle() = Unit

    /**
     * The name to report instead of [real], the account name, or null to keep it. Only with a world loaded: the login
     * handshake reads the same getter, and Hypixel would refuse a name that is not the account's. [real] is passed in
     * because asking the user for it here would come straight back through the mixin.
     */
    @JvmStatic
    fun override(real: String?): String? {
        if (! enabled) return null
        val mc = Minecraft.getInstance()
        if (mc.level == null) return null

        val typed = nick.value.trim()
        if (typed.isNotEmpty()) return typed.takeUnless { it == real }

        if (! auto.value) return null
        val seen = mc.player?.name?.string?.trim().orEmpty()
        return seen.takeIf { it.isNotEmpty() && ! it.equals(real, ignoreCase = true) }
    }
}
