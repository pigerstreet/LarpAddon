package com.github.noamm9.features.impl.dungeon

import com.github.noamm9.commands.CommandBuilder
import com.github.noamm9.commands.NaCommand
import com.github.noamm9.config.ConfigManager
import com.github.noamm9.config.types.*
import com.github.noamm9.event.impl.*
import com.github.noamm9.features.Feature
import com.github.noamm9.init.types.ICommandProvider
import com.github.noamm9.utils.*
import com.github.noamm9.utils.ChatUtils.addColor
import com.github.noamm9.utils.ChatUtils.formattedText
import com.github.noamm9.utils.ChatUtils.removeFormatting
import com.github.noamm9.utils.ChatUtils.toComponent
import com.github.noamm9.utils.NumbersUtils.romanToDecimal
import com.github.noamm9.utils.NumbersUtils.toFixed
import com.github.noamm9.utils.dungeons.enums.DungeonClass
import com.github.noamm9.utils.items.ItemRarity
import com.github.noamm9.utils.items.ItemUtils.lore
import com.github.noamm9.utils.network.ProfileUtils
import com.github.noamm9.utils.network.cache.ProfileCache
import com.github.noamm9.utils.render.Render2D.drawString
import com.github.noamm9.utils.render.RenderHelper.width
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import net.minecraft.network.chat.*
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import java.util.*
import kotlin.math.abs
import kotlin.random.Random

object PartyFinder: Feature(), ICommandProvider {
    private val showJoinStats by ToggleSetting("Join Stats", true).withDescription("Prints the dungeon stats of a player that joins your party.").section("Join Stats")

    private val showLevelReq by ToggleSetting("Show Level Req", true).withDescription("Shows the red level requirement number.").section("Menu")
    private val showMissingOverlay by ToggleSetting("Show Missing Classes", true).withDescription("Shows missing classes on the head.")
    private val showMenuButton by ToggleSetting("Better PF Button", true).withDescription("Adds a button beside the Party Finder that opens the Better PF site's live F7/M7 party list as a screen. Clicking a party clicks it in the real menu when it is on the page you have open.")

    private val showMissingTooltip by ToggleSetting("Show Missing List", true).withDescription("Shows the list of missing classes at the bottom of the tooltip.").section("Tooltip")
    private val showTooltipStats by MultiCheckboxSetting(
        "Show Player Stats", mutableMapOf(
            "Catacombs Level" to false,
            "Total Secrets & Avg" to false,
            "Magical Power" to false,
            "PB Time" to false
        )
    ).withDescription("Shows player stats (Cata/Secrets/PB) in tooltip.")

    private val autoKick by ToggleSetting("Auto Kick", false).withDescription("Automatically kick players that don't meet requirements.").section("Auto Kick")
    // fork: kick against the floor actually queued in Party Finder (owner, 2026-10-23: never change the setting by hand)
    private val autoKickQueuedFloor by ToggleSetting("Use Queued Floor", true).withDescription("Check joiners against the floor your party is queued for in Party Finder (read from the Group Builder or your listing). Floor and Master Mode are used until a queued floor has been seen.").showIf { autoKick.value }
    private val autoKickFloor by DropdownSetting("Floor", 6, listOf("F1", "F2", "F3", "F4", "F5", "F6", "F7")).showIf { autoKick.value }
    private val masterMode by ToggleSetting("Master Mode", true).showIf { autoKick.value }
    private val informKicked by ToggleSetting("Inform Kicked", false).withDescription("Send a party chat message before kicking.").showIf { autoKick.value }
    // fork: a Maximum Seconds for every floor (F1-F7, M1-M7), each saved on its own - only the selected floor's shows
    // (owner, 2026-10-23: switching floors no longer means setting the time again)
    private val kickFloorLabel get() = (if (masterMode.value) "M" else "F") + (autoKickFloor.value + 1)
    private val effectiveFloorLabel get() = queuedFloorLabel?.takeIf { autoKickQueuedFloor.value } ?: kickFloorLabel
    private val maximumSeconds: Map<String, SliderSetting<Int>> = listOf("F", "M").flatMap { m -> (1 .. 7).map { "$m$it" } }.associateWith { label ->
        // fork: 1-second steps, as upstream's ba568afc asked for, on every floor's slider
        SliderSetting("Maximum Seconds $label", 400, 60, 480, 1, suffix = "s").withDescription("Maximum S+ PB time in seconds on $label.")
            .showIf { autoKick.value && effectiveFloorLabel == label }.also { configSettings.add(it) }
    }
    private val minimumSecrets by SliderSetting("Minimum Secrets", 0, 0, 200, 1, suffix = "k").withDescription("Minimum secrets in thousands.").showIf { autoKick.value }
    private val minimumMagicalPower by SliderSetting("Minimum MP", 0, 0, 3000, 10).withDescription("Minimum MP. Set to 0 to disable. Skipped when Inventory API is off.").showIf { autoKick.value }
    // fork: a joke kick message - a share of joiners who meet the requirements are told their IQ is too low, and stay
    private val iqCheck by ToggleSetting("IQ Check", false).withDescription("Sends a fake kick message in party chat for a made-up shortfall (IQ, height, weight, IRL networth...), e.g. IQ(83/140), to a random share of joiners who meet the requirements. Nobody is kicked for it.").showIf { autoKick.value }
    private val iqMessageChance by SliderSetting("IQ Message Chance", 20, 1, 100, 1, suffix = "%").withDescription("Chance that a joiner who meets the requirements gets a joke kick message.").showIf { autoKick.value && iqCheck.value }
    private val jokeIq by ToggleSetting("Joke: IQ", true).withDescription("IQ(83/140)").showIf { autoKick.value && iqCheck.value }
    private val jokeHeight by ToggleSetting("Joke: Height", true).withDescription("Height(5'3\"/5'10\")").showIf { autoKick.value && iqCheck.value }
    private val jokeWeight by ToggleSetting("Joke: Weight", true).withDescription("Weight(112kg/90kg)").showIf { autoKick.value && iqCheck.value }
    private val jokeNetworth by ToggleSetting("Joke: IRL Networth", true).withDescription("IRL Networth(\$312/\$50k)").showIf { autoKick.value && iqCheck.value }
    private val jokeRizz by ToggleSetting("Joke: Rizz", true).withDescription("Rizz(2/10)").showIf { autoKick.value && iqCheck.value }
    private val jokeAura by ToggleSetting("Joke: Aura", true).withDescription("Aura(-4210/10000)").showIf { autoKick.value && iqCheck.value }

