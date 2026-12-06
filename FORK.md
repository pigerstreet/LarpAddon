# Fork notes

This fork tracks [Noamm9/NoammAddons](https://github.com/Noamm9/NoammAddons). Everything below exists
so that pulling upstream updates stays a one-command job.

## Syncing with upstream

```sh
git sync            # fetch upstream + rebase the current branch onto it (autostashes local edits)
git push --force-with-lease origin 26.1.2
```

`git sync` is a local alias for `git fetch upstream && git rebase --autostash upstream/<current branch>`.
Rebasing (not merging) keeps the fork as "upstream + a short list of my commits", which is what makes
the next sync cheap. The force-push is expected: rebasing rewrites the commits of this fork only.

The `upstream` remote is push-disabled on purpose, so `git push upstream` cannot go anywhere.

## Customisations

Keep every change to upstream files as small as possible, and put real code in new files. A patch that
touches 6 lines rebases cleanly for years, one that reorganises a file conflicts on every sync.

### Movable storage overlay

Lets the storage overlay be positioned and scaled from the hud editor (`/na` -> hud editor) like any
other hud element, instead of being locked to the centre of the screen.

| File | Change |
| --- | --- |
| `features/impl/general/storageoverlay/StorageOverlayHud.kt` | **New.** The hud element: position, scale, and the editor preview. |
| `features/impl/general/storageoverlay/StorageOverlay.kt` | 1 line: registers the hud element. |
| `features/impl/general/storageoverlay/StorageOverlayScreen.kt` | 4 lines: `Measurements` anchors on the hud element, and the companion object is no longer private. |
| `ui/hud/HudElement.kt` | 1 word each: `x`, `y` and `scale` are `open`, so the element can back them with its own state. |

Notes for when one of those lines conflicts:

* `StorageOverlayScreen.Measurements.x/y` must come from `StorageOverlayHud.panelX/panelY`, and
  `playerX` must be relative to `x` so the player inventory travels with the panel.
* `StorageOverlayHud` mirrors the column/width/height formulas of `Measurements` for its editor
  preview. If upstream changes that layout, the preview drifts (cosmetic only) until it is updated.
* Reset in the hud editor puts every element at (20, 20), which for a whole menu is the top left
  corner. `StorageOverlayHud` sets upstream's `defaults` hook to send it back to auto instead. The
  editor assigns the default x/y/scale and *then* invokes `defaults`, so the hook has the last word.
* The overlay stays screen-centred until it is actually moved. `x`/`y` default to `-1f`, which means
  "auto", and opening the hud editor converts that into a real position.

### Tooltips scale with the storage overlay

An item tooltip inside the overlay is drawn at the overlay's own scale instead of full gui size.

| File | Change |
| --- | --- |
| `features/impl/general/storageoverlay/StorageOverlayTooltip.kt` | **New.** Works out the scale a tooltip should use. |
| `mixin/MixinGuiGraphicsExtractor.java` | The `tooltip` wrapper multiplies in `StorageOverlayTooltip.scale()`, and applies `ItemTooltip`'s own scale/scroll only while its scrolling is on. |
| `features/impl/general/storageoverlay/StorageOverlay.kt` | 1 line: the `Tooltip Scale` slider. |

The factor is `Resolution.scale * StorageOverlay.scaleSetting`, because the overlay is drawn inside
`Resolution`'s space *and* scaled again by its own setting, while vanilla draws tooltips in plain gui
space. If upstream reworks that mixin, keep the `storageScale` multiply and the `scrolling` guard.

### Faster inventory search

`InventorySearch.matches` walks the lore components directly instead of going through `ItemUtils.lore`.
`lore` maps every line through `formattedText`, so the old matcher built a formatted string for each
line of each stack only to strip the formatting straight back off. It runs per stack per frame - for
every rendered slot, and for every stack of every cached page while `Hide Non-Matching Pages` filters -
so on a full storage that was a few thousand throwaway strings a frame. Same results, no allocation.

### Cached storage pages are only matched once per query

`StorageOverlayScreen.visibleStorageData` runs once per frame from the render. With `Hide
Non-Matching Pages` on it re-matched every stack of every cached page - roughly a thousand items,
each with its whole lore walked - to recompute a verdict that only changes when the query or the
page does. The verdicts are now memoised in an `IdentityHashMap` keyed on the `NBTInventory`.

| File | Change |
| --- | --- |
| `features/impl/misc/InventorySearch.kt` | New `matchKey`, a string of everything `matches` depends on. |
| `.../storageoverlay/StorageOverlayScreen.kt` | `matchCacheKey` + `matchCache` fields and a `pageMatches` helper, used for the non-active pages. |

This is safe because `NBTInventory` is an immutable data class that `savePage` **replaces** rather
than edits, so a re-saved page is a new object and misses the cache. Note that `savePage` mutates the
`storageMenuData` map in place, so keying the cache on the map would have been wrong. The open page is
still matched live every frame against its real slots, since items move under you and it is only 45 of them.

### Fewer nbt copies for etherwarp

`EtherwarpHelper.getEtherwarpDistance` resolved `skyblockId` twice. Both `skyblockId` and `customData`
call `CustomData.copyTag()`, which deep copies the item nbt, and this runs every frame the overlay is
up. The id is now read once. Same results.

| File | Change |
| --- | --- |
| `utils/items/EtherwarpHelper.kt` | `getEtherwarpDistance` reads `skyblockId` into a local instead of resolving it twice. |

### Per-slot render handlers do less work

`ContainerEvent.Render.Slot.Pre`/`.Post` fire once per slot per frame, so anything a handler does
before it decides the slot is uninteresting is paid ~54 times a frame in every menu. Three handlers
were doing real work up front. Nothing here changes what gets drawn - the reordered checks are all
pure predicates, so the order they are tested in cannot change the outcome.

| File | Change |
| --- | --- |
| `features/impl/dungeon/SalvageOverlay.kt` | Checks reordered so `baseStatBoostPercentage` gates first. Only dungeon gear has it, so most stacks bail after one nbt read instead of also paying `skyblockId` (a second deep copy), a display name and the two lists `PlayerUtils.getArmor()` builds. |
| `features/impl/general/ProtectItem.kt` | `getProtectType` returns early when neither `protectStarred` nor `protectRarity` is on, so `customData` is not deep copied, and the display name is built inside the condition that needs it rather than always. The uuid and id branches now also require their protection list to be non-empty, which skips two more deep copies until something has actually been protected. |
| `features/impl/dungeon/ChestProfit.kt` | The screen title was rebuilt and both croesus regexes re-run for every slot. a `TitleInfo` cached against the title component identity carries all three, which is stable for the life of a screen. |
| `features/impl/dungeon/PartyFinder.kt` | Each of the 21 head slots rebuilt its lore list, stripped formatting off every line and ran two regexes over each, every frame. A `HeadInfo` memo keyed on the stack (weak keys, so it cannot outlive the menu) parses each head once. |
| `features/impl/dungeon/PartyFinder.kt` | The missing-class initials drawn on those heads were still rebuilt per head per frame out of `HeadInfo.classes` and five formatted constants, five strings stripped each time. They are folded into `HeadInfo` as `missingLines`, and the stripped class names are kept once as `classNamesPlain` (two other call sites were rebuilding them too). |
| `features/impl/dungeon/ChestProfit.kt` | Every head of the Croesus menu had its name component flattened and its whole lore list rebuilt out of nbt - a component flattened per line - every frame, to re-decide a highlight that cannot change while the menu is open. A `CroesusHead` memo, keyed on the stack the same way, reads each head once. It also returns early when both croesus toggles are off, which used to do all of that and then draw nothing. |

Worth knowing for future passes: a disabled `Feature` **unregisters its listeners**
(`Feature.onDisable`), so a handler with no `enabled` check is not running while the feature is off.
These only cost anything when the feature is actually on.

### Tooltips resolve the item id once

`ContainerEvent.Render.Tooltip` fires every frame an item tooltip is on screen, and four features
listen. `ItemUtils.skyblockId` deep copies the whole item nbt, flattens the display name, and for
several ids rebuilds the lore on top of that - and `ItemTooltip` asked for it twice per frame.

| File | Change |
| --- | --- |
| `features/impl/general/ItemTooltip.kt` | Resolves `skyblockId` into `itemId` once and hands it to both the market lookups and the npc sell lookup. |
| `utils/items/ItemUtils.kt` | `skyblockId` read `hoverName.unformattedText` at the top of the getter and threw it away for every item that has an id in its nbt - which is everything Hypixel hands out. It is only read on the branch for an item with no id at all, so it moved there. |

The original other half of this patch is gone: it used to split `marketId` into a `marketIdOf(id)` that
only copied the tag for the three ids that read it. Upstream deleted `marketId` outright in `9ecc6c94`,
folding book/rune/potion/pet/shard resolution into `skyblockId` itself with the tag read once into a
local - the same fix, arrived at independently. If a future sync brings `marketId` back, that split is
the shape to restore.

### Render handlers check their toggles before doing the work

`RenderOptimizer` listens to two of the busiest packets in the game and did the expensive part of each
before asking whether any setting wanted the answer.

Entity metadata arrives for every mob nametag and health tick. The handler scanned the packet's fields
for a `Component` and built a formatted string out of it, then used the result only if `Hide Healer
Orbs` was on. Equipment packets never stop in a dungeon, and the handler pulled the skull texture -
a profile lookup and a ~300 character base64 string - out of every equipped item of every entity,
then compared it against as many equally long constants. With those toggles off, none of it was ever
read.

Every condition involved is a pure predicate over the same values the original code tested, so the
reordering cannot change which entities get hidden. Upstream's `shouldDiscard` block is left exactly
as written; the guards sit above it.

| File | Change |
| --- | --- |
| `features/impl/visual/RenderOptimizer.kt` | `ClientboundSetEntityDataPacket` returns early unless `hideHealerOrbs` is on. `ClientboundSetEquipmentPacket` returns early unless some head or hand toggle is on, and skips a slot no toggle wants before reading its texture. |
| `features/impl/visual/MaskTimers.kt` | The invulnerability overlay took `maxByOrNull` over a list `filter` had just allocated, every frame. It takes the maximum directly and rejects it when not positive. |

`3aa4e039`'s parent `e906209a` added a name-string cache for `Hide 0 Health` and invalidates it from this
same metadata branch. That invalidation has to sit above the `Hide Healer Orbs` early return - a rebase
put it below, which with Healer Orbs off meant the cache was never cleared and a health bar first seen at
full was never seen reaching 0. If this section conflicts again, check that ordering first.

### The action queue keeps one runner

`ActionUtils.queue` serialises actions that move the player - swapping to a rod, changing a mask,
rotating and shooting. Upstream moved `running = true` out of the guarded block in `queue` and into the
top of `run`, which only executes once the coroutine is dispatched. In that window a second `queue`
still saw `running == false` and launched a second runner over the same queue, and `scope` is
`Dispatchers.Default`, so the two drained it on different threads.

AutoI4 has two producers that can land in that window - the `BlockChangeEvent` handler and the stall
watchdog, which both queue a `shootAtBlock` - and the whole point of the queue is that those never
overlap. `processingJob` also only tracked the newer runner, so `reset` cancelled one and left the
other running.

| File | Change |
| --- | --- |
| `utils/ActionUtils.kt` | `running` is set under the lock again, and cleared in the same critical section that finds the queue empty rather than after the loop - clearing it afterwards leaves a gap where a caller sees `running == true`, declines to launch, and its action sits unclaimed. Upstream's `catch` and `isBlocked` handling are untouched. |

### The dungeon scanner stops re-resolving the same chunk

`WorldUtils.getStateAt` resolves the chunk and re-runs the bobby class-name comparison on every call,
and the two column scanners in `ScanUtils` went through it for every block: `getCore` reads 129 blocks
and `getHighestY` up to 257, per tile of the 11x11 grid, four times a second while the scan is
unfinished. Grid cells that hold no room never stop being rescanned - an empty column reads as height
0, so the cell stays `Unknown` and is retried on every pass for the rest of the run.

The chunk is the same for a whole column, so it is resolved once per call and queried directly. An
unresolvable chunk still reads as air, which is what `getStateAt` returned for one, so results are
identical.

`findMimicRoom` was separate: it ran every tick for the whole of a floor 6 or 7 run until the mimic
turned up, and each call rebuilt a list of every block entity in render distance before doing a block
state lookup per entry. It is throttled to the same 250ms the tile scan already uses. Upstream has
since made that call cheat-only (`76dc9d2a`), but the strict build draws the mimic on its map, so the
guard is removed again and the throttled scan runs in both variants.

These are modest savings rather than dramatic ones - the per-lookup cost is small, it is the
repetition that adds up - but they cost nothing in behaviour.

| File | Change |
| --- | --- |
| `utils/WorldUtils.kt` | `getLoadedChunk` is no longer private, so a caller walking a column can hoist it. |
| `utils/dungeons/map/utils/ScanUtils.kt` | `getCore` and `getHighestY` resolve the chunk once and index it directly. `getHighestY` returns 0 up front for an unloaded chunk, which is what the old air-reading loop produced. |
| `utils/dungeons/map/handlers/DungeonScanner.kt` | `findMimicRoom` throttled to 250ms with its own timer. |

### The update checker only checks when the button is clicked

Upstream ran an hourly `ThreadUtils.loop` in `UpdateChecker.init` that called `runCheck()` directly.
It looked at neither `enabled` nor `Check On Startup`. `Feature.initialize` calls `init` on every
feature whether it is toggled on or not, and the loop lives on the mod coroutine scope rather than in
the feature's listener set, so `onDisable` had nothing to unregister - the update notification kept
arriving every hour with the feature switched off.

There was also a startup check, five seconds after the game loaded, gated on `enabled` and the
`Check On Startup` toggle (default on). That one is gone too: this fork is built from a newer base
than the release the update API reports, so an automatic check could only ever announce a version
that is not this build.

| File | Change |
| --- | --- |
| `features/impl/dev/UpdateChecker.kt` | The hourly loop is gone, along with its now-unused `java.util.concurrent` import, and so is the `GameStartEvent` startup check with its `Check On Startup` toggle and the `init` that registered it. `Check For Updates` is the only entry point: it runs `runCheck(true)` and nothing else does. |

A `checkOnStartup` key left in an existing config file is simply not read - `ConfigManager.read`
walks the JSON and looks up known settings by name, so an orphan key is ignored rather than fatal.

`AutoGFS` starts a similar unguarded loop, but its `refill` opens with an `enabled` check, so it is
fine as it is. If a sync reintroduces either check here, delete it again rather than gating it -
nothing should check for updates without the button being pressed.

### Events are not built for listeners that do not exist

`EventBus.post` returns immediately when nothing is listening, but it cannot say so until the event
object exists - and the two hottest callers build one per rendered entity per frame and per block
update. Every listener for both events belongs to a feature that ships disabled, so on a default config
all of that was allocated and dropped.

| File | Change |
| --- | --- |
| `event/EventBus.kt` | New `hasListeners(Class)`. `_unregisterListener` drops the map key when the last listener goes, so `containsKey` is exactly "would `post` do anything". |
| `mixin/LevelChunkMixin.java` | Asks first. This also skips the `getBlockState` call that read the old state out of the chunk - the expensive half - plus a `BlockPos` and the event. |
| `mixin/MixinEntityRenderDispatcher.java` | Asks first, after the vanilla return value check. |

Adding anything above the inline `register`/`listener` helpers in `EventBus.kt` shifts their line
numbers, so a jar diff will show every class that inlines them as changed. That is the `SourceDebugExtension`
line map only - after the change above, 125 of 130 changed classes had byte-identical instructions.

### The server brand is not re-lowercased for every packet

`LocationUtils.onHypixel` was `mc.player?.connection?.serverBrand()?.lowercase()?.contains("hypixel")`,
and `LocationUtils`' own `MainThreadPacketReceivedEvent.Post` handler reads it for **every packet the
client handles** - both packet mixins funnel through that event, so in a dungeon that is a few thousand
throwaway strings a second in the hottest path the mod has.

`serverBrand()` is a plain field read on the connection, so the same `String` instance comes back until
a new connection handles the brand plugin message. The result is computed once per instance and reused,
keyed on identity. Over a simulated 200k reads with the connection occasionally replaced, the lowercase
ran 208 times instead of 200,000 with the same answer every time.

| File | Change |
| --- | --- |
| `utils/location/LocationUtils.kt` | `onHypixel` became a getter over `brandCache`/`brandIsHypixel`. The cached expression is upstream's, unchanged. |

The two fields are read from the render thread as well (the debug hud), but a stale read only costs a
recompute, and neither a reference nor a boolean can tear, so no lock is needed.

**Retired 2026-11-18 (update-259).** Upstream 98d5b3bd turned `onHypixel` into a `@JvmField var` set once
per `BrandPayload` (cleared on `ClientboundLoginFinishedPacket`). That is the same once-per-brand cost with
a plain field read, so the fork's getter and its two cache fields were dropped and upstream's line is taken
as is. Nothing to re-apply on a conflict here any more.

### The Livid cache is checked the right way round

`LividSolver`'s tick handler meant to skip its entity scan while the right Livid is already cached, but
it asked for `currentLivid.isRemoved` rather than `! currentLivid.isRemoved`. That is backwards in both
directions: with a live cached Livid - the normal case for the whole fight - it rescanned every tick,
walking everything in `entitiesForRendering` through a sequence and a `filterIsInstance` twenty times a
second; and when the cached entity actually had been removed it took the early return and kept the dead
id instead of looking for the new one.

| File | Change |
| --- | --- |
| `features/impl/dungeon/solvers/LividSolver.kt` | One negation, in the `TickEvent.Start` guard. |

### The tab list survives a ping update

`TabListUtils` invalidated its cache on every `ClientboundPlayerInfoUpdatePacket`, and the server sends
one carrying nothing but a fresh ping for all ~80 players once a second. Each of those forced the next
`getTabList` to re-sort every player through the comparator and build a new display-name component for
each - and `DungeonListener` reads the list on that same packet, so in a dungeon it also re-ran two
regexes over all 80 lines.

Only three of the eight actions can change what `fetchTabList` produces. `getNameForDisplay` reads
`getTabListDisplayName` (`UPDATE_DISPLAY_NAME`), the team, and `profile.name`; `decorateName` reads
`getGameMode` (`UPDATE_GAME_MODE`); and the set of players is `onlinePlayers`, which is the whole
`playerInfoMap` rather than the listed subset, so only `ADD_PLAYER` grows it. Enumerating all 255
non-empty action sets, the fork skips the rebuild for 31 of them and none of those 31 can change the
output.

| File | Change |
| --- | --- |
| `utils/TabListUtils.kt` | Dirty only on `UPDATE_DISPLAY_NAME`, `ADD_PLAYER` or `UPDATE_GAME_MODE` - `EnumSet` lookups, so three bit tests. Also dirty on `ClientboundPlayerInfoRemovePacket`, which upstream never handled, so a player leaving used to leave a stale entry until something unrelated cleared it. |

Team membership arrives on `ClientboundSetPlayerTeamPacket` and is still not watched, as upstream did
not watch it either. Hypixel sends those constantly and every line here carries a tab list display name,
so the team only ever affects sort order - watching it would hand the saving straight back.

### The debug flag registry is safe across threads

`NoammAddons.debugFlags` overrides `contains` to record the flag in `availableDebugFlags`, so every flag
*check* is a write. Those checks come from several threads - `Event.isCanceled` consults one on every
cancellation, and the autoclicker, chat helpers and puzzle solvers read flags from coroutines on
`Dispatchers.Default` - so a plain `LinkedHashSet` was being mutated concurrently, which can corrupt its
table and leave a later read spinning. Same class of bug as the rarity cache below.

| File | Change |
| --- | --- |
| `NoammAddons.kt` | `availableDebugFlags` is a `ConcurrentHashMap.newKeySet()`. |

A `synchronizedSet` would not have been enough: the one reader is `/na debug`'s tab completion, which
iterates the set, and a synchronized wrapper's iterator still throws if another thread adds mid-walk.
The cost is insertion order in the completion list, which was arbitrary anyway.

### The rarity cache is safe across threads

`ItemRarity.rarityCache` was a bare `WeakHashMap`. `PartyFinder` runs up to five profile lookups at
once (it caps `pendingRequests` at 5), and each resolved `DungeonStats.magicalPower` walks a whole
talisman bag through `ItemUtils.getRarity`, so several threads could be writing that map at the same
time. Concurrent writes to a `HashMap`-family map can corrupt its table and leave a later read
spinning forever, which would hang whichever thread hit it. It is now wrapped in
`Collections.synchronizedMap`.

| File | Change |
| --- | --- |
| `utils/items/ItemRarity.kt` | `rarityCache` is a synchronized map, and typed as `MutableMap` so the wrapper fits. |

`getRarity` still reads and then writes without holding the lock across both. That is deliberate -
the only cost is two threads occasionally computing the same rarity and storing the same answer.

### The reload cosmetics button counts down from the right number

`Cosmetics.reload` allows a reload every `15_000`ms but built its "please wait another ..." message
from `150_000`, so the button said two and a half minutes when the real wait was fifteen seconds.
One digit, in `features/impl/dev/Cosmetics.kt`.

`formatTime` also returns an empty string under a second, so the final second read "Please wait another
 before reloading again." The call site falls back to "1s" there.

### The lobby regex does not run for every scoreboard tick

Hypixel draws its sidebar out of teams, so `ClientboundSetPlayerTeamPacket` arrives many times a
second in every lobby and every dungeon. `LocationUtils` flattened both components to strings, joined
and stripped them and ran `lobbyRegex` over the result on every one - to reassign a server id it
already had, and to test a dungeon flag that was already set.

| File | Change |
| --- | --- |
| `utils/location/LocationUtils.kt` | Returns before building the string once the id is known and the dungeon is detected, and only runs the regex while the id is still missing. |

Neither answer can change once it is known: `serverId` belongs to the server and `inDungeon` only
goes back to false on `WorldChangeEvent`, which resets both. A blank id does not count as known - the
capture group is `\w{0,6}`, which also matches nothing, so the id can come back empty before the
scoreboard has rendered and upstream leant on the next packet to correct it. The regex therefore
keeps running until it produces something, which is the behaviour upstream had.

**Re-applied 2026-11-18 (update-259)** over upstream 98d5b3bd, which made `inDungeon` a getter over
`world == WorldType.Catacombs` (world now comes from `ClientboundSetDefaultSpawnPositionPacket`) and gates
the floor line on `dungeonFloor == null`. The early return now stops on `dungeonFloor != null`, not
`inDungeon`: the spawn packet makes `inDungeon` true before the sidebar's floor line arrives, so stopping on
it would skip the floor. `dungeonFloor` and `serverId` are both cleared in `reset()` on world change.
Notes for when this conflicts: take upstream's block, then re-add the two lines (`needServerId` + early
return on `dungeonFloor != null`) and the `if (needServerId)` guard on the regex.

