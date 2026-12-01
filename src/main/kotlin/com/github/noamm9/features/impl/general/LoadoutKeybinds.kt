package com.github.noamm9.features.impl.general

import com.github.noamm9.NoammAddons
import com.github.noamm9.config.types.KeybindSetting
import com.github.noamm9.config.types.MultiCheckboxSetting
import com.github.noamm9.config.types.ToggleSetting
import com.github.noamm9.event.impl.*
import com.github.noamm9.features.Feature
import com.github.noamm9.mixin.IKeyMapping
import com.github.noamm9.utils.*
import com.github.noamm9.utils.ChatUtils.unformattedText
import com.github.noamm9.utils.items.ItemUtils.lore
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.minecraft.network.protocol.game.*
import net.minecraft.world.inventory.Slot

object LoadoutKeybinds: Feature("Allows you to bind SkyBlock loadout slots to your keyboard.") {
    private val blockBarrierClick by ToggleSetting("Block Barrier Click")
    private val closeAfterUse by ToggleSetting("Auto Close On Use")
    private val keepOpenSlots by MultiCheckboxSetting("Keep Open On", (1 .. 12).associate { "Slot $it" to false }.toMutableMap())
        .withDescription("Loadout slots that won't auto close the menu").showIf { closeAfterUse.value }
    private val useHotbarBinds by ToggleSetting("Use Hotbar Binds")
    private val keybinds = (1 .. 12).mapIndexed { index, slot ->
        KeybindSetting("Loadout Slot $slot", when (index) {
            in 0 .. 8 -> InputConstants.KEY_1 + index
            9 -> InputConstants.KEY_0
            10 -> InputConstants.KEY_MINUS
            11 -> InputConstants.KEY_EQUALS
            else -> InputConstants.UNKNOWN.value
        }).hideIf { useHotbarBinds.value }.apply(configSettings::add)
    }

    private val loadoutMenuRegex = Regex("""^\(\d+/\d+\) Loadouts$""")
    private var lastClick = System.currentTimeMillis()
    private var inLoadoutMenu = false
    /// fork: the cached Loadouts menu of Engineer Client's 50 Ping Menus (see PingMenusCompat): clicks on it are queued and replayed into the real one.
    private val inFakeMenu get() = PingMenusCompat.isFakeMenu(loadoutMenuRegex)
    /// fork: set when the cached menu was closed with a click queued; armed into [pendingAutoClose] once Engineer Client has replayed the
    /// click and closed the real menu (its close packet), so the menu Hypixel re-opens after the equip is closed too, but the first real open is not.
    @Volatile private var armAfterFakeClose = false
    @Volatile private var pendingAutoClose = false
    /// fork: the 3 s clear timers below take a generation, so a timer from an earlier arm cannot clear a flag armed since
    @Volatile private var autoCloseGen = 0
    @Volatile private var fakeCloseGen = 0
    private val slots = listOf(
        14, 15, 16,
        23, 24, 25,
        32, 33, 34,
        41, 42, 43
    )

    private val hotbarKeyMap by lazy {
        mc.options.keyHotbarSlots.withIndex().associate { (i, key) -> (key as IKeyMapping).key.value to i }
    }