    /// fork: one made-up shortfall for the joke kick message, picked at random from the enabled kinds
    private fun jokeReason(): String? {
        val pool = mutableListOf<() -> String>()
        if (jokeIq.value) pool.add { "IQ(${Random.nextInt(60, 100)}/140)" }
        if (jokeHeight.value) pool.add { val inches = Random.nextInt(56, 67); "Height(${inches / 12}'${inches % 12}\"/5'10\")" }
        if (jokeWeight.value) pool.add { "Weight(${Random.nextInt(95, 141)}kg/90kg)" }
        if (jokeNetworth.value) pool.add { val nw = Random.nextInt(- 2000, 900); "IRL Networth(${if (nw < 0) "-" else ""}\$${abs(nw)}/\$50k)" }
        if (jokeRizz.value) pool.add { "Rizz(${Random.nextInt(0, 4)}/10)" }
        if (jokeAura.value) pool.add { "Aura(-${Random.nextInt(100, 9000)}/10000)" }
        return pool.randomOrNull()?.invoke()
    }

    private val dungeonGroupJoinRegex = Regex("^Party Finder > (\\w{1,16}) joined the dungeon group! \\((\\w+) Level (\\d+)\\)$")
    /// fork (owner 2026-11-28): a player invited or joining the party has no Party Finder line, so Join Stats never
    /// printed for them. Same shape as PartyUtils' own join pattern, including the optional rank prefix.
    private val partyJoinRegex = Regex("^(?:\\[[^]]+] )?(\\w{1,16}) joined the party\\.$")
    private val kickedPlayers = Collections.synchronizedSet(HashSet<String>())

    /// fork: the optional non-word prefix lets a name another mod badged (NoFrills' block list) still match, so a blocked
    /// player gets stats, the missing-class count and the prefetch like everyone else.
    /// fork (2026-11-29): the level's brackets are optional. The listing's member line is the only place the stats, the
    /// missing-class list and the prefetch key on, and it used to be the one shape that silently matched nothing - a line
    /// rendered as "Name: Archer 45" instead of "Name: Archer (45)" left the tooltip exactly as Hypixel wrote it, with no
    /// stats and no "(Loading...)" to say a lookup was even tried.
    private val partyMembersRegex = Regex("^\\s*(?:[^\\w\\s]+\\s*)?(\\w{1,16}):?\\s+(Archer|Tank|Berserk|Healer|Mage)\\s*\\(?\\s*(\\d+)\\s*\\)?\\s*$")
    private val pfTimeRegex = Regex("(?<![\\w:.])(?:sub\\s*)?(?:(\\d+)[:.]?([0-5])([\\dx])|(\\d{1,2}))(?![\\w:]|\\.\\d)", RegexOption.IGNORE_CASE) // https://regex101.com/r/cFt0mB/1
    private val levelRequiredRegex = Regex("Dungeon Level Required:\\s*(\\d+)")
    private val floorRegex = Regex("Floor:\\s*Floor\\s+(\\w+)")
    private val selectedClassRegex = Regex("Currently Selected: (.+)")
    private val selectDungeonClassRegex = Regex("§7View and select a dungeon class\\.")

    /// fork: the tab list's layout placeholders, whose profile names look like `!B-a`. This pattern was
    /// being compiled inside the filter, so a full `Regex` was built for each of the ~80 tab entries on
    /// every keystroke that asked the `pfs` argument for suggestions.
    private val tabPlaceholderRegex = Regex("^![A-Z]-[a-z]$")

