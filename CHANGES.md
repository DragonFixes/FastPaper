# FastPaper: changes

FastPaper is a fork of [Paper](https://github.com/PaperMC/Paper) (Minecraft 26.3) with performance changes.
The rule for every change: **gameplay stays exactly the same.** Nothing here alters what a player,
command block or datapack can observe: the same entities are found, in the same order, with the
same random rolls and the same side effects. Each change makes the server do *less work* to reach
the same answer, by one of three methods:

- **Skip work whose answer is already known.** Example: a lookup that can only return "nothing".
- **Remember (cache) an answer** and reuse it until something it depends on changes.
- **Walk less data.** Example: an index that goes straight to the entities that can match, instead of checking every entity.

Every change has a switch to turn it off (`-D` flag on the java command line, or its key in
`config/fastpaper-global.yml`), so it can be disabled on a live server without a rebuild.

**Every optimisation is on by default**, including the few that do not keep gameplay identical: 0045 (parallel
entity ticking: tick order), 0051 (async pathfinding: mobs react a tick later), 0071 (async locate: answers
arrive ticks later), async plugin enabling (startup only: plugins enable in no fixed order), and the Leaf/Gale options marked "changes gameplay" in
[Defaults of the Leaf and Gale options](#defaults-of-the-leaf-and-gale-options). Those are the exceptions to the
rule above; each says what differs, and each can be turned off on its own. Defaults only fill in keys that are
missing from a settings file: a server whose file already has `enabled: false` keeps it.

Patches 0036 to 0058 started on the upstream branches (Swift-ality/Paper); see the README for credits.

| Patch | What | Switch (set to `false` to disable) |
|---|---|---|
| 0036 | `nbt=` checks only build the requested NBT keys | `fastpaper.nbtKeyFilter` |
| 0037 | `@e[type=...]` goes straight to entities of that type | `fastpaper.selectorIndex` |
| 0038 | `@e[tag=...]` goes straight to entities with that tag | `fastpaper.selectorTagIndex` |
| 0039 | Test-framework fix only (no gameplay code) | - |
| 0040 | Villager/portal POI search uses a bit array instead of a hash set | `fastpaper.poiSearchBitset` |
| 0041 | Mob brains loop over a prepared flat list | `fastpaper.flatBrainLoop` |
| 0042 | Far-away job-site data stays loaded for 30 s | `fastpaper.poiRetain` |
| 0043 | Villagers skip searches that cannot find anything | `fastpaper.poiEmptySearchCache` |
| 0044 | Spawning skips biome lookups that can only say "no cost" | `fastpaper.spawnCostSkip` |
| 0045 | Mobs tick on several threads at once (Async-style; **changes tick order**) | `fastpaper.asyncEntities` |
| 0046 | Entity tracker (who sees what, entity packets) runs on several threads | `fastpaper.asyncTracker` |
| 0047 | Mob target searches skip the plugin ally-rule lookup while no plugin uses it | `fastpaper.allyFastPath` |
| 0048 | Parallel ticking: entity pushes, cramming and entity searches behave like serial ticking | part of `fastpaper.asyncEntities` |
| 0049 | Nearest-target searches trace line of sight nearest-first | `fastpaper.nearestFirstLineOfSight` |
| 0050 | Brain sensors sort nearby entities on plain numbers (same order) | `fastpaper.sensorSort` |
| 0051 | Ground mobs search paths on pathfinding threads (**mobs react one tick later**) | `fastpaper.asyncPathfinding` |
| 0052 | Parallel ticking: village-distance queries take turns (fixes a crash in the tracker's queue) | part of `fastpaper.asyncEntities` |
| 0053 | Natural spawning looks up the biome only for water ambient mobs | `fastpaper.spawnLazyBiome` |
| 0054 | Box searches (pushing, `getEntities`) read entity boxes from flat copies, same order | `fastpaper.packedBoxes` |
| 0057 | Region files (chunks, entities, POI) are compressed by libdeflate through FFM, same zlib format | `fastpaper.nativeDeflate` |
| 0058 | Inside-block effects (fire, water, powder snow ...) skip their per-entity flush when nothing was collected | `fastpaper.insideEffectSkipEmpty` |
| 0059 | Villagers/piglins looking for a nearby player check the entity type before the distance | `fastpaper.lookInteractTypeFirst` |
| 0060 | Brain behaviours remember their Paper tick-rate setting instead of looking it up every tick | `fastpaper.behaviorRateCache` |
| 0061 | Brain behaviours check their required memories from a flat array | `fastpaper.flatMemoryCheck` |
| 0062 | Grouped brain behaviours loop over their children by index | `fastpaper.gateIndexLoop` |
| 0063 | Brain loops call behaviours through their class, so the JIT can inline them | `fastpaper.brainDirectDispatch` |
| 0064-0068 | Leaf 26.3 patches (Purpur, Gale, Leaf); **not gameplay-identical**, see their section and the Leaf/Gale defaults | Leaf, Gale and Purpur config files |
| 0069 | Villagers/piglins looking for a nearby player only visit the players their sensor saw | `fastpaper.lookInteractTypeIndex` |
| 0050+ | Brain sensors sort one packed array instead of two (same order) | `fastpaper.sensorSortPacked` |
| 0071 | `/locate`, eyes of ender and dolphins search on locate threads (**answers arrive ticks later**) | `fastpaper.asyncLocate` |
| 0113 | Server side of the Jade, AppleSkin, AsteorBar and Xaero map mods (Leaves via Leaf) | off unless `network.protocol-support.*` in `leaf-global.yml` |
| 0114 | Secure seed fixes; structure randoms stay vanilla while only gameplay uses the faster random generator | `misc.secure-seed.enabled` (off), `performance.faster-random-generator.enable-for-worldgen` (off) in `leaf-global.yml` |
| 0118 | Blocks no player can see are sent as stone, so X-ray packs and freecam show nothing | `misc.visibility-anti-xray.enabled` (off) in `leaf-global.yml` |
| 0122, chunk workers, `/pregen` | Faster terrain, ores, lighting and saving; chunk workers follow tick time; built-in pregeneration | `optimizations.*`, `pregen.*` |
| 0121 and plugin loading | Plugins enable on several threads (**changes enable order**); libraries and jars prepared in parallel; converted classes cached | `fastpaper.plugins.*` |
| 0123-0125 | Fixes from Leaf, Paper 26.4 and Purpur (**some change behaviour**, see below) | none (correctness fixes) |

The numbers below come from spark profiles of real servers (ms of main-thread time per tick) and from
benchmarks in the test suite.

---

## 0036: `nbt=` selectors only serialise what they compare

**Before:** `@a[nbt={SelectedItem:...}]`, `@e[nbt={Tags:[...]}]` and `nbt` entity predicates
converted the *whole* entity to NBT on every check, then compared only the keys in the pattern. For a
player that means the full inventory and ender chest, every check. A server running such a selector
in a command block every tick spent about 7 ms/tick on it.

**Now:** the entity's save code still runs completely (so its side effects happen exactly as before),
but writes to keys the pattern does not mention go to a throwaway output that never encodes anything.
Only the requested keys are encoded. Because `nbt=` only ever compares the pattern's keys, the result
is identical.

**Gain:** one check against a player with a full inventory: about 53 us -> 2.6 us (about 20x). No gain if
the pattern itself asks for `Inventory` or `EnderItems`.

**Code:** `io.papermc.paper.fastpaper.nbt.FastPaperEntityNbt`, hooks in `EntitySelectorOptions` (`nbt` option)
and `NbtPredicate`.

## 0037: index for `@e[type=...]`

**Before:** every world-wide `@e` (no `distance`/`dx` volume) walked *every loaded entity* and checked
its type one by one, even when only a handful could match.

**Now:** the server keeps a snapshot of the entity table in its exact walking order, split per entity
type. `@e[type=zombie]` walks only the zombie list. The order matters for gameplay (`limit=`,
`execute as` order, which entity `limit=1` picks), so the lists keep the original order exactly. The
snapshot is rebuilt only after entities are added or removed, and only once a second selector actually
needs it. Untyped `@e` walks the snapshot as a plain array, which is also faster than the hash table.

**Gain:** with ~3000 entities: `@e[type=zombie]` 24 us -> 2 us (11x); untyped `@e` about 1.7x.

**Code:** `io.papermc.paper.fastpaper.entity.SelectorEntityIndex`, hooks in Moonrise's `EntityLookup`,
`ServerLevel`, `EntitySelector`.

## 0038: index for `@e[tag=...]`

**Before:** `@e[tag=X]` also walked every loaded entity.

**Now:** each tag gets its own list of entities that carry it, again in the original walking order. To
know when such a list is out of date, every entity's tag set now reports changes (add, remove,
clear, removal through an iterator, NBT load, including changes made by plugins through the Bukkit
API). The list is only used when **all** other filters in the selector are side-effect free. `nbt=`,
`predicate=` and `advancements=` keep the full walk, because filters run in written order and e.g.
`@e[nbt={},tag=x]` saves every entity it looks at, including ones without the tag.

**Gain:** with ~3000 entities: `@e[tag=X]` 66 us -> 5.6 us; `@e[type=marker,tag=X]` 76 us -> 5 us.

**Code:** `io.papermc.paper.fastpaper.entity.FastPaperTagSet` (the entity tag set), tag lists in
`SelectorEntityIndex`, option allow-list in `EntitySelectorParser`.

## 0040: POI search without a growing hash set

**Before:** each villager search for a bed, workstation or meeting point (and each nether portal
search) did a flood-fill over about a thousand chunk sections and created a new hash set to remember
visited sections, which grew and re-hashed every time.

**Now:** a reusable bit array covering the search box answers "already visited?" instead. The flood
fill visits the same sections in the same order and returns the same results.

**Gain:** 1.2-2.4x per empty 48-block search (the rest of the search cost remains; see 0043).

**Code:** `io.papermc.paper.fastpaper.poi.SectionVisitSet`, used in Moonrise's `PoiAccess`.

## 0041: flat brain behaviour loop

**Before:** every tick, every mob with a brain (villagers, piglins, axolotls, frogs, ...) walked three
nested maps (priority -> activity -> behaviours) to decide which behaviours to start, and again to
collect the running ones.

**Now:** the brain keeps a prepared flat list of (activity, behaviours) groups in the same order,
rebuilt only when behaviours are added or removed. Each group's activity is still checked at the
moment it is reached, exactly as before, because a behaviour that starts can switch the mob's
activity for the groups after it.

**Gain:** a whole villager brain tick about 4.1 us -> 2.5 us (1.5-1.7x).

**Code:** `Brain` (patch). Also introduced **shadow verify** (`-Dfastpaper.verify=true`): the original code
does the real work and the new path is checked against it step by step; any difference is reported.

## 0042: keep far-away job-site data loaded for a while

**Before:** a villager whose job site is far away (e.g. moved to a trading hall) checked that job site
every tick. Its chunk's POI data was not loaded, so the server read it from disk with the main thread
waiting, then dropped it immediately and read it again the next tick: 192 blocking disk reads in 200
ticks in a test.

**Now:** after such a read the data stays in memory for 30 seconds (a timed ticket that keeps only the
POI data, not the chunk; nothing there is loaded, generated or ticked). The data is identical either
way.

**Gain:** 192 -> 0 blocking reads per 200 ticks in that test; about 0.5 ms/tick of waiting on one
profiled server.

**Code:** `io.papermc.paper.fastpaper.poi.PoiRetention`, Moonrise `ChunkHolderManager#loadPoiChunk`.

## 0043: villagers skip searches that cannot find anything

**Before:** every villager searched 48 blocks for a free bed, workstation and meeting point every
20-40 ticks. In trading halls (no beds, villagers locked in cells) these searches almost always find
nothing, over and over.

**Now:** when a search finds no candidate at all, the villager remembers that, together with where it
stood and a "change counter" sum for every chunk the search covered. Every change to beds, workstations
or their free slots bumps its chunk's counter. The next search from the same block with an unchanged
sum is skipped; the result would be the same empty list. The random roll that schedules searches,
the retry bookkeeping and the pathfinding step still run as before.

**Gain:** about half of all searches skipped for 30 wandering villagers; villagers locked in one block
skip nearly all. One profiled server spent about 1.4 ms/tick on these searches.

**Code:** `io.papermc.paper.fastpaper.poi.EmptySearchCache`, counters in `PoiManager#setDirty`, used in
`AcquirePoi`.

## 0044: spawning skips biome lookups that can only say "no cost"

**Before:** natural spawning rebuilds its mob counts every tick by visiting every mob, and for each one
samples the biome-based `NATURAL_MOB_SPAWNS` setting at the mob's position, only to ask for that
mob's "spawn cost". Every spawn attempt does the same. Only a few biome/mob pairs define a cost at all
(vanilla: soul sand valley and warped forest, for a few nether mobs), so almost every lookup ends with
"no cost".

**Now:** every spawn-settings object, wherever it comes from (biomes, dimensions, datapacks), registers
which mob types it has costs for. For a mob type that was never registered, no setting anywhere can
give it a cost, so the lookup is skipped and treated as "no cost", exactly what it would have returned.

**Gain:** the per-tick mob count rebuild with 300 mobs: about 30 us -> 6 us (5x). One profiled server
spent 2.6 ms/tick in these lookups.

**Code:** `io.papermc.paper.fastpaper.spawn.SpawnCosts`, hooks in `MobSpawnSettings` and `NaturalSpawner`.

## 0045: parallel entity ticking, modelled on the Async mod (on by default)

**This one is different:** it does **not** keep gameplay identical (tick order). It is on by default; turn it off
with `parallel-entity-ticking.enabled: false` in `config/fastpaper-global.yml` or `-Dfastpaper.asyncEntities=false`.
With it off, the original loop runs unchanged.

**Before:** every entity in a world ticks one after another on the main thread. A server with a few thousand
mobs spends most of its tick there, while the other CPU cores idle.

**Now (when on):** like the [Async](https://github.com/AxalotLDev/Async) mod, mobs tick on several threads at
the same time:

- Each world tick, the entity list is split. **Mobs** go to the parallel phase. **Everything else** (players,
  projectiles, minecarts, boats, items, XP orbs, falling blocks, TNT, displays, ...) ticks on the main thread
  in its usual order afterwards, as do mobs that ride or are ridden, are in a portal, or are bosses, shulkers,
  raiders or copper golems. Extra types can be pinned to the main thread with
  `-Dfastpaper.asyncEntities.sync=minecraft:bee,...`.
- Parallel mobs are grouped by 64x64-block area (neighbours usually land on the same thread) and the groups
  are shared out to worker threads (`-Dfastpaper.asyncEntities.threads`, default up to 8) and the main thread.
- **Anything that changes shared state** takes one shared lock while the parallel phase runs, so two
  threads never change it at once: block changes and block breaking, entities being added, removed or
  moving to another chunk section, plugin events (plugins see one event at a time), damage and mob attacks,
  explosions, game events (vibrations), scheduled block ticks, villager job/bed claims and gossip, iron
  golem spawning, breeding, beehive entry, and mobs picking up items (re-checked under the lock, so two
  mobs can never take the same item).
- **Reading** (looking at blocks, searching for nearby entities) is not locked. Paper's entity storage is
  built so readers can run while one writer changes it.
- A worker that needs a chunk loaded from disk hands the load to the main thread, which serves such
  requests while it waits for the workers (loading a chunk drives the main thread's chunk queue, which must
  not run on two threads).
- Fewer than `-Dfastpaper.asyncEntities.minParallel` (default 32) mobs in a world: plain serial loop.

**What changes for gameplay:** the order in which mobs act within one tick is no longer fixed. Two mobs
racing for the same thing (a bed, an item, a target) may resolve differently from run to run, and plugins
receive mob events from worker threads (one at a time). Breeding pairs give twins somewhat more often
(vanilla already does this sometimes). Exact-tick contraptions that depend on which mob moves first can
behave differently. This is the same trade-off Async makes.

- Three spots in vanilla/Moonrise code were not safe with other threads reading at the same time; the tests
  found each one, and each fix gives the same result when ticking serially:
  - `Entity#getInBlockState` checked its cached value and then read it again (another thread could clear
    it in between): it now reads the field once.
  - Moonrise's per-chunk "entities by class/type" maps are filled lazily by searches, so a search could
    write while another thread read: new keys now go into a fresh copy that replaces the map
    (copy-on-write).
  - The villager "nearest living entities" sensor sorted mobs by a distance that changed during the sort
    (they move on other threads), which makes Java's sort throw: in the parallel phase it now measures each
    distance once and sorts by those numbers.
- **Fix (2026-11-24): an entity removed by another thread while its own tick moves it.** One full GameTest
  run with every parallel switch on logged `NullPointerException: ... because "old" is null` in
  `EntityLookup.moveEntity`, on a worker ticking a slime (in `brain_all_types`, which also has a frog, and
  frogs eat small slimes). The cause was not a chunk unload. Moonrise's removal files the entity under section
  `Integer.MIN_VALUE`, and `moveEntity` read the section fields *before* taking the shared lock. So a worker
  still moving an entity that another worker had just removed (eaten, picked up, discarded) looked up a chunk
  that does not exist. With slightly different timing it filed the removed entity into a chunk again instead.
  Two related windows had the same cause. The status update after the move could bring the removed entity
  back into the tracked lists (the tracker then crashed on its missing chunk data). And `Entity#setRemoved`
  ran its "is this entity in the middle of a status update" check without the lock, so it could catch the
  mover's update half-way and silently **refuse the removal** (the slime would survive being eaten). Now, only
  while the parallel phase holds the lock: `moveEntity` re-checks the section fields under the lock (removed:
  no move; moved by another thread: redo with the current fields), the status update after a move skips an
  entity that was removed meanwhile, and `setRemoved` runs entirely under the lock. Serial ticking takes none
  of these paths. Test `async_removed_while_moving`: 32 entities per round are moved across a chunk-section
  border on one thread while a partner on another thread discards each one, for 40 rounds. Afterwards no move
  may have thrown, every victim must be removed, and no chunk may still hold a removed entity. Before the
  fix it failed in the first round every time (11-22 NPEs, or refused removals, or the tracker crash); after
  it, 40/40 rounds in 6 of 6 runs. It runs its parallel phases directly, so it checks this in every mode.

**Gain:** entity ticking spreads over the CPU cores. Benchmark (`bench_async_entities`): one entity tick pass
over 300 villagers takes 2.9 ms serially and 0.65 ms in parallel with 8 workers plus the main thread
(**4.5x**). How much a real server gains depends on how many mobs it has and how much of their tick is reading
(AI, pathfinding, sensors, collisions) rather than locked writes.

**Code:** `io.papermc.paper.fastpaper.async.FastPaperAsync`, hook in `ServerLevel#tick`, fixes in `Entity`,
`ChunkEntitySlices` and `NearestLivingEntitySensor`, lock calls in `Level`,
`ServerLevel`, `LivingEntity`, `Mob`, `Villager`, `BreedGoal`, `AnimalMakeLove`, `VillagerMakeLove`,
`PoiManager`, `BeehiveBlockEntity`, `LevelTicks`, Moonrise's `EntityLookup`, `ServerChunkCache#syncLoad` and
`PaperEventManager`.

**Tests** (`FastPaperAsyncTests`, run with `-Dfastpaper.asyncEntities=true -Dfastpaper.asyncEntities.minParallel=1`):
64 mixed mobs fighting, burning and wandering for 300 ticks with no entity tick errors and a consistent
entity storage (every entity found by id, UUID and position, exactly once, in the right chunk section); 40
husks over 40 swords (no sword duplicated); 16 cows and 16 goats breeding (babies between half and all of
the adults that bred); 12 villagers and 12 workstations (no workstation claimed twice); worker threads
loading far chunks, with and without the lock held, without deadlock. Each test also requires that worker
threads really ticked entities. With the lock switched off on purpose, the same tests crash the server.

## 0046: parallel entity tracker (on by default)

**Before:** after entities tick, the tracker visits every entity on the main thread: it works out which
nearby players should see it (pairing: spawn packet; unpairing: remove packet) and sends its movement,
rotation and data changes to them. Its cost grows with entities x players near them (0.9 ms/tick in a profile
with 8,000 zombies and one player).

**Now (on by default; `-Dfastpaper.asyncTracker=false` or `parallel-entity-tracker.enabled: false` in `config/fastpaper-global.yml` turns it off):**
the same per-entity work is shared out to the worker threads of patch 0045 (the main thread helps). Entity
ticking is finished at that point, so no entity changes while its packets are built.

- Pairing and unpairing a player (the spawn/remove packets, the `PlayerTrackEntityEvent` /
  `PlayerUntrackEntityEvent` plugin events and the debug-subscriber registry) take the shared lock.
- Players and item frames (several frames can show the same map, whose data is shared) stay on the main
  thread.
- Packets from worker threads go into each connection's existing send queue, which Paper flushes on the main
  thread after all worlds have ticked, in the same tick; packets from one entity to one player keep their
  order. Only the order *between* different entities' packets can differ.

**Gameplay:** unchanged; the tracker only decides what clients are told.

**Gain:** small on its own: a tracker pass over 1,500 moving cows with 16 players took about 0.45 ms serially and
0.3-0.4 ms in parallel (`bench_async_tracker`, noisy at this size). It scales with players x entities, so it
matters on busy servers.

**Tests** (`FastPaperTrackerTests`, real packets through fake players): two players pair with 80 cows (spawn
packets), one leaves 3,000 blocks and is unpaired from all (remove packets) while the other keeps them, then
comes back and is paired again; 80 cows moved every tick all deliver movement packets. While writing them,
the fake players turned out to send every packet straight from the calling thread (their connection was
never marked live the way a real one is), which loses packets when several threads send at once; they now
behave like real players.

## 0047: target searches skip the unused ally-rule lookup

**Before:** when a mob looks for something to attack (a zombie scanning for villagers, an iron golem for
monsters), every candidate is checked with `isAlliedTo`. That asks both mobs whether the other is an ally, and
each answer included Paper's Allies API: fetch both mobs' plugin-side (Bukkit) objects, creating them if they
did not exist yet, and look in a rule map that plugins can fill. Almost no server has such rules, but with
10,000 zombies near 10,000 villagers this lookup alone took 0.78 s per tick (19% of the tick).

**Now:** the first time any plugin adds an ally rule to any entity, a global flag is set (and stays set).
Until then every rule map is provably empty, so the lookup can only answer "no" and is skipped. The team check
in the same method also reads the team once instead of twice. Who counts as an ally is unchanged: players on
one team, tamed animals and their owners, illagers, an evoker and its vexes, an allay and its player, and plugin
rules once one exists.

**Gain:** target search over 150 zombies x 150 villagers behind glass about 1.15x (`bench_ally_target_search`);
bigger with more mobs in range of each other (see the 20k bench).

**Tests:** `ally_differential` (144 pairs of players with and without a team, wolf, allay, evoker, vex,
illagers, zombie, villager, iron golem: identical with the shortcut on and off, and the known allies come out
as allies), `ally_plugin_rule_respected` (a rule added through the API makes a zombie leave villagers alone; it
catches a missing flag), `ally_zombie_targets_villager` (vanilla targeting still works).

---

## 0048: crowds behave like serial ticking under parallel ticking

**Found by:** the 20k bench. With parallel ticking, tightly packed villagers died of entity cramming
("squished too much") about 1.5x as often per tick as on stock Paper. Serial FastPaper matched stock Paper.

**Cause:** when an entity leaves a chunk section, Moonrise removes it from that section's list by shifting the
rest of the list down, in place. A search on another thread walking that list at the same moment skips one
entity (or, across lists, sees one twice). In a crowd that means a pair of mobs does not push apart in that
tick, so mobs separate less, clump, and pass the cramming limit more often.

**Now (only while parallel ticking is enabled):**
- during the parallel phase a removal only clears the entity's slot (searches already skip empty slots), and
  the list is compacted on the main thread right after the phase, keeping the order, so it ends up exactly as
  in-place removal would have left it. Nothing shifts while other threads read, so every search sees every
  entity;
- the push between two mobs (`Entity#push(Entity)`) is recorded and applied on the main thread right after the
  parallel phase, because the other mob may be writing its own motion on another thread at that moment and
  one of the two updates would be lost (`-Dfastpaper.asyncEntities.deferPushes=false` turns this part off);
- before cramming damage, the entities found are recounted without duplicates.

**Result** (2,000 villagers, ~5.5 per block, the same number of ticks): squish deaths in the first 1,200
ticks: stock Paper 91, FastPaper serial 103, FastPaper parallel before the fix 141, with the fix 101 (measured with a
first version that copied the list on every removal; that was too slow in 20k crowds, so it was replaced by
the clear-then-compact removal above, which needs no copying).

---

## 0049: nearest-target searches trace line of sight nearest-first

**Before:** when a mob looks for the nearest thing to attack or flee from (`NearestAttackableTargetGoal` for
zombies, skeletons, golems, wolves ..., avoid-entity goals, `getNearestPlayer`), every candidate in range went
through the full targeting check, including a line-of-sight ray trace, and only then was the nearest passing
one kept. The ray is the expensive part: a zombie next to a village traced a ray to every villager within 35
blocks. In the 20k profile these rays were a third of all entity work (1.27 s of worker time per tick).

**Now:** every check except the ray still runs on every candidate, in the same order (they have no side
effects). Then rays are traced to the 4 nearest survivors first, nearest-first, with ties going to the earlier
one in the list, exactly as the vanilla loop prefers. The first one that is visible is the entity vanilla
returns, and the rays to farther candidates are skipped. If those 4 are all hidden (a wall in the way), the
rest are traced in list order, skipping any candidate farther than the best visible one so far. When nothing
is visible, every ray is still traced, as before.

**Only difference:** a mob caches its line-of-sight answers for one tick. Skipped candidates are not in that
cache, so if the same mob checks one of them again later in the same tick, it traces a fresh ray. That gives
the same answer unless a block on that ray changed in between, within that one tick.
`-Dfastpaper.verify=true` runs the vanilla loop as well (filling the cache exactly as vanilla does), uses its
answer and reports any difference.

**Gain:** 150 zombies searching 150 villagers in sight: 2.15x (`bench_los_nearest_target`); behind glass
(nothing visible, every ray still needed): 1.02x, so no loss. The 20k bench has a glass wall between zombies and
villagers, so nothing is visible and it does not gain (356 ms/tick with the switch off, 370-402 with it on,
within run-to-run noise). The gain is where targets are in view: zombies near a village, skeletons near
players, golems near monsters.

**Tests:** `los_differential` (40 random layouts of zombies, skeletons, villagers (some invisible, some on
exactly equal distances), golems and fake players among random glass pillars; list, tag and nearest-player
searches with combat, non-combat, short-range and selector conditions: 7,680 searches, identical with the fast
path on and off), `los_zombie_targets_visible_villager` (a zombie ignores a nearer villager behind glass and
targets the visible one).

---

## 0050: brain sensors sort nearby entities on plain numbers

**Before:** every 20 ticks, each villager, piglin, axolotl, frog, etc. lists all living entities within its
follow range and sorts them by distance (`NearestLivingEntitySensor`); mobs that pick up items do the same
for items (`NearestItemSensor`). The sort used `Comparator.comparingDouble(body::distanceToSqr)`, so Java's
TimSort recomputed two distances on every comparison, through a lambda. In the 20k profile this was about 9%
of all entity work (0.36 s of worker time per tick).

**Now:** each distance is computed once, and the list is sorted by the pair (distance, position in the
list) on two primitive `long` arrays. A squared distance is never negative or NaN, and for those values the
raw bits of a double sort exactly like `Double.compare`. Breaking ties by list position is what the stable
TimSort does, so the order is identical, ties included. Computing each distance once also keeps the sort
valid while other threads move entities, so the separate parallel-ticking sort from 0045 is gone.

**Gain:** 300 villagers each sorting their ~300 neighbours: 1.87x (`bench_sensor_sort`).

**Tests:** `sort_differential` (60 random layouts of villagers, piglins and items on a quarter-block grid,
so many share a spot or a distance: 5,760 sorts with 10,381 equal-distance neighbours, same order as the
comparator sort), `sort_sensor_memory_nearest_first` (a real villager's sensor memory is nearest first).
`-Dfastpaper.verify=true` also sorts the vanilla way on every sensor tick and reports any difference.

---
## 0051: async pathfinding (on by default)

**Like 0045, this changes timing.** It is on by default; `async-pathfinding.enabled: false` in fastpaper-global.yml
(`-Dfastpaper.asyncPathfinding=false`) turns it off. Threads: `async-pathfinding.threads` (default 2).

**Before:** every path search (A* over the blocks around the mob) runs on the main thread inside the mob's
tick. Where mobs chase something (1500 zombies hunting 300 villagers through a maze, `SCENARIO=chase`) that
was 22% of the main thread (3.4 of 15.3 ms/tick).

**Now:** for ground mobs (plain `GroundPathNavigation` + `WalkNodeEvaluator`: zombies, skeletons, villagers,
animals, golems ...), `createPath` does everything up to the search on the main thread as before (checks,
`EntityPathfindEvent`, the region snapshot), plus the part that reads the mob: the start node, the targets,
and a snapshot of the mob values the search uses (position, bounding box, step height, fall distance). The
search itself runs on a pathfinding thread and `createPath` returns a *pending* path.

- **When the path is applied:** at the start of the mob's next AI step, everything that requested a path
  gets it, and what `createPath`/`moveTo` would have done with the result happens then. Until then the
  navigation treats the path as "not done, nothing to follow yet". So the mob starts walking one tick later.
- **Code that reads the path straight away** gets the real result: the path waits for the search, or runs
  it on its own thread if no pathfinding thread has started it. The result never depends on thread timing,
  and a pool that falls behind only means the main thread runs the searches itself.
- **Villagers' walking** (`MoveToTargetSink`) looks at "can reach" straight away. With a pending path it now
  starts walking, and updates the "can't reach since" memory (or takes vanilla's partial step towards the
  target) when the path is applied.
- **Block changes on a pending path** are kept, and checked against the path when it is applied, as vanilla
  does on a block update.
- **Plugin API** (`Pathfinder.findPath`): still answers synchronously.

**What can differ from vanilla:**
- Mobs react one tick later.
- The search reads the world during the rest of that tick, so a block changed in that window may or may not
  be seen.
- A request that finds no path looks like a success for that one tick (`moveTo` returns true, a goal may
  start), and becomes "no path" when applied.

**Not affected:** spiders, swimmers, flyers, amphibians and the sniffer keep the synchronous search. With
parallel entity ticking (0045) on, the searches already run on the entity worker threads and stay
synchronous, so this switch then makes no difference.

**Also fixed (affects 0045 too):** the shared path-type cache (`PathTypeCache`) stored keys and types in two
arrays, so another thread could read a new key with an old type. It now stores one immutable entry per slot.
Same hits and misses on one thread.

**Gain:** 64 zombies requesting paths across an obstacle arena: 9-10x less main-thread time per request
(`bench_async_pathfinding`). Chase scenario (serial ticking): 14.1 -> 11.6 ms/tick (-18%,
`SCENARIO=chase perf-bench.mjs fastpaper asyncpath`). With parallel ticking on it makes no difference (3.9 vs 4.2 ms, noise).

**Tests:**
- `path_async_differential`: 30 random obstacle layouts with doors, fences, walls, water, slabs, trapdoors,
  rails, honey, powder snow, magma, cobwebs, berry bushes, cauldrons and leaves. Zombies, a baby zombie,
  villagers, iron golems (two-wide search), cows, chickens, skeletons and pigs request paths to a block, to
  the nearest of three blocks, and to an entity. Result: 1440 requests, all searched on the pool, every
  async path identical to the synchronous one, node for node.
- `path_pending_semantics`: covers moveTo with a pending path, reuse for the same target, nothing applied
  in the requesting tick, the applied path equal to the synchronous one, two equal requests, a boxed-in
  mob, and a wall built on the pending path.
- End to end: `path_zombie_hunts_through_maze` and `path_villager_walks_to_target` (walking around a wall,
  and a boxed villager recording "can't reach").
- The whole suite also runs with async pathfinding on, alone and with parallel ticking.

---
## 0052: parallel ticking takes turns on the village distance tracker

**The bug (0045, parallel ticking only):** "how close is this to a village" (`ServerLevel#isCloseToVillage`:
zombies' `MoveThroughVillageGoal`, raids, cats, iron golem spawning ...) is answered by Moonrise's village
distance tracker in `PoiManager`. Every query first works through the tracker's pending updates, which
writes its internal queues. With parallel ticking, zombies on different worker threads asked at the same
time and corrupted those queues: `ArrayIndexOutOfBoundsException` in
`Delayed8WayDistancePropagator2D$NoResizeByteArrayFIFODeque.removeFirstByte`, and the zombie was removed
by Paper's entity-crash guard. Found by looping the full suite with parallel ticking (run 66 of 66). It was
the cause of the earlier unexplained `async_mob_crowd` failure ("1 entity ticks threw").

**Fix:** queries and source updates take the parallel-ticking lock (`FastPaperAsync.lock`, a no-op outside the
parallel phase). The answer does not depend on which thread does the pending work, so gameplay is
unchanged.

**Test:** `async_village_distance_parallel_queries`: 300 rounds of village sources added and removed on the
main thread, then 600 distance queries at once on the worker threads (180,000 in all). Before the fix it
failed on the first run, and the corrupted tracker even broke the single-thread check afterwards. After the
fix nothing throws, and every parallel answer equals a single-thread query. The test runs on the worker
threads whatever the suite setting.

---
## 0053: natural spawning looks up the biome only when it is used

**Before:** every natural spawn attempt (`NaturalSpawner#getRandomSpawnMobAt`) looked up the biome at the
position, but only used it for water ambient mobs (in reduced-water-ambient biomes such as rivers, 98% of
those attempts are skipped). For every other category the lookup was thrown away. In a 19-player server
profile (simulation distance 10, spawns every tick) that unused lookup was 11 of the 47 ms/tick spent on
spawning.

**Now:** the biome is only looked up for water ambient attempts. A biome lookup has no side effects, and the
random roll still comes after it, so the same mobs spawn.

**Gain: small.** Bench `SCENARIO=spawn` (a normal world, 10 still creative players 600 blocks apart,
simulation distance 10, the 19-player server's spawn settings, every mob cleared every 3 s so the caps never
fill), each mode run twice: picking the spawn mob costs 1.56 / 1.62 ms/tick without the skip and 1.51 / 1.35
ms with it, about 10% less; total MSPT is the same within noise. The lookup itself is gone, but the next one
(the mob list from the biome's spawn settings, which reads the same biome data) now pays the memory misses the
first one used to pay. So the 11 ms in the profile above is not what this saves there; expect a few ms.

**Tests:** `spawn_lazy_biome_differential`: a 24x24 arena, half river and half plains, with a water pool, a
dark stone room and open grass, and a flying creative player above. 2,800 natural spawn attempts, 400 for
each category, from random start positions. Each attempt runs four times with the level's random seeded
the same: switch off, on, off, on. The spawned mobs (type, position, rotation) and the random state
afterwards must be identical, and the two runs with the same setting must agree (otherwise the test's
cleanup is broken). Result: about 290 mobs spawn per run, all identical.

---
## 0054: box searches read entity boxes from flat copies

**Before:** every entity's push check (`LivingEntity#pushEntities` -> `Level#getPushableEntities`), and every
other box search without an entity class, walks each overlapping 16x16x16 section's entity list and follows
entity -> AABB for every entity in it. In a crowd that pointer chasing is the cost: 12% of the tick in the
farm bench, and 16% of the entity work in the 20k bench.

**Now:** each "all entities" section list keeps a flat `double[]` copy of its entities' boxes, in list order.
The search reads the copies and compares exactly like `AABB#intersects`, so it finds the same entities in
the same order. Keeping the copies in sync:
- `Entity#setBoundingBox` is the only place an entity's box is set, and it updates the copy.
- Adding, removing and compacting a list move the copies along with the entities.
- During the parallel entity phase (0045) box changes only mark the list stale; stale lists are rebuilt
  right after the phase. Searches during the phase, or on a stale list, use the entities' own boxes, so a
  worker never reads half a box.

**Gain:** farm bench (1400 mobs, serial ticking), each mode run twice: 8.0 / 8.5 ms/tick with the copies,
8.8 / 9.1 ms without (about 7%); the push checks went from 1.33 to 1.00 ms/tick. Microbench
`bench_packed_boxes` (400 cows in one chunk, so the list stays in the CPU cache): 1.15x. The gain grows with
crowds that do not fit in the cache. Parallel ticking does not use the copies during the phase.

**Tests:** `boxes_differential`: 150 entities in the arena (cows and zombies with AI, slimes of sizes 1-4,
items, armor stands) for 150 ticks. Every tick some are teleported (some into the next section and back),
killed or spawned. Then each entity's pushing search and two wider box searches run with the copies and
with the entities' own boxes. 63,435 searches compared, all identical, same order. `-Dfastpaper.verify=true`
checks every copy against the entity's own box during every search. The whole suite also runs with
parallel ticking, which exercises the stale-and-rebuild path.

---

## 0057: region files are compressed by libdeflate through FFM

**Before:** every chunk, entity and POI save goes through `java.util.zip` (`DeflaterOutputStream`, the JDK's
stock zlib) and every load through `InflaterInputStream`. That work runs on the chunk I/O and worker threads,
not the main thread, but it shows up as slower chunk loading, slower pre-generation and autosave CPU.

**Now:** `RegionFileVersion.VERSION_DEFLATE` hands the whole chunk to libdeflate (bundled, MIT, 1.26) with one
Foreign Function & Memory call (a `critical` downcall straight on the Java byte array, no copy into native
memory). A chunk is already one complete buffer on both sides: `RegionFile` reads the whole stream into memory
before decoding, and saves collect into a `ChunkBuffer`, so nothing is streamed piece by piece.
- **Same file format.** libdeflate reads and writes standard zlib streams. Worlds stay readable by vanilla,
  stock Paper and every region tool, and existing worlds load as before. Only the compressed bytes differ
  (another encoder picks other matches); the decompressed chunk is identical.
- **Anything unexpected uses the old code.** A stream libdeflate rejects (corrupt, truncated, preset
  dictionary) is decoded by the original `InflaterInputStream` on the same bytes, so damaged chunks fail or
  load exactly as before (stock Paper even loads a chunk whose checksum bytes are cut off, because it stops
  reading once the NBT ends; that still works). No library for the OS (ARM, macOS, musl/Alpine) or a failed
  start-up self test means `java.util.zip`, with one log line saying so.
- One compressor and one decompressor per thread; they are freed when the thread dies.
- Natives in the jar: `linux_x86_64/libdeflate.so` (needs glibc 2.14+) and `windows_x86_64/libdeflate.dll`,
  built from the libdeflate 1.26 source with `-O2`; libdeflate picks its AVX2/BMI2 code at run time.
- Switches: `fastpaper.nativeDeflate` (fastpaper-global.yml `optimizations.native-region-deflate`), level
  `fastpaper.nativeDeflate.level` (0-12, default 6 = the JDK's default, same file size), and
  `fastpaper.nativeDeflate.library=<path>` to use a system libdeflate instead.

**Gain:** 3,715 real chunks from the test world (7.1 MB compressed, 53 MB raw), one thread, Windows, this PC:

| | `java.util.zip` (Paper) | libdeflate via FFM |
|---|---|---|
| load (decompress) | 88.6 ms (600 MB/s) | 25.3 ms (2.1 GB/s), **3.5x** |
| save, level 6 | 685 ms | 205 ms, **3.3x**, files +1.4% |
| save, level 1 | - | 115 ms, 5.9x, files +8% |

Per chunk that is about 24 -> 7 us to load and 184 -> 55 us to save. The time to build the NBT itself is
not included and does not change. Main-thread MSPT only gains where the main thread waits for a chunk.

**Tests:** JUnit `FastPaperNativeDeflateTest`: library loads on Linux/Windows x86_64; six payloads (empty, 1 byte,
text, 300 KB noise, 24 MB of zeros to force buffer growth, 2 MB mixed) written in uneven pieces, each codec
reading the other's output back bit-exact; 600+ corrupt, truncated and trailing-junk streams give the same
bytes or the same exception class as the JDK; 40 chunks (one big enough for an external `.mcc` file) written
and read through a real `RegionFile` in all four native/JDK combinations. GameTest `native_deflate_real_chunks`:
the chunks around the test (with a chest, water and redstone placed) serialised by the real save code and
round-tripped through all four combinations. `-Dfastpaper.verify=true` decodes every native read with the JDK as
well and checks that the JDK reads back every native save. A planted bug (native saves lose their last byte)
fails `bothCodecsReadEachOther`.

**Not covered:** ARM and macOS (no bundled library, JDK path, not run here), musl, and a Linux server run (the
.so was built in WSL Ubuntu and round-tripped there through dlopen, but no Linux JVM loaded it in this change).

---

## 0058: inside-block effects skip empty flushes

**Before:** every entity, every tick, runs `Entity#applyEffectsFromBlocks`, which collects what the blocks
it is inside do to it (fire, lava, water, powder snow, cauldrons) in an `InsideBlockEffectApplier.StepBasedCollector`.
The collector "flushes" its per-step lists at every block step and once more at the end: five effect types,
two map lookups each, and `ArrayList#addAll` of empty lists, which allocates an empty array every time. For
almost every entity nothing was collected, so all of that moves nothing. In profile GhlizX39EE (16 players,
88 ms/tick) `applyEffectsFromBlocks` was 4.75 ms/tick, and about half of it was this flushing
(`advanceStep` -> `flushStep`, `applyAndClear` -> `flushStep`). q: 1.96 ms/tick.

**Now:** the collector counts the effects added since the last flush (`apply`, `runBefore`, `runAfter` are
the only ways in; the lists are private). A flush with a count of zero returns at once. A flush that has
something to move runs the original loop unchanged, so effect order and timing stay the same.

**Gain:** `bench_inside_blocks` (200 cows standing still, some on short grass, switch flipped in the same
server): 323 -> 69 ns per `applyEffectsFromBlocks` call, **4.65x**. Moving mobs walk more blocks, so their
gain is smaller; on G's numbers this should take roughly 2 ms/tick off the 4.75 (estimate, measure with a
new profile).

**Tests:** behaviour tests for every vanilla path into the collector, green on unmodified code first:
`inside_fire_ignites`, `inside_lava_ignites`, `inside_lava_cauldron_ignites`, `inside_water_extinguishes`,
`inside_water_cauldron_drains` (burning pig is put out and the cauldron drops a level),
`inside_powder_snow_freezes`, `inside_burning_melts_powder_snow`, plus `inside_mixed_field` (24 burning and
normal mobs on a random field of fire, water, lava, powder snow, cobwebs, berries and pressure plates for
80 ticks). `-Dfastpaper.verify=true` checks at every skipped flush that the lists really are empty. A planted bug
(`runBefore` not counted) fails `inside_water_cauldron_drains`.

**Not covered:** the estimate for moving mobs, and parallel entity ticking (0045) was not run separately
(the collector belongs to one entity, so no thread shares it).

---

## 0059-0063: villager brains do less work per tick (FastPaper)

Found in a spark profile of a live server with a large villager population and parallel entity ticking:
villagers were about 85% of all entity time and their brain tick about 73%. Each of the five changes below
reaches the same answer with less work and has its own switch.

**0059: look-and-interact checks the type first.** Every tick, villagers (and piglins) look for a player
within 4 blocks among everything their sensor saw (`SetLookAndInteract`). The filter computed the distance to
every neighbour before checking whether it was a player at all, so in a crowd of villagers almost every
distance was wasted (about 96 s of the 540 s profile). The type is now checked first. Both checks have no side
effects, so the same entity is found and the same entities reach the line-of-sight test in the same order.

**0060: behaviours cache Paper's tick-rate setting.** Paper's `tick-rates.behavior` setting was looked up in a
`HashBasedTable` on every `Behavior#tryStart` (about 26 s). Each behaviour now keeps the resolved value for its
(table, entity type) pair. A config reload deserialises a new table, so a reload is picked up immediately. The
three values sit in one immutable holder, so parallel ticking never sees a half-written cache.

**0061: required memories from a flat array.** `Behavior#hasRequiredMemories` walked an `ImmutableMap`'s entry
set through iterator objects on every start attempt (about 29 s). The entries are copied into two arrays once,
in the map's own order, and checked with the same early exit. Maps that are not an `ImmutableMap` keep the map walk.

**0062: gate behaviours loop by index.** `GateBehavior` (villager work, rest, play and idle packages) visited
its children through Guava's transforming iterator and a stream (about 70 s). It now reads the same entry list
by index in the same order. "None running, so stop" is still checked in a second pass after every child has
ticked. Shuffling is unchanged, so the same random rolls are used.

**0063: direct calls instead of interface calls.** The brain loops call `getStatus`, `tryStart` and `tickOrStop` on
dozens of behaviour classes from one call site, which the JIT cannot inline. Each call became an interface
table lookup (`itable stub`, about 15% of villager tick time). Nearly every behaviour is a `OneShot`, `Behavior`
or `GateBehavior`, whose versions are final (or never overridden), so the loop tests the class and calls the
method directly. Anything else still goes through the interface. The same methods run (`FastPaperBehaviors`).

**Gain:** villager brain tick with 150 crowded villagers: 3378 ns -> 2442 ns (1.38x, `bench_brain_switches`).
With all on but one, the brain tick is slower by: 0059 +292 ns, 0060 +359 ns, 0061 +164 ns, 0062 +577 ns, 0063 +708 ns.

**Tests:** the whole suite (72 tests) passes with all switches on, with the five switches off, with parallel
entity ticking three times, and with `-Dfastpaper.verify=true` (56.9 million checks, 0 mismatches).
0059, 0060 and 0061 compute the original answer next to the cached/fast one under shadow verify.

---

## 0064-0068: Leaf 26.3 patches (`dev/leaf-patches`)

Leaf's `ver/26.3` patches ([Winds-Studio/Leaf@60c5729](https://github.com/Winds-Studio/Leaf/tree/60c5729)),
squashed by origin. Each patch's commit message lists the original Leaf patches and their authors.

| Patch | Contents |
|---|---|
| 0059 | Purpur's server changes (Purpur config, ridables, gameplay options) |
| 0060 | Gale and Leaf configuration, `/leaf` commands, configurable vanilla profiler |
| 0061 | Gale-era optimizations, log-noise options and MC bug fixes |
| 0062 | Patches ported from Pufferfish, Lithium, SparklyPaper, Carpet Fixes, Akarin and other forks |
| 0063 | Leaf's own performance patches and features |

The paper-side Leaf and Purpur patches, Leaf's sources (`org.dreeam.leaf`, `org.purpurmc.purpur`,
`org.galemc.gale`, ...) and `leaf.at` live outside these feature patches, in `paper-server/src`,
`paper-api/src` and `build-data/paper.at`.

**These patches do not follow the "same gameplay" rule.** Switches live in Leaf's, Gale's and Purpur's config
files, not in `-Dfastpaper.*` flags. Several of them (MC bug fixes, Purpur options that default to non-vanilla
values) change behaviour as shipped. Every Leaf and Gale performance option is on by default; see
[Defaults of the Leaf and Gale options](#defaults-of-the-leaf-and-gale-options) for which ones change gameplay.

Not included, because FastPaper already covers the same ground: Leaf's Rebrand, Petal async
pathfinding (0051), SparklyPaper parallel world ticking and its API (0045), the
Multithreaded Tracker (0046), Sakura's swap-remove entity list (it reorders entities and
breaks FastPaper's packed boxes), Leaf's PoiAccess visited-section set (0040), the
limit-pushable-entity-queries push path and the per-level radix sort in sensors (both share
per-level state that FastPaper's parallel entity ticking would race on). Purpur's `/tpsbar` and
`/rambar` are unregistered; FastPaper's own versions stay.

FastPaper adaptations inside 0059-0063:

- FastPaper's flat brain loop updates the running counts of Leaf's brain behaviour sets. Leaf's tick
  loop skips sets whose count is zero.
- Leaf's "unchecked" chunk accessors only use the non-synchronised chunk map on its owning thread,
  and fall back to the concurrent map elsewhere (FastPaper's entity threads).
- Per-world MSPT tracking runs in the normal serial world loop.
- Villager POI search radius (Purpur option) feeds FastPaper's empty-search cache.
- Leaf's cached collision lists are per thread, not per world, so entities colliding on FastPaper's
  entity threads do not share them.
- The global temptation lookup publishes each per-tick result once (compare-and-set), so mobs on
  several threads never see a half-filled set.
- Leaf's biome cache (`optimize-biome`) is skipped while entities tick in parallel.
- Unflushed packet sending (Paper PR via Leaf) falls back to normal sending on channels whose
  event loop is not a `SingleThreadEventLoop` (embedded and local channels).

The gameplay-parity suite passed with Leaf in `fastpaper.asyncEntities` mode (several runs) and with
`fastpaper.verify`, with Leaf's options at their earlier defaults (most performance options off).
`fastpaper.asyncPathfinding` together with Leaf, and the suite with every Leaf option at its new default
(`-PgameTestShippedDefaults=true`), have not been run yet.

### Defaults of the Leaf and Gale options

Every Leaf and Gale option whose purpose is speed is on by default (`config/leaf-global.yml`,
`config/gale-world-defaults.yml`). Defaults only fill in missing keys; servers whose files already hold a value
keep it. "Same gameplay" means the option is meant to give the vanilla result; the others are marked.

| Option | Default | Effect on gameplay |
|---|---|---|
| `async.async-mob-spawning.enabled` | true | **Timing:** mob counts for natural spawning are taken on a spawn thread and used a tick later |
| `async.async-playerdata-save.enabled` | true | Same gameplay (player files written off the main thread) |
| `performance.check-survival-before-growth.cactus-check-survival` | true | Same result: a cactus that could not survive pops as an item instead of being placed and broken |
| `performance.dab.enabled` | true | **Changes gameplay:** brains and goals of mobs far from players tick less often (up to every `max-tick-freq` ticks) |
| `performance.despawn-time.proactive-weak-loading-despawn` | true | **Changes gameplay (experimental):** entities with a configured despawn time also despawn while weak-loaded |
| `performance.faster-random-generator.enabled` | true | **Changes gameplay:** gameplay random rolls use Xoroshiro128++ (same odds, different sequence) |
| `performance.faster-random-generator.use-legacy-random-for-slime-chunk` | true | Keeps slime chunks where vanilla puts them while the faster generator is on |
| `performance.reuse-random-ticking-blockpos` | true | Same gameplay (experimental); a plugin that keeps the position from a random tick may see it change |
| `performance.cache-biome.enabled`, `.mob-spawning`, `.advancements` | true | Same gameplay (skipped while entities tick in parallel) |
| `performance.optimize-mob-despawn` | true | Same gameplay (experimental) |
| `performance.optimize-entity-activation` | true | **May change gameplay (experimental):** Leaf's activation-range pass replaces Paper's |
| `performance.only-tick-items-in-hand` | true | **Changes gameplay:** only held items get their inventory tick (e.g. maps update only in hand) |
| `performance.optimize-mob-spawning` | true | **May change gameplay (experimental):** spawn chunk filtering |
| `performance.optimize-no-action-time.disable-light-check` | true | **Changes gameplay:** mobs' idle timer counts up in bright light too, which affects random despawn |
| `performance.optimize-player-movement` | true | **Changes gameplay:** skips the server-side edge back-off and redundant view distance updates for players |
| `performance.optimize-random-tick` | true | **Changes gameplay (experimental):** random ticks are picked by Leaf's random tick system |
| `performance.optimize-waypoint` | true | **Changes timing (experimental):** locator bar waypoints update only when the entity moves to another block |
| `performance.optimized-powered-rails` | true | **May change redstone:** powered rail updates use FxMorin's RailOptimization order |
| `performance.reduce-packets.*` (move, motion, particles) | true | Client-side only: fewer redundant entity and particle packets |
| `performance.datapack.skip-inactive-entity-for-execute-command` | true | **Changes gameplay:** entity arguments of commands run by the server (functions, the console) skip inactive entities |
| `performance.skip-map-item-data-updates-if-map-does-not-have-craftmaprenderer` | true | **Plugin maps:** maps without the vanilla renderer stop updating |
| `performance.sleeping-block-entity` | true | Same gameplay (idle hoppers and furnaces sleep) |
| `performance.throttle-mob-spawning.enabled` | true | **Changes gameplay:** chunks that keep failing to spawn a category try less often |
| `performance.use-virtual-thread.bukkit-async-scheduler`, `.folia-async-scheduler`, `.download-pool` | true | Same gameplay; plugin async tasks run on virtual threads |
| `performance.create-snapshot-on-retrieving-blockstate` | **false** (the fast value) | **Plugin API:** inventory holders are the live block state, not a snapshot |
| `network.OptimizeNonFlushPacketSending` | true | **Not compatible with ProtocolLib:** set false on servers that use it |
| `network.async-switch-state` | true | Same gameplay; joining players switch connection state off the main thread |
| Gale `small-optimizations.use-optimized-sheep-offspring-color` | true | Same gameplay (lookup table for lamb colours) |
| Gale `small-optimizations.load-chunks.to-spawn-phantoms` | **false** (the fast value) | **Changes gameplay:** phantoms do not spawn where the chunk is not loaded |
| Gale `small-optimizations.load-chunks.to-activate-climbing-entities` | **false** (the fast value) | **Changes gameplay:** climbing checks do not load chunks |
| Gale `small-optimizations.save-fireworks` | **false** (the fast value) | **Changes gameplay:** fireworks in flight are not saved with the chunk |
| `-DLeaf.disable-vanilla-profiler` | true | No gameplay effect; `/debug start` and `/perf` profiling are unavailable |
| `-DLeaf.disable-vanilla-debug-feature` | true | No gameplay effect; vanilla debug renderers (debug subscriptions) send nothing |
| `-DLeaf.enable-io-uring` | true | No gameplay effect; used only where io_uring is available (Linux) |
| `-DLeaf.enableFMA` | true where the CPU has FMA | **Last-bit rounding** of entity distances (`distanceTo`, `distanceToSqr`) |

Left off on purpose:

- `performance.faster-random-generator.enable-for-worldgen`: new chunks would no longer match the seed, which
  leaves seams against chunks generated earlier. It changes saved worlds permanently.
- `misc.region-format.format-name` stays `MCA`: `B_LINEAR` writes region files vanilla cannot read.
- Numeric limits and intervals keep their vanilla values: Gale `reduced-intervals.*` (`check-stuck-in-wall`,
  `villager-item-repickup`, `update-entity-line-of-sight`, `increase-time-statistics`), Gale
  `max-projectile-chunk-loads.*`, Gale `entity-wake-up-duration-ratio-standard-deviation` and Leaf
  `performance.entity-goal.start-tick-chance.*`. Upstream Gale ships 10, 100, 4, 1, 10, 10 and 0.2 for some of
  these.
- Not performance options: Leaf `dont-save-entity.*` (a TNT safety feature), the `gameplay-mechanisms.*` and
  protocol options, Gale `gameplay-mechanics.*`, and Purpur's options (including `villager.lobotomize`).

---

## 0069 and 0050+: villager crowds, from a second profile (FastPaper)

Found in a 7-minute spark profile of a live FastPaper server (`dev/leaf-patches`, parallel entity ticking)
with 1,756 villagers among 2,290 entities and two players. Entity ticking was about 340 s of CPU over the main
thread and four entity threads, almost all of it villager brains.

**0069: look-and-interact visits only entities of the wanted type.** Every tick, each villager (and piglin)
looks for a player within 4 blocks among everything its sensor saw (`SetLookAndInteract`). 0059 made each
check cheaper, but the walk still visited every neighbour: in a crowd that is hundreds of villagers per
villager per tick, about 26 s of the profile's CPU, the largest single cost in the brain. Now the sensor's
visible-entities object builds, on first use, the list of its entries of that type, in the same order, and the
search walks only that list. An entity's type never changes and the sensor never edits its list afterwards, so
the list stays exact; its size is checked so a changed list would be rebuilt. Entities of other types fail the
filter and never reach the line-of-sight test, so the same entity is found after the same line-of-sight tests.

**0050+: one packed array instead of two.** 0050 sorts (distance, position) pairs with fastutil's two-array
quicksort (about 21 s of the profile's CPU in the sensor sort). Now each element is one `long`: the distance
bits with the low 12 bits replaced by the position, sorted by the JDK's primitive sort. Elements whose distances
are equal after that truncation are put in exact (distance, position) order by an insertion pass over each such
run, using the full distances. The order is the same as 0050's; lists longer than 4,096 use the two-array sort.

**Gain:** look-and-interact search with 149 neighbours and no player, index built once per sensor update:
238 ns -> 91 ns per search (2.62x, `bench_look_interact`). Sensor sort: 1.4-2.2x over the two-array sort for 8
to 2,048 neighbours (standalone benchmark on hall-like distances); `bench_sensor_sort` (300 villagers x 299
neighbours) is now 4.27x faster than the comparator sort, against 1.87x for 0050 alone.

**Tests:** `look_interact_type_index_differential` (villagers, piglins and two players: every villager's
sensed entities searched for four types at five distances, indexed and full walk, the same entity; some
searches must find a player), `look_interact_villager_targets_player` (a villager next to a player in a crowd
picks the player as its interaction target), `sort_differential` (now alternates the packed and two-array
sorts), and the `FastPaperSortPackedTest` unit test (random distances, exact ties, distances differing only in the
truncated bits, the largest packed list). `-Dfastpaper.verify=true` also runs the full walk for every
look-and-interact search and reports any difference. A planted bug (the index skipping its first entry) fails
both look-and-interact tests. The whole suite (74 tests) passes normally, with `-Dfastpaper.verify=true` (56.8
million checks, 0 mismatches) and three times with parallel entity ticking.

---

## 0070: data commands can modify player data (FastPaper, off by default)

A gameplay feature, not a performance change. Vanilla refuses `/data merge|modify|remove entity <player>`
and `/execute store ... entity <player>` with "Unable to modify player data". With
`gameplay-mechanisms.modify-player-data.enabled: true` in Leaf's global config, those commands change the
player instead, like the [Modify Player Data](https://github.com/eclipseisoffline/modifyplayerdata) mod
(eclipseisoffline, LGPLv3) does on Fabric and NeoForge. Off by default, so the vanilla error stays unless
an owner opts in.

The patch only routes `EntityDataAccessor.setData` for players to
`io.papermc.paper.fastpaper.playerdata.PlayerDataEditor`. The data commands write back the player's whole
tag, so the editor first keeps only the keys whose value differs from the current tag, then applies each one
through the setter gameplay uses, so the client is updated:

- Supported: `Pos`, `Rotation`, `Motion`, `fall_distance`, `Fire`, `Air`, `Invulnerable`, `PortalCooldown`,
  `invulnerable_time`, `Silent`, `NoGravity`, `Glowing`, `TicksFrozen`, `HasVisualFire`, `Tags`, `data`,
  `Health`, `HurtTime`, `AbsorptionAmount`, `attributes`, `active_effects`, `current_explosion_impact_pos`,
  `current_impulse_context_reset_grace_time`, `FallFlying`, `last_hurt_by_player(_memory_time)`,
  `last_hurt_by_mob`, `ticks_since_last_hurt_by_mob`, `equipment`, `locator_bar_icon`, `Inventory`,
  `SelectedItem`, `SelectedItemSlot`, `SleepTimer`, `XpSeed`, `Score`, `foodLevel`, `foodTickTimer`,
  `foodSaturationLevel`, `foodExhaustionLevel`, `abilities`, `EnderItems`, `warden_spawn_tracker`,
  `seenCredits`, `entered_nether_pos`, `recipeBook`, `respawn`, `spawn_extra_particles_on_fall`,
  `raid_omen_position`, `post_effects`.
- Ignored, as in the mod (other commands cover them): `UUID`, `Dimension`, `playerGameType`, `XpLevel`,
  `XpP`, `XpTotal`, `CustomName`, `RootVehicle`, `OnGround` and the rest of the tag.
- Removing `Tags`, `data` or `active_effects` empties them (the player tag omits them when empty).

Differences from the mod, for Paper: `Pos` and `Rotation` teleport with cause `COMMAND`, so plugins see a
`PlayerTeleportEvent`. `active_effects` goes through `removeAllEffects`/`addEffect` with cause `COMMAND`, so
effect attribute modifiers (speed, strength, health boost) come and go with the effects. `attributes` resets
base values and permanent modifiers in the existing attribute map instead of replacing it, so armour and
effect modifiers stay and Bukkit's attribute API keeps working. `LeftHanded` is left out: the client resends
its main hand with its settings. `HasVisualFire` sets Paper's visual-fire override.

Access transformers added for the editor: `FoodData.tickTimer`, `Player.sleepCounter`,
`ServerPlayer.enteredNetherPosition`, `LivingEntity.currentImpulseContextResetGraceTime`,
`LivingEntity.lastHurtByMobTimestamp`, `LivingEntity.equipment`.

**Tests:** `modify_player_data` (a fake op player types the commands): with the switch off, `data merge` on
the player fails and changes nothing; with it on, `foodLevel`, `Health`, `Air` via `execute store`, `Tags`
append and remove, `SelectedItemSlot`, `Inventory` append, `active_effects` (speed raises movement speed,
removing it restores it), `attributes` and `Pos` apply, and a merge of an unrelated key leaves the player
where they are.

## 0071: async locate (FastPaper, on by default)

`/locate structure` and `/locate biome`, eyes of ender and dolphin treasure searches can take seconds on a
far or modded world, all on the main thread; that freezes the server and can trip the watchdog. With
`async-locate.enabled: true` in `config/fastpaper-global.yml` (`-Dfastpaper.asyncLocate=true`) the search runs on locate
threads instead, like the [Async Locator](https://github.com/thebrightspark/AsyncLocator) mod (bright_spark,
MIT; see also [Async Locator Refined](https://github.com/Alvaro842DEV/AsyncLocator-Refined)). On by default; the
answer arrives a few ticks later (`async-locate.enabled: false` turns it off).

- **`/locate`** typed by a player or the console replies when the search is done. Anything that reads the
  result in the same tick still searches on the main thread: command blocks, functions (output suppressed),
  `execute store` and `return run` (they set a result callback). `/locate poi` always does, because POI data is
  main-thread only (Moonrise checks it) and its search is bounded to 256 blocks. Queue full: "try again".
- **Eyes of ender** are thrown once the stronghold is found, from where the player is then, if they still hold
  an eye in that hand. Nothing is used up before that, so there is nothing to refund.
- **Dolphins** fed fish wait in place while the search runs; then they swim off or give up, as in vanilla. If
  the goal stops before the answer arrives, the dolphin keeps its fish and tries again later.

`StructuresLocateEvent` still fires on the calling thread before the search starts:
`ChunkGenerator#findNearestMapStructure` is split into `prepareLocate` (checks and event) and
`searchNearestMapStructure` (the search). The search is safe off-thread without `createReference`: Moonrise's
`StructureCheck` uses synchronised caches, and off-thread chunk loads go through the chunk scheduler, so the main
thread only adds a ticket. If a plugin switches the event to "find unexplored", that search runs on the main
thread, since claiming a structure raises an unsynchronised reference count. Biome searches only sample the
noise. Results go back through the server's task queue and are dropped if the world was unloaded.

Switches: `async-locate.locate-command`, `.eye-of-ender`, `.dolphins` (each on by default once enabled),
`.threads` (2), `.max-queued` (64; more are refused).

Not covered yet: explorer maps (cartographer trades, chest loot). They claim the structure they find, and the
map item would need a placeholder that is filled in later.

**Code:** `io.papermc.paper.fastpaper.locate.AsyncLocate`.
**Tests:** `async_locate_command` (a fake op player): with the switch on, `/locate` biome, missing biome and
structure replies arrive after the command, not inside it, and match the main-thread replies word for word;
`execute store ... run locate` still replies at once.

---

## 0072 and up: ported from `upstream/main` (December 2026)

Upstream rewrote its history and moved to `upstream/main` (patches up to 0284). Most of its new patches are
one-by-one re-ports of Leaf patches that FastPaper already has through 0064-0068; those were not ported again.
The patches below are upstream's own (or from forks Leaf does not carry). Each section names the upstream patch
number in brackets; the FastPaper patch number differs. All switches are on by default.

### 0072 (upstream 0055): the path-type cache never keeps a stale entry

A fix for parallel entity ticking (0045) and async pathfinding (0051), which share `PathTypeCache` between
threads. A search that read a block before it changed could write the old path type back after the change's
invalidation, and that entry then answered every later lookup. Now a compute writes its entry only if the slot
is still what it saw before reading the block (compare-and-set), and an invalidation always replaces the slot.
A path type is a pure function of the blocks, so on one thread the cache answers exactly as before.
No switch (a correctness fix). **Tests:** `path_type_cache_block_change`, `path_type_cache_air_gap_wall`.

### Small-host chunk workers (upstream ps02, plain source)

Moonrise picks `cores / 2` chunk workers and turns anything up to 3 into 1 and 4 into 2, so a 5-core host
generates chunks on one thread while the main thread idles. On a host with 4 to 8 cores FastPaper uses
`min(cores - 2, (3 * cores + 4) / 5, cores - reserved)` workers, never fewer than Paper's default. `reserved`
is the main thread plus the enabled thread pools: parallel entity ticking and async pathfinding count all their
threads, the parallel tracker alone counts one. An explicit `chunk-system.worker-threads` or
`-D<brand>.WorkerThreadCount` is unchanged. Chunk contents are the normal multi-worker behaviour any larger
host already has.

**Gain (upstream's PerfBench, 5-thread container):** 93.6-94.2 -> 222.5-225.7 chunks/s (2.4x), 3 workers.
**Switch:** `optimizations.small-host-chunk-workers` (`-Dfastpaper.smallHostChunkWorkers`, default on).
**Tests:** `SmallHostWorkersTest` (unit).

### 0073-0100: faster world generation (upstream 0196-0198, 0241-0246, 0254-0262, 0263-0276)

Upstream's whole world-generation line, applied in upstream's order. Every step writes the same chunks (blocks,
biomes, heightmaps, Moonrise counters, ticking lists, post-processing marks) and has its own switch; the code
lives in `io.papermc.paper.fastpaper.worldgen` and the patches named below. Leaf barely touches these classes.

| FastPaper | Upstream | What | Switch (`-D`) |
|---|---|---|---|
| 0073 | 0196 | A still-air chunk is filled straight from the density buffer into packed sections (FastNoise); falls back for anti-xray presets, retrogen, non-empty chunks | `fastpaper.fastNoiseFill` |
| 0074 | 0197 | Fixed-biome worlds fill sections with the one biome; the End samples biomes per quart-y layer | `fastpaper.fastBiomeFill`, `fastpaper.fastEndBiome` |
| 0075 | 0198 | The surface pass walks columns from section palettes; the surface biome comes from a quart cube whose corners agree | `fastpaper.fastSurface`, `fastpaper.fastSurfaceBiome` |
| 0076-0081 | 0241-0246 | Noise maths (perlin, smeared perlin, End islands, biome corner choice, nested noise stacks) in the bundled C2ME kernels (DivineMC dv0063), bit-exact with Moonrise's FMA and non-FMA paths | `fastpaper.nativeNoise` |
| 0082 | 0254 | The aquifer reuses its 12 decoded neighbour locations while the grid anchor is unchanged | `fastpaper.aquiferAnchorCache` |
| 0083 | 0255 | `LinearPalette#idFor` tries the index it returned last | `fastpaper.paletteLastHit` |
| 0084 | 0259 | Density getters of the surface pass share one volume index per block | `fastpaper.sharedDensityIndex` |
| 0085 | 0260 | Ore placement reads the build height once per vein | `fastpaper.oreHeightHoist` |
| 0086 | 0262 | Surface rules run as one flat instruction array (and, from 0096, generated bytecode) | `fastpaper.flatSurfaceRules`, `fastpaper.surfaceRuleBytecode` |
| 0087-0099 | 0263-0275 | Noise lab: uniform sections, interval-proven lazy density, fill counts, fill fast path, lazy nearest-four aquifer, ore vein sections and columns, ore sphere tables, beard cull, surface test once, flat climate tree bounds, per-thread climate resolver state | `fastpaper.uniformSections`, `fastpaper.lazyDensity`, `fastpaper.classifyFromProofs`, `fastpaper.fillCounts`, `fastpaper.fillFastPath`, `fastpaper.cornerShare`, `fastpaper.aquiferTop2Lazy`, `fastpaper.oreVeinSections`, `fastpaper.oreVeinColumns`, `fastpaper.oreSphereTables`, `fastpaper.beardCull`, `fastpaper.surfaceTestOnce`, `fastpaper.surfaceDirectWrites`, `fastpaper.climateFlatBounds`, `fastpaper.climateResolverState` |
| 0100 | 0276 | Worldgen allocation cuts: positional randoms without allocation, hoisted method references | `fastpaper.positionalNoAlloc` |

All of them are in `config/fastpaper-global.yml` under `optimizations.*`, on by default. Two upstream switches
stay `-D`-only and off: `fastpaper.fastNoiseHeightmap` (slower than Paper's heightmap priming) and
`fastpaper.aquiferTop4` (replaced by `fastpaper.aquiferTop2Lazy`). `fastpaper.fillStats`, `fastpaper.lazyDensity.timing`,
`.verify` and `.symbolic` are diagnostics.

The native noise library is `fastpaper-noise.dll` / `fastpaper-noise.so` in
`paper-server/src/main/resources/io/papermc/paper/fastpaper/natives/` (prebuilt by upstream; sources and build script in
`native/noise/`, MIT, see `fastpaper-noise-COPYING.txt`). On any other platform, or when its load-time self test
fails, generation stays on the Java path. `-Dfastpaper.nativeNoise.library=<path>` loads another build.

FastPaper adaptations: the native biome corner choice sits in Leaf's cached `getBiome` (it keeps Leaf's
same-chunk shortcut). Upstream's noise-fill block counts also maintain its inside-block counter (upstream 0253), which
FastPaper does not have, so that line is left out.

**Gain (upstream's PerfBench, one chunk worker):** the whole line 134.5 -> 200.9 chunks/s (+49%). Native noise
alone +3.7% (243.0 -> 251.9 chunks/s). Surface step 2741 -> 2256 us per overworld chunk (x1.21), End x1.70.
Aquifer `computeSubstance` self time about 20% lower. Worldgen allocation batch -22% bytes.

**Tests:** GameTests `portk_parity_chunks`, `portk_parity_antixray`, `portk_parity_end_guard`, `portl_parity_surface`,
`portm_parity_noise`, `portm_parity_chunks`, `masked_parity_chunks` (generates the same chunks with every switch off
and on and compares every block, biome, heightmap, counter, ticking-list entry, block entity, scheduled tick and
post-processing offset), `aquifer_anchor_cache_parity`, `beard_cull_parity`, `climate_tree_parity`,
`climate_resolver_parity`, `flat_surface_rules_parity`, `flat_surface_rule_condition_order`, `ore_height_hoist_parity`,
`ore_sphere_tables_parity`, `positional_random_parity`, `shared_density_index_parity`, plus the `portk/portl/portm`
and `masked` benchmarks; unit tests `LinearPaletteTestSuite` and `FlatSurfaceRulesTestSuite`.

### 0101-0112 and the async heartbeat: smaller exact main-thread changes

Each one answers exactly what the code it replaces answers; upstream has no server measurement for them yet
(the figures are the spark-profile cost of the work removed, on a ~900-mob server).

| FastPaper | Upstream | What | Switch (`-D`) |
|---|---|---|---|
| 0101 | 0148 | `randomTeleport` (chorus fruit, endermen) reads the target column's chunk once instead of per block (DivineMC dv0024) | `fastpaper.teleportChunkLookup` |
| 0102 | 0152 | The job-site POI search is skipped when its predicate can never match (DivineMC dv0073) | `fastpaper.nitwitJobSearch` |
| 0103 | 0248 | The three per-tick level loops walk a `ServerLevel[]` rebuilt in `addLevel`/`removeLevel` instead of a new iterator (0.16 ms/tick profiled) | `fastpaper.levelArrayIteration` |
| 0104 | 0249 | `processTicketUpdates` reads its ThreadLocal once per call (0.04 ms/tick profiled) | `fastpaper.ticketUpdateThreadLocal` |
| 0105 | 0250 | `isInWall` answers false at once when every section its eye box touches is loaded and all air; unloaded chunks take the original path, loads included | `fastpaper.inWallAirSkip` |
| 0106 | 0258 | The tracker reads the entity's `visibleByDefault` while the player has no hide/show override, instead of building the entity's Bukkit wrapper (0.04 ms/tick profiled) | `fastpaper.trackerVisibilityFast` |
| 0107 | 0261 | A shared-flag write whose bit already has the value is skipped (`SynchedEntityData#set` ignored it anyway) | `fastpaper.skipUnchangedEntityWrites` |
| 0109 | 0256 | Class-filtered box searches return at once when the level holds no entity of that class (per-class counts kept by `EntityLookup` on its owning thread; touched from another thread they stop being trusted and the full search runs) | `fastpaper.entityClassPresence` |
| 0110 | 0251 | Grass and mycelium resolve their base (dirt) block once instead of a registry lookup per random tick (0.04 ms/tick profiled) | `fastpaper.spreadBaseBlockCache` |
| 0111 | 0252 | Snow and ice random ticks read light from the chunk being ticked; other threads, levels and chunks take the chunk-map lookup | `fastpaper.randomTickLightChunk` |
| 0112 | 0283 | With per-player mob spawns, consecutive mobs in one chunk reuse one nearby-player list for the per-player mob count (a memo created per `createState` call) | `fastpaper.mobTypeMapChunkMemo` |
| plain source | ps01 | The async scheduler only wakes its management thread when an async task can be due: it tracks the earliest pending tick and a changed flag set after every add or cancel (0.21 ms/tick profiled, mostly `unpark`) | `fastpaper.asyncHeartbeatSkip` |

FastPaper adaptations: 0106 compares against SparklyPaper's `canSeeChunkMapUpdatePlayer` (Leaf), and
`CraftPlayer#fastpaper$hasVisibilityOverrides` reads its inverted-visibility map. Upstream's 0261 also skips the
frozen-tick decrement; Leaf's "Only update frozen ticks if changed" does that already, so only the shared-flag
half is in 0107. ps01 keeps Leaf's async executor and includes upstream's `lab/heartbeat-verify` fix (verify mode
only checks a dropped heartbeat from a run submitted after it). 0110 caches inside Leaf's frozen-registry
lookup (BuiltInRegistries.BLOCK). 0108 (upstream 0247) is test infrastructure: a test's AssertionError fails that
test instead of crashing the GameTest server.

**Tests:** `level_array_follows_map`, `ticket_update_blocked_guard`, `in_wall_section_boundary`, `in_wall_damage`,
`tracker_visibility_parity`, `entity_write_skip_parity`, `class_presence_parity`, `lab2_spread_base_block`, `lab2_random_tick_light` (GameTests), `FastPaperSchedulerTestSuite` (unit, both switch
positions, records the tick every task ran on). 0101 and 0102 have no ported test: the upstream ones sit
in large files next to tests for Leaf ports FastPaper does not carry in that form.


## 0113: mod protocol support for Jade, AppleSkin and Xaero maps (Leaves via Leaf, off by default)

A mod-support feature, not a performance change. Players with these client mods get their server-side features
on FastPaper, with no server mod or plugin. Every protocol is off by default; nothing is sent to clients without
the mod, and a protocol that is off announces no channels and ignores its payloads.

Switches, under `network.protocol-support` in `config/leaf-global.yml` (applied by `/leaf reload`; clients
learn the channels when they join, so players already online rejoin after a protocol is switched on):

| Key | Default | What it does |
|---|---|---|
| `jade-protocol` | `false` | [Jade](https://github.com/Snownee/Jade) (protocol 9) tooltips get server data: container and furnace contents, brewing stand, beehive, campfire, jukebox, lectern, chiseled bookshelf, command block, comparator/sculk sensor power, hopper lock, trial spawner cooldown, mob growth/breeding timers, pet owner and armour, status effects, zombie villager conversion, next chicken/armadillo/sniffer drop |
| `appleskin-protocol` | `false` | [AppleSkin](https://github.com/squeek502/AppleSkin) shows real saturation, exhaustion and the natural regeneration game rule |
| `appleskin-protocol-sync-tick-interval` | `20` | Ticks between AppleSkin updates (values below 1 mean every tick) |
| `asteorbar-protocol` | `false` | AsteorBar gets saturation and exhaustion (same framework, came with it) |
| `xaero-map-protocol` | `false` | Xaero's Minimap and World Map get a server id on join, respawn and world change, so waypoints and maps stay per server |
| `xaero-map-server-id` | random | The id sent to Xaero's maps; keep it fixed so clients keep their maps |

Source: the Leaves protocol framework (`org.leavesmc.leaves.protocol`, [LeavesMC/Leaves](https://github.com/LeavesMC/Leaves),
GPL-3.0-only, by violetc and contributors) as Leaf parked it for 26.3 under `leaf-archived-patches/work/26.3`
([Winds-Studio/Leaf@dde98e91](https://github.com/Winds-Studio/Leaf/tree/dde98e91/leaf-archived-patches/work/26.3)).
Leaf's own 26.3 builds do not ship it yet ([Winds-Studio/Leaf#925](https://github.com/Winds-Studio/Leaf/issues/925)).

FastPaper adaptations:

- Serverbound payloads, server ticks and player leave reach the Leaves manager through Leaf's existing protocol
  core (`org.dreeam.leaf.protocol.Protocols`, which already serves Do a Barrel Roll), so payloads are handled on
  the main thread and the packet codec needs no Leaves hook. Outgoing Leaves payloads are encoded to raw bytes
  before sending. Patch 0072 adds only three hooks: the `minecraft:register` channel list, player join (channel
  announcement) and Xaero's world id in `PlayerList.sendLevelInfo`.
- Handlers of every protocol are registered and check their switch on each call (Leaf registered only the
  protocols on at startup), which is what makes `/leaf reload` work. Player-leave cleanup always runs.
- Jade's shearable-block walk follows Jade's own 26.3 loot model (one condition holder per pool and entry,
  `HolderSet` terms and nested tables). Access transformers: `Armadillo.scuteTime`,
  `Tadpole.getTicksLeftUntilAdult()`, `LootTable.pools`, `LootPool.entries`, `LootPool.condition`,
  `CompositeEntryBase.children`, `LootPoolEntryContainer.condition`, `NestedLootTable.value`,
  `CompositeLootItemCondition.terms`.
- Jade data requests run on the main thread through the server's task queue instead of Leaves' internal plugin.

Not included: Syncmatica (Leaf still has it as a TODO for 26.3) and ChatImage (Leaf dropped it in 1.21.8); their
config keys stay but do nothing. "AppleCore" has no modern server protocol; AppleSkin is its current equivalent.

**Code:** `org.leavesmc.leaves.protocol` (`core`, `jade`, `AppleSkinProtocol`, `AsteorBarProtocol`,
`XaeroMapProtocol`). **Tests:** compile and checkstyle only; not yet tried with the client mods.

## 0114: secure seed fixes and vanilla worldgen randoms

Secure seed (Matter, by plasmoapp, via Leaf; in 0068) places ores, structures and slime chunks from a 1024-bit
feature seed instead of the 64-bit world seed. It stays **off by default** (`misc.secure-seed.enabled` in
`config/leaf-global.yml`), since turning it on changes where new chunks place them. With it off, this patch changes
nothing about it. The fixes come from Leaf's unmerged `fix/secure-seed` branch
([Winds-Studio/Leaf@f634d32d](https://github.com/Winds-Studio/Leaf/commit/f634d32d69ba1d492ce1ed8d26ddb4a3d6d9d215)),
except those marked FastPaper:

- 64-bit reads aligned to a word returned 0, and reads across two words dropped or mixed up bits.
- Mineshafts, buried treasure and pillager outposts still used the 64-bit seed for their placement chance.
- The feature seed was one global array shared by every world. It is now set per thread from the world being
  generated, so worlds made by plugins use the feature seed saved with them.
- Dimensions were told apart by their position in the world list. They now have fixed ids (custom ones by name).
- Slime chunk checks used whichever dimension the thread had last worked on.
- `/seed` shows the feature seed of the world it is run in.
- `/leaf reload` no longer flips the switch on a running server; it needs a restart.
- FastPaper: async locate sets the seed and dimension on its own threads, so `/locate`, eyes of ender and dolphins
  find what the world generates.
- FastPaper: ocean monuments, which are rebuilt from the seed when a chunk loads, use the secure random they were
  generated with.

**Worlds that already ran with secure seed on** place structures and ores differently in chunks generated from
now on. Existing chunks are not touched. The feature seed is saved in each world's `world_gen_settings.dat`. Starting
the server with secure seed off drops it from that file, and turning it on again picks a new one; note the seed from
`/seed` first.

Faster random generator: trial chamber room choices, structure block replacements and structure block palettes used
the gameplay random, so they did not match the vanilla seed although `enable-for-worldgen` was off. They now use
`RandomSource.createForWorldgen`, which follows that switch. Only chunks generated from now on change; a
structure that was half generated before the update can show the old block pattern in one part and the vanilla
pattern in the rest.

Not ported: the branch's terrain secure seed (experimental, unfinished upstream).

**Tests:** `SecureSeedTest` (unit) and `secure_seed_locate` (GameTest, needs `-PgameTestSecureSeed=true`).

## 0115: grown ghastlings keep no baby steering

A vanilla bug fix. A ghastling flies by setting its movement inputs (`yya` for up and down); a happy ghast pushes its
motion directly and never touches them. `yya` does not decay, so a ghastling that grew up while flying kept its last
climb or dive input: the happy ghast was pushed up or down constantly, until it was unloaded or stood still for a
player. The inputs are now cleared when it grows up. Happy ghasts already stuck this way recover when their chunk
reloads. No switch (a correctness fix).

**Tests:** `ghastling_drops_baby_steering` (fails without the fix), `ghastling_grows_in_air`,
`ghastling_grows_on_ground`, `ghastling_growth_client_and_save`.

## 0116-0117: Paper's map patches (Paper `ver/26.3`)

Paper's own feature patches 0036 (rework map holder tracking) and 0037 (unload unused map data), kept at the end of
the series so the FastPaper numbers stay valid.

FastPaper adaptation: Paper drops a carried map that was not ticked during the tick. With Leaf's
`only-tick-items-in-hand` (on by default) maps outside the hands are not ticked, so their player marker would vanish
and the whole map would be sent again each time it is held. Players who carry a map they have held now keep all
their maps up to date from the inventory in that mode.

**Tests:** `carried_map_stays_held` (hand-only ticking on and off).

## 0118: visibility anti-xray (FastPaper, off by default)

The server no longer sends a player blocks below the surface that this player cannot see. Ores, but also caves,
structures, chests and bases, arrive as plain stone (deepslate below y 0, netherrack in the Nether, end stone in the
End) and turn into the real blocks when they come into sight. An x-ray resource pack or a freecam then shows solid
stone. Paper's own anti-xray (`paper-world-defaults.yml`) replaces or adds ores but still sends every cave and base.

What the server does in the world stays the same; only what is sent changes. With the switch off, each hook is one
check of a static boolean.

### What is hidden

- **Blocks:** every cell that is not on the surface, not in sight and not already revealed. A section with nothing
  revealed is sent as one block type, so neither its palette nor its block count tells what is in it.
- **Block entities, block events and block-breaking progress** at hidden cells.
- **Light** of sections with nothing revealed in them or in the section above or below.
- **Entities** in hidden places (`hide-entities`). Never hidden from a player: themself, their vehicle and passengers,
  and an entity they are leashed to.

What is always sent as it is:

- **The surface:** each cell at or above the lowest ground of the 3x3 columns around it, where ground is the highest
  opaque block that is not a leaf. That covers terrain, trees and the walls and roofs of houses. The inside of a
  house counts as hidden until a player can see in.
- **Everything, for spectators** and for players with `fastpaper.antixray.bypass` (with `use-permission` on).

### Switches

Under `misc.visibility-anti-xray` in `config/leaf-global.yml`. A change to `enabled`,
`disabled-worlds`, `threads` or `valuables` needs a restart:

| Key | Default | What it does |
|---|---|---|
| `enabled` | `false` | Turns the feature on |
| `disabled-worlds` | `[]` | Worlds where everything is sent, by name or dimension key (`minecraft:the_end`) |
| `use-permission` | `false` | Players with `fastpaper.antixray.bypass` (operators by default) get everything |
| `hide-entities` | `true` | Also hides entities in places the player cannot see |
| `eye-margin` | `4` | Blocks around the eye that one calculation covers (2 to 16); a new one runs once the eye moved half of it |
| `max-sweep-radius` | `12` | Chunks around the player within which places below the surface are shown (3 to 32) |
| `update-interval-ticks` | `2` | Least ticks between two calculations for one player (1 to 20) |
| `rehide-after-seconds` | `30` | A section out of sight this long is hidden again; 0 or less keeps it shown |
| `threads` | `2` | Most worker threads for the calculation. At most a third of the CPUs is used, and at least one thread |
| `valuables` | ores, containers, spawners, ... | Blocks that also need an exact line of sight (see below); `*` stands for any text |

### Why a player never runs into a block that is not there

A hidden cell is only harmless while the player cannot see it, so the calculation may show too much but never too
little. It starts in a box around the eye and spreads from open cell to neighbouring open cell, always away from the
box. A straight line only ever moves one way on each axis, and the cells it crosses share faces, so every line of
sight from any eye position in the box is one of these paths. The result is every cell reached plus its neighbours: all
that can be seen, and some cells round corners that cannot. The rest of the design keeps that direction:

- Only blocks that fill their whole cell and cannot be seen through stop the spread. Glass, leaves, water, slabs,
  stairs and doors count as open.
- The calculation runs on worker threads, and the box is stretched along the player's movement, so the result is
  there before the player is. A teleport calculates at once, in the same tick.
- Revealed blocks stay revealed, with normal updates, until their section was out of sight for
  `rehide-after-seconds`.

Showing cells round a corner would give away ores there. `valuables` therefore also need a line from the eye to one of
nine points on a face of the block, or to be within 4 blocks. Until then they are sent as stone.

### Cost

One calculation runs on a worker thread, for one player, when they moved or something near them changed. Measured
outside the server on a 384 block high test world, median and 95th percentile:

| World | Radius 10 | Radius 32 |
|---|---|---|
| Caves, eye in a cave | 2.2 / 2.9 ms | 77 / 129 ms |
| Caves, eye on the surface | 3.5 / 4.3 ms | 81 / 123 ms |
| No caves | 1.5 / 2.0 ms | 19 / 23 ms |

That is why `max-sweep-radius` stops at 12 by default. Sweeps after a teleport or a change close by run on the tick
thread with a radius of 3 chunks. Main-thread time and memory with many players are not measured yet.

The client gets less data: 329 chunks of normal terrain took 233 KB on the network instead of 1,185 KB
(`visibility-check -Mode stats`, one run each).

Chunk packets are built per player while the feature is on, because each player is shown something else.

The work is spread out, so that it does not hold up a player's other packets or the tick:

- **Packets:** sections within 16 blocks of the eye are shown at once. The rest follows closest first, about 72 KB per
  tick before compression, and the light of a chunk is sent once, after its blocks. The far parts of a very large cave
  take about 4 seconds to fill in. Teleporting into one sent a bot 594 KB in its busiest second instead of 1,631 KB.
  `-Dfastpaper.visibilityPacketLimit=false` removes the limits per tick.
- **Reading chunks:** chunks within 4 of a player are read at once, the others closest first for about 2 ms per tick
  and level. Teleporting to 841 loaded chunks that were not read yet took 61 to 76 ms in one tick, and now takes 2.5 to
  3.7 ms. `-Dfastpaper.visibilityReadMicros` sets the time in microseconds; 0 reads all of them at once.
- **Workers:** they use at most a third of the CPUs, since Linux gives them the same priority as the tick thread. A
  calculation shares the masks that did not change with the one before it: 232 KB of new memory instead of 1,298 KB on
  the surface of a world with caves (median, radius 12).

### Known limits

- Ores and other valuables visible through a gap so narrow that none of the nine points is in line can stay stone until
  the player moves. Other blocks have no such limit.
- A cave further away than `max-sweep-radius` chunks looks closed, even with a clear view of it.
- Cells near a revealed cave wall, and open cells just round a corner, are sent before they are in sight.
- A player who has seen a place still has its blocks until the section is hidden again or the chunk unloads. A
  modified client can remember them for longer.
- Sounds and explosions are not filtered and can still give away that something happens at a hidden place. Particles
  there are dropped.
- Biomes are sent as they are, so a modified client can find a deep dark or lush caves, though not their blocks.
- Light is sent for a section with revealed blocks and the ones above and below it, so a modified client can spot a
  hidden light source there.
- A client mod that draws a map of caves only gets the caves its player has seen.
- A plugin's fake block (`sendBlockChange`) passes the filter. A plugin that sends the real block at a hidden position
  through its own packets shows it.
- It takes the place of Paper's anti-xray, which should be off in worlds that use this.

**Code:** `io.papermc.paper.fastpaper.visibility`, config `VisibilityAntiXray`. **Tests:** unit tests of the
calculation in the same package, and the network test `gametests/bots/visibility-check`.

## 0119-0120: cheaper fluid and village searches (FastPaper)

Found in a spark profile of a quiet server (1 player, 458 entities, about 2 ms per tick), where flowing fluids took 10%
of the main thread, 7.3% of it in the search for the nearest drop.

| Patch | What | Switch (`-D`) | Measured |
|---|---|---|---|
| 0119 | Flowing water and lava look up to 4 blocks around for the nearest drop. The search checks each block once instead of once per direction it is reached from, and stops when a direction can no longer beat the best one | `fastpaper.fluidSlopeSearch` | One spread is 1.2 to 1.8x faster: 14.0 to 7.6 us on an open floor, 6.9 to 5.9 us between many walls |
| 0120 | `MoveThroughVillageGoal` (zombies) picks random spots and only uses those in a village. It checks that before the water and path type checks | `fastpaper.villageCheckFirst` | One search with no village in reach is 3.4x faster: 1.84 to 0.55 us |

The figures are from `bench_fluid_village_search` (one run, median of 8 rounds). The effect on a real server is not
measured yet.

**Why the result is the same**

- **0119:** the first time the search reaches a block is over its shortest path. The only direction it leaves out from
  there leads back to a block it already checked, so reaching the block again finds nothing new. A direction further from
  a drop than the best one so far was never used.
- **0120:** a spot outside a village has the lowest possible weight and is never picked. The random rolls are the same.
  The path type check can load a chunk next to the spot; that no longer happens for a spot outside a village.

Both are also in `config/fastpaper-global.yml` as `optimizations.fluid-slope-search` and
`optimizations.village-check-first`.

**Tests:** `fluid_slope_differential` (800 spreads of water and lava over random walls, stairs, slabs, fluids and holes,
switch on and off), `village_spot_differential` (600 searches with the same random seed, switch on and off). A planted
bug in each is caught. Shadow verify covers 0119.

## 0121 and plugin loading: faster startup with many plugins (FastPaper)

Only server startup is affected. `/bukkit:reload` and plugins loaded at runtime enable one by one on the main thread.

| Key in `config/fastpaper-global.yml` | What | Switch (`-D`) |
|---|---|---|
| `plugins.async.try-all` | Enables plugins on several threads. **Changes the order in which unrelated plugins enable** | `fastpaper.plugins.async.tryAll` |
| `plugins.async.sync-plugins` | Plugins that always enable on the main thread | `fastpaper.plugins.async.syncPlugins` |
| `plugins.async.threads` | Threads for it; 0 = cores - 1, at most 8 | `fastpaper.plugins.async.threads` |
| `plugins.parallel-prepare` | Opens plugin jars and resolves `libraries:` on several threads, while the server boots | `fastpaper.plugins.parallelPrepare` |
| `plugins.class-cache` | Keeps the converted classes of Bukkit plugins in `cache/fastpaper-plugins` | `fastpaper.plugins.classCache` |
| `plugins.timings` | Logs the slowest plugins after startup | `fastpaper.plugins.timings` |

### How async enabling works

Plugins are still created and `onLoad` still runs on the main thread, in load order. For `onEnable`:

- **Dependencies:** a plugin starts once every plugin it depends on (`depend`, `softdepend`, `loadbefore` and the Paper
  plugin equivalents) is enabled.
- **Main thread API:** there is one server lock. A plugin takes it at its first call that needs the main thread
  (`isPrimaryThread`, sync events, worlds, recipes, scoreboards, services, the command map) and keeps it until it is
  enabled, so these plugins take turns.
- **Undeclared dependencies:** `getPlugin("X")` waits for X if X comes earlier in load order. `getPlugins()` and service
  lookups wait for all earlier plugins.
- **Listeners** of equal priority are put back in load order afterwards.
- **Worlds** created in `onEnable` belong to the main thread (patch 0121).

### What can differ

- Log lines, `PluginEnableEvent` and scheduler tasks follow the order in which plugins finish.
- Commands and permissions in `plugin.yml` are registered before the first `onEnable`, so they win over a command of the
  same name that an earlier plugin registers from code.
- Services of equal priority are ranked by which was registered first.
- A plugin can break if it remembers the thread `onEnable` runs on as the main thread, changes server internals without
  any main thread check, or uses another plugin's static fields without declaring or looking it up. List it in
  `sync-plugins`.
- A wait that never ends is given up after 2 minutes with a warning that names the plugins.

### Class cache

A cache file is used only if the jar, the plugin's name and api-version, the server build, the Java version and the active
compatibilities are the same; otherwise it is replaced. Signed jars and Paper plugins are not cached. Deleting the folder
is safe.

### Measured

Only with the 43 test plugins of `gametests/plugins`, several of which sleep in `onEnable`: enabling took 2.5 to 3.9 s
instead of 8.2 to 12.1 s. The gain on real servers, and that of the class cache, is not measured.

**Tests:** `gametests/plugins/plugin-loading-check` (async and serial starts must give the same results),
`PluginEnableSchedulerTest`, `PluginPrepareTest`, `PluginClassCacheFileTest`.

## 0122, chunk workers and /pregen: faster chunk generation (FastPaper)

Patch 0122 and plain source in `io.papermc.paper.fastpaper.{worldgen,feature,compression}`, `MoonriseCommon` and
`io.papermc.paper.fastpaper.pregen`. The generated chunks are the same; the order of a section's palette entries can
differ.

| What | Switch (`-D`) |
|---|---|
| Below the preliminary surface, surface rules are resolved once per layer, and deepslate is written 16 blocks at a time. Not in the Nether, near possible sulfur caves, or where the fast surface walk is skipped | `fastpaper.surfaceDeepLayers` |
| Ore vein richness is only sampled in chunks that read it | `fastpaper.oreVeinLazyRichness` |
| A block well inside one aquifer cell answers for the blocks below it | `fastpaper.aquiferColumnRun` |
| Interpolated density steps four columns side by side | `fastpaper.interpolateColumns` |
| Ore blobs look up the section once per row, stop a row at the sphere's edge and test the surface height per chunk | `fastpaper.oreFastPlace` |
| A feature's biome filter skips the lookup when every biome in the 3x3 chunks has the feature | `fastpaper.biomeFilterSkip` |
| Feature indices per biome and structures per step are built once per generator | `fastpaper.featureIndexCache` |
| Glow lichen and sculk veins (also live sculk) loop over directions instead of building streams | `fastpaper.multifaceLoops` |
| Section block states and biomes are saved without their codecs; stock servers read the same data | `fastpaper.directSectionNbt` |
| Each thread reuses the buffer that collects a chunk before compression | `fastpaper.deflateBufferReuse` |
| Light checks at chunk edges skip blocks that cannot receive light | `fastpaper.lightEdgeShortcut` |
| Light sources of a new chunk are found by palette index | `fastpaper.lightSourceScan` |
| The visibility anti-xray reads a chunk once a player comes near. An unread chunk counts as opaque, so nothing hidden is shown | `fastpaper.lazyVisibilityMasks` |
| The biome tree is searched once per quart column, and depth is applied to the winners of each depth range | `fastpaper.climateColumns` |
| The noise fill turns 16 densities into a mask, writes the solid blocks from it and asks the aquifer only about the others | `fastpaper.fillColumns` |
| Each aquifer anchor's 12 locations are decoded once per chunk | `fastpaper.aquiferAnchorTable` |
| Direct surface writes do not take the block container's lock | `fastpaper.surfaceUnlockedWrites` |
| Heightmaps of a generating chunk are primed from section storage, a row at a time | `fastpaper.fastHeightmapPriming` |
| Generation regions build their environment attributes only when something asks for them | `fastpaper.lazyRegionAttributes` |
| Loading a section counts storage words that hold one block state in one step | `fastpaper.uniformBlockCounts` |
| Scheduling a generation step looks up each neighbour's holder once instead of twice | `fastpaper.scheduleNeighbourReuse` (`-D` only) |

All but the last are also in `config/fastpaper-global.yml` under `optimizations.*`, and all are on by default.

### Adaptive chunk workers

The default worker count has to be safe on a busy server, so it leaves cores idle on a quiet one: with the default
parallel ticking and pathfinding pools, a 4-core host gets one worker. That count is the floor. While chunk tasks wait
and ticks use under 40% of their time, one worker is added every 3 seconds, up to 2 on 2-3 cores, cores - 1 on 4-8
cores, and half the cores (7 to 16) above. When the last 20 ticks average 60% or more, the extra workers are removed and
none are added for 30 seconds. A container's CPU limit shows up as longer ticks too. Ignored when
`chunk-system.worker-threads` or `-D<brand>.WorkerThreadCount` is set.

**Switch:** `optimizations.adaptive-chunk-workers` (`-Dfastpaper.adaptiveChunkWorkers`, default on).

### /pregen

`/pregen start (<world>) (<center x> <center z>) <radius> (square|circle (<inner radius>))` generates chunks in advance.
Radii are in blocks, and nothing closer to the center than the inner radius is generated, so
`/pregen start minecraft:war 0 0 13000 square 11000` makes a ring. `pause`, `resume`, `cancel`, `status` and `speed`
control it (permission `fastpaper.command.pregen`).

Cells of 4x4 regions are visited in a spiral from the center. Complete chunks are recognized from their region file without loading
them. The task slows down above `pregen.max-mspt` and pauses by itself when disk space or heap runs low. On hosts with a
disk quota set `pregen.max-server-folder-gb`, because the server cannot see the quota. Progress is kept in
`fastpaper-pregen.properties` in the world's dimension folder, and a cell only counts as finished once its chunks are
complete on disk. Chunks that fail three times are logged and skipped. **Settings:** `pregen.*` in
`config/fastpaper-global.yml`.

| While a task runs | Switch |
|---|---|
| Chunk workers may use every core while ticks are short, one more per quiet second | `pregen.extra-workers` |
| The last two rows stay loaded, so the unfinished chunks ahead of them are not saved and read back | `pregen.keep-front-loaded` |
| Chunks that only hold structure starts and biomes are not saved when they unload; they are generated again if needed | `pregen.drop-early-chunks` |

### Measured

Ryzen 7 7800X3D, `gametests\tools\pregen-bench.bat`, one run each of 25 to 30 s, chunks/s:

| Setup | Chunky | `/pregen` |
|---|---|---|
| All 16 threads, adaptive workers (12 to 16 s runs) | 554 | 534 |
| 4 threads, 1 worker, switches off | 89 | |
| 4 threads, 1 worker | 107 | 96 |
| 4 threads, 3 workers | 210 | 206 |

The table is from before the `climateColumns`, `fillColumns`, `aquiferAnchorTable`, `surfaceUnlockedWrites`,
`fastHeightmapPriming`, `lazyRegionAttributes` and `uniformBlockCounts` switches and the `/pregen` settings above. With
them, on a test server with 5 cores and 8 GB (radius 1500, about 35,000 chunks, three runs each unless noted):

| Build | Chunky | `/pregen` |
|---|---|---|
| Without them (one run) | 729 | 700 |
| With them | 777, 777, 794 | 822, 803, 842 |

`/pregen` leads by about 5% on that server, using about 5 cores where Chunky uses 4 to 4.7: it may use every core while
ticks are short. The time ends with the last generated chunk, before the last saves are on disk.

**Tests:** all 126 GameTests, also with `-Dfastpaper.verify=true` (235 million checks, 0 mismatches). The FEATURES step
depends on the order neighbours are decorated in, so two runs of the same build differ too: three worlds with the
switches off and three with them on had no chunk that differed consistently between the two groups
(`gametests/tools/compare-worlds.py`). Four worlds without the later switches and five with them had no block that
differed consistently in 342 chunks
(`gametests/tools/compare-worlds.py`). Unit tests: `AdaptiveChunkWorkersTest`, `PregenAreaTest`, `FastPaperSectionNbtTest`.
## 0123-0125: fixes from Leaf, Paper and Purpur (December 2026)

Correctness fixes, so they have no switch of their own. Taken from Leaf's `ver/26.3` up to
[4bc9de2](https://github.com/Winds-Studio/Leaf/commit/4bc9de2ce7ac4d22ad3fabb4ce5086e01f75a3b7), Paper's `main` (26.4;
Paper's `ver/26.3` had nothing new) and Purpur. Each Paper fix was checked against the 26.3 code first; fixes for bugs
that only exist in 26.4 are left out.

### 0123: hoppers and sleeping block entities (Leaf 6857ebc04)

Fixes for `performance.sleeping-block-entity` (on by default) and Leaf's `VanillaHopper` option: when a sleeping hopper
wakes, how long it waits after waking, and how it notices changed containers and item stacks.

FastPaper adaptation: Leaf keeps the hopper event flags per world for its parallel world ticking. FastPaper ticks worlds
one after another, so they stay static.

### 0124: Paper fixes backported from 26.4

| Paper commit | What it fixes |
|---|---|
| 65b51ad96f | A keepalive answer that arrives out of order no longer disconnects the player |
| 2f41c8a759 | The join position is set before the client can confirm it |
| 7996df60fb | Advancement progress is saved before a resource reload, also when a plugin starts it |
| c938907c37 | The team for disabled player collisions is found and cleaned up again |
| cbf1c8da33 | Creative players pick up items with a full inventory; a full inventory leaves the pickup delay alone |
| a46bd21868, b97ccca36a | Dragging into an armor slot equips the item; one slot packet less per click on one-item slots |
| 6b6aef7d64 | Traders react to shift-clicked trades |
| e8db5ee90e | Furnaces, campfires and brewing stands only reuse the last recipe for the same input |
| 0a3e6e2808 | A dispenser keeps its item when equipping it fails |
| 497c793c47 | Command blocks with output tracking off send no feedback |
| b83d26a321 | Sleep status updates when the last sleeper gets up. Ignored and AFK players only count while someone is in bed |
| 5233cf9707 | Burning TNT can leave fire behind. `TNTPrimeEvent` fires while the TNT is still there, before the spread event |
| a3d95154ad | Effect clouds shrink while choosing targets, as in vanilla, so the event can list fewer entities |
| 12446aede8 | Bells can reveal raiders again without a 60-tick wait |
| 7ea3901786 | Villager and piglin "pick one at random" behaviours are really shuffled |
| d949c6dc34 | Zombie villagers show their real profession (MC-302467) |
| 9c0805a8b6 | Villager maps respect `skip_existing_chunks` |
| 0b1dd40cee | `Block#breakNaturally` plays the break sound |
| 9f4248b5f7 | `BlockDispenseEvent#setItem(null)` throws an `IllegalArgumentException` |
| 5ec64b32fb | An `auto-save-interval` of 0 or less turns chunk autosave off |
| e19204b11f | Entity chunks without saved data can unload. With automatic send distance, players get their own view distance (at least 2), not one chunk more |
| a9c57203d7 | A crash right after startup is reported without a second error hiding it |

### 0125: Leaf and Purpur

| Commit | What it fixes |
|---|---|
| Leaf 40028851f | With DAB, new mobs think at full rate until their distance is known; `max-tick-freq: 0` no longer divides by zero |
| Leaf adf173479 | Piercing arrows hit entities in the order the arrow reaches them. **Differs from vanilla**, which sorts by the entities' positions |
| Purpur 97ae672b | Teleport-if-outside-border uses the real respawn world and a safe spot. The teleport cause is `PLUGIN` |
| Purpur 4e3cd597 | With custom day or night lengths, clients get the clock speed when it changes, and the sky clock every 4 ticks instead of every tick |

## 0126: command trees built safely off the main thread (FastPaper)

Paper collects the commands sent to a player on another thread. A plugin that registered commands at that moment, for
example one loaded by PlugManX, could make it fail with a `ConcurrentModificationException`, and the player did not get
the new command list. A correctness fix, so it has no switch.

- Nodes are matched by identity. Their hash code covers everything below them, and `/execute ... run` redirects to the
  root, so matching by content read every command of the server.
- Children are read from a copy taken under a lock (`CommandNode#childrenSnapshot`).
- When a command redirects to one that was replaced, its children are converted like any others. **Differs from Paper**,
  which sends them all: players no longer see subcommands they have no permission for there.

**Tests:** unit test `UsableCommandsTest`, which builds the tree while another thread registers and removes commands. With
the old lookup it fails with the same exception.

## How the changes are tested

- **GameTests inside a real Paper server** (`./gradlew :paper-server:runGameTests`): behaviour tests
  written and passed on unmodified Paper before each change (selectors, villagers claiming beds and
  jobs, piglins, sleeping, ...), plus side-by-side tests that run the old and new code on the same
  data and require identical results. Fake players join through the real network path where a player
  is involved.
- **Every change is run three ways:** all switches off (plain Paper behaviour), all on, and with shadow
  verify. Paper's own unit tests run too.
- **Planted bugs:** for each change a deliberate bug was introduced once to prove the tests catch it.
- **Network bot tests** (`gametests/bots`): two bots join a real test server and type a scripted set
  of commands with many selectors; the replies with all changes on and all off must be identical (they
  are: 266 selector counts and 1,291 execution-order lines).

Details: `gametests/README.md`, `docs/fastpaper-perf-candidates.md`.
