package com.github.noamm9.features.impl.dungeon

import com.github.noamm9.config.types.SliderSetting
import com.github.noamm9.config.types.ToggleSetting
import com.github.noamm9.event.EventBus
import com.github.noamm9.event.impl.ChatMessageEvent
import com.github.noamm9.event.impl.DungeonEvent
import com.github.noamm9.event.impl.WorldChangeEvent
import com.github.noamm9.features.Feature
import com.github.noamm9.utils.*
import com.github.noamm9.utils.dungeons.DungeonListener
import com.github.noamm9.utils.dungeons.enums.DungeonClass
import com.github.noamm9.utils.items.ItemUtils.skyblockId
import com.github.noamm9.utils.location.LocationUtils

object AutoGFS: Feature("Automatically refills dungeon items from your sacks using /gfs while in dungeons.") {
    /// fork: refill once when the run starts instead of topping items up every few seconds all run.
    private val onlyAtStart by ToggleSetting("Only At Run Start", true).withDescription("Refill once when the dungeon run starts instead of checking all run.")
    private val delay by SliderSetting("Check Delay", 20.0, 5.0, 60.0, 1.0, "s").withDescription("How often to check for refills.").hideIf { onlyAtStart.value }

    private val refillPearl by ToggleSetting("Refill Pearl")
    private val refillTNT by ToggleSetting("Refill TNT")
    private val refillJerry by ToggleSetting("Refill Jerry")
    private val refillLeaps by ToggleSetting("Refill Leaps")
    private val refillTwilight by ToggleSetting("Refill Twilight").withDescription("Refills Twilight during M7 boss phases. Keeps a full stack when playing Mage, including in boss.")

    private val pyTwilight by ToggleSetting("Refill after lightning", true).section("Twilight").showIf { refillTwilight.value }
    private val coreTwilight by ToggleSetting("Refill in Core").showIf { refillTwilight.value }
    private val p5Twilight by ToggleSetting("Refill after M7 relics", true).showIf { refillTwilight.value }
    private val twilightAmount by SliderSetting("Twilight Amount", 8, 4, 32, 1).withDescription("The amount of Twilight you want the auto to pull out of sacks").showIf { (p5Twilight.value || pyTwilight.value) && refillTwilight.value }

    private val p5Message = Regex("^\\[BOSS] Wither King: I no longer wish to fight, but I know that will not stop you\\.$")
    private val pyMessage1 = Regex("^\\[BOSS] Storm: (ENERGY HEED MY CALL|THUNDER LET ME BE YOUR CATALYST)!$")
    private var pyHappened = false

    private val sackEmptyMessage = Regex("^You have no (.+) in your Sacks!$")
    private val emptySacks = mutableSetOf<String>()
    private var refillCursor = 0
    /** when the shared sack listener may be unregistered; see [gfs] */
    @Volatile private var sackListenerExpiry = 0L

    override fun init() {
        register<WorldChangeEvent> {
            pyHappened = false
            emptySacks.clear()
            requestedAt.clear()
        }

        ThreadUtils.loop({ delay.value * 1000 }) {
            // fork: ThreadUtils.loop runs on Dispatchers.Default, and refill() walks the player's inventory (and can
            // send a command) - it has to hop to the client thread like the run-start path below does
            if (! onlyAtStart.value) mc.execute { refill() }
        }
        /// fork: posted from DungeonListener's coroutine once Mort's map line arrives and classes are known,
        /// so the refill hops to the client thread before it reads the inventory.
        register<DungeonEvent.RunStartedEvent> { if (onlyAtStart.value) mc.execute { refill(atStart = true) } }

        register<ChatMessageEvent> {
            if (! refillTwilight.value) return@register
            if (! LocationUtils.inDungeon) return@register
            if (! LocationUtils.inBoss) return@register
            if (LocationUtils.dungeonFloor != "M7") return@register
            val clazz = DungeonListener.thePlayer?.clazz ?: return@register
            if (clazz == DungeonClass.Mage) return@register
            val msg = event.unformattedText

            val dps = clazz.equalsOneOf(DungeonClass.Archer, DungeonClass.Berserk)
            fun fn() = gfs("twilight_arrow_poison", twilightAmount.value)

            when {
                coreTwilight.value && msg == "The Core entrance is opening!" && dps -> fn()
                p5Twilight.value && ! dps && p5Message.matches(msg) -> fn()
                pyTwilight.value && ! pyHappened && clazz == DungeonClass.Archer && pyMessage1.matches(msg) -> fn().also { pyHappened = true }
            }
        }
    }