    private val classOrder = listOf(DungeonClass.Archer, DungeonClass.Tank, DungeonClass.Berserk, DungeonClass.Healer, DungeonClass.Mage)
    private var selectedClass = DungeonClass.Empty
    private var inPartyFinder = false

    // fork: the floor last seen queued, "F7"/"M7"; kept across lobbies because the party listing is
    private var queuedFloorLabel: String? = null
    private val builderFloorRegex = Regex("^Currently Selected: Floor ([IVX]+)$")
    private val builderTypeRegex = Regex("^Currently Selected: (Master Mode )?The Catacombs$")
    private val listingFloorRegex = Regex("^Floor: Floor ([IVX]+)$")
    private val listingTypeRegex = Regex("^Dungeon: (Master Mode )?The Catacombs$")

    private fun readQueuedFloor(lore: List<String>, typeRegex: Regex, floorRegex: Regex): String? {
        val lines = lore.map { it.removeFormatting().trim() }
        val master = lines.firstNotNullOfOrNull { typeRegex.matchEntire(it) }?.groupValues?.get(1)?.isNotEmpty() ?: return null
        val floor = lines.firstNotNullOfOrNull { floorRegex.matchEntire(it) }?.groupValues?.get(1)?.romanToDecimal() ?: return null
        if (floor !in 1 .. 7) return null
        return (if (master) "M" else "F") + floor
    }

    private val fetchSemaphore = Semaphore(5)
    private val pendingFetches = Collections.synchronizedSet(HashSet<String>())

    /// fork: the slot render below fires once per slot per frame, and for each of the 21 head slots it
    /// rebuilt the whole lore list, stripped the formatting off every line and ran two regexes over each
    /// one - a few hundred regex passes and a couple of hundred throwaway strings every frame the Party
    /// Finder menu was open, all to recompute the same numbers. A head's stack is replaced rather than
    /// edited when the menu refreshes, so the stack itself is a sound key: a refreshed slot misses the
    /// cache and is reparsed, the rest are answered from it.
    ///
    /// Both readings live on one immutable result rather than in fields of their own, so a merge cannot
    /// leave them holding a verdict that belongs to some other head - it either keeps this whole class or
    /// fails to compile.
    private class HeadInfo(lore: List<String>, wantLevel: Boolean, wantClasses: Boolean) {
        val levelRequired: Int
        val missingLines: List<String>

        init {
            var level = 0
            val found = mutableSetOf<DungeonClass>()

            for (line in lore) {
                val cleanLine = line.removeFormatting()
                if (wantLevel) levelRequiredRegex.find(cleanLine)?.groupValues?.get(1)?.toInt()?.let { level = it }
                if (wantClasses) partyMembersRegex.matchEntire(cleanLine)?.destructured?.let { found.add(DungeonClass.fromName(it.component2())) }
            }

            levelRequired = level

            /// fork: the two short lines the overlay draws are a function of the classes just read and of
            /// the class order, and nothing else - so they are folded in here, where a head is parsed once,
            /// rather than rebuilt from that reading for every head on every frame. The shape is the one
            /// the draw site had: the missing initials in declaration order, two to a line, blanks dropped.
            /// The class colour comes from the ClassColors setting via [DungeonClass.code].
            missingLines = if (! wantClasses) emptyList()
            else {
                val missing = classOrder.filter { it !in found }.map { "${it.code}&l${it.name.take(1)}" }
                listOf(
                    missing.take(2).joinToString(""),
                    missing.drop(2).take(2).joinToString("")
                ).filter { it.isNotBlank() }
            }
        }
    }

    /// the keys are weak so the map cannot outlive the menu: Party Finder replaces its listings often,
    /// and once a refreshed slot drops the old stack nothing else holds it. WeakHashMap falls back to
    /// identity here because ItemStack overrides neither equals nor hashCode, which is what is wanted.
    /// Only the render thread touches this, so it needs no synchronizing - unlike [ItemRarity]'s cache.
    private var headCacheKey: Pair<Boolean, Boolean>? = null
    private val headCache = WeakHashMap<ItemStack, HeadInfo>()

    private fun headInfo(stack: ItemStack): HeadInfo {
        val key = showLevelReq.value to showMissingOverlay.value
        if (key != headCacheKey) {
            headCache.clear()
            headCacheKey = key
        }
        return headCache.getOrPut(stack) { HeadInfo(stack.lore, key.first, key.second) }
    }

    /// fork (perf): the tooltip below rebuilt its replacement text for every line of the hovered
    /// listing on every frame the tooltip was open - a strip, a substring, a trim, a template and an
    /// `addColor` per line - and all of it is a function of that line alone, which does not change
    /// while the mouse stays on one head. One entry per line index, keyed on the formatted source
    /// line the way [headCache] is keyed on the stack, so a refreshed listing misses and is rebuilt.
    /// The stats suffix is deliberately NOT in the entry: that answer arrives asynchronously, and it
    /// has to keep being read - and to keep triggering its fetch - on every frame.
    private class TooltipLine(val source: String, val clean: String, val playerName: String, val clazz: DungeonClass?, val level: Int, val head: String)

