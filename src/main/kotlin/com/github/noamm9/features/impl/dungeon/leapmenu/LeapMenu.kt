package com.github.noamm9.features.impl.dungeon.leapmenu

import com.github.noamm9.NoammAddons
import com.github.noamm9.config.types.ColorSetting
import com.github.noamm9.config.types.DropdownSetting
import com.github.noamm9.config.types.KeybindSetting
import com.github.noamm9.config.types.ListSetting
import com.github.noamm9.config.types.SliderSetting
import com.github.noamm9.config.types.TextInputSetting
import com.github.noamm9.config.types.ToggleSetting
import com.github.noamm9.event.impl.ChatMessageEvent
import com.github.noamm9.event.impl.CheckEntityRenderEvent
import com.github.noamm9.event.impl.ContainerEvent
import com.github.noamm9.event.impl.KeyboardEvent
import com.github.noamm9.event.impl.MainThreadPacketReceivedEvent
import com.github.noamm9.event.impl.PacketEvent
import com.github.noamm9.event.impl.ScreenEvent
import com.github.noamm9.event.impl.TickEvent
import com.github.noamm9.features.Feature
import com.github.noamm9.features.impl.dungeon.InstantLeap
import com.github.noamm9.features.impl.dungeon.LeapDebug
import com.github.noamm9.features.impl.dungeon.LeapMenuApi
import com.github.noamm9.features.impl.dungeon.map.DungeonMap
import com.github.noamm9.features.impl.dungeon.map.MapConfig
import com.github.noamm9.init.types.ICustomMenu
import com.github.noamm9.ui.utils.Resolution
import com.github.noamm9.utils.ChatUtils
import com.github.noamm9.utils.ChatUtils.unformattedText
import com.github.noamm9.utils.GuiUtils
import com.github.noamm9.utils.SoundUtils
import com.github.noamm9.utils.containsOneOf
import com.github.noamm9.utils.dungeons.DungeonListener
import com.github.noamm9.utils.dungeons.DungeonPlayer
import com.github.noamm9.utils.dungeons.enums.DungeonClass
import com.github.noamm9.utils.items.ItemUtils.skyblockId
import com.github.noamm9.utils.location.LocationUtils
import com.github.noamm9.utils.remove
import com.github.noamm9.utils.render.Render2D.drawCenteredString
import com.github.noamm9.utils.uppercaseFirst
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.protocol.game.ClientboundContainerClosePacket
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Items

object LeapMenu: Feature("Custom Leap Menu and leap message"), ICustomMenu {
    internal val customLeapMenu by ToggleSetting("Leap Menu", false).section("Custom Menu")
    internal val scale by SliderSetting("Menu Scale", 50f, 30, 100, 1).showIf { customLeapMenu.value }.section("Default")
    val showLastDoorOpener by ToggleSetting("Show Last Door Opener", false).showIf { customLeapMenu.value }
    /// fork (owner, 2026-11-27): the colour was fixed grey; this is its setting (default: the grey it always was)
    val doorOpenerColor by ColorSetting("Door Opener Color", java.awt.Color(135, 135, 135), false).withDescription("Colour of the last door opener's box (white while hovered).").showIf { customLeapMenu.value && showLastDoorOpener.value }
    val tintDeadPlayers by ToggleSetting("Tint Dead Players", true).showIf { customLeapMenu.value }
    val highlightInCore by ToggleSetting("Highlight Players in core", true).withDescription("Hightlights teammates in green if they are inside core in F7/M7 S3").showIf { customLeapMenu.value }
    internal val leftClickOnly by ToggleSetting("Left Click Only").withDescription("Prevents leaping unless clicked with left mouse button")
    /// fork: Instant Open, see InstantLeap.
    /// fork: a timeline of the leap menu in config/leap-debug.log, see LeapDebug
    val debugLog by ToggleSetting("Leap Debug", false).withDescription("Writes what the leap menu does to config/leap-debug.log (right click, screens, keypresses, use-item packets), to find a menu that opens twice.").showIf { customLeapMenu.value }
    internal val instantOpen by ToggleSetting("Instant Open", true).withDescription("The leap menu opens the moment you right-click a leap, drawn from what's already known of your party, and can be clicked straight away; the leap you pick is clicked in the real menu the instant it arrives. Off: the menu opens when Hypixel sends it.").showIf { customLeapMenu.value }

