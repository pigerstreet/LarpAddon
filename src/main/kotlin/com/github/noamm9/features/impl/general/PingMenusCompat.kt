package com.github.noamm9.features.impl.general

import com.github.noamm9.NoammAddons.mc
import com.github.noamm9.utils.ChatUtils.unformattedText

/// fork: Engineer Client's 50 Ping Menus shows a cached copy of /wardrobe, /loadouts, /pets, /stats and /equipment under this container
/// id before the server's real menu opens, queues clicks made on it, and replays them into the real menu. Without Engineer Client no
/// menu ever has this id, so every check here is false and nothing changes.
object PingMenusCompat {
    const val FAKE_MENU_ID = 1_000_050

    /** The cached copy of a menu is the open container. */
    val isFakeMenu get() = mc.player?.containerMenu?.containerId == FAKE_MENU_ID

    /** The cached copy is open and its title matches [regex]. */
    fun isFakeMenu(regex: Regex) = isFakeMenu && mc.gui.screen()?.title?.unformattedText?.matches(regex) == true
}