    override fun init() {
        register<MainThreadPacketReceivedEvent.Pre> {
            if (event.packet is ClientboundOpenScreenPacket) inLoadoutMenu = event.packet.title.unformattedText.matches(loadoutMenuRegex)
            else if (event.packet is ClientboundContainerClosePacket && inLoadoutMenu) inLoadoutMenu = false
        }

        register<PacketEvent.Sent> {
            if (armAfterFakeClose && event.packet is ServerboundContainerClosePacket) { /// fork
                armAfterFakeClose = false
                inLoadoutMenu = false // the real menu is closed now; if Hypixel does not re-open it nothing else would clear this
                armAutoClose()
                return@register
            }
            if (! inLoadoutMenu) return@register
            if (event.packet !is ServerboundContainerClosePacket) return@register
            inLoadoutMenu = false
            pendingAutoClose = false
        }

        register<MainThreadPacketReceivedEvent.Post> {
            if (! pendingAutoClose) return@register
            val packet = event.packet as? ClientboundOpenScreenPacket ?: return@register
            if (! packet.title.unformattedText.matches(loadoutMenuRegex)) return@register

            // fork: the cheat jar closes the re-opened menu at once; the legit jar closes it a couple of ticks later.
            if (NoammAddons.isCheat) player.closeContainer()
            else {
                val containerId = player.containerMenu.containerId
                ThreadUtils.scheduledTask((0 .. 1).random()) {
                    if (mc.player?.containerMenu?.containerId == containerId) mc.player?.closeContainer()
                }
            }
            pendingAutoClose = false
        }

        register<ContainerEvent.Keyboard> {
            if (! inLoadoutMenu && ! inFakeMenu) return@register
            if (System.currentTimeMillis() - lastClick < 300) return@register
            if (event.key.equalsOneOf(InputConstants.KEY_ESCAPE, KeyMappingHelper.getBoundKeyOf(mc.options.keyInventory).value)) return@register
            val index = if (useHotbarBinds.value) hotbarKeyMap[event.key] ?: return@register
            else keybinds.indexOfFirst(KeybindSetting::isDown).takeUnless { it == - 1 } ?: return@register
            event.isCanceled = true
            click(index)
        }

        register<ContainerEvent.MouseClick> {
            if (! inLoadoutMenu && ! inFakeMenu) return@register
            if (System.currentTimeMillis() - lastClick < 300) return@register
            if (event.button.equalsOneOf(InputConstants.MOUSE_BUTTON_LEFT, InputConstants.MOUSE_BUTTON_RIGHT)) return@register
            val index = if (useHotbarBinds.value) hotbarKeyMap[event.button] ?: return@register
            else keybinds.indexOfFirst { it.matches(event.button, mouse = true) }.takeUnless { it == - 1 } ?: return@register
            event.isCanceled = true
            click(index)
        }

        register<ContainerEvent.SlotClick> {
            if (! blockBarrierClick.value) return@register
            if (! inLoadoutMenu && ! inFakeMenu) return@register
            if (event.slotId != 49) return@register
            event.isCanceled = true
        }
    }

    private fun click(index: Int) {
        val slot = slots[index].takeIf(::isSlotEquipable) ?: return
        val onFake = inFakeMenu /// fork
        GuiUtils.clickSlot(slot, GuiUtils.ButtonType.LEFT)

        lastClick = System.currentTimeMillis()
        if (closeAfterUse.value && keepOpenSlots["Slot ${index + 1}"] != true) {
            /// fork: closing the cached menu through its screen makes Engineer Client replay the queued click and close the real one unseen;
            /// closeContainer() here would send a close packet for the fake container id.
            if (onFake) {
                armFakeClose()
                mc.gui.screen()?.onClose()
                return
            }
            // fork: the cheat jar closes on the click; the legit jar closes a couple of ticks later, so the menu is
            // not shut in the same instant the equip was clicked. The flag is armed only after our own close has
            // gone out - the Sent handler clears it on any close while the menu is up, and arming first would stop
            // the re-opened menu from ever being closed.
            if (NoammAddons.isCheat) {
                player.closeContainer()
                armAutoClose()
            }
            else {
                val containerId = player.containerMenu.containerId
                ThreadUtils.scheduledTask((0 .. 1).random()) {
                    val p = mc.player
                    if (p == null || p.containerMenu.containerId != containerId) return@scheduledTask
                    p.closeContainer()
                    // armed only when our own close really went out: otherwise the next menu the player opens by hand
                    // would be auto-closed a tick later with nothing having asked for it
                    armAutoClose()
                }
            }
        }
    }

    /// fork: the cheat jar used to arm the clear timer before the flag; both now go together, generation-guarded.
    private fun armAutoClose() {
        pendingAutoClose = true
        val gen = ++autoCloseGen
        ThreadUtils.setTimeout(3000) { if (gen == autoCloseGen) pendingAutoClose = false }
    }

    /// fork: same for the cached-menu arm - a stale timer used to clear an arm made after it.
    private fun armFakeClose() {
        armAfterFakeClose = true
        val gen = ++fakeCloseGen
        ThreadUtils.setTimeout(3000) { if (gen == fakeCloseGen) armAfterFakeClose = false }
    }

    private fun isSlotEquipable(slot: Int) = player.containerMenu.getSlot(slot).takeIf(Slot::hasItem)?.item?.lore?.any { it.contains("Left-click to equip!") } ?: false
}