    private val tooltipLines = ArrayList<TooltipLine?>()

    private fun tooltipLine(index: Int, line: String): TooltipLine {
        tooltipLines.getOrNull(index)?.takeIf { it.source == line }?.let { return it }

        val clean = line.removeFormatting()
        val match = partyMembersRegex.matchEntire(clean)?.destructured
        val entry = if (match == null) TooltipLine(line, clean, "", null, 0, "")
        else {
            val (playerName, className, cLvl) = match
            val level = cLvl.toInt()

            // fork: keep a badge another mod put before the name (NoFrills' block list indicator is red)
            val badge = clean.substringBefore(playerName).trim().let { if (it.isEmpty()) "" else "§c$it " }
            TooltipLine(line, clean, playerName, DungeonClass.fromName(className), level, " $badge§b$playerName: §e$className ${getColor(level)}$level ")
        }

        while (tooltipLines.size <= index) tooltipLines.add(null)
        tooltipLines[index] = entry
        return entry
    }

    private val headSlots = setOf(
        10, 11, 12, 13, 14, 15, 16,
        19, 20, 21, 22, 23, 24, 25,
        28, 29, 30, 31, 32, 33, 34, 44
    )

    /// fork: the Party Finder is gone without a Close event when the Better PF screen was over it (PartyFinderMenu.kt).
    internal fun menuScreenLost() {
        inPartyFinder = false
        prefetchQueue.clear()
    }

