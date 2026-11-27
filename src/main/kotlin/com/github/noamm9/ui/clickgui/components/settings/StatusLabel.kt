package com.github.noamm9.ui.clickgui.components.settings

import com.github.noamm9.config.ConfigHolder
import java.awt.Color

/** A short piece of live state drawn next to a setting's name, e.g. whether Auto Tune has found its offset yet. */
class StatusLabel(val text: String, val colour: Color = Color(140, 140, 140))

/**
 * fork: settings that carry live state register a label here instead of the widget holding a field, because a widget
 * is rebuilt every time the config window opens while the setting itself lives for the whole session.
 */
object StatusLabels {
    private val byConfig = HashMap<ConfigHolder<*>, () -> StatusLabel?>()

    operator fun set(config: ConfigHolder<*>, label: () -> StatusLabel?) {
        byConfig[config] = label
    }

    fun of(config: ConfigHolder<*>): StatusLabel? = byConfig[config]?.invoke()
}