    private val chatListener = EventBus.listener<ChatMessageEvent> {
        val item = sackEmptyMessage.matchEntire(event.unformattedText)?.groupValues?.get(1) ?: return@listener
        emptySacks.add(item.lowercase().replace(" ", "_"))
        listener.unregister()
    }

    private fun refill(atStart: Boolean = false) {
        if (! enabled || ! LocationUtils.inDungeon) return
        if (mc.gui.screen() != null) return
        if (DungeonListener.thePlayer?.isDead == true) return

        var pearlCount = 0
        var jerryCount = 0
        var tntCount = 0
        var leapCount = 0
        var twilightCount = 0

        for (stack in player.inventory.nonEquipmentItems) when (stack.skyblockId) {
            "ENDER_PEARL" -> pearlCount += stack.count
            "INFLATABLE_JERRY" -> jerryCount += stack.count
            "SUPERBOOM_TNT" -> tntCount += stack.count
            "SPIRIT_LEAP" -> leapCount += stack.count
            "TWILIGHT_ARROW_POISON" -> twilightCount += stack.count
        }

        /// fork: at run start top up any shortfall, including from empty; the periodic check keeps upstream's
        /// "you already carry some, and at least 4 are missing" gate so it never runs /gfs for one pearl.
        val pending = listOf(
            RefillEntry(pearlCount, 16, "ender_pearl", refillPearl.value),
            RefillEntry(jerryCount, 64, "inflatable_jerry", refillJerry.value),
            RefillEntry(tntCount, 64, "superboom_tnt", refillTNT.value),
            RefillEntry(leapCount, 16, "spirit_leap", refillLeaps.value),
            RefillEntry(twilightCount, 64, "twilight_arrow_poison", refillTwilight.value && DungeonListener.thePlayer?.clazz == DungeonClass.Mage),
        ).filter { it.enabled && (atStart || it.current > 0) && it.max - it.current >= (if (atStart) 1 else 4) && it.gfsName !in emptySacks && ! recentlyRequested(it.gfsName) }

        if (pending.isEmpty()) return
        /// fork: with Only At Run Start this is the only refill that runs, so it tops up everything at once
        /// instead of one item per check.
        if (atStart) return pending.forEach { gfs(it.gfsName, it.max - it.current) }
        val target = pending[refillCursor % pending.size]
        refillCursor ++
        gfs(target.gfsName, target.max - target.current)
    }

    /// fork: a /gfs lands seconds after it is asked for (it waits in the 3 s command queue behind the others), so a
    /// second check inside that window - the run-start event arriving twice, or the next periodic check - counted the
    /// same shortfall again and asked for it twice: the Inflatable Jerry over-refill. One request per item per 20 s.
    private val requestedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /// fork: nanoTime, not wall clock - currentTimeMillis can step (NTP correction) and would either let a second
    /// request through inside the 20 s window or suppress a real refill after a forward step.
    private fun recentlyRequested(id: String) = System.nanoTime() - (requestedAt[id] ?: 0L) < 20_000_000_000L

    private fun gfs(id: String, count: Int) {
        requestedAt[id] = System.nanoTime()
        ChatUtils.sendCommand("gfs $id $count", 3000)
        // fork: one shared listener, but a timer per request. The command queue holds each command ~3 s, so a
        // request made 2 s after another has its reply at ~5 s while the first request's timer unregisters the
        // listener at 5 s - that sack never learned it was empty and was re-requested every 20 s for the run
        sackListenerExpiry = System.nanoTime() + 5_000_000_000L
        ThreadUtils.setTimeout(5000) { if (System.nanoTime() >= sackListenerExpiry) chatListener.unregister() }
        chatListener.register()
    }

    private data class RefillEntry(val current: Int, val max: Int, val gfsName: String, val enabled: Boolean)
}