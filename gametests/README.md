# FastPaper gameplay-parity tests

Rule 1 for every change to this fork: gameplay stays identical. These tests pin
vanilla behaviour down so an optimisation that changes it fails the build.

```
./gradlew :paper-server:runGameTests                      # all tests (selector *:*)
./gradlew :paper-server:runGameTests -PgameTests=fastpaper:hopper*
./gradlew :paper-server:runGameTests -PgameTestKeepWorld=true
./gradlew :paper-server:runGameTests -PgameTestJvmArgs="-Dfastpaper.nbtKeyFilter=false"   # suite with a change switched off
./gradlew :paper-server:runGameTests -PgameTestJvmArgs=-Dfastpaper.verify=true          # shadow verify (see below)
./gradlew :paper-server:runGameTests -PgameTestJvmArgs="-Dfastpaper.asyncEntities=true -Dfastpaper.asyncEntities.minParallel=1"   # parallel entity ticking (patch 0045)
./gradlew :paper-server:runGameTests -PgameTestShippedDefaults=true                  # every optimisation at its shipped default
./gradlew :paper-server:runGameTests -PgameTests=fastpaper:secure_seed* -PgameTestSecureSeed=true   # secure seed and structures on
./gradlew :paper-server:runGameTests -PgameTests=fastpaper:hopper* -PgameTestSleepingBlockEntity=false # the ticks hoppers have when they never sleep
```

The server ships with every optimisation on, including the ones that change tick order, timing or gameplay.
The suite compares against vanilla, so by default the task pins those to vanilla: `fastpaper.asyncEntities`,
`fastpaper.asyncPathfinding` and `fastpaper.asyncLocate` are passed as `false` (unless `-PgameTestJvmArgs` names
them), and `config/leaf-global.yml` is written with Leaf's gameplay-changing options off (DAB, faster RNG,
throttled and async mob spawning, skip-inactive `execute`, hand-only item ticking, and the other keys listed in
the task). The parallel tracker and the gameplay-identical Leaf options stay on. The settings files
(`fastpaper-global.yml`, `leaf-global.yml`, `gale-*.yml`) are deleted before each run, so every run starts from
the defaults. `-PgameTestShippedDefaults=true` skips the pinning.

The task boots a real Paper server (full CraftBukkit) from the dev classpath in
`paper-server/build/gametest/run`, on a fresh flat world, with every datapack in
`gametests/packs/` copied into `world/datapacks`. Tests run at x=z=100000 using
vanilla's GameTest framework. Results go to `paper-server/build/gametest/report.xml`
(JUnit style) and `result.txt`; the task fails if any required test fails.

Vanilla's headless `net.minecraft.gametest.Main` can't start under Paper (null
Paper services), which is why this runs inside a normal server.
The runner is `paper-server/src/main/java/io/papermc/paper/fastpaper/gametest/FastPaperGameTests.java`.
It does nothing unless `-Dfastpaper.gametest` is set.

## Network bot tests (`gametests/bots`)

Selectors checked end to end over the real network, the way players and command blocks use them:

```
./gradlew createPaperclipJar
cp paper-server/build/libs/paper-paperclip-*.jar run-bots/fastpaper.jar   # run-bots/ is git-ignored
cd gametests/bots && npm install && node compare.mjs
```

`run-bots/` needs `plugins/ViaVersion.jar` and `plugins/ViaBackwards.jar` (5.12.3+, Modrinth): the bots
are raw `minecraft-protocol` clients connecting as 1.21.11 (the bot library has no 26.3 support yet).
Via only translates packets; commands and selectors run server-side unchanged.