    private val mapLeap by ToggleSetting("Map Leap", false).withDescription("Click a teammate on the dungeon map to leap to them.").showIf { customLeapMenu.value && DungeonMap.enabled && MapConfig.mapEnabled.value }
    /// fork: the wheel page must be reachable whenever Map Leap is not *actually* active - the old predicate read the
    /// raw setting, so turning the Dungeon Map (or Map Enabled) off left the menu on the wheel path with its toggle hidden
    private val wheelLeap by ToggleSetting("Wheel Leap", false).withDescription("Shows all five players, yourself included, on a wheel, so everyone keeps their slot when you change class (upstream 4d3cbf6e). Map Leap takes priority when it is on.").showIf { customLeapMenu.value && ! (mapLeap.value && DungeonMap.enabled && MapConfig.mapEnabled.value) }
    private val mapLeapAfterBlood by ToggleSetting("After Blood Only", false).withDescription("Use the regular leap menu until the Blood opens, then switch to Map Leap.").showIf { customLeapMenu.value && mapLeap.value }
    val mapLeapScale by SliderSetting("Map Leap Scale", 1.5f, 0.5f, 3f, 0.1f).showIf { customLeapMenu.value && mapLeap.value }.section("Map")

    val sorting by DropdownSetting("Leap Order", 0, arrayListOf("A-Z Class", "A-Z Name", "Odin Sorting", "Custom sorting", "No Sorting")).withDescription("How to sort the leap menu. /na leaporder to configure custom sorting.")
    private val customLeapOrderSetting by ListSetting<String>("Custom Leap Order").hidden()
    private val customLeapTypeSetting by TextInputSetting("Custom Leap Type", "name").hidden()

    private val leapKeybinds by ToggleSetting("Leap Keybinds").showIf { customLeapMenu.value }.section("Leap Keybinds")
    private val keybindMode by DropdownSetting("Mode", 0, listOf("Corners", "Class")).showIf { leapKeybinds.value }
    private val keybindKeys = (0 until 4).map { i -> KeybindSetting("Slot ${1 + i}", InputConstants.KEY_1 + i).showIf { leapKeybinds.value && keybindMode.value == 0 }.apply(configSettings::add) }
    private val classesKeys = DungeonClass.entries.dropLast(1).map { KeybindSetting(it.name.lowercase().uppercaseFirst(), InputConstants.UNKNOWN.value).showIf { leapKeybinds.value && keybindMode.value == 1 }.apply(configSettings::add) }
    private val queueKeybinds by ToggleSetting("Queue Keybinds", true).withDescription("A leap keybind pressed right after right clicking a leap item, before the menu has opened, is held and used once the menu is ready (instead of swapping your hotbar slot).").showIf { leapKeybinds.value }
    private val queueWindow by SliderSetting("Queue Window (ms)", 500f, 100, 1500, 50).withDescription("How long after right clicking a leap item a keybind is still held for the menu, and how long a held keybind waits for the menu before it is dropped.").showIf { leapKeybinds.value && queueKeybinds.value }

    /// fork: queue leap keybinds pressed in the gap between the right click and the menu opening.
    private var leapUsedAt = 0L
    private var queuedKey = - 1
    private var queuedAt = 0L

    internal val announceSpiritLeaps by ToggleSetting("Announce Leap", true).section("Extras")
    internal val leapMsg by TextInputSetting("Leap Message", "Leaping to {name}").withDescription("replaces {name} with the player name").showIf { announceSpiritLeaps.value }
    private val hideAfterLeap by ToggleSetting("Hide Players").withDescription("Hides players for a certain amount of time after you leap")
    private val hideTime by SliderSetting("Hide Time", 3.5, 0.5, 5.0, 0.1).showIf { hideAfterLeap.value }

    data class LeapMenuPlayer(val slotIndex: Int, val player: DungeonPlayer)

    val players = Array<LeapMenuPlayer?>(4) { null }
    private var clicked = false

    internal val wheelLeapEnabled get() = customLeapMenu.value && wheelLeap.value && ! (mapLeapEnabled && ! LocationUtils.inBoss)

    internal val mapLeapEnabled get() = customLeapMenu.value && mapLeap.value && DungeonMap.enabled && MapConfig.mapEnabled.value && (! mapLeapAfterBlood.value || DungeonListener.bloodOpenTime != null)

    private val renderer: LeapMenuRenderer
        get() = when {
            mapLeapEnabled && ! LocationUtils.inBoss -> MapLeapRenderer
            wheelLeapEnabled -> WheelLeapRenderer
            else -> GridLeapRenderer
        }

