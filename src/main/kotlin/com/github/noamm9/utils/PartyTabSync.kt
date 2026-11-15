package com.github.noamm9.utils

import com.github.noamm9.event.EventBus.register
import com.github.noamm9.event.impl.TickEvent
import com.github.noamm9.init.types.ISelfInit
import com.github.noamm9.utils.ChatUtils.removeFormatting
import com.github.noamm9.utils.location.LocationUtils

/**
 * fork (owner, 2026-11-16): "cant the larpaddon partyhud just take the party data from the tablist? ... the party hud
 * doesnt update unless I do /party list". PartyUtils only learns the roster from chat, so a party joined before the mod
 * watched it, or a join/leave line it missed, stayed wrong until /pl. Hypixel's tab list has a "Party: (4/5)" section
 * with every member; once a second this reads it and hands the names to [PartyUtils.fromTab]. Roles are not in the tab
 * list, so those still come from chat and /pl. With no Party section (a tab layout without the widget) nothing changes.
 */
object PartyTabSync: ISelfInit {
    private val header = Regex("^Party:? \\((\\d+)(?:/\\d+)?\\)")
    private val member = Regex("^(?:\\[[^]]+] )?(\\w{1,16})")
    private var ticks = 0

    override fun init() {
        register<TickEvent.End> {
            if (++ticks % 20 != 0 || !LocationUtils.onHypixel) return@register
            val section = read() ?: return@register
            PartyUtils.fromTab(section.first, section.second)
        }
    }

    /** The section's stated member count and the names under it, or null when there is no Party section. */
    private fun read(): Pair<Int, List<String>>? {
        val lines = TabListUtils.getTabList()
        val start = lines.indexOfFirst { header.containsMatchIn(it.first.string.removeFormatting().trim()) }
        if (start < 0) return null
        val count = header.find(lines[start].first.string.removeFormatting().trim())!!.groupValues[1].toInt()
        val names = ArrayList<String>(count)
        for (i in start + 1 until lines.size) {
            val raw = lines[i].first.string.removeFormatting()
            // members are indented one space under the header; a blank or unindented line is the next section
            if (!raw.startsWith(" ") || raw.isBlank()) break
            member.find(raw.trim())?.let { names += it.groupValues[1] }
            if (names.size >= count) break
        }
        return count to names
    }
}