`selector-bots.mjs <mode> [-D flags]` starts a fresh server (flat world in the `the_void` biome, so no
mob spawns while chunks generate and every run creates identical entities with identical ids), joins
`Tester` (op) and `Other`, and plays a scripted scenario: 64 uniquely named entities (pig, cow, zombie,
armor stand, villager, marker, sheep, item), tags/scores/teams/inventories, then four rounds of
mutations (tag add/remove with `limit=`, `data merge`, kills, scoreboard resets, new summons), each
followed by 53 counting selectors (`execute if entity`) and 17 order selectors
(`execute as <sel> run tellraw` prints each entity's name in execution order). Every reply is flattened
to text/translation keys (hover/click data with UUIDs dropped) into `run-bots/transcript-<mode>.txt`.

`compare.mjs` runs it with every FastPaper switch on and with all off and requires identical transcripts.
2026-11-20: identical (1798 lines: 266 counts, 1291 order lines). A planted order bug in the type index
(buckets sorted by entity id) changed 97 lines, so the comparison does catch selector differences.

Bot gotchas: mineflayer's movement/teleport replies got the bots kicked ("Invalid move player
packet") through the version translation, hence raw clients that only confirm teleports, acknowledge
chunk batches and send chat commands. Animals spawned during chunk generation made two runs create
different entities, so different entity ids and a different `limit=` pick; the void biome fixes that.

### Visibility anti-xray (`visibility-check`)

Joins a real server as a client and checks what `misc.visibility-anti-xray` sends it:

```powershell
gametests\bots\visibility-check.bat                          # scenes, with the newest deploy\*-server.jar
gametests\bots\visibility-check.bat -FeatureOff              # same scenes, everything must be real: tests the test
gametests\bots\visibility-check.bat -Mode walk -Sites 20     # fly through caves and count ghost blocks
gametests\bots\visibility-check.bat -Mode stats              # bytes of chunk data; again with -FeatureOff to compare
node gametests\bots\visibility-selftest.mjs                  # decoders and rules, no server needed
```

The script starts the jar on 127.0.0.1 in `paper-server/build/visibility-check` (2 GB heap; `-Jar`, `-Port`,
`-Memory`, `-WorkDir` change that) and always stops it. The exit code is 0 for passed, 1 for a failed check and 2 when
the test could not run. The server's output is in `server.log` in that folder.

- The client (`visibility-protocol.mjs`) speaks 26.3 itself and needs no npm packages or Via plugins: translating to an
  older version would rewrite the chunk data under test. Its packet ids are positions in `GameProtocols`; the self-test
  compares them with the patched sources, so run it first after a Minecraft update.
- `scenes` builds ores, sealed rooms, a tunnel with a corner, a cave, a tree and a house in a flat world over RCON and
  records every block itself. That record is the truth. State ids are learned by placing each block in the open.
- After each step every loaded cell must be the real block or the replacement, the surface must be real, and every
  cell that 8000 rays from the eye reach must be real. Chunk packets must not list hidden blocks in a palette, count,
  block entity or light array.
- `walk` has no such record, so a datapack function asks the server which cells around the player are open. A ghost
  block is an open cell in sight that is still the replacement once the client has settled. "Late" cells are the same
  while moving; they are reported, not failed.
- The test server hides again after 5 seconds (`-RehideSeconds`) instead of the default 30.

## Shadow verify

`-Dfastpaper.verify=true` makes optimisations that support it (so far the flattened brain loop) run the
original code authoritatively and walk the fast path in lockstep, reporting any difference through
`io.papermc.paper.fastpaper.FastPaperVerify`. The runner prints `shadow verify: N checks, M mismatches` and
fails the run if M > 0. Some bugs are invisible to behaviour tests (a planted "activity gate always
true" passed every behaviour test) but not to verify, so a release needs a verify run too.

## Fake players

`FastPaperFakePlayer` joins a fake player through the normal join path (`PlayerList#placeNewPlayer`,
join event, permissions) on an in-memory netty channel. `command("...")` writes a real
`ServerboundChatCommandPacket` into that channel, so the command goes through the same route as a
typed one (packet listener, `PlayerCommandPreprocessEvent`, permission checks, `@s`/`@p` from the
player). `drainChat()` returns the messages the server sent back. Use it for anything a player would
do in real gameplay; always `FastPaperFakePlayer.leaveAll(helper)` in a `finally` block (cleanup is per
test, because tests in a batch run side by side).

```java
FastPaperFakePlayer op = FastPaperFakePlayer.join(helper, "FastPaperOp", new BlockPos(2, 1, 2), true);   // op
FastPaperFakePlayer guest = FastPaperFakePlayer.join(helper, "FastPaperGuest", new BlockPos(6, 1, 6), false);
helper.runAfterDelay(1, () -> {
    try {
        guest.command("tag @s add x");          // refused: guest is not an op
        op.command("tag @p add nearest");       // @p resolved from the op's own position
    } finally {
        FastPaperFakePlayer.leaveAll(helper);
    }
});
```

## Adding a test

Java function test:
1. Add a method to `FastPaperTestFunctions.java` and register it in `load(...)` as `fastpaper:<name>`.
2. Add `packs/fastpaper-parity/data/fastpaper/test_instance/<name>.json`:
   ```json
   { "type": "minecraft:function", "function": "fastpaper:<name>", "environment": "fastpaper:default",
     "structure": "fastpaper:platform", "max_ticks": 100, "setup_ticks": 0, "required": true }
   ```
   `fastpaper:platform` is 9x6x9 with a stone floor at relative y=0. For a different size:
   `python gametests/tools/make_platform.py packs/fastpaper-parity/data/fastpaper/structure/<name>.nbt X Y Z`.

Block-based test (build it in game): in `./gradlew :paper-server:runDevServer`, use
`/test create fastpaper:<name>`, build the setup inside the box with test blocks
(start / log / accept / fail), `/test export`, then copy the exported `.nbt` into
`packs/fastpaper-parity/data/fastpaper/structure/` and give its test instance
`"type": "minecraft:block_based"`.

`fastpaper:default` freezes time at midnight (`clock_time` 18000), clears the weather and
disables mob spawning, so results don't depend on the clock. Midnight matters: in a
daytime world an unhelmeted zombie catches fire on a random roll each tick, which
made a Health check fail about 1 run in 13. Write every test against the unmodified code first: it has
to pass before your change and after it.

Gotchas found while building this:
- `helper.setBlock(pos, Blocks.REDSTONE_WIRE)` places an unconnected "dot" that
  powers nothing sideways; start from the cross state (see `redstone_dust_lights_lamp`).
- 26.x structure NBT palettes use `id`, not `Name`.
- 26.3 entity types live in `EntityTypes`, not `EntityType`.
- 26.3 inline predicates: `{type:"minecraft:entity_properties",entity:"this",predicate:{nbt:{...}}}`
  (`type`, not `condition`; entity predicates are a map of sub-predicates).
- Player saves contain wall-clock fields (`bukkit.lastPlayed`, `Paper.LastSeen`) that differ
  between any two saves; mask them when comparing saves.
- Test commands print to the server log (not suppressed) so a malformed command shows up.
- Never assume which entity `limit=1` (or `execute as` order) picks: it follows the entity table's
  iteration order, which changes with every other entity in the world (other tests included). Pick
  the affected entity at runtime; check order only in a differential test.
- Selector filters run in the order written and stop at the first failure: `@e[tag=x,nbt={}]` never
  runs `nbt=` on entities without `x`, `@e[nbt={},tag=x]` does (and `nbt=` has side effects).
- For a cache that only engages on a repeated query, run the query at least twice before the
  assertion, or a planted bug will slip past (it did once).
- Paper keeps time per world: the `clock_time` test environment only works because patch 0039 makes
  it set the level's clock (before that, `fastpaper:default`/`fastpaper:day` silently did nothing).
- Villagers (any mob) far from players are kept inactive by Paper's entity activation range and
  don't walk: put a fake player near any test that needs mobs to move (see `FastPaperPoiTests`).
- Villagers only walk to a workstation in their day schedule; use `fastpaper:day` for job tests.
- `-PgameTests` takes one selector; comma lists silently match fewer tests. Run mutation checks
  against the whole suite.

## Parallel entity ticking (patch 0045)

`-Dfastpaper.asyncEntities=true` (the shipped default; the suite pins it off unless asked) ticks mobs on worker threads. That changes the order in which mobs act inside a
tick, so its tests (`FastPaperAsyncTests`, `fastpaper:async_*`) check what must hold in any order: no entity tick
throws, the entity storage stays consistent, nothing is duplicated (items, births, workstation claims), and
workers can load chunks without deadlock. Run the whole suite in this mode with `minParallel=1` (so even
small tests tick in parallel) **several times**: races are probabilistic, a single clean run proves little.
All other tests must pass in this mode too. `fastpaper:bench_async_entities` (optional) measures serial vs
parallel on 300 villagers.

## Parallel entity tracker (patch 0046)

The tracker is on by default (also in the suite, from 64 tracked entities per world).
`-Dfastpaper.asyncTracker.minParallel=1` runs it on the worker threads for every world. `fastpaper:tracker_*` check pairing, unpairing and movement packets through fake players; run them (and the
whole suite) in that mode several times. `fastpaper:bench_async_tracker` (optional) times one tracker pass.