### Teammate nametags stop being hidden when the feature stops hiding them

`TeammateESP` draws its own name above each teammate, so `MixinAvatarRenderer.shouldShowName` asks it
whether to suppress the vanilla one. The answer is memoised per entity id for the frame, and the map
was emptied by a `cache.clear()` sitting at the **bottom of the loop that draws the names** - so it
cleared once per teammate drawn, and not at all on a frame where that loop did not run. Turn `Show
Teammate Name` off, finish the run, or walk a floor solo, and every id cached while it was on stays
cached for the rest of the session. Entity ids are handed out per world and reused, so whatever
inherits one of them in the next lobby silently loses its nametag.

| File | Change |
| --- | --- |
| `features/impl/dungeon/TeammateESP.kt` | `cache.clear()` moved to the top of the `RenderWorldEvent` handler, ahead of both guards, so it runs once per frame whatever else happens. |
| `features/impl/dungeon/TeammateESP.kt` | The three toggle checks moved out of `cache.getOrPut` and in front of it. They answer the same for every entity, so caching them was pointless, and caching them is what let a `true` outlive the toggle that produced it. Only the teammate lookup is memoised now. |

No world-change reset is needed on top of this: `inDungeon` is now tested before the cache is
consulted, and the per-frame clear covers moving between dungeons. If a sync conflicts, the thing to
preserve is that the clear cannot be skipped by an early return and that the toggles are read live.

### Two lookups that could throw, and a regex compiled per tab entry

Small, unrelated, all in code the fork was already editing.

| File | Change |
| --- | --- |
| `features/impl/dungeon/PartyFinder.kt` | `classNames[classNames.map { .. }.indexOf(component1())]` throws `IndexOutOfBounds` the moment `Currently Selected: (.+)` captures anything but one of the five class names - and `(.+)` will capture whatever is on the line. `getOrNull` instead: not knowing the selected class only costs the tooltip its grey highlight. |
| `features/impl/dungeon/ChestProfit.kt` | `lore[lore.lastIndex - 3]` throws on any Croesus head with under four lore lines. Now `getOrNull`, inside `CroesusHead`. |
| `features/impl/dungeon/PartyFinder.kt` | The `pfs` argument filtered the tab list against `"^![A-Z]-[a-z]$".toRegex()` **inside** the filter lambda, compiling a fresh `Pattern` for each of the ~80 entries on every keystroke. Hoisted to `tabPlaceholderRegex`. |


### The scoreboard dirty check is not reflective

`ScoreboardUtils` is the one listener here that nothing can turn off - it is an `ISelfInit`, not a
`Feature` - and it ran on every packet the client receives.

| File | Change |
| --- | --- |
| `utils/ScoreboardUtils.kt` | The `Set<KClass>` and its `none { it.java.isInstance(...) }` are replaced by a five-branch `when (event.packet)`. Same five packet types, same answer, no iterator and no `KClass.java` hop. The set had no other reader, so it goes too. |

`features/impl/dev/ScoreboardLogger.kt` has the same construct and is deliberately left alone: it is a
`Feature`, so its listener is unregistered while it is off, and it ships disabled.

### The clock builds its formatter once

| File | Change |
| --- | --- |
| `features/impl/visual/InfoDisplay.kt` | `DateTimeFormatter.ofPattern` sat inside the hud lambda, so the clock parsed the pattern and built a whole formatter on every frame it drew, to print a string that changes once a second. Both shapes it can take are hoisted to fields. |

`DateTimeFormatter` is immutable, and `HH:mm`/`HH:mm:ss` hold only numeric fields, which render through
`DecimalStyle.STANDARD` regardless of locale - so nothing about the output depends on when the formatter
was built.

### Croesus prices pets with the id the rest of the file builds

`9ecc6c94` taught the Croesus preview to price pets, but its id builder is the only one in the file that
does not underscore the spaces in a name.

| File | Change |
| --- | --- |
| `features/impl/dungeon/ChestProfit.kt` | 1 call: `.replace(" ", "_")` on the pet name in `getIdFromName`, matching the shard branch one line above it, `enchantNameToID`, and `skyblockId`'s own pet branch. |

The opened-chest path prices through `skyblockId`, which builds `PET-${petInfo.type}-${tier}` from nbt,
and Hypixel's pet types are underscored. The Croesus preview built `PET-GOLDEN DRAGON-LEGENDARY`, missed
both price maps and scored the pet at 0. Checked against a table of 14 pets: 7 were mispriced, every one
of them multi-word, which is most of the expensive ones - Golden Dragon, Ender Dragon, Black Cat, Blue
Whale. After the change, 0.

### Two more lore reads that could throw

Both are the shape of the Croesus read fixed further up: a constant index into a lore list whose length
nothing checked.

| File | Change |
| --- | --- |
| `utils/items/ItemUtils.kt` | `skyblockId`'s `ENCHANTED_BOOK` branch reads `lore[0]` and `lore[2]`. They become `getOrNull`, falling back to the raw id. `skyblockId` is read from twenty-odd call sites, several of them per frame while a tooltip or menu is open, so a throw here loses a whole render rather than one id. |
| `features/impl/dungeon/PartyFinder.kt` | The Party Finder menu check reads `lore[5]` off the slot-50 nether star. `getOrNull` leaves the menu unrecognised instead, which is what an absent star already did. Thrown inside a container-open handler, the old version lost the rest of the handler with it. |

Checked by simulating both against the originals: the book branch over all 1,365 lore shapes up to five
lines drawn from the four strings it distinguishes, and the star over every lore length 0-8. No
behavioural difference in any case where the original returned; the only divergences are the 6 shapes
each where it threw.

### Fixed-point numbers print the way they are asked to

`NumbersUtils.toFixed` rounded through `roundToInt` and rebuilt the result from `Double.toString`.

| File | Change |
| --- | --- |
| `utils/NumbersUtils.kt` | `toFixed` rounds with `roundToLong` and cuts the digits from the rounded Long. The now-unused `roundToInt` import is swapped for `abs` and `roundToLong`. |

That fixes three things. `toFixed(0)` could not print zero decimals and returned "30.0" - which is what
every Float or Double slider with a whole-number step shows as its value in the gui (7 of them: Check Delay,
Rarity Opacity, Clicks Per Second, Blink Duration, Rotation X/Y/Z). `Double.toString` switches to scientific
notation at 1e7, so 12345678.9 printed as "1.23456789E7". And `roundToInt` clamps, so anything past about
2.1e9 / 10^precision printed as 21474836.47.

Checked on the JVM against a port of the original over 8,000,000 values at precision 0-3, including exact
.5 ties: 5,905,868 identical, and every difference is one of the two bugs - 2,000,000 precision-0 cases that
lost the ".0" and 94,132 that had overflowed. No other output changed.

### Dragons out of render distance can be seen dying on the scoreboard

When a Wither dragon's entity is unloaded, `WitherDragons` asks `DragonCheck.isAliveOnScoreboard` every
server tick and marks it dead after a grace period if the answer is no. Part of that answer is
`healthRegex.find(line)?.value != "0"`, but the pattern required a b/m/k suffix, which a bare 0 never has.

| File | Change |
| --- | --- |
| `features/impl/floor7/dragons/DragonCheck.kt` | 1 character: the suffix in `healthRegex` is optional. |

