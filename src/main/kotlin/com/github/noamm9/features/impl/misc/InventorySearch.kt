package com.github.noamm9.features.impl.misc

import com.github.noamm9.config.types.ColorSetting
import com.github.noamm9.config.types.ToggleSetting
import com.github.noamm9.event.impl.*
import com.github.noamm9.features.Feature
import com.github.noamm9.ui.clickgui.components.settings.Style
import com.github.noamm9.ui.hud.HudElement
import com.github.noamm9.ui.utils.Resolution
import com.github.noamm9.ui.utils.TextInputHandler
import com.github.noamm9.utils.ChatUtils.removeFormatting
import com.github.noamm9.utils.ChatUtils.unformattedText
import com.github.noamm9.utils.NumbersUtils
import com.github.noamm9.utils.render.Render2D.drawCenteredString
import com.github.noamm9.utils.render.Render2D.drawRect
import com.github.noamm9.utils.render.Render2D.highlight
import gg.essential.universal.UMinecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.client.input.MouseButtonInfo
import net.minecraft.core.component.DataComponents
import net.minecraft.world.item.component.ItemLore
import net.minecraft.world.item.ItemStack
import com.mojang.blaze3d.platform.InputConstants
import java.awt.Color

object InventorySearch: Feature("Lets you search in inventory and supports math") {
    private val ignoreCaps by ToggleSetting("Ignore Caps", true)
    private val searchLore by ToggleSetting("Search Lore", true)
    val highlightColor by ColorSetting("Highlight Color", Color.RED)

    private var searchQuery = ""
    private var expressionResult: Double? = null
    private val searchHandler = TextInputHandler({ searchQuery }) {
        expressionResult = evaluateExpression(it)
        searchQuery = it
    }

    // fork: upstream moved `isSearching` and `matches` to the bottom of the object, and deleted the
    // `color` alias. The fork's copy of this block is dropped here rather than kept in both places,
    // but `color` and `matchKey` are NOT dropped: upstream has no equivalent of either, and the
    // fork's own storage overlay reads both — `InventorySearch.color` at StorageOverlayScreen:238
    // and :310, `InventorySearch.matchKey` at :343. Both are re-added on the surviving block below.
    private lateinit var searchHud: HudElement
    private const val WIDTH = 200f
    private const val HEIGHT = 22f

    override fun init() {
        searchHud = hudElement(
            shouldDraw = { false },
            centered = { true }
        ) { context, example ->
            searchHandler.x = - WIDTH / 2
            searchHandler.y = 0f
            searchHandler.width = WIDTH
            searchHandler.height = HEIGHT

            val localMouseX = (Resolution.getMouseX() - searchHud.x) / searchHud.scale
            val localMouseY = (Resolution.getMouseY() - searchHud.y) / searchHud.scale

            context.drawRect(- WIDTH / 2, 0f, WIDTH, HEIGHT, Color(15, 15, 15, 200))
            val color = if (searchHandler.listening) Style.accentColor else Color(255, 255, 255, 30)
            context.drawRect(- WIDTH / 2, HEIGHT - 1, WIDTH, 1f, color)

            if (example || searchQuery.isEmpty() && ! searchHandler.listening) context.drawCenteredString("§8Search...", 0f, 6f)
            else if (expressionResult != null) searchHandler.draw(context, localMouseX, localMouseY, " = §e${NumbersUtils.formatComma(expressionResult)}")
            else searchHandler.draw(context, localMouseX, localMouseY)

            WIDTH to HEIGHT
        } defaults {
            x = Resolution.width / 2f
            y = Resolution.height - 30f - HEIGHT / 2f
        }

        register<ScreenEvent.PostRender> {
            if (UMinecraft.currentScreenObj !is AbstractContainerScreen<*>) return@register

            Resolution.push(event.context)
            searchHud.renderElement(event.context, false)
            Resolution.pop(event.context)
        }

        register<MouseClickEvent> {
            if (UMinecraft.currentScreenObj !is AbstractContainerScreen<*>) return@register
            if (event.action == InputConstants.RELEASE) searchHandler.mouseReleased()
            if (event.action != InputConstants.PRESS) return@register

            val x = (Resolution.getMouseX() - searchHud.x) / searchHud.scale
            val y = (Resolution.getMouseY() - searchHud.y) / searchHud.scale
            val mbe = MouseButtonEvent(0.0, 0.0, MouseButtonInfo(event.button, event.action))

            if (searchHandler.mouseClicked(x, y, mbe)) event.isCanceled = true
        }

        register<KeyboardEvent.CharTyped> {
            if (UMinecraft.currentScreenObj !is AbstractContainerScreen<*>) return@register
            if (! searchHandler.listening) return@register
            searchHandler.keyTyped(event.charEvent)
            event.isCanceled = true
        }

        register<KeyboardEvent.KeyPressed> {
            if (UMinecraft.currentScreenObj !is AbstractContainerScreen<*>) return@register

            if (event.keyEvent.key == InputConstants.KEY_F && event.keyEvent.hasControlDown()) {
                searchHandler.listening = ! searchHandler.listening
                event.isCanceled = true
                return@register
            }

            if (! searchHandler.listening) return@register
            searchHandler.keyPressed(event.keyEvent)
            event.isCanceled = true
        }

        register<ContainerEvent.Render.Slot.Pre> {
            if (! matches(event.slot.item)) return@register
            event.slot.highlight(event.context, highlightColor.value, 3)
        }
    }

