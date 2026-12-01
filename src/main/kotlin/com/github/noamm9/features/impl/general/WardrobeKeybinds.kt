package com.github.noamm9.features.impl.general

//#if CHEAT
//#endif
import com.github.noamm9.NoammAddons
import com.github.noamm9.config.types.KeybindSetting
import com.github.noamm9.config.types.ToggleSetting
import com.github.noamm9.event.impl.*
import com.github.noamm9.features.Feature
import com.github.noamm9.mixin.IKeyMapping
import com.github.noamm9.utils.*
import com.github.noamm9.utils.ChatUtils.unformattedText
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.minecraft.network.protocol.game.*
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

object WardrobeKeybinds: Feature("Make it possible to bind armor slots to your keyboard.") {
    private val closeAfterUse by ToggleSetting("Auto Close On Use")
    private val preventUnequip by ToggleSetting("Prevent Unequip")
    private val useHotbarBinds by ToggleSetting("Use Hotbar Binds")
    private val keybinds = (1 .. 9).mapIndexed { index, slot ->
        KeybindSetting("Wardrobe Slot $slot", InputConstants.KEY_1 + index)
            .hideIf { useHotbarBinds.value }.apply(configSettings::add)
    }

    private val wardrobeMenuRegex = Regex("""^\(\d+/\d+\) Armor Sets$""")
    private var lastClick = System.currentTimeMillis()
    private var inWardrobeMenu = false
    @Volatile private var pendingAutoClose = false /// fork: @Volatile, written from the timeout thread
    /// fork: the cached Armor Sets menu of Engineer Client's 50 Ping Menus (see PingMenusCompat): clicks on it are queued and replayed into the real one.
    private val inFakeMenu get() = PingMenusCompat.isFakeMenu(wardrobeMenuRegex)
    /// fork: set when the cached menu was closed with a click queued; armed into [pendingAutoClose] once Engineer Client has replayed the
    /// click and closed the real menu (its close packet), so the menu Hypixel re-opens after the equip is closed too, but the first real open is not.
    @Volatile private var armAfterFakeClose = false
    /// fork: the 3 s clear timers below take a generation, so a timer from an earlier arm cannot clear a flag armed since
    @Volatile private var autoCloseGen = 0
    @Volatile private var fakeCloseGen = 0
    private val keyMap = listOf(36, 37, 38, 39, 40, 41, 42, 43, 44)

    private val hotbarKeyMap by lazy {
        mc.options.keyHotbarSlots.withIndex().associate { (i, key) -> (key as IKeyMapping).key.value to i }
    }

    override fun init() {
        register<MainThreadPacketReceivedEvent.Pre> {
            if (event.packet is ClientboundOpenScreenPacket) {
                inWardrobeMenu = event.packet.title.unformattedText.matches(wardrobeMenuRegex)
            }
            else if (event.packet is ClientboundContainerClosePacket && inWardrobeMenu) {
                inWardrobeMenu = false
            }
        }

        register<PacketEvent.Sent> {
            if (armAfterFakeClose && event.packet is ServerboundContainerClosePacket) { /// fork
                armAfterFakeClose = false
                inWardrobeMenu = false // the real menu is closed now; if Hypixel does not re-open it nothing else would clear this
                armAutoClose()
                return@register
            }
            if (event.packet is ServerboundContainerClosePacket && inWardrobeMenu) {
                inWardrobeMenu = false
                pendingAutoClose = false
            }
        }

        register<MainThreadPacketReceivedEvent.Post> {
            if (! pendingAutoClose) return@register
            val packet = event.packet as? ClientboundOpenScreenPacket ?: return@register
            if (! packet.title.unformattedText.matches(wardrobeMenuRegex)) return@register

            pendingAutoClose = false
            // fork: the cheat jar closes the re-opened menu at once; the legit jar closes it a couple of ticks later.
            if (NoammAddons.isCheat) player.closeContainer()
            else {
                val containerId = player.containerMenu.containerId
                ThreadUtils.scheduledTask((0 .. 1).random()) {
                    if (mc.player?.containerMenu?.containerId == containerId) mc.player?.closeContainer()
                }
            }
        }

        register<ContainerEvent.Keyboard> {
            if (! inWardrobeMenu && ! inFakeMenu) return@register
            if (System.currentTimeMillis() - lastClick < 300) return@register
            if (event.key.equalsOneOf(InputConstants.KEY_ESCAPE, KeyMappingHelper.getBoundKeyOf(mc.options.keyInventory).value)) return@register
            val index = if (useHotbarBinds.value) hotbarKeyMap[event.key] ?: return@register
            else keybinds.withIndex().find { (_, key) -> key.isDown() }?.index ?: return@register
            val slot = keyMap.getOrNull(index)?.takeUnless { player.containerMenu.getSlot(it).item == ItemStack.EMPTY } ?: return@register
            event.isCanceled = true

            if (isSlotEquipped(slot) && preventUnequip.value) return@register

            GuiUtils.clickSlot(slot, GuiUtils.ButtonType.LEFT)

            lastClick = System.currentTimeMillis()
            if (closeAfterUse.value) closeAfterReopen()
        }

        register<ContainerEvent.MouseClick> {
            if (! inWardrobeMenu && ! inFakeMenu) return@register
            if (System.currentTimeMillis() - lastClick < 300) return@register
            if (event.button.equalsOneOf(InputConstants.MOUSE_BUTTON_LEFT, InputConstants.MOUSE_BUTTON_RIGHT, InputConstants.MOUSE_BUTTON_MIDDLE)) return@register
            val index = if (useHotbarBinds.value) hotbarKeyMap[event.button] ?: return@register
            else keybinds.withIndex().find { (_, key) -> key.isDown() }?.index ?: return@register
            val slot = keyMap.getOrNull(index)?.takeUnless { player.containerMenu.getSlot(it).item == ItemStack.EMPTY } ?: return@register
            event.isCanceled = true

            if (isSlotEquipped(slot) && preventUnequip.value) return@register

            GuiUtils.clickSlot(slot, GuiUtils.ButtonType.LEFT)

            lastClick = System.currentTimeMillis()
            if (closeAfterUse.value) closeAfterReopen()
        }
    }

    private fun isSlotEquipped(slot: Int) = player.containerMenu.slots[slot].item.`is`(Items.DYE.lime())

    fun closeAfterReopen() {
        if (PingMenusCompat.isFakeMenu) { /// fork: through the cached menu's screen, see LoadoutKeybinds.click
            armFakeClose()
            mc.gui.screen()?.onClose()
            return
        }
        // fork: the cheat jar closes on the click; the legit jar closes a couple of ticks later, so the menu is not
        // shut in the same instant the equip was clicked. The flag is armed only after our own close has gone out,
        // because the Sent handler clears it on any close while the menu is up.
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
}