    private val playerRegex = Regex("(?:\\[.+?] )?(?<name>\\w+)")
    private var shouldHide: Long = 0

    var customLeapOrder: List<String>
        get() = customLeapOrderSetting.value
        set(value) {
            customLeapOrderSetting.value = value.toMutableList()
        }

    var customLeapType: String
        get() = customLeapTypeSetting.value
        set(value) {
            customLeapTypeSetting.value = value
        }

    override fun init() {
        register<ChatMessageEvent> {
            val message = event.unformattedText
            if (! message.endsWith("!")) return@register
            if (! message.startsWith("You have teleported to ")) return@register
            val name = message.remove("You have teleported to ", "!")

            if (announceSpiritLeaps.value) leapMsg.value.replace("{name}", name).takeUnless { it.isBlank() }?.let {
                ChatUtils.sendPartyMessage(it)
            }

            if (hideAfterLeap.value) shouldHide = System.currentTimeMillis() + ((hideTime.value * 1000L).toLong())
        }

        register<CheckEntityRenderEvent> {
            if (System.currentTimeMillis() > shouldHide) return@register
            if (event.entity !is Player) return@register
            if (event.entity == player) return@register
            if (event.entity.distanceToSqr(player) > 4) return@register
            if (DungeonListener.dungeonTeammatesNoSelf.none { it.name == event.entity.name.unformattedText }) return@register
            event.isCanceled = true
        }

        register<ScreenEvent.PreRender> {
            if (! customLeapMenu.value) return@register
            if (! event.screen.isLeapMenu()) return@register
            event.isCanceled = true
            // fork: the menu opened, so the right click is answered; hotkeys pressed after the leap must act at once.
            leapUsedAt = 0L
            // fork: a pick made on Instant Open's stand-in is waiting for this menu's head; it is clicked and closed at once, so
            // it is not drawn (it showed up a second time, then the leap went through)
            if (InstantLeap.holding() && mc.gui.screen() !is InstantLeap.Predicted) return@register

            updateLeapMenu()
            if (queuedKey != - 1) {
                val key = queuedKey
                if (System.currentTimeMillis() - queuedAt > queueWindow.value.toLong()) queuedKey = - 1
                else keyToIndex(key)?.let { index ->
                    if (players[index] != null) {
                        queuedKey = - 1
                        triggerLeap(index)
                        return@register
                    }
                }
            }
            LeapMenuApi.drawBefore(event.context)

            if (players.filterNotNull().isEmpty()) {
                event.context.drawCenteredString(
                    "§4§lNo players found",
                    Resolution.width / 2,
                    Resolution.height / 2,
                    scale = 4
                )
                return@register
            }

            renderer.render(event.context, event.mouseX, event.mouseY)
            // fork: the API's after-boxes hooks draw in screen space; Map Leap has no boxes.
            if (renderer != MapLeapRenderer) LeapMenuApi.drawAfter(event.context)
        }

        register<ContainerEvent.MouseClick> {
            if (! event.screen.isLeapMenu()) return@register
            // the close is deferred to the next key press in the legit jar, so a double click or a second box would
            // otherwise send a second PICKUP into the same live menu
            if (clicked) {
                event.isCanceled = true
                return@register
            }
            if (LeapMenuApi.clickBlocked()) {
                event.isCanceled = true
                return@register
            }

            getKeybindIndex(event.button, mouse = true)?.let {
                event.isCanceled = true
                return@register triggerLeap(it)
            }

            if (event.button != InputConstants.MOUSE_BUTTON_LEFT && leftClickOnly.value) {
                event.isCanceled = true
                return@register
            }

            event.isCanceled = true
            // fork: a click on empty map space is taken too, not passed to the hidden chest slot under it
            val i = renderer.getHoveredIndex() ?: return@register
            triggerLeap(i)
        }

        register<ContainerEvent.Keyboard> {
            if (! event.screen.isLeapMenu()) return@register
            if (clicked) {
                clicked = false
                player.closeContainer()
                // the menu is gone: without this the key that closed it would also trigger a leap, and that click
                // would go out against the inventory menu (container id 0) with a leap-menu slot index
                return@register
            }

            val index = getKeybindIndex(event.key, mouse = false) ?: return@register
            LeapDebug.log { "container key ${event.key} on ${event.screen.javaClass.simpleName} slot=$index" }
            event.isCanceled = true
            triggerLeap(index)
        }

        register<PacketEvent.Sent> {
            if (event.packet is ServerboundUseItemPacket) InstantLeap.noteUseItemSent()
            if (event.packet is ServerboundUseItemPacket) LeapDebug.log { mc.player?.mainHandItem?.skyblockId?.takeIf { it.contains("LEAP") }?.let { "SEND use-item held=$it by ${LeapDebug.who()}" } }
            if (event.packet !is ServerboundUseItemPacket) return@register
            val id = mc.player?.mainHandItem?.skyblockId
            if (id == "SPIRIT_LEAP" || id == "INFINITE_SPIRIT_LEAP") {
                leapUsedAt = System.currentTimeMillis()
                queuedKey = - 1
            }
        }

        register<KeyboardEvent.KeyPressed> {
            if (! queueKeybinds.value || ! leapKeybinds.value || ! customLeapMenu.value) return@register
            if (event.action != InputConstants.PRESS || mc.gui.screen() != null) return@register
            val now = System.currentTimeMillis()
            if (now - leapUsedAt > queueWindow.value.toLong()) return@register
            val key = event.keyEvent.key
            val bound = keybindKeys.any { it.value == key } || classesKeys.any { it.value == key }
            if (! bound) return@register
            LeapDebug.log { "QUEUE key $key (screen=${mc.gui.screen()?.javaClass?.simpleName}, ${now - leapUsedAt}ms after the leap use)" }
            event.isCanceled = true
            queuedKey = key
            queuedAt = now
        }

        register<TickEvent.End> { InstantLeap.tick() }

        register<MainThreadPacketReceivedEvent.Post> {
            if (event.packet is ClientboundContainerClosePacket) clicked = false
            // a menu replaced without a close must not leave the "close on the next key" flag armed
            if (event.packet is ClientboundOpenScreenPacket) clicked = false
            LeapDebug.log {
                val p = event.packet
                if (p is ClientboundContainerClosePacket) "RECV container-close"
                else if (p is net.minecraft.network.protocol.game.ClientboundOpenScreenPacket) "RECV open-screen '${p.title.string}' id=${p.containerId}"
                else null
            }
        }
        register<PacketEvent.Sent> {
            if (event.packet is ServerboundContainerClosePacket) clicked = false
            if (event.packet is ServerboundContainerClosePacket) LeapDebug.log { "SEND container-close by ${LeapDebug.who()}" }
        }
    }