    override fun onDisable() {
        super.onDisable()
        expressionResult = null
        searchQuery = ""
    }

    // fork: upstream deleted this alias when it made `highlightColor` public, but the fork's own
    // storage overlay reads it by that name (StorageOverlayScreen:238, :310), so it is restored
    // here rather than rewriting those call sites.
    val color get() = highlightColor.value

    /// fork: identifies everything [matches] depends on, so a caller that runs it over the same
    /// stacks every frame can memoise the verdicts and redo the work only when this changes.
    /// Read by StorageOverlayScreen:343. Upstream has no equivalent.
    /// the two flags render as a fixed set of prefixes, so no separator is needed to keep
    /// different (flags, query) combinations from colliding
    val matchKey get() = "${ignoreCaps.value}-${searchLore.value}-$searchQuery"

    val isSearching get() = enabled && searchQuery.isNotBlank()

    fun matches(stack: ItemStack): Boolean {
        // upstream's `!enabled` guard, which arrived with its "not resetting on disable" fix, on top
        // of the fork's lore walk below. The two are independent: the guard is about a disabled
        // feature, the walk is about not rebuilding every lore line as a formatted string.
        if (! enabled || searchQuery.isBlank() || stack.isEmpty) return false
        if (stack.hoverName.unformattedText.contains(searchQuery, ignoreCaps.value)) return true
        if (! searchLore.value) return false
        /// fork: walks the lore components directly. `lore` would build a formatted string for every
        /// line of every stack just to have the formatting stripped off again, and this runs per
        /// stack per frame while the storage overlay filters pages.
        return stack.getOrDefault(DataComponents.LORE, ItemLore.EMPTY).styledLines().any {
            it.string.removeFormatting().contains(searchQuery, ignoreCaps.value)
        }
    }

    // Shunting Yard Algorithm
    private fun evaluateExpression(expr: String): Double? {
        if (expr.isBlank()) return null
        if (expr.none { it.isDigit() }) return null

        val operators = mapOf(
            "+" to (1 to false),
            "-" to (1 to false),
            "*" to (2 to false),
            "x" to (2 to false),
            "/" to (2 to false),
            "u-" to (3 to true) // unary minus
        )

        val tokens = mutableListOf<String>()
        var i = 0

        while (i < expr.length) when {
            expr[i].isWhitespace() -> i ++

            (expr[i] == '+' || expr[i] == '-') &&
                (tokens.isEmpty() || tokens.last() == "(" || tokens.last() in operators) -> {
                if (expr[i] == '-') tokens.add("u-")
                i ++
            }

            expr[i].isDigit() || expr[i] == '.' -> {
                val start = i
                while (i < expr.length && (expr[i].isDigit() || expr[i] == '.')) i ++
                if (i < expr.length && expr[i].lowercaseChar() in "kmbt") i ++
                tokens.add(expr.substring(start, i))
            }

            expr[i] in "+-*x/()" -> {
                tokens.add(expr[i].toString())
                i ++
            }

            else -> return null
        }

        val output = mutableListOf<String>()
        val stack = ArrayDeque<String>()

        for (token in tokens) {
            val numCheck = NumbersUtils.parseCompactNumberDouble(token)
            when {
                numCheck != null -> output.add(token)

                token == "(" -> stack.addFirst(token)

                token == ")" -> {
                    while (stack.isNotEmpty() && stack.first() != "(") output.add(stack.removeFirst())
                    if (stack.isEmpty() || stack.removeFirst() != "(") return null
                }

                token in operators -> {
                    val (currentPrec, currentRightAssoc) = operators[token] !!
                    while (stack.isNotEmpty() && stack.first() in operators) {
                        val (topPrec, _) = operators[stack.first()] !!
                        val shouldPop = topPrec > currentPrec || (topPrec == currentPrec && ! currentRightAssoc)
                        if (! shouldPop) break
                        output.add(stack.removeFirst())
                    }
                    stack.addFirst(token)
                }

                else -> return null
            }
        }

        while (stack.isNotEmpty()) {
            if (stack.first() == "(" || stack.first() == ")") return null
            output.add(stack.removeFirst())
        }

        val evalStack = ArrayDeque<Double>()

        for (token in output) {
            val num = NumbersUtils.parseCompactNumberDouble(token)

            when {
                num != null -> evalStack.addFirst(num)

                token == "u-" -> {
                    if (evalStack.isEmpty()) return null
                    evalStack.addFirst(- evalStack.removeFirst())
                }

                token in operators -> {
                    if (evalStack.size < 2) return null

                    val b = evalStack.removeFirst()
                    val a = evalStack.removeFirst()

                    val res = when (token) {
                        "+" -> a + b
                        "-" -> a - b
                        "*", "x" -> a * b
                        "/" -> if (b == 0.0) return null else a / b
                        else -> return null
                    }
                    evalStack.addFirst(res)
                }

                else -> return null
            }
        }

        val result = evalStack.singleOrNull() ?: return null
        return result.takeIf { it.isFinite() }
    }
}