With the suffix mandatory the match could never be "0", so the clause was always true and a dragon whose
line read 0 kept counting as alive. Checked on the JVM: `1.2M`, `450k`, `0.5M` and `10M` match exactly as
before and stay alive; `Ice Dragon 0` now reads dead; a line with no number still reads alive, as it did.
This only makes the author's existing check reachable - if Hypixel never prints a bare 0 there, nothing
changes.

### Glow highlights work behind walls with EntityCulling installed

Every highlight in the mod is a glow, decided in `Minecraft.shouldEntityAppearGlowing`. Box3D turns glow into
boxes by cancelling `CheckEntityGlowEvent`, and a cancel makes that method answer `false` so the vanilla outline
isn't drawn on top. EntityCulling asks the same method from its own `CullThread` (`CullTask.cullEntities`) and
deliberately never culls an entity that answers `true` - so with Box3D on, every ESP target behind a wall was
told "not glowing", culled, never extracted, and never got its box. Star mobs, the right Livid, blazes, withers,
Thorn, spirit bears, dragons and teammates all only lit up once in view, while mods that draw boxes straight
from their own id lists (OdinClient's Highlight) showed them at once.

| File | Change |
| --- | --- |
| `mixin/MixinMinecraft.java` | Cheat branch, 1 line: a cancelled glow returns `false` only on the client thread and `true` to any other caller. The render thread still suppresses the outline; EntityCulling gets the truth and keeps the target un-culled, which also keeps it ticking. |
| `features/impl/dungeon/StarMobESP.kt` | `checkStarMob` only records a nametag in `checked` once a mob was found. It used to record it first, so a mob not yet loaded on the first metadata packet was never looked for again. |
| `features/impl/dungeon/StarMobESP.kt` | The fallback search box is `expandTowards(0, -2, 0)` instead of `move(0, -1, 0)`. Nametag stands are markers with `EntityDimensions.fixed(0, 0)`, so the old box was a single point one block below the nametag; the new one contains that point. |

With Box3D off this already worked, because an uncancelled glow answers `true` everywhere. `1.2.7-29` shipped
a workaround instead - a star-mob-only tick handler forcing EntityCulling visibility through reflection, plus a
`ModCompatibility` helper - and both were removed when the real cause was found. If a sync conflicts on this
line, the rule is only that the render thread must keep getting `false` for a cancelled glow.
### The legit glow check raycasts only when something would glow

The legit build refuses glow to entities out of line of sight, and it checked that first - a
`hasLineOfSight` raycast to every entity being drawn, every frame, before knowing whether any feature wanted it
to glow. In a busy lobby that is thousands of block raycasts a second for nothing.

| File | Change |
| --- | --- |
| `mixin/MixinMinecraft.java` | Legit branch only: `CheckEntityGlowEvent` is posted first, and the invisibility and line-of-sight checks run only for an entity that would glow. A glow refused there also sets the glow flag false. The cheat branch is unchanged. |

Same answers as before for every entity: one that would not glow returns the vanilla value either way, one in
sight is unaffected, and one out of sight still returns the vanilla value. The difference is that the refused
case now clears the flag - before, it returned without touching it, so Box3D kept whatever it had been set to
the last frame the entity was in sight.

### Leap Counter reads a walking teammate's position once

`LeapCounter` works out where a teammate is from every movement packet, on `MainThreadPacketReceivedEvent.Post`.
For a relative move it decoded the packet's delta against the entity's position codec - but Post fires after
`ClientPacketListener.handleMoveEntity`, which has already decoded that delta and called `setBase` with the
result, so decoding again added the move a second time.

| File | Change |
| --- | --- |
| `features/impl/floor7/LeapCounter.kt` | 1 line: the relative-move branch reads `positionCodec.base`, the exact position the packet just moved the entity to. |

Leaps themselves arrive as teleport or position-sync packets, which were never affected. The double-applied
position only mattered for a teammate walking across the edge of a leap region, where it could count a
teammate who hadn't arrived or miss one who had.

### Star Mob ESP can draw its own boxes, like OdinClient

Any glow - vanilla outline or Box3D's box, which reads the glow flag - only exists while Minecraft is drawing
that entity, so every renderer that skips a mob (render distance, EntityCulling, Sodium, entity view distance
mods) took its highlight with it. OdinClient's Highlight never had this problem because it draws boxes straight
from its own list of starred entity ids.

| File | Change |
| --- | --- |
| `features/impl/dungeon/StarMobESP.kt` | Cheat-only `Box ESP` toggle (on by default) and `Box Style` dropdown. A `RenderWorldEvent` handler draws a through-walls box for every id in `starMobs`, plus bats and fels while their toggles are on. |
| `features/impl/dungeon/StarMobESP.kt` | With `Box ESP` on, the glow listener still sets the colour but cancels the event and clears the entity's glow flag, the way Box3D does. The render thread then draws no outline and Box3D draws no second box, while EntityCulling's cull thread still hears "glowing" (see the section above) and keeps the mob un-culled, so it keeps moving smoothly. |

The legit build used to be untouched: it kept the line-of-sight glow, which must not show through walls. The strict
build now draws the boxes there too (upstream's `76dc9d2a` gate is gone from `Box ESP`, the cancel block and the render
handler alike - see "The strict build un-gates the boxes" below), so re-adding a `//#if CHEAT` around those three
takes the feature away from the legit jar again. With `Box ESP` off the feature still behaves exactly as upstream's.

### Puzzle solver click colours each save to their own key

A setting is saved under its `jsonName`, which defaults to its display name, and `PuzzleSolvers` has three
`ColorSetting`s all named "Click Color" - Boulder, Water Board and Ice Fill. `ConfigManager.save` writes them
into one JSON object, so the last (Ice Fill) overwrote the other two; `read` then hands the value to
`getSettingByName`, whose `find` returns the first (Boulder). So every restart gave Boulder Ice Fill's colour,
and neither Water Board's nor Ice Fill's own colour ever persisted.

| File | Change |
| --- | --- |
| `features/impl/dungeon/solvers/PuzzleSolvers.kt` | `.jsonName("Boulder Click Color")` and `.jsonName("Water Board Click Color")`. Ice Fill keeps "Click Color", so the value already saved there - which was Ice Fill's - loads into Ice Fill. |

The display names are unchanged. A scan of every feature for other colliding keys found none (Map Config's two
"Vanilla Head Marker" settings already had distinct `jsonName`s).

### Auto GFS can refill only at the start of a run

Upstream's Auto GFS checks the inventory every few seconds for the whole run and tops items back up with /gfs.

| File | Change |
| --- | --- |
| `features/impl/dungeon/AutoGFS.kt` | New `Only At Run Start` toggle, on by default. While it's on, the periodic loop skips `refill()` and one refill runs on `DungeonEvent.RunStatedEvent`, hopped to the client thread with `mc.execute` because that event is posted from `DungeonListener`'s coroutine. `Check Delay` is hidden while it's on. Off restores upstream's behaviour exactly. |

Upstream's `refill()` builds a pending list, filters it to items you already carry some of with at least 4
missing and whose sack isn't known-empty, then tops up one entry per check round-robin. The fork's `atStart`
widens that same filter - zero counts, and a single missing item counts - and tops up every pending entry at
once instead of one, so an empty Superboom TNT slot or the last pearl isn't silently skipped at run start.

The Twilight refills are separate chat-triggered boss moments and are not affected. The whole file is cheat-only.

### Closing the command shortcuts editor outside a world doesn't crash

`CommandShortcutsScreen.onClose` rebuilt the shortcut tab-completion nodes with
`mc.connection?.commands as CommandDispatcher<...>`. Outside a world `mc.connection` is null, and a plain `as`
cast of null throws - and the editor is reachable from the title screen through the Mod Menu integration, so
opening NoammAddons from Mod Menu, visiting Command Shortcuts and closing it crashed the game.

| File | Change |
| --- | --- |
| `ui/gui/CommandShortcutsScreen.kt` | 1 line: `as?` and `?.let(CommandShortcuts::build)`. The shortcuts are still saved just above; with no connection there is no command tree to update, and `ClientCommandRegistrationCallback` rebuilds them on the next join. |

A scan of the whole codebase for the same shape - a safe call followed by a non-safe cast - found no other
instance, and no GUI screen or config button touches `player`/`level`.

### Nothing in chat says [NA]

| File | Change |
| --- | --- |
| `NoammAddons.kt` | `PREFIX` is a getter returning a fresh empty `Component`. This is the safety net: any use upstream adds later prints nothing. |
| `utils/ChatUtils.kt` | `modMessage` and `clickableChat` no longer prepend it (which would leave a stray space). |
| `utils/dungeons/map/handlers/ClearInfoUpdater.kt` | Same, on the end of run clear info line. |

The Watcher speed alert in `BloodCamp` was the only one other players could see, and upstream took
the prefix off that one itself in `d81c0a60`, so the fork no longer touches that file. The rest are
client side, so this is about screenshots rather than leaks. If a sync conflicts, `PREFIX` alone
covers it - the call sites are only edited so messages do not start with a stray space. Upstream
turned `PREFIX` from a `String` into a `Component` in `d81c0a60` (the legit build gets a different,
less obvious prefix); an empty `Component` keeps every upstream call site compiling as written. It is
a getter rather than a stored value on purpose - `Component.empty()` is a `MutableComponent`, and a
single upstream `PREFIX.append(..)` that forgot the `copy()` would append into the shared instance
and every later message would carry everything printed before it.

### Removed the rat overlay

Upstream ships a joke that, roughly once every few days of playtime, blits a full-screen image over
the game for three seconds. The code is deliberately written to look like a session-id stealer
(`AutoSessionIdStealer.stealBrowserCookies`, variables named `OAUTH_TOKENS`, `BLOCKCHAIN_GRABBER`);
it does none of that, it only downloads `bigrat.monster/media/bigrat.jpg`. It is still removed here.

| File | Change |
| --- | --- |
| `init/AutoSessionIdStealer.kt` | **Deleted.** |
| `event/impl/RatEvent.kt` | **Deleted.** |
| `NoammAddons.kt` | 5 lines removed from `onInitializeClient` plus 3 now-unused imports. |

If a sync conflicts here, upstream touched the joke again: delete whatever it added and drop the
calls back out of `onInitializeClient`.

### The cheat jar is named na.jar

`build.gradle.kts` sets `archiveFileName` on `jarCheat`, so it builds as `na.jar` instead of
`NoammAddons-<version>-<mc>-cheat.jar`. The legit jar keeps upstream's name.

### Hot paths: fewer allocations, fewer reads

Six small changes, all in code that runs every frame, every tick, or on every tooltip. One is a
correctness fix; the rest remove work whose result was being thrown away.

| File | Change |
| --- | --- |
| `mixin/MixinMinecraft.java` | The event object was allocated per entity per frame just to ask whether any listener wanted it. It is built only once a listener is known to exist. |
| `features/impl/floor7/IHateDiorite.kt` | The pillars do not move, so 7,448 block reads per tick (4 pillars Ã— 7 Ã— 38 Ã— 7) are now read once. |
| `features/impl/floor7/terminals/TerminalSolver.kt` | The cursor test was `mx > width && my > height`, which only rejected a cursor past *both* edges at once. It now rejects one past either. This one is a bug fix, not an optimisation. |
| `features/impl/misc/shit/AutoBlazeDagger.kt` | `filter { } .forEach { }` over every rendered entity built a whole list and then used only its first usable entry â€” the body returns as soon as one armour stand yields a shield and a dagger. Replaced with a direct short-circuiting loop: same order, same first match, no allocation. |
| `utils/NumbersUtils.kt` | `commaFormat` / `commaTruncateFormat` shared one `NumberFormat` across threads; now a `ThreadLocal`. |
| `utils/network/WebUtils.kt` | `connectTimeoutMillis` bounds only TCP/TLS setup, so a server that completed the handshake and then stalled held the request open indefinitely. Adds a read timeout. |

If a sync conflicts here, each change is independent and small: take upstream's version and re-apply
the note in that one file. `TerminalSolver.kt` is the one to keep if only one survives, because it
is a bug fix rather than a saving.

### The legit jar is the strict build

LarpAddon builds two jars from one tree: `na.jar` (CHEAT) and `NoammAddons-*-legit.jar` (LEGIT), split by
`//#if CHEAT` gates. The owner runs the CHEAT jar in `tung sahur` and the LEGIT jar in `tung sahur legit`, and from
2026-12-01 **both are built and installed on every change**. The legit jar is the repo's own legit build, plus this
fork's modifications, plus the cheat-only features that are client-side only. Every difference from the cheat jar is
either a `//#if CHEAT` gate (which the cheat build never sees) or a branch on `NoammAddons.isCheat`, a per-variant
value the preprocessor writes at build time - it is a `@JvmField var` with no writer anywhere, so the compiler cannot
fold it. The cheat jar's behaviour is unchanged: its share of the diff is dead branches, comments, and one filter that
returns `false` on its first line.

**Built into the legit jar now** (their `//#if CHEAT` wrapper or block removed): `AutoGFS`, `TrevorHelper`,
`HiddenMobs`, `IHateDoors`, `IHateDiorite`, `LavaToWater`, `SnappyTappy`, `ZeroPingCamera`; `StarMobESP` Box ESP +
Box Style; `Box3D` Phase; `MapConfig` Cheater Map + Mimic ESP + Highlight Mimic Room + Class Split Highlight, with
`MapRenderer` and `DungeonMap` drawing them; `Camera` Camera Clip + Custom Camera Distance (their
`showIf { isCheat }` removed); `PlayerOpacity` Click Through; `BreakerHelper` both guards; `ArchitectDraft` Auto
Draft; `ChatFeatures` Auto dialogue. Their support mixins (`MixinCamera`, `MixinEntityRenderDispatcher`,
`MixinEntityRenderer`, `MixinFluidStateModelSet`, `MixinLavaFogEnvironment`, `MixinKeyboardInput`,
`MixinLocalPlayer`, `MixinRenderSectionRegion`, `MixinSodiumLevelSlice`, `MixinMinecraft`,
`MixinMultiPlayerGameMode`) lost their `//#if CHEAT` with them: without that the features compiled in but nothing
called them. `DungeonScanner`'s mimic scan (which gated only the mimic, never the tile scan) and
`EtherwarpHelper.getZeroPingCameraPos` are un-gated for the same reason. `MixinCamera` keeps its `Custom FOV` members
gated, and `MixinMinecraft`'s legit branch now answers a cancelled glow the way the cheat branch does, or
EntityCulling culls the very entities Box ESP draws.

**Still cheat-only**: `AutoTerminal`, `TermAutoClicker`, `AutoI4`, `DebuffHelper`, `PvpBlink`, `AutoBlazeDagger`,
`Abilities` Auto Use Ultimate, the `BloodCamp` triggerbot set, `Secrets` triggerbot and hitboxes, `M7Relics` relic
look / both triggerbots / Block Wrong Relic / Full Block Anvil, `SimonSays` triggerbot and auto start, `Etherwarp`
Left-Click Etherwarp, and `/na swapmask`.

**Close timing** (this replaces the previous "the legit jar keeps the auto-close features" patch): Instant Open stays
in both jars; a leap or pet picked in the legit jar sets `clicked = true` instead of closing at once (upstream's own
shape); the held leap click goes out 80-160 ms after the menu's contents arrive and its close 1-2 ticks after that;
the loadout and wardrobe auto-closes go out 1-2 ticks late in the legit jar only, and only for the container that was
clicked; `Close Chest` stays immediate in both, because the open is cancelled and a late close would shut whatever menu
the server has open by the time it lands. The cheat jar keeps every
instant path. `ThreadUtils.scheduledTask(n)` fires n+1 ticks after the tick it is called in, so the expression is
`(0 .. 1).random()`, not `1 + (0 .. 1).random()`.

**Quiet menu** (`features/impl/misc/QuietMenu.kt`, strict build only): hides those eight features' ClickGui entries
and the un-gated settings from their own pages, and mirrors one innocuous toggle for each onto the Camera page (Auto
Refill, Animal Helper, Helper Accept, Helper Call, Show Invisible Mobs, Glass Doors, Glass Pillars, Clear Lava, Smooth
Keys, Camera Prediction, Box ESP, Phase Boxes, Full Map, Split Outline, Chest Highlight, Click Through, Auto Draft, Auto
Dialogue). Settings that only exist as a dependent of a hidden one but get no mirror of their own are hidden in place:
`StarMobESP` Box Style, `MapConfig` Mimic ESP Color, Undiscovered Room Tint and Undiscovered Room. The real setting stays
authoritative: a tick resync overwrites a mirror from its target, so a config load cannot leave the two disagreeing.
`ui/clickgui/components/CategoryPanel.kt` filters the hidden entries (cached, keyed on QuietMenu's generation, because a
plain getter rebuilt the list several times a frame) and `ui/clickgui/ClickGuiScreen.kt` drops a settings window whose
feature has just been hidden. An `Advanced settings` switch in the same group puts every hidden setting (and the eight
hidden feature entries) back on their own pages for editing, and hides them again when it is switched off - setting each
one's own `showIf` back with it, not just the switch. Neither the mirrors nor the switch persist: their `jsonName` carries
a per-session UUID and `ConfigManager.save` skips the `quiet-menu-` prefix, so a saved value cannot come back on the next
launch or through `/na config load`. A name that no longer resolves is logged once instead of failing silently.

Notes for when this conflicts: in `Secrets.kt` keep `closeChest` and its `MainThreadPacketReceivedEvent.Pre` handler
outside `//#if CHEAT` (the hitboxes stay inside); in `LeapMenu`/`PetMenu` keep the `if (NoammAddons.isCheat)` branch;
in the eight whole-feature files upstream may re-add the gate, so after a sync check that each still starts without
`//#if CHEAT`; in `CategoryPanel` keep the `QuietMenu.hides` filter on the feature list.

### Slot Binding imports the bindings upstream's refactor orphaned

Upstream's `68d7d7ee` moved the bindings from `config/noammaddons/slotbindings.json` (a `PogObject`) into a `MapSetting`
named `bindings` inside `config.json`, with no migration. Every existing user's bindings reset to empty on that update
(owner, 2026-10-06; the old file was intact in both instances).

| File | Change |
| --- | --- |
| `features/impl/general/SlotBinding.kt` | `importLegacyBindings()` reads `slotbindings.json` once if `bindings` is empty, then renames the file to `slotbindings.json.imported` so it never re-imports. |

It runs on first use (click, bind, draw), not in `init()`: `ConfigManager.load()` runs after every feature's `init()` and would
overwrite an import done there. If upstream adds its own migration, delete this one; on a conflict in `SlotBinding.kt`, keep
upstream's code and re-add the function and its three call sites.

### Protect Item obeys its two toggles; the loadout auto-close flag is volatile

`ProtectItem.protect()` always stored an item under its UUID when it had one, but `getProtectType` only reads the UUID list when
`Protect UUID` is on. With that toggle off the keybind said "protecting" and stored an entry nothing ever checked. It now picks the
UUID branch only if `Protect UUID` is on and the ID branch only if `Protect Skyblock ID` is on.

`LoadoutKeybinds.pendingAutoClose` is cleared from a timer thread and read on the game thread, so it is `@Volatile`.

| File | Change |
| --- | --- |
| `features/impl/general/ProtectItem.kt` | 2 lines: the `when` branches in `protect()` are gated on `protectUUID.value` / `protectID.value`. |
| `features/impl/general/LoadoutKeybinds.kt` | 1 line: `@Volatile` on `pendingAutoClose`. |

Notes for when this conflicts: keep upstream's code and re-add the two gates and the annotation.

### IHateDoors refreshes its glass map when toggled

Upstream's `77fdc21b refactor` deleted the `onEnable`/`onDisable` overrides in `IHateDoors.kt`. The glass map is then only
built when the dungeon-entry packet arrives, so turning the feature on or off mid-dungeon did nothing until the next run.
The fork keeps both overrides (`super.onEnable(); updateRenderStates()` and the same for `onDisable`).

Notes for when this conflicts: keep upstream's new code and re-add the two overrides above `val checker`.

### SS BROKE is a HUD element

The `SS BROKE!` title used `ChatUtils.showTitle`, which draws at a fixed spot with no setting. The fork draws it as a
HUD element instead (`SS Broke Alert` in the HUD editor, default 15% from the top, scale 2.5). `SimonSays.kt` sets
`ssBrokeUntil` for 2 seconds when the device breaks; the element is shown while that is in the future and is gated by
the existing `Show Title` toggle. `SS Started!` (after a break is fixed) uses the same element and position through
`ssAlertText`, instead of `ChatUtils.showTitle`.

Notes for when this conflicts: keep upstream's code and re-add the `ssBrokeUntil` field, the `hudElement("SS Broke Alert")`
block at the top of `init()` and the assignments where the two title calls were (`ssAlertText` + `ssBrokeUntil`).

### The SS Broke message also spams SSRS

`SimonSays.kt` spammed `SSRS` in party chat only when a skip was judged failed (fewer than three lamps in the first
second). The owner wanted the device-break message to carry the same spam (owner, 2026-11-17), so the two lines now live
in `spamSsrs()` and are sent both by the skip-fail check and by the break branch, the latter under `SS Break Alert` and
`SS Skip Fail Spam`. The two lines keep different `SSRS` counts (32 and 30) because Hypixel's repeated-message filter
drops an identical second line.

Notes for when this conflicts: keep upstream's skip-fail block and re-add the `spamSsrs()` helper and its two call sites.

### Mask notices are HUD elements

`MaskTimers.kt` showed the Proc and Ready notices with `ChatUtils.showTitle` (fixed spot) and drew the invulnerability
timer at a hard-coded screen position. The fork makes all three HUD elements (`Mask Proc Notification`,
`Mask Ready Notification`, `Mask Invulnerability Timer`), gated by their existing toggles and shown for 2 seconds
(the invulnerability one while a timer runs). Covers every mask (Bonzo, Spirit, Phoenix pet).

`/na masktest` shows the proc notice through the real draw path (and `showProc` logs `[MaskProc] ... hudScale= resolutionScale=`) so it can be compared with the HUD editor.

Notes for when this conflicts: keep upstream's code and re-add the `procText/readyText` fields, `showProc`/`showReady`,
the three `hudElement` blocks at the top of `init()`, and drop the old `RenderOverlayEvent` block.

### Auto Kick sends its party message when you are not the leader

`PartyFinder.kt` only ran auto kick when `PartyUtils.isLeader()` was true, so a wrong leader state (or being a member)
meant no message at all. `autoKickPlayer(name, leader)` now always checks the player; the `Kicking ...` party message
(when `Inform Kicked` is on) is sent either way, and only the `/party kick` and the 60s rejoin list need `leader`.

Notes for when this conflicts: keep upstream and re-add the `leader` parameter, the call site without the
`isLeader()` gate, and the `if (leader)` guards around the two `party kick` calls and `kickedPlayers`.

### /na cata

`NaCommand.kt` gets a `cata <name>` subcommand that calls `PartyFinder.printPlayerStats` (made non-private), the same stats
view the join stats use, fetched from this mod's own server. It exists as a fallback for when Odin's `/cata` fails on a
429 or a connect timeout. It is `/na cata` rather than `/cata` so it does not clash with Odin's command.

Notes for when this conflicts: keep upstream and re-add the `literal("cata")` block and drop `private` from `printPlayerStats`.

### HUD alerts look like Odin's titles

`ui/hud/AlertStyle.kt` holds the timing of a vanilla title as Odin sets it (`setTimes(0, 20, 5)`): no fade in, 20 ticks shown,
5 ticks fading out, 4x, centred 40 units above the middle of the screen. The SS Broke/Started alert and the mask Proc and Ready
notices use it (`AlertStyle.color(until)` for the fade, `DURATION_MS`, `DEFAULT_SCALE`, `TITLE_Y_OFFSET` for the defaults) and
are still HUD elements, so they can be moved. The Proc notice says just the mask name ("Spirit"), in white, like Odin's alert. Saved positions and scales are not changed by the new defaults.

### Terminals centre the cursor

A `Center Cursor` toggle (default on) in `TerminalSolver.kt` moves the cursor to the middle of the window on `TerminalEvent.Open`, through `mc.execute` so it runs after the screen is up. Notes for when this conflicts: keep upstream and re-add the toggle and the three lines in the `Open` handler.

### Auction price input defaults to a 150k undercut

`AuctionPriceInput.kt`: `Default mode` now defaults to Undercut (1) and a new `Default text` setting ("150k") pre-fills the box when `Remember Input > Text` is off. Notes for when this conflicts: keep upstream and re-add the setting, the changed default, and `input = defaultText.value`. The box is also pre-filled when `Remember Input > Text` is on but nothing has been typed yet this session (`inputTyped`); before that it opened empty.

### The leap menu has an API

`features/impl/dungeon/LeapMenuApi.kt` lets engineerClient add its leap features (target ring, Click Delay, Leap Outline, Leap
Preview, leap-corner vignette, POV Previews) to this menu instead of Odin's, which the owner does not use. engineerClient reaches it by
reflection, so its public names (`beforeMenu`, `afterBoxes`, `clickBlockers`, `boxScale`, `boxAlpha`, `hideHudMap`, `isOn`,
`isShowing`, `isMapMode`, `order`, `boxes`) must not change without changing engineerClient's `LeapMenus.kt` too.
`hideHudMap` is read by `map/MapRenderer.shouldDraw`: engineerClient draws its POV previews under every HUD, and the owner wants
every HUD over them except the Dungeon Map, so it hides the map HUD while the previews are up. Map Leap draws the map itself and
is not affected.

`LeapMenu.kt` changes, all small: `customLeapMenu`, `scale` and `mapLeapEnabled` are `internal`; the render calls
`LeapMenuApi.drawBefore` after `updateLeapMenu()` and `drawAfter` after `Resolution.pop`, takes its scale from
`LeapMenuApi.userScale()` and its box size from `LeapMenuApi.BOX_WIDTH`/`BOX_HEIGHT`/`PADDING`, and multiplies the box background
alpha by `LeapMenuApi.alpha()`; the click handler returns early, taking the click, when `LeapMenuApi.clickBlocked()`; and the Leap
Order `when` is its own function, `sortedTeammates()`, so the API can say who each box will hold before the menu opens.
`Resolution.refresh()` is public so the API can work out the boxes outside a render.

Notes for when this conflicts: keep upstream and re-add those calls. If upstream changes the box sizes or the grid arithmetic in
the render, change `LeapMenuApi` to match, or engineerClient's ring and outline land off the boxes.

### View bobbing options (upstream PR #432)

Noamm9/NoammAddons PR #432, open on the 26.2 branch, taken early: Camera gets a View Bobbing section that overrides the
vanilla option and scales or disables camera and hand bobbing separately (`Camera.kt` settings plus `getBobScale`, and three
injections in `MixinGameRenderer`). The targets were checked against the 26.1.2 jar: `renderLevel` and `renderItemInHand` each
read `OptionsRenderState.bobView` once and call `GameRenderer.bobView` once, and `CameraEntityRenderState.bob` is a public float.
`renderLevel` also *writes* `bobView` (it copies `Options.bobView` into the render state), so the `@ModifyExpressionValue` is
pinned to `opcode = Opcodes.GETFIELD`: an `@At("FIELD")` with no opcode matches the store too, which has no value to modify.

One change from the PR: `View Bobbing` defaults to off, not on. The override applies whenever Camera is enabled, so the PR's
default turns bobbing back on for anyone who keeps vanilla View Bobbing off. Off keeps today's behaviour for them.

Notes for when this conflicts: when upstream merges the PR, take upstream's version and keep only the default. If the
`bobView` targets move in a later Minecraft, the game fails to start (this repo's mixins are required), so re-check them.

### Secrets lookup for Odin's Secrets Counter

`utils/network/SecretsApi.kt` (new file) exposes `ProfileUtils.getSecrets` as `SecretsApi.secrets(name): CompletableFuture<Long?>`.
The owner's Odin overlay (`SecretsCounter.kt`) asks it when Odin's own lookup fails and the end-of-run list would say N/A. Odin
reaches it by reflection, so the class name, `secrets` and its signature must not change without changing that overlay too.

Notes for when this conflicts: nothing upstream touches, so it cannot. If `ProfileUtils.getSecrets` changes signature, adapt the
one call in `SecretsApi`.

### Dungeon stats lookup for Odin's player checks

`utils/network/ProfileApi.kt` (new file) exposes `ProfileUtils.getProfile` (NoammAPI's dungeon stats) as
`ProfileApi.stats(name): CompletableFuture<Map<String, Any>?>`, a map of plain values: `secrets`, `bloodMobKills`, `fastestSPlus`,
`fastestSPlusMaster`, `magicalPower` (absent with the inventory API off) and `pets` ("TYPE:TIER"). The owner's Odin overlay
(`RequestUtils.larpStats`) uses it when Odin's own profile lookup fails, for Party Finder autokick and the first-death Spirit pet
check. Odin reaches it by reflection, so the class name, `stats`, its signature and the keys must not change without changing that
overlay too.

Notes for when this conflicts: nothing upstream touches, so it cannot. If `DungeonStats` renames a field, adapt `ProfileApi`.

### API sign-in retries sooner after a refusal

`utils/network/ApiAuth.kt`: a refused sign-in (seen as `429 Rate limit exceeded`) retried after 15 minutes every time, so one
refusal at launch left every NoammAPI feature (Party Finder stats, `/na cata`, the Odin fallbacks) off for a quarter of an hour.
It now retries after 2, 4, 8, then 15 minutes, and the count resets on a successful sign-in. `utils/network/NoammAPI.kt`: with no
token, the error only blames an expired session when the key pair is really missing; a refused sign-in now says so.

Notes for when this conflicts: keep `failedAuths` and the `minutes` line in the non-success branch; take upstream's message
wording if it changes and keep only the keyPairUnavailable split.

### Better PF screen on the Party Finder

New file `features/impl/dungeon/PartyFinderMenu.kt` (`PfMenuFeed`, `PfMenuButton`, `PfMenuScreen`), and in `PartyFinder.kt` the
`Better PF Button` toggle, one `PfMenuButton.register` line in `init`, `PfMenuFeed.ensure()` when the menu opens, `PfMenuFeed.close()`
on its Close event, and `menuScreenLost()`. A button beside the real Party Finder opens a screen listing the Better PF site's
live F7/M7 parties (undonecoffee.com/betterpf, the viewer WebSocket `/betterpf/api/pfmenu`, read only: nothing about the player is
sent). Clicking a party clicks its head in the real menu when that party is on the page that is open. The real menu stays the open
container underneath (the screen field is set directly, as AuctionPriceInput does), and Esc goes back to it.

Notes for when this conflicts: nothing upstream has a screen like it. If `PartyFinder.init` or its Close handler is rewritten, keep
the four hook lines; if the site's feed changes shape, only `PfMenuFeed.handle` and `listing` read it.

### /stats shows the S+ PBs in the open

`features/impl/dungeon/PartyFinder.kt`, `showStats`: the F7 and M7 S+ times are printed as one plain line above the
Pets line instead of living only in the Floor Completions hover, and the completion lines are built from the union of the
completion counts and the S+ times, so a backup API that sends only times (devonian) still gets them.

Notes for when this conflicts: keep the `pbLine` block before the Pets line and the `fastestTimeSPlus.keys` union in the two
`highestFloor` lines; take upstream's layout otherwise.

### Player Clear Info can go to party chat, and AutoRequeue counts the run's team

`utils/dungeons/map/handlers/ClearInfoUpdater.kt`, `features/impl/dungeon/map/MapConfig.kt`: new `Clear Info To Party` toggle
(default on, shown with Player Clear Info). At the end of the run each player's line is also sent to party chat, 250 ms apart,
as `Name: 32 secrets, 5-7 rooms` (the same numbers the chat list shows; 5-7 is 5 solo and 2 stacked). `Only My Stats`
(default off, shown with Clear Info To Party) sends only the caller's own line; the local chat list keeps every player.

`features/impl/dungeon/AutoRequeue.kt`: with Check Party on, "enough players" is the five who played the run still being in the
party, instead of `PartyUtils.members.size == 5`; the chat-built member list keeps anyone whose "left" line was missed, so it
read 6+ and printed "Not enough players in party!". The message now says how many of the run are still in the party.

Notes for when this conflicts: keep the party block after the `results.forEach` in `sendClearInfoMessage`, the `team`
snapshot it filters through, and the `team` check in AutoRequeue; take upstream's layout otherwise.

### Secrets lookups for the clear-info lines no longer print 0 when they fail

`utils/network/ProfileUtils.kt` `getSecrets(name, fresh)`, `utils/network/ProfileFallback.kt` `secrets`,
`utils/dungeons/map/handlers/ClearInfoUpdater.kt`. The NoammAddons API refusing its sign-in (429) failed every secrets lookup,
and `getOrDefault(before)` turned that into "0 secrets" for the whole team (a start-of-run failure set the baseline to 0 the same
way). Now: the lookup falls back on Odin's secrets endpoint (retried on 429/timeout), the end-of-run lookup is `fresh` (not the
start's cached value) and waits 1.5 s, lookups are 400 ms apart, and a failed lookup prints and sends `N/A`. A start total
of `-1` marks "no start total", so a player who genuinely had 0 lifetime secrets gets a real count instead of `N/A`.

Notes for when this conflicts: keep `fresh` and the `getElse { ProfileFallback.secrets }` in `getSecrets`, the `-1` start total
(`DungeonPlayer.secretsBeforeRun`, meaning "no start total" so a genuine 0 is not read as a failure), and `N/A` instead of 0.

### The Better PF screen filters and sorts like the site

`features/impl/dungeon/PartyFinderMenu.kt` (`PfMenuScreen`). Laid out like the site, centred on the screen: toolbar, then a grid of party cards (3-6 columns by width). A "Need" row (Arch/Bers/Heal/Mage/Tank: parties missing that class
are lifted, the rest faded; click again to clear), "Sort" (Fastest, Cata, Open), class-coloured names, Cata and S+ PB colour
bands per floor, the missing classes under a party with open slots, and parties with a slow or missing S+ PB greyed out. The
rules are a copy of the site's list script, so change them there first (`undonecoffee.com/betterpf`). The class and sort
choice is kept for the session (companion fields).

The party lines of Clear Info To Party go out most secrets first (N/A last); the chat list keeps team order.

The Better PF screen remembers its floor tab, Need class and Sort between openings and between games
(`config/noammaddons/betterpf-menu.properties`). The floor tab used to start on F7 every time.

The Better PF screen has a third toolbar row with engineerClient's Better PF Online as buttons (they replace its
`/betterpf online` and `lfg` commands): Online Page (the site's online page, signed in), Online Link (toggle: engineerClient
tells the site who you are, your party, where you are and your F7/M7 PBs) and Upload Missing (runs the site does not
have). `EcBetterPf` reaches `com.engineerclient.betterpf.BetterPfApi` by reflection, like engineerClient reaches
`LeapMenuApi`, so neither mod needs the other; the row is absent without engineerClient, and the buttons say so when
Better PF is off in its panel. Renaming anything in `BetterPfApi` silently removes the row's effect.

### Your terminals stand out

Terminal ESP lights the terminal itself — the command block nearest the stand, because the stand floats in the air in
front of it and the block the stand is in (or the one under it) is not the terminal — of a terminal that is one of your
class's jobs (Role Colors, from Engineer Client's `TermRoleMarks`): opaque outline 4 wide and a fill, whatever the mode.
Engineer Client's Terminal Hitboxes draws that same stand box (and was coming out under this one), so while its module
is on the stand box is its own and this draws only the role's block; with it off, every stand box keeps the normal mode
and colours. Notes for when this conflicts: keep `terminalBlock()` (the command-block lookup), the `if (mine)
renderBlock(...)` call before upstream's `renderBoxBounds`, and the `if (ecBoxes) continue` between them.

### The Simon Says progress HUD sits where Devonian's does

The `SS: n/4` element (`Progress Display`) is at Devonian's `SimonSaysProgressDisplay` spot and size — default
`x = 351.07, y = 154.2, scale = 3.32` — and draws white: the format's default is `&fSS: {stage}/{maxStage}` and the
stage is no longer coloured by how far through the sequence it is. Notes for when this conflicts: keep the
`hudElement("Simon Says Progress")` block's `defaults { ... }` and the plain `progressFormat.value.replace(...)` pair.

### Party alerts work in the P3 Sim

`ChatUtils.sendPartyMessage` returns when `PartyUtils.isInParty` is false, and in Engineer Client's P3 Sim LarpAddon
never learns a party (it parses Hypixel's chat, and `onHypixel` is false), so I4 Party Alerts sent nothing there. It
now also sends when `P3Sim.getInSim()` (looked up by name) is true; the sim's server answers `/pc`. And
`I4Helper.DEVICE_DONE_REGEX` accepts a trailing `(0.203s | 9.179s)`, which the sim's "completed a device!" line carries,
so the alert and the i4 helper see the completion. Keep both through a rebase.

The sim also knows no phase to LarpAddon (`LocationUtils` reads Hypixel's packets, `F7Phase` stays null), so I4 Party Alerts
arms with `F7Phase == 3 || ChatUtils.inP3Sim()` while you stand on the plate.

### AutoI4 puts the mask on when the device finishes early
The mask swap fires at server tick 70/140 after Goldor starts; finishing i4 first stopped the timer (`onComplete` sets it to -1),
so the mask never went on. `onComplete` now swaps it at once (priority 5, ahead of the leap at 4) while `isOnDev()`. All three
callers go through `swapMask`, which runs once per run (`maskSwapped`), and the delayed swap no longer bails on `tickTimer == -1`.
Keep that through a rebase of `AutoI4`.

### Minecraft 26.2 port

Branch `port/26.2` is the fork replayed onto `upstream/26.2` (upstream's 26.2 line is its own branch, not a continuation of 26.1.2).

* `Keep the render batches alive across frames` is carried again in a 26.2 shape (`RenderBatcher` is double-buffered). `submitCustomGeometry` only stores its lambda, which runs in `LevelRenderer.render` -> `FeatureRenderDispatcher.prepareFrame` -> `CustomFeatureRenderer.buildGroup` after `flush` returns, so a flush must not empty the lists it just submitted. The set a flush submits is instead emptied at the next flush, when it is swapped back in (collect and prepare are consecutive, synchronous steps of one `render` call, so its lambdas have run by then). Empty batches are skipped, as before. Checked by javap against the 26.2 client jar; not run in game.
* `Read the Blood Camp move from the position codec` is already upstream (`9f503885`).
* `Minecraft.screen` is gone in 26.2: the Better PF screen and Center Cursor use `mc.gui.screen()` and `IGui.setScreenDirect`.
* The two vanilla mixins (`MixinDynamicUniformStorage`, `MixinCloudRenderer`) still match 26.2's `endFrame`/`render`/`nextBlock`/`oldBuffers`, checked with javap.

### Classgraph stays on the 4.8 line

Upstream's `chore: bump classgraph version` (`1e65a922`) moved the bundled classgraph to `6.0.0` and rewrote
`ClassGraphInitializer` to the 6.0-only API (`enableClassLoaders`, `getAllClassesImplementing`,
`getAllSubclasses`); the fork commit `init the class` (`6a1f60b0`) builds on that rewrite. Both are reverted here.

The reason is not taste: **classgraph is on the shared mod classpath**, so the version this jar ships is the version
every other mod on the instance resolves against, and `6.0.0` changed `ScanResult` from `java.io.Closeable` to
`java.lang.AutoCloseable` only. Any mod compiled against 4.8.x that writes Kotlin's `scan().use { }` on a
`ScanResult` emits a `CHECKCAST java/io/Closeable` and dies at launch:

    java.lang.ClassCastException: class io.github.classgraph.ScanResult cannot be cast to class java.io.Closeable

Measured 2026-10-18 with `quoi-1.1.1+26.2.jar` (same author, built against `4.8.184`) â€” the game crashed in
`quoi.annotations.AnnotationLoader.load` before any feature loaded. Reproduced outside the game: the identical cast
throws `IncompatibleClassChangeError: Class io.github.classgraph.ScanResult does not implement the requested
interface java.io.Closeable` against 6.0.0 and succeeds against 4.8.195. (6.0.0 is also compiled for Java 25 and
split into four jars, `classgraph-base`/`-classpath`/`-vfs`.)

Notes for when this conflicts: in `build.gradle.kts` keep `bundled("io.github.classgraph:classgraph:4.8.195")`, and
in `ClassGraphInitializer.kt` keep `enableAllInfo()` / `overrideClassLoaders(ctx)` / `getClassesImplementing` /
`getSubclasses`. The fork's `true` in `Class.forName(name, true, â€¦)` (initialise the class) is the point of
`init the class` and must survive â€” it reads the loader from the thread rather than the field the 6.0 rewrite added.
Move to 6.0 only if every mod on the instance that links classgraph has been rebuilt against it; check with
`javap -classpath <nested classgraph>.jar io.github.classgraph.ScanResult | head -2`.

## Recording mode: scripted swaps wait a recording's delay

`com.github.noamm9.RecordingApi.recording` is a plain `@JvmField @Volatile` boolean that a mod which records the
world (engineerClient's Dungeon Recorder, by reflection) sets while its recording is being written. `AutoI4` reads it
for one thing: its `Recording Delay` setting (server ticks, default 10) is added to the mask and rod swaps while it is
on, so a replay of the run does not show them firing on the frame the boss timer allows. `maskDelay` keeps meaning what
it always meant, and `onComplete`'s mask swap takes only the recording delay, so nothing about live play changes.

Notes for when this conflicts: the flag is read in `AutoI4.recordingTicks`, through `queueMaskSwap` / `queueRodSwap`;
`WorldUtils.setBlockAt` is deliberately NOT gated on it - the recorder writes the server's blocks instead, so the owner
keeps seeing the glass while a replay renders the dungeon vanilla. Keep the field name and type: EC finds it by
`Class.forName("com.github.noamm9.RecordingApi").getField("recording")`, and a renamed field silently returns live
timings with no error on the other side.

## Clear info to party: one sender

`com.github.noamm9.ClearInfoApi` holds an `AtomicBoolean`: `claim()` is true for exactly one caller per run and
`reset()` starts a run. `ClearInfoUpdater` resets it on `DungeonEvent.RunStatedEvent` and claims it immediately
before its party loop. engineerClient's Clear Breakdown reads the same object by reflection
(`Class.forName("com.github.noamm9.ClearInfoApi")`, the way `RecordingApi` is read), waits five seconds after its
own report is ready, then claims and posts only if Clear Info has not already sent.

Why: both mods query the same Hypixel API, but the owner's EC clear breakdown has often been inaccurate. LarpAddon's
fresh lookup is preferred: if its party lines claim the slot first, EC's local report still prints but it does not
send a duplicate. If LarpAddon has not sent five seconds after EC's report is ready, EC claims as a fallback and
sends the same wording ("Name: 12 secrets, 3-5 rooms"). With the fork's own Clear Info To Party off, only EC can
send after that fallback wait, and the reset is outside that setting.

Notes for when this conflicts: keep the object's name, the two method names (`claim`, `reset`) and their
`@JvmStatic` - EC finds them by reflection, and a rename leaves EC claiming every run, which is the race again. Keep
the reset outside the `MapConfig.printPlayersClearInfo` gate in `init()`: with the fork's Clear Info off, EC is the
only sender and a claim left over from the last run would silence it.

### Leap Order "Odin Sorting" keeps fixed corners

`LeapMenu.odinSorting` used to shuffle every box when the player changed class. It now fixes the corners: Archer top-left,
Mage top-right, Healer bottom-left, Tank bottom-right, and Berserk takes the corner of the player's own class (a Berserk player
sees the plain layout). Only the table changed, so `LeapMenuApi.order()` and the boxes engineerClient's Core and Early Enter
leap highlights read keep the same shape; they look a teammate up by name. A missing teammate still closes the gap (unchanged).

### Party Finder stats for a badged name

`PartyFinder.partyMembersRegex` accepts a leading non-word prefix (`(?:[^\w\s]+\s*)?`), so a member line another mod
has badged (NoFrills' block list puts a red indicator before a blocked player's name) still gets stats, and the tooltip
line keeps the badge in red. Notes for when this conflicts: keep the non-capturing prefix group (group numbers matter
to the two other users of the regex) and the `badge` line before `event.lore[index] = ...`.

### Chat formatting uses a colour lookup table

`ChatUtils.formatted` walks every styled segment of a Component and needs the legacy `ChatFormatting` for the
segment's colour. It used to find it with `ChatFormatting.entries.firstOrNull { TextColor.fromLegacyFormat(it)?.value ==
textColor.value }` - a scan of all 22 entries constructing a `TextColor` for each one, per segment. `formattedText`
is forced on every chat line (PartyUtils), every action-bar packet (ActionBarParser, ActionBarMessageEvent) and
every tab-list entry (DungeonListener), so a 10-segment line paid ~220 of those.

The scan is replaced by `legacyFormatsByColor`, a `Map<Int, ChatFormatting>` built once, so a segment costs one
lookup. Notes for when this conflicts: keep the map built from `TextColor.fromLegacyFormat` (not a hard-coded table)
so it keeps tracking the enum if vanilla adds a format, and keep the `style.color?.let { ... }` shape - an
uncoloured segment still contributes only its decorations and text.

### Perf: the cheap gates on the chat, action-bar and tab-list paths

Four small patches, all "same output, less work per line":

- `ActionBarParser.extractStats` ran nine regex scans over the whole action-bar string on every packet. One combined
  check (`§[c63ab47]|T[123]` - every parser below needs one of those codes or the salvation token) skips all nine
  when nothing can match; the early return performs the same resets a matchless pass did.
- `PartyUtils.handleLine` forced `formattedText` (the full styling walk) for every Hypixel chat line. It is now a
  lazily-taken split, only after the cheap unformatted line contains a token every handled branch needs, and the
  rank maps are built on first `upsert()` (their only reader) instead of per line.
- `BadgeText.decorateTab` scanned `namePrefixes` linearly for every tab entry every frame, because Hypixel's tab
  UUIDs never match `prefixes`. The matched key is cached per display name until `namePrefixes` is rebuilt.
- `ScoreTracker`'s system-chat branch lowercased (copied) every line in a dungeon before testing it. A raw
  case-insensitive token check runs first.
- `SoundManager.recordPlayedSound` and `MixinAbstractSoundInstance.onGetVolume` run for every played sound; both now
  return before doing anything when the feature is off (the mixin before building the identifier string).

Notes for when this conflicts: keep the combined action-bar marker a strict superset of the nine parsers' colour
codes - if a parser gains a new colour, add it there or the early return silently stops it matching. Keep the
PartyUtils token list in step with the branches it guards (it is a superset, not a whitelist: extra tokens only cost
a call, a missing one drops the line). Keep `resolvedNameKeys` cleared in `rebuildNames()` or a stale key survives a
name-map change.

### The dungeon map is not rebuilt for every packet

`HotbarMapScanner.updateMap` cleared and reallocated its 121-slot tile cache on every `ClientboundMapItemDataPacket`, and
most packets (player heads, decorations) carry the same colour array, so `MapUpdater`'s 0..10 x 0..10 pass rebuilt every
tile from scratch for nothing. It now keeps the cache and returns early when `mapData.colors` is byte-identical to the
snapshot it last derived from.

`MapUpdater`'s pass is deliberately still run every packet: it also does the world-dependent door check (`opened`) and
`SpecialColumn.update()`, so skipping it would delay door-open detection. Only the tile rebuild is skipped.

`getTile` rescans into a fresh tile when a cached tile's `state` is no longer the one these colours produced: the adopted
tile instances are handed to `DungeonScanner`, and MapRenderer's cheater reveal / DungeonListener mutate that state, so
upstream's fresh-per-packet read is what made those mutations revert. Notes for when this conflicts: `cachedStates` and
`lastColors` must be reset wherever `cachedTiles` is (they are, in `calibrate()`), and the early return must stay AFTER
the colours snapshot is taken.

### The party finder tooltip is built once per line

The PartyFinder tooltip handler rebuilt each member line's replacement text (strip, substring, trim, template, `addColor`)
for every line on every frame the tooltip was open. `tooltipLine(index, line)` caches one entry per line index keyed on
the formatted source line, the way `headCache` is keyed on the stack. The stats suffix is deliberately not cached: it
arrives asynchronously and must keep being read - and trigger its fetch - every frame. Notes for when this conflicts:
keep the cache keyed on the formatted line (a refreshed listing must miss), and keep `head` pre-coloured with `stats`
appended after `addColor()`, which is identical per character to colouring the concatenation.

## Custom names survive a failing Mojang lookup

`Cosmetics.init()` maps each cosmetic person (UUID) to a Minecraft name before `TextReplacer.init()` can replace
anything, and it read that mapping with `getMojangBatched(uuids).getOrThrow()`. On 2026-11-01 the lookup service
(`https://mowojang.matdoes.dev/`) answered 502, the batch timed out, and `getOrThrow()` threw out of the
`.onSuccess` block — so `TextReplacer.init()` was never reached, `TextReplacer.ready` stayed `false`, and **every**
other player's custom name vanished while the cosmetic data itself had loaded fine. The failure was a WARN from
the ktor scope ("background task failed: HttpRequestTimeoutException") and nothing in the mod said the names were off.

Three changes, all of them small:

* `ProfileUtils.getMojangBatched` wraps each 100-UUID chunk in `runCatching`, so a timeout, 429 or 5xx costs only
  that chunk instead of throwing out of `awaitAll` and discarding the cache hits with it.
* `Cosmetics.init` reads the batch result with `getOrNull().orEmpty()`, so `TextReplacer.init()` always runs with
  whatever was resolved (the cache still had most of it) and a failed lookup can no longer kill the whole map.
* Whoever the client already has a profile for — anyone in the tab list — is filled in from
  `mc.connection.getPlayerInfo(uuid)?.profile?.name` after the batch, which needs no network at all. Those are
  exactly the players whose names are drawn.

Notes for when this conflicts: keep `TextReplacer.init(customNames)` reachable on every path through the
`.onSuccess` block — if a new lookup is added above it, it must not throw. Keep the `resolved` set; without it the
tab-list pass would overwrite a name the batch already resolved (same value, but it costs a lookup per player). The
tab list is only readable on the client thread: this runs on `Dispatchers.IO` while the map is built, and
`getPlayerInfo` is safe to read there, but do not call `mc.player`/`mc.level` from it.

**Second half (2026-11-01 evening): the names were still missing, because the mapping was incomplete.**

The fix above stopped the crash, but it only ever knew the names it could look up: on a bad day that is the local
cache, and it was **203 of the site's 464 custom names**. Its one tab-list pass ran at `init()`, which on a cold
start happens on the title screen, when `mc.connection` is null - so it added nothing. The names it did resolve were
for players who were not in the game.

Now:

* `Cosmetics` keeps `namedUuids` (who has a custom name on the site) and `names` (uuid -> Minecraft name) as fields,
  instead of throwing them away at the end of `init()`.
* `fillFromTabList()` adds the name of every player in the tab list whose uuid is still unknown - no network at all.
  It runs on the client thread from `init()`, on `ClientPlayConnectionEvents.JOIN`, and every 20 ticks from a
  `ClientTickEvents` handler while anyone is still missing. It stops by itself once every name is known.
* `publishNames()` rebuilds `TextReplacer` from `names` whenever that set grew, and logs
  `custom names active: N of M players with one`. That line is the difference between "no mapping" and "mapping but
  not drawn", which is the question this bug kept asking.

Notes for when this conflicts: keep every `TextReplacer.init()` call on the client thread (`mc.execute`) - it swaps
the automaton arrays behind a volatile `ready`, so rebuilding it from an IO thread can be observed half-built. Keep
the tick handler's early `namedUuids.isEmpty()` / `names.size >= namedUuids.size` exits; without them it scans the
uuid list four times a second for ever.

## A failed profile lookup is retried after 90 seconds

The Party Finder stats (and the hub nametags) read `ProfileCache`. A failed lookup was stored as a
`CachedEntry(null)` in the same Guava cache as a success, `expireAfterAccess(1, TimeUnit.HOURS)`, so one burst
of 429/503 from the stats APIs (hypixel.odtheking.com answered rate-limited on 2026-11-01) left `(Failed)` next
to that player for an hour, and nothing retried in that time.

`ProfileCache.get` now treats a failure entry older than `FAILED_TTL_MS` (90 s) as a miss: it invalidates it
and returns `NotFound`, so the next render fetches again. Successes still live an hour - the stats change rarely,
and shortening that would refetch a whole party every time.

Notes for when this conflicts: the TTL lives in `get`, not in the cache builder, and it reads
`CachedEntry.timestamp` - if upstream drops the timestamp, store the failure time beside the entry instead. Keep
the success path at an hour.

**2026-11-01 evening, again: 8 of 464.** The lookup was down while the client ran, and the batch runs only at init, so the names stayed at whatever the cache and tab list gave until a restart. The tick now retries the batch with a backoff (60 s, doubling to 10 min while it answers nothing), and publishes whenever it learns anyone new. Notes when this conflicts: keep the retry inside the existing tick (it is throttled by `batchBackoffMs`, not by the 20-tick tab sweep), and keep the `names` map written only on the client thread.

## An osu! slot style for the terminal solver

`Slot Style` in `TerminalSolver` has a fourth entry, `Osu!`. It draws the solver's slots with osu!'s own skin rather than
the mod's rectangles: the hit circle (a tinted `hitcircle` plus osu!'s white `hitcircleoverlay` rim on top), an
`approachcircle` that closes in, a `lighting` flash plus the `hit300` judgement on every click, and osu!'s `cursor`
with a fading `cursortrail` instead of the plain mouse pointer drawing. The slot colour settings still choose the tint;
`Osu! Hitsound` (see `sounds/CREDITS.txt`) plays osu!'s hit sound alternatively to the Click Sound while this style is
selected.

The textures live in `assets/noammaddons/textures/gui/osu/<skin>/` - `default` (osu!'s legacy skin, CC BY-NC 4.0) and
`rafis` (the "Rafis 2018-03-26 HDDT" skin) - with both credited in that directory's `CREDITS.txt`. `Osu! Skin` picks
between them while the style is `Osu!`; a file a skin does not ship falls back to `default`, which is how the Rafis
skin gets osu!'s `lighting` flash, and its 1x1 `hit300` (osu! hides the judgement with it) is replaced by the default's so the 300 always shows.
`OsuSkin.kt` is a new file: it holds the skin table, the fallback and one quad helper, drawn through
`GuiElementRenderState` with an explicit `FilterMode.LINEAR` sampler because the GUI pipeline samples a plain texture
nearest-neighbour and a 256px circle in a 16px slot aliases badly. The upstream edit is small: the `Osu! Skin` setting,
`drawSlot`'s style-3 branch, two calls in the two renderers, and the overlay.

The "300" is fired by the click, not inferred from the solution. The first version watched `solution` and drew the
burst when a slot left it, so a click Hypixel confirmed later than `Break Timeout` could draw it twice, and a Melody
button press drew nothing (its solution list is empty by design). `hoveredClick()` now records the hit itself.

Notes for when this conflicts: keep the `Osu! Skin` dropdown next to `Slot Style`, and keep the style-3 branch in
`drawSlot` (the non-square Melody column stays a capsule -
a wide slot would need a horizontal slider body, and none exists yet), and keep `drawOsuOverlay` called after
`handler.render` in both `renderTerminal` and the `ScreenEvent.PreRender` handler, because it must draw over the
slots. Keep `noteOsuHit` inside `hoveredClick` - if upstream moves the click somewhere else, the hook has to move
with it - and keep Melody's mapping from its hover index (a button, 0-2) to the grid with
`hoveredButton * 9 + gridSize.first - 1`. Do not re-add a solution-diff burst: it double-fires on a late
confirmation. `OsuSkin.kt` is a new file and survives a rebase untouched; if a Minecraft bump renames
`GuiElementRenderState` / `TextureSetup` / `addVertexWith2DPose`, only `osuSprite` has to be ported.
### Osu! style, second pass: fidelity, score and combo, trail

- **Circles are no longer washed out.** The solver colours carry a translucent alpha (130); the circle is now tinted with
  that colour at full alpha, as osu! tints a hit circle with a combo colour. `Osu! Tint Circles` off draws the skin's own
  white circles instead (the Rafis skin's `skin.ini` sets every combo colour to white).
- **Numbers inside the circle.** With `Osu!` selected `drawCenteredText` prints an all-digit label (Numbers' count,
  Rubix's click count) with the skin's `default-N` sprites; anything else (Rubix's "-1") still uses the font.
- **Judgements, score and combo.** A terminal has no timing windows, so a click is judged by the gap since the previous
  one (<= 400 ms 300, <= 800 ms 100, else 50; the first click is 300). A click inside the grid on a slot that is not a
  solution slot is a miss (`hit0`, combo to 0; nothing extra is sent). Score is osu!'s classic
  `value + value * combo / 25`, drawn bottom right in the skin's `score-N` digits; combo bottom left. Display only: none of it
  feeds `hoveredSlot` or a click.
- **Cursor trail.** The old trail stamped one 2-6 unit dot per frame, and the default skin's trail is a 10px faint dot, so
  it was invisible. Stamps are now interpolated along the path every 1.2 units, last 260 ms, and are sized from the skin's
  own trail-to-cursor proportion with a 5 unit floor. A jump over 60 units (the cursor being centred) draws no line.
- **Cursor centre.** The default skin's `cursormiddle` is drawn over the cursor; a skin that ships none (Rafis) does not
  borrow it.
- Conflict notes: `noteOsuMiss` is called from `Terminal.click()` and `noteOsuHit` from `hoveredClick()`; keep both. The
  overlay now takes the grid `width` for the score.

## Wheel Leap: upstream 4d3cbf6e's Wheel render mode, as a toggle

Upstream 4d3cbf6e adds a `Wheel` entry to a new `Render Mode` dropdown (Default / Map / Wheel) and moves LeapMenu into a
`leapmenu` package split into one renderer per mode. The fork keeps LeapMenu in one file with `Map Leap` as a toggle (the
Leap Menu API and Engineer Client call into it), so only the wheel itself is ported:

- `WheelLeapRenderer.kt` is a new file: five slots, yourself included, drawn with `drawAnnularSegment`. Default and Odin
  sorting give each class its own slot; any other sorting fills the wheel in its order with you last.
- `LeapMenu.kt`: a `Wheel Leap` toggle (off by default, hidden while `Map Leap` is on), `wheelLeapEnabled`, one branch in the
  `ScreenEvent.PreRender` handler after the map branch, and the click handler reads `WheelLeapRenderer.hoveredIndex`.
  `leapBoxColor` went from `private` to `internal`.
- Not taken: the Render Mode dropdown (it would drop the saved `Map Leap` toggle), the package move and the Grid/Map renderer files.

Notes for when this conflicts: keep the three one-line hooks in `LeapMenu.kt`; if upstream's `leapmenu` package arrives,
take its `WheelLeapRenderer` and delete this file instead.

## F7 Titles as HUD elements: upstream c41b463e + c2e42664 around the three-section terminal title

Upstream makes the crystal, wither and lightning titles movable HUD elements (`F7 Titles`) next to `Terminal Titles`, replacing
the packet-title and `RenderOverlayEvent` timer. Merged by hand on top of 256e2097: `F7Titles.kt` is upstream's file with the
fork's three-section terminal title kept (`terminalLeft` / `terminalCenter` / `terminalRight`, each an upstream `Title`, drawn
right-aligned / centred / left-aligned around `{progress}` by the `Terminal Titles` element; `formatTerminalTitle` still returns
a `Triple`). The Storm enraged pling now plays from `showTitle` for every title, as upstream does.

Notes for when this conflicts: take upstream's `F7 Titles` element and `Title` class whole, and keep only the three-section
terminal fields, the `Triple` return of `formatTerminalTitle`, and the `Terminal Titles` draw block.

## Party roster from the tab list

The owner (2026-11-16): the Party HUD only updated after `/party list`. `PartyUtils` learns the roster from chat alone, so a
party joined before the mod watched it, or a missed join/leave line, stayed wrong until `/pl`. `utils/PartyTabSync.kt` is a new
file: once a second it reads the tab list's `Party: (n/m)` section and calls `PartyUtils.fromTab(count, names)`, a new
`internal` function in `PartyUtils.kt` (one block after `sync()`). It adds members it does not know; it removes members only when
the section is complete (as many names as its stated count, the player included) and never in a dungeon, where the section is
the dungeon team and a disconnected member is still in the party. Roles are not in the tab list, so they still come from chat.
For 5 s after `reset()` (left, kicked, disbanded) `fromTab` ignores the tab while not in a party: the widget lags the chat line
and would re-add the old party (deep review 2026-11-16).

Notes for when this conflicts: keep `fromTab` (it only calls `upsert`/`removeMember`); if upstream adds its own tab-list
roster, drop `PartyTabSync.kt` and `fromTab` together.

## HTTP/1.1 only

`WebUtils.client` sets `protocols(listOf(Protocol.HTTP_1_1))` in the OkHttp engine config. HTTP/2 reads every connection on its
own `OkHttp <host>` thread and closes the socket from another thread when the connection fails; under Pandora's AppContainer
sandbox a socket closed while a thread polls it is a fatal `EXCEPTION_INVALID_HANDLE` (0xc0000008), not an IOException (hs_err
2026-11-15, `Http2Reader.readConnectionPreface` on `OkHttp mowojang.matdoes.dev`). Same family as `fastFallback(false)` and the
raised request timeout above. The websocket already ran on HTTP/1.1.

Notes for when this conflicts: keep the one `protocols(...)` line inside the `engine { config { } }` block.

## Terminal completion sound named apart from the Click Sound

Upstream 7327e33f added a second `createSoundSettings` block to TerminalSolver named just "Sound", whose Volume/Pitch/Play
Sound rows carry the same names as the Click Sound's. Settings save by name, so the two blocks shared one saved Volume and
Pitch, and in the GUI the new block read as a duplicate of the click sound (owner, 2026-11-23: "I dont see the terminal
completion sound"). `createSoundSettings` takes an optional `labelPrefix` (default empty, every other caller unchanged);
TerminalSolver's block is "Completion Sound" with "Completion Volume" / "Completion Pitch" / "Play Completion Sound".

Notes for when this conflicts: keep the `labelPrefix` parameter (before `showIf`, so trailing-lambda callers still compile)
and the TerminalSolver call's name and prefix.

## Open GUI Instantly (ported from Engineer Client's Terminals)

The owner uses LarpAddon's terminal solver, not Engineer Client's, so Engineer Client's "Open GUI Instantly" lives here too
(owner, 2026-11-25). New `terminals/InstantGui.kt`: when a click on an "Inactive Terminal" stand goes out and no screen is
open, a blank `WaitScreen` opens at once so the mouse is free before Hypixel's window arrives; the real window replaces it.
It closes itself when Hypixel says the terminal is already completed or unresponsive, or after 400 ms + 2 x average ping.
Off by default: `TerminalSolver.instantGui`. Hooks in TerminalListener: `InstantGui.show()` where the click is let through,
`tick()` in the server-tick handler, and a `ChatMessageEvent` handler.

Notes for when this conflicts: keep the `else { interactCooldown = 15; InstantGui.show() }` branch in `hit()`, the two
one-line hooks, and the `instantGui` setting above Slot Gap.

Engineer Client's follow-up (upstream 5d7c8bc0, a7c53168, 57d2307b, taken 2026-11-26): the wait screen is no longer empty. `TerminalSolver.drawBlank()` draws the solver's
own background and border (Slot Gap, Padding, Background / Border Color, Custom Menu's Scale) in the grid of the terminal chosen by `Blank Screen Size`
(default Colors, the biggest; Engineer Client's default was Select All). Engineer Client's chest fallback has no counterpart here because the solver's menu is always the custom one.
Engineer Client also skips the screen for a terminal of a section that is not live: `TerminalESP.isLive(entity)` is false when the stand's section is not the lowest section that still
has an Inactive Terminal stand (an untracked stand counts as live), and `hit()` only calls `InstantGui.show()` when it is true.

Notes for when this conflicts: keep `drawBlank` and its three settings lines, the `TerminalESP.isLive` check in `hit()` and the `isLive` function.

## Loadout Keybinds work on Engineer Client's cached Loadouts menu (50 Ping Menus)

Engineer Client's 50 Ping Menus (threshold 0 ms here) shows a cached copy of `/loadouts` under container id 1000050 before the real menu
opens, and queues clicks made in it, replaying them into the real menu. `LoadoutKeybinds` only armed itself from the real
`ClientboundOpenScreenPacket`, so the binds did nothing on the cached menu. `inFakeMenu` (container id 1000050 and a Loadouts title) now
also arms the Keyboard / MouseClick / barrier-block handlers; `GuiUtils.clickSlot` already uses the current container id, so the click is
queued by Engineer Client. Auto Close On Use closes the cached menu through `screen.onClose()` (Engineer Client then replays the click and
closes the real menu unseen) instead of `closeContainer()`, which would send a close packet for the fake id. Without Engineer Client the id
never matches and nothing changes.

Notes for when this conflicts: keep `inFakeMenu`, the three `! inLoadoutMenu && ! inFakeMenu` guards and the `onFake` branch in `click()`.

The auto-close has one more step: Hypixel re-opens the menu after an equip, and `pendingAutoClose` is what closes that re-open. It cannot
be armed at the click (the first real open would be closed before Engineer Client replays the queued click), so the `onFake` branch sets
`armAfterFakeClose`, and the `PacketEvent.Sent` handler arms `pendingAutoClose` when Engineer Client's own close packet for the real menu
goes out (that is after the replay). New `general/PingMenusCompat.kt` holds the container id and the `isFakeMenu` checks.

## Wardrobe Keybinds and Center Cursor On Menus on the cached menu

Same cause as above. `WardrobeKeybinds` gets `inFakeMenu` (Armor Sets title), the two `! inWardrobeMenu && ! inFakeMenu` guards, the same
`armAfterFakeClose` step in its `PacketEvent.Sent` handler, and `closeAfterReopen()` closes the cached menu through its screen. In
`CenterCursorOnMenus` the tick handler that seeds NoFrills' cursor also centres the cursor once the cached menu is the open container
(no open-screen packet has arrived by then); the real menu that replaces it keeps the cursor where it is, as for any menu replacing a menu.

Notes for when this conflicts: keep the `/// fork` blocks in `WardrobeKeybinds` and the `isFakeMenu` branch in `CenterCursorOnMenus`'s TickEvent.End handler.

Review fixes: the armed `PacketEvent.Sent` branch also clears `inLoadoutMenu` / `inWardrobeMenu` (it returns before the usual reset, and Engineer Client's
cancelled real open had set the flag, so without this the bound keys were swallowed in other container screens until the next menu); `CenterCursorOnMenus`'s
open-screen Post handler returns when no container screen exists (Engineer Client cancelled the open); `WardrobeKeybinds.pendingAutoClose` is @Volatile.

## Party Finder: a listing whose member line lost its brackets still gets its stats

`PartyFinder.kt` keys the whole tooltip overlay on two shapes it does not own: `partyMembersRegex` for a member line, and
`inPartyFinder` for "this is the dungeon Party Finder" (the nether star's lore at index 5 mentions no `Combat Level:`).
When either shape moves, nothing says so - no stats, no `(Loading...)`, no `(Failed)`, no missing-class line, no prefetch -
because every one of them is skipped silently. Owner, 2026-11-29: the per-player cata/secrets/MP/PB he had always got from
this mod stopped appearing while every switch for it was still on. The level's brackets are now optional
(`\(?\s*(\d+)\s*\)?`) and the star is read by content rather than by index (any line mentioning `Combat Level:` means a
non-dungeon finder). Both are supersets of the old shapes, so a listing that used to match still matches.

Notes for when this conflicts: keep the optional brackets in `partyMembersRegex` and the `lore.none { ... "Combat Level:" }`
test in the `"Party Finder"` branch of `ContainerFullyOpenedEvent` (and the `it.isNotEmpty()` guard that keeps an empty star
lore from being read as the dungeon finder).

## Simon Says: Start Button Highlight

While the device is waiting for its first press (`LocationUtils.F7Phase == 3 && stage <= 0`) `SimonSays.kt` draws the start button's own outline
over `startButton` (110,121,91) with `phase = true`, so it renders through players. The button's block shape is what is boxed
(`getBlockState(pos).getShape(level, pos)`), not the whole cell and not an inflated cube, so the highlight is the button on its attached face rather than the
block it is mounted on; an empty shape (chunk not loaded, block gone) draws nothing. The owner asked for this because teammates leap on top of him before Simon Says and cover the button; the box
disappears the moment the sequence starts (`stage > 0`, i.e. a press was accepted). Settings `Start Button Highlight` (default on) and `Start Button Color` (default
`Color.CYAN`) sit next to Outline and Phase, outside the CHEAT block, so the LEGIT jar draws it too.

Notes for when this conflicts: keep the two settings, the `renderStartBox` call before the `solution.isEmpty()` early return (the solution is empty while the
button is waiting, so a call after it would never draw), and `renderStartBox` itself. Needs the game: whether the button's own outline reads clearly at the
device distance now that it is no longer padded out to a whole block.

## Hub Map: hardcoded image

`src/main/resources/assets/noammaddons/hub-map.png` is the owner's FACEITSync card (1081x354, scaled to 1664 wide and centred on a transparent
1664x896 canvas so neither Crop nor Fit cuts it). `HubMap.reload()` always calls `loadDefault()`: the Image dropdown and Image URL are ignored.

Notes for when this conflicts: keep our `hub-map.png` and the single `loadDefault()` line in `reload()`; take upstream's other changes.

## The location gates the network thread writes are volatile

`LocationUtils`'s `PacketEvent.Sent` handler runs on the network thread and writes `inBoss`, `F7Phase`, `P3Section` and
`dungeonFloorNumber` every movement packet; `PacketEvent.Received` writes `onHypixel`. The render and tick threads read
all five continuously (the map, the F7 devices, the lore/ESP gates). They were plain fields, so a reader could keep a
stale value for an unbounded time. `DungeonListener.currentTime` (written by the server tick, read by that network
handler) and `bossEntryTime` (written by it, read by the HUD) had the same shape.

Only the field annotations changed: no value, no gate, no ordering, no timing. The handler was deliberately *not*
moved onto `mc.execute` - that would delay every gate by a tick, which is a visible behaviour change.

Notes for when this conflicts: keep the `@Volatile` on those seven fields; if upstream moves the `Sent` handler onto the
client thread, they can go back to plain fields.

## PvpBlink: the blink state the network thread writes is volatile

`PvpBlink` queues packets and starts/stops the desync from `PacketEvent.Sent` (network thread) while `RenderWorldEvent`
draws the spoofed position from those same fields on the render thread, and `TickEvent.Start` calls `stopBlink()` from the
client thread. `isBlinking`, `isFlushing`, `blinkStartTime` and the five `ServerPlayer` coordinates are now `@Volatile`;
only visibility changed, the desync itself is untouched.

Notes for when this conflicts: keep the annotations on those eight fields.

## Water Board: one owned solve loop, and an immutable published solution

`WaterBoardSolver` polls every 500 ms on `Dispatchers.Default` until it recognises the pattern, and the render thread reads
the answer. Three defects in that handover (perf pass 2026-11-26):

- the solution was one `HashMap` cleared and refilled in place, so `onRenderWorld`'s `solution.toMap()` copy walked a map
  that was being mutated on another thread. The pass now builds a local map and swaps it into a `@Volatile` reference
  nothing mutates after publication (the render thread reads the field once, no copy);
- `patternId` was assigned before the map was refilled, so anything reading it in that window saw a pattern with no
  solution. The id is now assigned last, after the solution, and a pattern the data has no entry for does not latch at
  all: the pass stops the loop with `patternId` still -1, so re-entering the room retries instead of leaving an empty
  board for the rest of the run;
- the loop's `Job` was thrown away, so `reset()` cancelled nothing and a re-entered room started a second loop. It is one
  field, cancelled in `reset()`, and `onRoomEnter` refuses to start another while it is active. `reset()` also bumps a
  token, so a pass already reading blocks when the room is left cannot publish its solution into the next room. The token
  check and the two writes are one `synchronized (publishLock)` critical section, and `reset()` invalidates inside the
  same lock - without it a reset landing between the check and the publish put the old room's pattern back, and
  `onRoomEnter` then returned early on `patternId != -1` with a stale board. The publish itself stays a `@Volatile`
  write, because the render thread reads it without taking the lock.

`ThreadUtils.loopJob` is that loop with its `Job` returned (upstream's `loop` keeps its signature and just delegates).
`center`, `rotation`, `waterLeverTick`, `solution`, `patternId` and `LEVER.clickCount` are `@Volatile`: they are written on
the main thread (and in `solve`) and read on the render thread.

Notes for when this conflicts: keep `loopJob` delegating to the same body as `loop`, and in `WaterBoardSolver` keep the
order "publish `solution`, then `patternId`" plus the `solveToken` check and both writes inside `synchronized (publishLock)`
- `reset()` must keep invalidating under that same lock; if upstream rewrites the solver, take it whole only if it no
longer mutates a shared map across threads.

## Leap Menu: Door Opener Color

The last door opener's box was a fixed grey (`doorOpenerBg` in `LeapMenuRenderer`). `LeapMenu.doorOpenerColor` is its colour setting (a `ColorSetting`, default the same grey, shown when Show Last Door Opener is on); the hover colour stays white. Owner request, 2026-11-27.

Notes for when this conflicts: keep the setting in `LeapMenu.kt` and the one `LeapMenu.doorOpenerColor.value` in `leapBoxColor`; drop the `doorOpenerBg` field.

## Leap menu API: setSetting

`LeapMenuApi.setSetting(name, value)` sets one of the custom leap menu's own settings by name (Show Last Door Opener, Door Opener Color, Announce Leap, Leap Message, Left Click Only, Instant Open, Leap Order) and saves the config. It takes Boolean, String, or Int (colour as RGB, Leap Order as the dropdown index) and answers false for anything else. engineerClient reads it by reflection (optional, like `hideHudMap`) and calls it when the matching setting in its own Leap Menu changes. `leftClickOnly`, `announceSpiritLeaps` and `leapMsg` in `LeapMenu.kt` went from `private` to `internal` so the API can reach them. Owner request, 2026-11-27.

Notes for when this conflicts: keep the three `internal` modifiers and the `setSetting` function; a renamed setting needs its string in the `when`.

## Room secrets API: teammates' counts from other mods' sockets
`utils/dungeons/map/handlers/RoomSecretsApi.offer(room, secrets)` raises a room's found-secrets count on the map, the way
`S2CPacketRoomSecrets` does for this mod's own relay. engineerClient (Odin's `ws.odtheking.com/<lobby>` room sync) and
devonian (its party websocket) call it by reflection, so a teammate who runs only one of those still shows on this map.
Room names are compared without spaces, hyphens and zero-width characters, plus four aliases (devonian's "Silvers Sword",
"Pillars", "Mini Rail Track", "Blaze"). A count only goes up. Runs on the client thread. Nothing here opens a connection.

## AutoGFS: one request per item per 20 s

`features/impl/dungeon/AutoGFS.kt`: `gfs()` records when each item was last asked for, and `refill()` skips an item asked
for in the last 20 s; the record clears on world change. A `/gfs` lands seconds after it is queued (3 s command spacing),
so a second check inside that window counted the same shortfall and asked again, overfilling Inflatable Jerry.
Notes for when this conflicts: keep `requestedAt` / `recentlyRequested` and the `!recentlyRequested(...)` term in the
`pending` filter; everything else is upstream's.

**Review pass, 2026-12-01 (four read-only subagents, every finding re-checked here).** Fixed after the first build:
the support mixins above were still gated (four features and two settings were dead in the legit jar); `MixinCamera`
split so Clip/Distance work in both while `Custom FOV` stays cheat-only; the mimic scan and the zero-ping etherwarp
position un-gated; the ladder of timing delays moved onto the client thread (`ThreadUtils.setTimeout` runs on
`Dispatchers.Default`) and each delayed `closeContainer()` now checks the container id it meant to close, because
`closeContainer()` closes whatever is open when it runs; `holding()` covers the pending click so the real leap menu
stops flashing; the leap keyboard handler returns after consuming `clicked` instead of firing a second leap at
container id 0; the loadout/wardrobe auto-close arms `pendingAutoClose` only after its own close has gone out; and the
quiet-menu mirrors are plain `ToggleSetting`s with a per-session random `jsonName` (`ToggleSetting` is final, and a
stable name would have let `config.json` load a mirror back over the real setting).
## WebSocket: reconnect on account switch (upstream 99fbbacd, ported small)

`utils/network/ApiAuth.kt` re-authenticates on the first world change after `mc.user.profileId` changes, and a
generation counter stops the old account's refresh timers; `websocket/WebSocket.kt` `dropSession()` closes the socket so
`connect()`'s retry reconnects with the new name and token. Upstream rewrote ApiAuth onto a StateFlow and WebSocket
onto `WebSocketMessageEvent`; the fork keeps its own event, backoff and first-failure chat line and takes only the
behaviour. Notes for when this conflicts: if upstream's structure is taken wholesale, drop this section and re-check
the fork's auth backoff (2/4/8/15 min) and the WebSocket failure-chat patch survive.

## Item overlays: bow ultimate enchant label

`features/impl/general/ItemOverlays.kt` draws a bow's ultimate enchant into its slot without a tooltip (`bowUltimate`,
dropdown Off / Terminators only / All bows, default Terminators only): SE (Soul Eater), Dupl (Duplex, also matched as
`reiterate`), FT (Fatal Tempo), OFA (One For All); another ultimate falls back to its initials, or to a four-letter
capitalised word when its id is a single word. It reads `customData.enchantments` - the same key `TermAutoClicker`
checks for `ultimate_rend` - so no lore parsing and no per-slot allocation beyond the key scan.
`MixinGui.onRenderHotbarSlot` calls `ItemOverlays.onHotbarSlotDraw`, which draws only this label, so the cake and book
overlays keep their previous inventory-only scope. Owner request, 2026-12-01.

Notes for when this conflicts: keep the `bowUltimate` setting, `drawBowUltimate` / `ultimateAbbreviation`, and the one
line in `MixinGui` before the `ItemRarityFeature` block. engineerClient may add this upstream; if it ships an
equivalent, delete all three and take theirs, unless this abbreviation set is the one wanted.

## Stream Mode: hide the cheat-only visuals from capture, keep them on screen

Owner request, 2026-12-02: while streaming (OBS, Discord, recordings), OBS must not see the cheat-only visuals, but
they must stay visible on the owner's screen, and the dungeon map must look like the legit map to viewers. Owner:
"make sure this is in the legit jar too", so the feature is compiled into BOTH jars (it is not behind `//#if CHEAT`).

`com.github.noamm9.streamer.StreamerMode` holds `@JvmField @Volatile active`, `cheatVisual` (`isCheat && !active`),
`blocked()` and `mapCheater` (`MapConfig.dungeonMapCheater && !active`). Everything it does is render-time state: no
setting is written, so turning Stream Mode off restores exactly what was on. `Streamer` (Misc page) owns F9 (toggle)
and F10 (panic).

- **Hidden from the game window, redrawn in a capture-excluded overlay:** the cheat map (`streamer/OverlayMap.kt`, a
  Java2D build of `MapRenderer`'s cheater view), Mimic ESP (`DungeonMap`), PvP Blink (`PvpBlink`), TrevorHelper, the
  Fake InvWalk HUD (`AutoTerminal`) and the Dagger HUD (`BlazeDaggerHUD`). World draws run inside
  `StreamerMode.divert { }` (a thread-local routing flag makes `RenderBatcher` and `Render3D.renderString` capture
  instead of submit); the HUDs register their text with `StreamerMode.registerHud(name) { lines }` and their
  `hudElement` gets `enabled = { ! StreamerMode.active }`.
- **The overlay window:** `streamer/NativeWin32.java` (FFM, JDK 25, no JNA or native binaries) creates a layered,
  click-through, non-activating, always-on-top tool window over the game's client area and sets
  `SetWindowDisplayAffinity(WDA_EXCLUDEFROMCAPTURE)`; `OverlayWindow.java` paints it from an immutable
  `OverlaySnapshot` on its own thread; `OverlayRenderer.kt` projects the captured world geometry with the frame's
  projection * view-rotation matrices and draws the 2D ops. If the window cannot be created or excluded, Stream Mode
  refuses to enable. OBS Game Capture (specific window) never captures another window; display capture relies on the
  display-affinity flag.
- **The map:** `StreamerMode.mapCheater` is the effective flag for the game window. `MapRenderer`'s private helpers
  take a `cheater` parameter, `applyCheater()` no longer mutates tile states, and `RoomTile` no longer suppresses the
  UNOPENED <-> UNDISCOVERED transitions, so the model keeps the server's states and the overlay can draw the cheater
  view while the game window draws the legit map. `DoorESP` reads the same flag for `hideUndiscovered`/`hideBrDoors`.
- **Render-time auto-off (all return on toggle-off):** `HiddenMobs` (a read-side `Entity.isInvisible` injection plus
  the `revealed` set), `IHateDoors` (the glass map is rebuilt on the flip and the doors re-meshed), `IHateDiorite`
  (records the replaced blocks and restores them while streaming), Camera Clip / Custom Camera Distance / Custom FOV /
  Disable Blindness / Disable Nausea, `Box3D` Phase, `BloodCamp`'s phase arguments, `DoorESP`'s fairy branches,
  `MixinLevelRenderer`'s outline-depth copy and `DepthTestGlow.shouldDepthTest`.

Notes for when this conflicts: every gate is one extra conjunct (`StreamerMode.blocked()` or `cheatVisual`) in an
existing condition; `BloodCamp`'s `NoammAddons` import becomes `StreamerMode`; the map helpers' `cheater` parameter
and the `UNOPENED` tint must be re-applied if upstream rewrites `MapRenderer`; `HiddenMobs.revealed` and the
`isInvisible` injection are the only new structures. Deliberately NOT hidden (not visual overlays, or shown because
upstream's legit build shows them): hitbox/shape mixins, ZeroPingCamera, DebugHUD, the ClickGUI and other screens, and
every HUD except the two listed. `LavaToWater` and `RenderOptimizer` also stay visible at the owner's request even
though upstream gates them.

## Terminals: EC click-model port (update 285)

Ported from engineerClient (`0a2b0a4d`, `7757ca77`, `3ee3bab9`), all in `floor7/terminals/`; every change only blocks, hides or clarifies a click, so both jars carry it.

- **Click model:** `TerminalClicks` counts server ticks (`tick()` is the first statement of `TerminalListener`'s `TickEvent.Server` handler): an unanswered click is re-offered after 40 ticks, and an older click on another slot is "passed" when a later one is answered first (1 tick grace). The `Break Timeout` slider is gone (a saved value is ignored).
- **Click Limit** (`ClickLimit.kt`, setting `Click Limit`, default off): no terminal click while 5 are waiting or were plinged in the last 10 server ticks. `TerminalClick.send()` and `TerminalSolver.click()` ask `ClickLimit.blocks()`; plings are read at HIGHEST priority on `MainThreadPacketReceivedEvent.Pre`, completion chat lines (`TerminalSection.TaskCompletedRegex`, now internal) take their own pling. `ServerTickFixer.worldHasPings` has a public getter.
- **Open guard:** `interactCooldown` is only armed for a live stand, cleared by the "already completed" / "not responsive" lines and by `reset()`. `InstantGui` remembers the stand it opened for, marks it done on "already completed", and closes when that stand is removed, renamed or no longer live.
- **Right-click packet:** `TerminalClick.send()` fills the changed slot and carried stack for a right click on an empty cursor (Rubix negative), without touching client state.
- **Simulator Worst RNG** (`TerminalSolver.simWorstRng`, default off): worst-case boards in all six sims; sim only.

Notes for when this conflicts: `ClickLimit.kt` and the `*Sim` helpers are new code; the upstream-file edits are the `tick()` call, the `expired()` call, three guarded lines in `TerminalClick.send()`, and the `hit()` branch in `TerminalListener`.

## Terminals: EC research speed aids (update 285b)

Ported from engineerClient's Terminals -> Research-Backed Speed Aids (`TermSpeedAids.kt` there). Drawing and sound only, so
none of it is behind `isCheat`; every toggle is a TerminalSolver setting in the new "Research Aids" section and starts OFF.
They run in real terminals and in the simulator, because both go through `TerminalSolver.renderTerminal` and `osuClick`.

- **Next-Target Path Lines** (+ colours, thickness): lines from the hovered slot (else the last click, else the grid centre)
  through the next three targets; Numbers in order, everything else greedy nearest neighbour.
- **Highlight Next Target Only:** every solution slot but the first path target is drawn dimmed (Red-Green, Colors, Start-With,
  Rubix; not Numbers or Melody). A hovered valid slot stays bright.
- **Hover Confirmation Outline** (+ colour): border on the hovered clickable slot, or Melody's hovered button.
- **High-Contrast Numbers Colors** (+ `Contrast: Own 3 Colors`, Contrast 1-3): Numbers' three panes use a fixed yellow/cyan/blue
  palette with dark digits on the bright ones (WCAG test); with the toggle, your own three colours and the same dark-digit rule.
  EC's fourth shade does not exist here (LarpAddon draws three panes). Dark digits do not apply to the Osu! style's skin digits.
- **Rubix Direction Symbols:** "+n" instead of "n" on a left-click tile, a green left edge there and a red right edge on a minus tile.
- **Melody Countdown Metronome / Approach Bar:** tick at 2 and 1 steps from the column and a pling on it; a filling bar on the
  active button. LarpAddon keeps no pane direction, so `TermSpeedAids.onMelodyPointer` tracks it from the pointer updates.
- **Rising Progress Click Pitch:** an extra pitched sound per click from `maxClicks() - completedClicks()`. Not for Melody.
- **Dim Background Behind Terminal:** a 65% black fill before the solver draws, also on the Open GUI Instantly blank screen.
- **Not ported:** EC's Click-Limit Budget Bar (excluded by request; `ClickLimit` is untouched).

Notes for when this conflicts: `TermSpeedAids.kt` and its test are new files. The edits to upstream files are: the settings
block after `wrongColor` in TerminalSolver; `drawSlot` is now a one-line wrapper over `drawSlotRaw` (the old body); in
`renderTerminal` the `primary`/`dimming` lines around `handler.renderSlot`, the `TermSpeedAids.draw` line after
`handler.render`, and `drawBackgroundDim` after `Resolution.push` (also in `drawBlank`); `TermSpeedAids.onClick` as the first line
of `osuClick`; `TermSpeedAids.reset()` in `resetLayout`; `drawCenteredText` gained a trailing `textColor` parameter;
NumberTerminal's colour/`drawCenteredText` calls, RubixTerminal's text and accent line, and one `onMelodyPointer` line in
MelodyTerminal.onSlotUpdate. If `drawSlot` or `renderTerminal` is reorganised upstream, re-apply those lines; the helpers need no change.

## Stream Mode: Keep World Features (update 291)

Owner request, 2026-12-05: a toggle inside Stream Mode so it does not touch the features that change the world or the camera, only the visuals.
`Streamer.keepWorldFeatures` (Misc page, default off). `StreamerMode.worldBlocked()` = `active && !keepWorldFeatures` replaces `blocked()` in the world/camera group only:
IHateDoors, IHateDiorite, Camera (clip, distance, FOV, no blindness, no nausea: `MixinCamera`, `MixinGameRenderer`, `MixinGui`, `MixinMobEffectFogEnvironment`, `Camera.kt`).
Everything else keeps `active` / `blocked()` / `cheatVisual`: the cheater map, star-mob and outline ESP (`MixinLevelRenderer`), Mimic ESP, HiddenMobs, DoorESP fairy branches, Box3D Phase and the cheat HUDs.
Flipping the toggle while streaming rebuilds the glass doors and the diorite pillars (`StreamerMode.worldFeaturesChanged()`, polled in the Streamer tick). Compiled into both jars like the rest of Stream Mode.
Notes for when this conflicts: one conjunct per call site, plus the new setting in `Streamer.kt` and the helper in `StreamerMode.kt`.

## Research aids / terminal ports (update 292)

Four draw-only ports from engineerClient's terminals, in both jars: none of them blocks a click, sends a packet or writes a setting.

- **Hitbox Numbers** (`TerminalESP`, default off, plus a size slider): each tracked terminal's number is drawn above its stand's
  box, `1` nearest the section's entrance, in Your Color for your own terminals and the outline colour otherwise. Drawn before
  the EC Terminal Hitboxes hand-off, so it shows there too.
- **Highlight Next Target Only -> On Numbers** (`TerminalSolver`, default off, only while Highlight Next Target Only is on):
  the same bright-next/dim-rest treatment on Numbers, whose solution is already in click order, so its first pane is the bright
  one and a hover cannot take it.
- **Terminal Tracer** (`TerminalESP`, default off): a line from the camera to your class's next terminal in the live section, in
  a chosen colour, `Auto` reading the tab list. The role table is the new `TermRoles.kt` (PF's roles per section, EC's parser
  kept as it is); a terminal is done once its stand leaves the tracked stands of that section, and nothing is drawn when the
  class is unknown or the role has no terminal left.
- **3D text z-fix** (`Render3D.renderString` / `renderComponent`): the text transform scales X and Y only and leaves Z at 1, so
  the font's 0.03 glyph-in-front-of-shadow gap is not scaled down under depth precision at small text scales (it used to
  z-fight). Multi-line Y offsets are unchanged.

Notes for when this conflicts: `TermRoles.kt` is new code. The upstream-file edits are the settings block and the two draw blocks
in `TerminalESP`, the `popOutNumbers` setting after `researchNextPopOut` and the `primary(...)` body in `TermSpeedAids`, and the
two `scale` lines in `Render3D`. If upstream reorganises `TerminalESP`'s render handler, keep the number draw before the EC
hand-off line and the tracer after the loop.