    private fun getKeybindIndex(code: Int, mouse: Boolean): Int? {
        if (! leapKeybinds.value) return null
        return when (keybindMode.value) {
            0 -> keybindKeys.indexOfFirst { it.matches(code, mouse) }.let { slot ->
                if (renderer == WheelLeapRenderer) WheelLeapRenderer.getKeybindIndex(slot) else slot
            }
            1 -> classesKeys.find { it.matches(code, mouse) }?.let { key ->
                players.indexOfFirst { it?.player?.clazz == DungeonClass.fromName(key.name) }
            }

            else -> - 1
        }?.takeIf { it in players.indices }
    }

    fun updateLeapMenu() {
        players.fill(null)

        // fork: Instant Open's stand-in has no heads yet; the boxes are who the real menu will hold.
        if (mc.gui.screen() is InstantLeap.Predicted) {
            sortedTeammates().take(4).forEachIndexed { i, player -> players[i] = LeapMenuPlayer(- 1, player) }
            return
        }

        val loadedHeads = mutableMapOf<String, Int>()
        val menu = player.containerMenu

        for (i in 0 until (menu.slots.size - 36)) {
            val stack = menu.slots[i].item
            if (stack.isEmpty || ! stack.`is`(Items.PLAYER_HEAD)) continue
            val headName = playerRegex.find(stack.hoverName.string)?.groups?.get("name")?.value ?: continue
            loadedHeads[headName] = i
        }

        sortedTeammates().take(4).forEachIndexed { i, player ->
            val slotIndex = loadedHeads[player.name]
            if (slotIndex != null) players[i] = LeapMenuPlayer(slotIndex, player)
        }
    }