    override fun init() {
        PfMenuButton.register { enabled && showMenuButton.value }

        register<ContainerEvent.Render.Slot.Post> {
            if (! inPartyFinder) return@register
            if (event.screen.title.string != "Party Finder") return@register
            if (! showLevelReq.value && ! showMissingOverlay.value) return@register
            if (event.slot.index !in headSlots) return@register
            val item = event.slot.item.takeUnless { it.isEmpty || ! it.`is`(Blocks.PLAYER_HEAD.asItem()) } ?: return@register

            val info = headInfo(item)
            val levelRequired = info.levelRequired

            event.context.pose().translate(event.slot.x.toFloat(), event.slot.y.toFloat())

            if (levelRequired != 0) {
                val str = "&c$levelRequired"
                event.context.drawString(str, 16f - str.width() * 0.6f, 0f, scale = 0.6f)
            }

            if (showMissingOverlay.value) {
                for ((i, line) in info.missingLines.withIndex()) {
                    event.context.drawString(
                        line,
                        0,
                        10f - if (i == 1) 6f else 0f,
                        scale = 0.65
                    )
                }
            }

            event.context.pose().translate(- event.slot.x.toFloat(), - event.slot.y.toFloat())
        }

        register<ContainerEvent.Render.Tooltip> {
            if (! inPartyFinder) return@register
            if (event.screen.title.string != "Party Finder") return@register
            if (! event.stack.`is`(Items.PLAYER_HEAD)) return@register
            if (event.screen.menu.slots.find { it.item == event.stack }?.index !in headSlots) return@register

            var floor = 0
            var type = 'F'

            val remainingClasses = classOrder.toMutableList()

            event.lore.toList().forEachIndexed { index, comp ->
                val parsed = tooltipLine(index, comp.formattedText)

                val cleanLine = parsed.clean
                if (cleanLine.contains("Dungeon: Master Mode")) type = 'M'
                floorRegex.find(cleanLine)?.groupValues?.get(1)?.let {
                    floor = it.toIntOrNull() ?: it.romanToDecimal()
                }

                if (parsed.clazz != null) {
                    val stats = if (showTooltipStats.value.values.any { it }) getLoreStats(parsed.playerName, floor, type) else ""

                    event.lore[index] = Component.literal(parsed.head + stats.addColor())
                    remainingClasses.remove(parsed.clazz)
                }
            }

            if (showMissingTooltip.value) {
                val comp = Component.literal("§cMissing: §7").apply {
                    remainingClasses.forEachIndexed { index, clazz ->
                        if (clazz == selectedClass) append("${clazz.code}§l${clazz.name}".toComponent()) else append("§7" + clazz.name)
                        if (index != remainingClasses.lastIndex) append("§7, ")
                    }
                }

                event.lore.add(comp)
            }
        }

        register<ContainerFullyOpenedEvent> {
            if (event.title.string == "Catacombs Gate") {
                event.items[45]?.lore?.takeIf { it.size > 3 && it[0].matches(selectDungeonClassRegex) }?.run {
                    selectedClassRegex.matchEntire(get(2).removeFormatting())?.destructured?.run {
                        /// fork: an unknown class line only costs the tooltip its highlight, never a throw -
                        /// [DungeonClass.fromName] falls back to [DungeonClass.Empty].
                        selectedClass = DungeonClass.fromName(component1())
                    }
                }
            }
            else if (event.title.string == "Group Builder") {
                // fork: slot 11 is the dungeon type, slot 12 the floor
                readQueuedFloor(event.items[11]?.lore.orEmpty() + event.items[12]?.lore.orEmpty(), builderTypeRegex, builderFloorRegex)?.let { queuedFloorLabel = it }
            }
            else if (event.title.string == "Party Finder") {
                // fork: while queued, slot 53 is your own listing's head
                event.items[53]?.takeIf { it.`is`(Items.PLAYER_HEAD) }?.lore?.let { readQueuedFloor(it, listingTypeRegex, listingFloorRegex) }?.let { queuedFloorLabel = it }
                /// fork: `lore[5]` throws whenever that star arrives with a shorter lore than this
                /// expects, and it throws inside a container-open handler, so the rest of the handler is
                /// lost with it. `getOrNull` leaves the menu unrecognised instead, which is exactly what
                /// the star being absent already does.
                /// fork (2026-11-29): the dungeon finder is the one whose star mentions no Combat Level,
                /// but the line that says so used to be read by index - one line added above it and the
                /// whole overlay (stats, missing classes, prefetch) silently did nothing at all.
                event.items[50]?.takeIf { it.`is`(Items.NETHER_STAR) }?.lore?.takeIf { it.isNotEmpty() }?.let { lore ->
                    if (lore.none { it.contains("Combat Level:") }) {
                        inPartyFinder = true
                    }
                }
                if (inPartyFinder) ProfileCache.clearFailed() // fork: a refresh/new page asks failed lookups again right away
                if (inPartyFinder && showTooltipStats.value.values.any { it }) prefetch(event.items)
                if (inPartyFinder && showMenuButton.value) PfMenuFeed.ensure()
            }
        }

        register<ContainerEvent.Close> { inPartyFinder = false; prefetchQueue.clear(); lastPrefetchItems = null; PfMenuFeed.close() }

        register<TickEvent.Start> {
            if (! inPartyFinder) return@register
            val items = lastPrefetchItems ?: return@register
            val now = System.currentTimeMillis()
            if (now - lastRetryAt < 5000 || prefetchRunning.get() || prefetchQueue.isNotEmpty()) return@register // don't pile a retry on one still running
            lastRetryAt = now
            if (showTooltipStats.value.values.any { it }) prefetch(items)
        }

        register<WorldChangeEvent> { kickedPlayers.clear() }

        register<PartyEvent.FinderGroupSettings> {
            if (event.floor !in 1 .. autoKickFloor.options.size) return@register
            val previousSettings = autoKickFloor.value to masterMode.value
            autoKickFloor.value = event.floor - 1
            masterMode.value = event.masterMode

            // fork: the time limit is kept per floor, so the note's time goes to the synced floor's own slider
            // (a note with an absurd number is ignored instead of overflowing)
            val limit = maximumSeconds.getValue((if (event.masterMode) "M" else "F") + event.floor)
            val previousLimit = limit.value
            run {
                val (minutes, tens, ones, minutesOnly) = pfTimeRegex.find(event.note.trim())?.destructured ?: return@run null
                if (minutesOnly.isNotEmpty()) return@run minutesOnly.toIntOrNull()?.takeIf { it < 1000 }?.times(60)
                val m = minutes.toIntOrNull()?.takeIf { it < 1000 } ?: return@run null
                return@run m * 60 + tens.toInt() * 10 + (ones.toIntOrNull() ?: 0)
            }?.let { limit.value = it }
            if (previousSettings != (autoKickFloor.value to masterMode.value) || limit.value != previousLimit) ConfigManager.save()

            if (autoKick.value) ChatUtils.modMessage(
                "&eUpdated Auto Kick settings. (${
                    (if (event.masterMode) "M" else "F") + event.floor + " " + formatTime(limit.value * 1000)
                })"
            )
        }

        register<ChatMessageEvent> {
            if (! autoKick.value && ! showJoinStats.value) return@register
            val text = event.unformattedText
            val finder = dungeonGroupJoinRegex.find(text)
            // fork (owner 2026-11-28): a plain "X joined the party." also gets its stats. It carries no dungeon class,
            // so it is only a stats trigger - auto kick still needs the Party Finder line.
            val name = finder?.groupValues?.getOrNull(1)
                ?: partyJoinRegex.find(text)?.groupValues?.getOrNull(1)?.takeIf { showJoinStats.value }
                ?: return@register
            if (name == mc.user.name) return@register

            scope.launch {
                if (showJoinStats.value) printPlayerStats(name)
                // fork: auto kick still needs the Party Finder line (only it carries the dungeon class)
                if (finder != null && autoKick.value) autoKickPlayer(name, PartyUtils.isLeader())
            }
        }
    }

    override fun CommandBuilder.command() {
        setName(*NaCommand.names)
        literal("pfs") {
            runs { scope.launch { printPlayerStats(mc.user.name) } }

            argument("name", StringArgumentType.word()) {
                suggests { TabListUtils.getTabList().mapNotNull { it.second.profile.name }.filterNot { it.matches(tabPlaceholderRegex) } }
                runs {
                    val ign = StringArgumentType.getString(it, "name")
                    scope.launch { printPlayerStats(ign) }
                }
            }

            // no you are not getting entrance floor support
            argument("floor", IntegerArgumentType.integer(1, 7)) {
                suggests { (1 .. 7).map(Int::toString) }
                runs {
                    val ign = StringArgumentType.getString(it, "name")
                    val floor = IntegerArgumentType.getInteger(it, "floor")
                    scope.launch { printPlayerStats(ign, floor) }
                }
            }
        }
    }

    // fork: public (the party-join message calls it), with upstream's optional floor
    suspend fun printPlayerStats(name: String, selectedFloor: Int? = null) {
        val cleanName = name.removeFormatting()

        val data = ProfileUtils.getProfile(cleanName).onFailure {
            ChatUtils.modMessage("&cFailed to get stats for $name. ${it.message?.take(100)}")
        }.getOrNull() ?: return
        val dungeons = data.dungeons

        val catacombs = dungeons.catacombs
        val masterCatacombs = dungeons.masterCatacombs

        val selectedArrow = data.favoriteArrow.lowercase().split("_").joinToString(" ") { it.uppercaseFirst() }
        val powerStone = data.selectedPower.lowercase().split("_").joinToString(" ") { it.uppercaseFirst() }

        /// fork: only the dragons (owner: "I just need to know if they have golden dragon and ender dragon"); the
        /// backup APIs send every pet the player owns.
        val pets = data.pets.filter { it.type == "GOLDEN_DRAGON" || it.type == "ENDER_DRAGON" }.map { pet ->
            val formattedType = if (pet.type == "GOLDEN_DRAGON") "Gdrag" else "Edrag"
            (runCatching { ItemRarity.valueOf(pet.tier).baseColor.toString() }.getOrNull() ?: "§7") to formattedType
        }.toSet()

        val inventoryApiEnabled = data.talismanBagData.isNotBlank()

        val armorComponents = data.armorInv.reversed().map { item ->
            val displayName = item.hoverName.formattedText
            val hoverText = buildList {
                add(displayName)
                addAll(item.lore)
            }.joinToString("\n")

            Component.literal("  $displayName".addColor()).withStyle {
                it.withHoverEvent(HoverEvent.ShowText(Component.literal(hoverText.addColor())))
            }
        }

        val completionComponents = listOfNotNull(
            // fork: a backup API sends the S+ times and no completion counts, so the floors are the union of both.
            catacombs.tierCompletions.let { completionObj ->
                val highestFloor = (completionObj.keys + catacombs.fastestTimeSPlus.keys).mapNotNull(String::toIntOrNull).maxOrNull() ?: return@let null
                val shownFloor = selectedFloor ?: highestFloor
                val header = "  &aFloor Completions &7(F$shownFloor): ${catacombs.fastestTimeSPlus["$shownFloor"]?.let(::formatTime) ?: "N/A"}"
                val hover = (0 .. highestFloor).joinToString("\n") { floor ->
                    val pb = catacombs.fastestTimeSPlus["$floor"]?.let(::formatTime) ?: "&cNo Comp"
                    val floorName = if (floor == 0) "Entrance" else floor.toString()
                    "&2&l*&a Floor $floorName: ${completionObj["$floor"]?.let { "&e$it &7(&6S+ &e$pb&7)" } ?: if (catacombs.fastestTimeSPlus["$floor"] != null) "&7(&6S+ &e$pb&7)" else "&cDNF"}"
                }

                Component.literal(header.addColor()).withStyle {
                    it.withHoverEvent(HoverEvent.ShowText(Component.literal(hover.addColor())))
                }
            },
            masterCatacombs.tierCompletions.let { completionObj ->
                val highestFloor = (completionObj.keys + masterCatacombs.fastestTimeSPlus.keys).mapNotNull(String::toIntOrNull).maxOrNull() ?: return@let null
                val shownFloor = selectedFloor ?: highestFloor
                val header = "  &l&4Master Completions &7(M$shownFloor): ${masterCatacombs.fastestTimeSPlus["$shownFloor"]?.let(::formatTime) ?: "N/A"}"
                val hover = (1 .. highestFloor).joinToString("\n") { floor ->
                    val pb = masterCatacombs.fastestTimeSPlus["$floor"]?.let(::formatTime) ?: "&cNo Comp"
                    "&c&l*&4 Floor $floor: ${completionObj["$floor"]?.let { "&e$it &7(&6S+ &e$pb&7)" } ?: if (masterCatacombs.fastestTimeSPlus["$floor"] != null) "&7(&6S+ &e$pb&7)" else "&cDNF"}"
                }

                Component.literal(header.addColor()).withStyle {
                    it.withHoverEvent(HoverEvent.ShowText(Component.literal(hover.addColor())))
                }
            }
        )

        ChatUtils.chat("&a&l--- &r&b$cleanName&b's Dungeon Stats &a&l---&r")
        ChatUtils.chat(
            "  &4Cata Level: &b${data.cataLevel.toFixed(2)} &f| &dClass Avg: &b${data.classAverage.toFixed(1)} &f| &dMP: ${
                if (data.hasMagicalPower) "&e${data.magicalPower}" else if (data.inventoryKnown) "&cAPI off" else "&7?"
            }"
        )
        ChatUtils.chat("  &bSecrets: &d${dungeons.secrets} &b(&d${data.secretAverage.toFixed(2)}&b) &f| &cBlood Mobs: &f${data.bloodMobsKilled}")
        // fork: the F7 and M7 S+ times in plain sight (owner: "most important thing is their pb times", "I only care
        // about m7 and f7 pbs"), not only in the hover.
        fun pb(times: Map<String, Long>) = times["7"]?.takeIf { it > 0 }?.let(::formatTime) ?: "&7none"
        ChatUtils.chat("  &aF7 S+: &e${pb(catacombs.fastestTimeSPlus)} &f| &cM7 S+: &e${pb(masterCatacombs.fastestTimeSPlus)}")
        ChatUtils.chat("  Pets: ${if (pets.isEmpty()) "&cNone" else pets.joinToString("&7,&r ") { it.first + it.second }}")
        ChatUtils.chat("  &9Power Stone: &e$powerStone &f| &6Arrows: &e$selectedArrow")
        ChatUtils.chat(" ")

        when {
            ! data.inventoryKnown -> ChatUtils.chat("  &7Armor unknown (stats from a backup API)")
            ! inventoryApiEnabled -> ChatUtils.chat("  &cInventory API is Off")
            armorComponents.isEmpty() -> ChatUtils.chat("  &cArmor data unavailable")
            else -> armorComponents.forEach(ChatUtils::chat)
        }

        if (completionComponents.isNotEmpty()) {
            ChatUtils.chat(" ")
            completionComponents.forEach(ChatUtils::chat)
        }

        ChatUtils.chat(" ")
        ChatUtils.chat(Component.literal("  §cPress to kick $cleanName").withStyle {
            it.withClickEvent(ClickEvent.RunCommand("/party kick $cleanName"))
        })
        ChatUtils.chat("&a&l------------------------------------&r")
    }

    /// fork: the kick message goes out whether or not you are the leader; only the /party kick needs leader.
    private suspend fun autoKickPlayer(name: String, leader: Boolean) {
        if (name.equalsOneOf("Noamm", mc.user.name)) return

        if (leader && name in kickedPlayers) {
            ChatUtils.modMessage("&9AutoKick &f> &cAuto-kicking &e$name &c(previously kicked)")
            ThreadUtils.scheduledTask(6) { ChatUtils.sendCommand("party kick $name") }
            return
        }

        val profile = ProfileUtils.getProfile(name).getOrElse {
            ChatUtils.modMessage("&9AutoKick &f> &cCouldn't check &e$name &c(${it.message?.take(60) ?: "lookup failed"}), not kicking")
            return
        }

        // fork: the kick reason names the floor the requirements were checked against, whatever the reason was
        var floorLabel = ""
        val reasons = mutableListOf<String>().apply {
            val dungeons = profile.dungeons
            floorLabel = effectiveFloorLabel
            val floor = floorLabel.drop(1).toInt()
            val dungeonType = if (floorLabel[0] == 'M') dungeons.masterCatacombs else dungeons.catacombs

            val maxSeconds = maximumSeconds.getValue(floorLabel).value
            val pbReq = formatTime(maxSeconds * 1000)
            val pb = dungeonType.fastestTimeSPlus["$floor"]
            if (pb == null) add("PB(No S+/$pbReq)")
            // fork: compare in milliseconds. `pb / 1000` truncated, so a PB up to 999 ms over the limit passed the check
            else if (pb > maxSeconds * 1000L) {
                add("PB(${formatTime(pb)}/$pbReq)")
            }

            if (minimumSecrets.value > 0 && dungeons.secrets < minimumSecrets.value * 1000) {
                add("Secrets(${dungeons.secrets / 1000}k/${minimumSecrets.value}k)")
            }

            if (minimumMagicalPower.value > 0 && profile.hasMagicalPower) {
                if (profile.magicalPower < minimumMagicalPower.value) {
                    add("MP(${profile.magicalPower}/${minimumMagicalPower.value})")
                }
            }
        }.ifEmpty {
            // fork: a joiner who meets the requirements may still get the joke IQ kick message, but is not kicked
            if (iqCheck.value && Random.nextInt(100) < iqMessageChance.value) {
                jokeReason()?.let { ChatUtils.sendCommand("pc Kicking $name: $it") }
            }
            return
        }

        if (leader) {
            ThreadUtils.setTimeout(60 * 1000) { kickedPlayers.remove(name) }
            kickedPlayers.add(name)
        }

        if (informKicked.value) {
            ChatUtils.sendCommand("pc Kicking $name ($floorLabel): ${reasons.joinToString(", ")}")
            if (leader) ThreadUtils.scheduledTask(6) { ChatUtils.sendCommand("party kick $name") }
        }
        else {
            ChatUtils.modMessage("&c${if (leader) "Kicking" else "Not kicking (not leader)"} &e$name ($floorLabel):&r ${reasons.joinToString(", ")}")
            if (leader) ChatUtils.sendCommand("party kick $name")
        }
    }

    /// fork: every listed member's lookup is queued when the Party Finder opens, so a party's stats are usually
    /// there by the time its tooltip is hovered, instead of each lookup starting on the hover. Two at a time, outside
    /// [fetchSemaphore], so a hovered lookup never waits behind the queue; leaving the menu drops what has not started.
    private val prefetchQueue = java.util.concurrent.ConcurrentLinkedQueue<String>()
    private val prefetchRunning = java.util.concurrent.atomic.AtomicBoolean(false)

    // fork: the menu's last items, re-prefetched every 5 s so a failed lookup is retried while the menu stays open
    private var lastPrefetchItems: Map<Int, ItemStack>? = null
    private var lastRetryAt = 0L

    private fun prefetch(items: Map<Int, ItemStack>) {
        lastPrefetchItems = items
        for ((slot, item) in items) {
            if (slot !in headSlots || ! item.`is`(Items.PLAYER_HEAD)) continue
            for (line in item.lore) {
                val key = partyMembersRegex.matchEntire(line.removeFormatting())?.groupValues?.get(1)?.uppercase() ?: continue
                if (key !in pendingFetches && ProfileCache.check(key) == null) prefetchQueue.add(key)
            }
        }
        drainPrefetch()
    }

    private fun drainPrefetch() {
        if (prefetchQueue.isEmpty() || ! prefetchRunning.compareAndSet(false, true)) return
        scope.launch {
            try {
                kotlinx.coroutines.coroutineScope {
                    repeat(2) {
                        launch {
                            while (true) {
                                val key = prefetchQueue.poll() ?: break
                                if (ProfileCache.check(key) != null || ! pendingFetches.add(key)) continue
                                try { ProfileUtils.getProfile(key) } finally { pendingFetches.remove(key) }
                            }
                        }
                    }
                }
            }
            finally {
                prefetchRunning.set(false)
                // names queued after the workers saw an empty queue would otherwise wait for the next menu update
                drainPrefetch()
            }
        }
    }

    private fun getLoreStats(name: String, floor: Int, type: Char): String {
        val key = name.removeFormatting().uppercase()
        val cached = ProfileCache.check(key)

        when {
            cached?.isFailure == true -> return "§c(Failed)"

            cached?.isSuccess == true -> {
                val data = cached.getOrThrow()
                return buildString {
                    if (showTooltipStats["Catacombs Level"]) append("§b(§6${data.cataLevel.toInt()}§b)§r ")
                    if (showTooltipStats["Total Secrets & Avg"]) append("§8[§a${data.dungeons.secrets}§8/§b${data.secretAverage.toFixed(2)}§8]§r ")
                    /// fork: unknown (inventory API off, or a fallback source without it) shows ?, not 0.
                    if (showTooltipStats["Magical Power"]) append("§8[§d${if (! data.hasMagicalPower) "?" else data.magicalPower}§8]§r ")
                    if (showTooltipStats["PB Time"]) {
                        val pbObj = if (type == 'F') data.dungeons.catacombs else data.dungeons.masterCatacombs
                        val pb = pbObj.fastestTimeSPlus["$floor"]?.let(::formatTime) ?: "N/A"
                        append("§8[§9$pb§8]§r ")
                    }
                }
            }

            cached == null -> {
                if (key !in pendingFetches) {
                    pendingFetches.add(key)
                    scope.launch {
                        fetchSemaphore.withPermit {
                            // fork: a throw or cancellation must still release the key, or the tooltip stays
                            // stuck on "(Loading...)" for the rest of the session
                            try {
                                ProfileUtils.getProfile(key)
                            } finally {
                                pendingFetches.remove(key)
                            }
                        }
                    }
                }
                return "§7(Loading...)"
            }
        }

        return ""
    }

    private fun getColor(level: Int) = when {
        level >= 50 -> "§c§l"
        level >= 45 -> "§c"
        level >= 40 -> "§6"
        level >= 35 -> "§d"
        level >= 30 -> "§9"
        level >= 25 -> "§b"
        level >= 20 -> "§2"
        level >= 15 -> "§a"
        level >= 10 -> "§e"
        level >= 5 -> "§f"
        else -> "§7"
    }

    private fun formatTime(milliseconds: Number): String {
        val totalSecs = milliseconds.toLong() / 1000
        val m = (totalSecs % 3600) / 60
        val s = (totalSecs % 60).toString().padStart(2, '0')
        return "$m:$s"
    }
}
