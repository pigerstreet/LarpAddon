package com.github.noamm9.features.impl.general

import com.github.noamm9.config.types.DropdownSetting
import com.github.noamm9.config.types.ToggleSetting
import com.github.noamm9.event.impl.ContainerEvent
import com.github.noamm9.features.Feature
import com.github.noamm9.utils.ChatUtils.unformattedText
import com.github.noamm9.utils.items.ItemUtils.customData
import com.github.noamm9.utils.items.ItemUtils.skyblockId
import com.github.noamm9.utils.location.LocationUtils
import com.github.noamm9.utils.remove
import com.github.noamm9.utils.render.Render2D.drawCenteredString
import com.github.noamm9.utils.render.Render2D.drawString
import com.github.noamm9.utils.render.RenderHelper.width
import com.github.noamm9.utils.uppercaseFirst
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.item.BowItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import kotlin.jvm.optionals.getOrDefault

object ItemOverlays: Feature("Display info about various items.", toggled = true) {
    private val cakeNumbers by ToggleSetting("Cake Numbers").withDescription("Displays the year of the cake in the New Year Cake Bag.")
    private val enchantedBookAbbreviation by ToggleSetting("Enchanted Book Abbreviation").withDescription("Shows the abbreviated name of books with only 1 enchantment")
    private val enchantedBookLevel by ToggleSetting("Enchanted Book Level").withDescription("Shows the tier of books with only 1 enchantment.")
    /// fork: the ultimate enchant of a bow, drawn in the slot (owner, 2026-12-01). Terminators only by default;
    /// switch to "All bows" wider, or "Off". engineerClient may add this upstream later — then this section and its
    /// two call sites go, unless the abbreviation set here is wanted.
    private val bowUltimate by DropdownSetting("Bow Ultimate Enchant", 1, listOf("Off", "Terminators only", "All bows"))
        .withDescription("Shows the ultimate enchant of a bow in the slot without hovering it (SE, Dupl, FT).")

    override fun init() {
        register<ContainerEvent.Render.Slot.Post> {
            onSlotDraw(event.context, event.slot.item, event.slot.x, event.slot.y)
        }
    }

    fun onSlotDraw(context: GuiGraphicsExtractor, stack: ItemStack, x: Int, y: Int) {
        if (! enabled || ! LocationUtils.inSkyblock) return
        if (cakeNumbers.value && stack.`is`(Items.CAKE)) {
            val name = stack.hoverName.unformattedText
            if ("New Year Cake (Year " in name) {
                val year = name.remove("New Year Cake (Year ", ")").trim()
                context.drawCenteredString("&b$year", x + 8, y + 8, scale = 0.8)
            }
        }

        if ((enchantedBookAbbreviation.value || enchantedBookLevel.value) && stack.`is`(Items.ENCHANTED_BOOK) && stack.skyblockId.startsWith("ENCHANTMENT_")) {
            stack.customData.getCompoundOrEmpty("enchantments").takeIf { it.keySet().size == 1 }?.let { enchantments ->
                val name = enchantments.keySet().first()
                val level = enchantments.getInt(name).getOrDefault("").toString()
                var scale = 0.8

                val prefix = run {
                    val parts = name.split("_")
                    if (parts[0] == "ultimate") "§d§l" + parts.drop(1).filter(String::isNotEmpty).joinToString("") { s -> s.take(1).uppercase() }.also {
                        if (parts.size > 3) scale = 0.6
                    }
                    else if (parts.size > 1) parts.joinToString("") { s -> s[0].uppercase() }
                    else parts[0].take(3).uppercaseFirst() + "."
                }

                if (enchantedBookAbbreviation.value) context.drawString(prefix, x, y, scale = scale)
                if (enchantedBookLevel.value && level.isNotEmpty()) context.drawString(level, x + 17 - level.width(), y + 9)
            }
        }

        if (bowUltimate.value != 0) drawBowUltimate(context, stack, x, y)
    }

    /// fork: the hotbar draws through `Hud.extractSlot`, and only this label is wanted there — the cake and book
    /// overlays keep the scope they had before this patch.
    fun onHotbarSlotDraw(context: GuiGraphicsExtractor, stack: ItemStack, x: Int, y: Int) {
        if (! enabled || ! LocationUtils.inSkyblock || bowUltimate.value == 0) return
        drawBowUltimate(context, stack, x, y)
    }

    private fun drawBowUltimate(context: GuiGraphicsExtractor, stack: ItemStack, x: Int, y: Int) {
        // fork: the type test runs first for both modes, so the non-bow slots of a chest or the hotbar never pay for the
        // skyblockId lookup (it allocates an Optional per call, and this runs per slot per frame).
        if (stack.item !is BowItem) return
        if (bowUltimate.value == 1 && stack.skyblockId != "TERMINATOR") return

        val ultimate = stack.customData.getCompoundOrEmpty("enchantments").keySet().firstOrNull { it.startsWith("ultimate_") } ?: return
        val abbreviation = ultimateAbbreviation(ultimate.removePrefix("ultimate_"))
        // fork (owner, 2026-12-01): a little down and to the right of the slot's corner, clear of the rarity overlay's
        // border.
        context.drawString("§d§l$abbreviation", x + 2, y + 2, scale = if (abbreviation.length > 2) 0.6 else 0.8)
    }

    /// fork: SE / Dupl / FT are the owner's abbreviations; anything else falls back to initials (`OFA`) or a short word.
    private fun ultimateAbbreviation(enchantId: String): String = when (enchantId) {
        "soul_eater" -> "SE"
        "duplex", "reiterate" -> "Dupl"
        "fatal_tempo" -> "FT"
        "one_for_all" -> "OFA"
        else -> enchantId.split("_").filter { it.isNotEmpty() }.let { parts ->
            if (parts.size > 1) parts.joinToString("") { part -> part.first().uppercase() }
            else parts.firstOrNull()?.replaceFirstChar { it.uppercase() }?.take(4) ?: enchantId.take(4).uppercase()
        }
    }
}