    fun sortTeammates(teammates: List<DungeonPlayer>): List<DungeonPlayer> {
        return when (sorting.value) {
            0 -> teammates.sortedWith(compareBy({ it.clazz.ordinal }, { it.name }))
            1 -> teammates.sortedBy { it.name }
            2 -> odinSorting(teammates).filterNotNull()
            3 -> {
                val sorted = teammates.toMutableList()
                sorted.sortWith(Comparator { a, b ->
                    val type = customLeapType.lowercase()
                    val priorityA = when (type) {
                        "name" -> customLeapOrder.indexOf(a.name.lowercase())
                        "class" -> customLeapOrder.indexOf(a.clazz.name.lowercase())
                        else -> - 1
                    }.takeIf { it != - 1 } ?: Int.MAX_VALUE

                    val priorityB = when (type) {
                        "name" -> customLeapOrder.indexOf(b.name.lowercase())
                        "class" -> customLeapOrder.indexOf(b.clazz.name.lowercase())
                        else -> - 1
                    }.takeIf { it != - 1 } ?: Int.MAX_VALUE

                    if (priorityA != priorityB) priorityA.compareTo(priorityB)
                    else when (type) {
                        "name" -> a.name.lowercase().compareTo(b.name.lowercase())
                        "class" -> a.clazz.name.lowercase().compareTo(b.clazz.name.lowercase())
                        else -> 0
                    }
                })
                sorted
            }

            else -> teammates
        }
    }

    /// fork: the Leap Order sort on its own, so LeapMenuApi can say who each box will hold before the menu opens.
    internal fun sortedTeammates(): List<DungeonPlayer> = sortTeammates(DungeonListener.dungeonTeammatesNoSelf)

    private fun keyToIndex(key: Int): Int? = when (keybindMode.value) {
        0 -> keybindKeys.indexOfFirst { it.value == key }.let { slot ->
            if (renderer == WheelLeapRenderer) WheelLeapRenderer.getKeybindIndex(slot) else slot
        }
        1 -> classesKeys.find { it.value == key }?.let { k ->
            players.indexOfFirst { it?.player?.clazz == DungeonClass.fromName(k.name) }
        }

        else -> - 1
    }?.takeIf { it in players.indices }

    private fun triggerLeap(index: Int) {
        val entry = players.getOrNull(index) ?: return
        if (entry.player.isDead) return ChatUtils.modMessage("§3LeapMenu >> §c${entry.player.name} is dead!")

        SoundUtils.playSound(SoundEvents.UI_BUTTON_CLICK, 0.25f, 1f)
        // fork: a pick on Instant Open's stand-in is held for the real menu, which closes itself after the click.
        if (mc.gui.screen() is InstantLeap.Predicted) return InstantLeap.hold(entry.player.name)
        // fork: while the legit jar's delayed pick is in flight the stand-in's entries (slot -1) are still the ones
        // on the real menu's screen; clicking one would send a slot -1 pick and eat the input for nothing
        if (entry.slotIndex < 0) return
        GuiUtils.clickSlot(entry.slotIndex, GuiUtils.ButtonType.LEFT)
        // fork: the cheat jar closes at once, like the click; the legit jar leaves the close to the next keyboard
        // press, so the menu is not shut in the same instant it was clicked.
        if (NoammAddons.isCheat) player.closeContainer() else clicked = true
    }

    fun odinSorting(teammates: List<DungeonPlayer>): Array<out DungeonPlayer?> {
        val neededSorting = odinSorting[DungeonListener.thePlayer?.clazz] ?: return teammates.toTypedArray()

        val quadrants = arrayOfNulls<DungeonPlayer>(4)
        val secondRound = mutableListOf<DungeonPlayer>()

        for (player in teammates) {
            val preferredIndex = neededSorting.indexOf(player.clazz)
            if (preferredIndex != - 1 && preferredIndex < 4 && quadrants[preferredIndex] == null) {
                quadrants[preferredIndex] = player
            }
            else secondRound.add(player)
        }

        for (i in quadrants.indices) {
            if (quadrants[i] == null && secondRound.isNotEmpty()) {
                quadrants[i] = secondRound.removeFirst()
            }
        }

        return quadrants
    }

    /// fork: fixed corners. Archer top-left, Mage top-right, Healer bottom-left, Tank bottom-right; the player's own
    /// class is not in the menu, so Berserk takes that class's corner and everyone else stays put.
    private val fixedCorners = listOf(DungeonClass.Archer, DungeonClass.Mage, DungeonClass.Healer, DungeonClass.Tank)

    private val odinSorting = DungeonClass.entries.filter { it != DungeonClass.Berserk && it in fixedCorners }.associateWith { own ->
        fixedCorners.map { if (it == own) DungeonClass.Berserk else it }
    } + (DungeonClass.Berserk to fixedCorners)

    override fun isActive() = mc.gui.screen()?.isLeapMenu() ?: false
    private fun Screen.isLeapMenu() = enabled && customLeapMenu.value && LocationUtils.inDungeon && title.string.lowercase().containsOneOf("spirit leap", "teleport to player")
}
