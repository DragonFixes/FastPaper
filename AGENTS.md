> **Note:** This file was written specifically for Claude (Claude Code), so
> some wording may not fit other agents exactly — e.g. Claude-specific tool
> names, skills, or features. Interpret those in terms of your own equivalents.
>
> The master copy of the global rules these instructions build on lives at
> `{USER HOME}/.claude/CLAUDE.md` (e.g. `C:\Users\<user>\.claude\CLAUDE.md`).
> Read it as well; rules there apply unless this file overrides them.

# FastPaper: instructions for coding agents

## What this repository is

FastPaper is a performance fork of [Paper](https://github.com/PaperMC/Paper)
(Minecraft 26.3). It is not Paper and is not supported by PaperMC. Its
performance work started from the patches by Swift-ality; the rule for
those is that gameplay stays identical (see `CHANGES.md`).

Layout (paperweight):

| Path | What |
|---|---|
| `paper-api/` | Bukkit/Paper API source |
| `paper-server/src/main/java/` | Server code owned by the fork (Paper + FastPaper, e.g. `io.papermc.paper.fastpaper`) |
| `paper-server/patches/sources/` | Per-file patches to Minecraft sources |
| `paper-server/patches/features/` | Larger feature patches (the numbered FastPaper patches) |
| `paper-server/patches/resources/` | Patches to Minecraft resources |
| `paper-server/src/minecraft/` | Generated, patched Minecraft working tree (its own git repo; created by `applyPatches`) |
| `CHANGES.md` | Every FastPaper change: what it does, its `-Dfastpaper.*` switch, measured gain |
| `docs/` | Design notes and perf candidates |
| `gametests/` | Gameplay-parity tests (datapacks, network bots, tools) |
| `scripts/` | Helper scripts (see below) |
| `fastpaper-loader/` | `fastpaperloader.jar`: standalone Gradle build (Java 8 bytecode) that downloads FastPaper from api.drak.gg and launches it; see its README |
| `deploy/` | Built server jar from `build-deploy`, loader in `deploy/loader/` (git-ignored) |

## Branches and remotes

| Name | What it is |
|---|---|
| `master` | Active FastPaper development (default branch). Originally branched from the old upstream `swift-invasive` branch. Work and commit here. |
| `dev/paper-clean` | `master` as it was before the Leaf patches were merged in. |
| `main` | Mirror of PaperMC/Paper `main`. Do not develop on it; only fast-forward it from `paper/main`. |
| remote `origin` | `git@github.com:DragonFixes/FastPaper.git`, the FastPaper repository |
| remote `paper` | `https://github.com/PaperMC/Paper`, upstream Paper |
| remote `upstream` | `git@github.com:Swift-ality/Paper.git`, the Swift-ality fork |
| `upstream/main` | The whole upstream patch series (0036 up) on top of Paper. Its history was rewritten after `master` branched, so the merge base with `master` is only a Paper commit. |
| `upstream/lab/*` | Upstream experiments (worldgen, allocation, goal selector, ...). Finished ones are squashed into `upstream/main`; the rest are unmeasured or dropped. |

Never push to `paper` or `upstream`. Push to `origin` only when the user asks.

### Pulling in Paper and upstream updates

FastPaper is on Minecraft 26.3. Paper develops 26.4.1 on `paper/main` and keeps 26.3 fixes on `paper/ver/26.3`, so
merge **`paper/ver/26.3`**; merging `paper/main` is a Minecraft version update. New Paper feature patches reuse
numbers FastPaper already has: rename them to the end of the series before `applyPatches`, so the numbers in
`CHANGES.md` stay valid. The mirror commands below apply again once FastPaper moves to the version on `paper/main`.

```powershell
git fetch --all --prune
git switch main; git merge --ff-only paper/main     # keep the mirror current
git switch master
git merge main                                       # Paper updates come through the mirror
.\gradlew.bat applyPatches                           # resolve patch conflicts, then rebuildPatches
```

Never `git merge upstream/main`: its rewritten history would replay the whole
upstream series on top of the copy `master` already has. Pull upstream work by
content instead: compare `git ls-tree upstream/main paper-server/patches/features/`
and `git show upstream/main:changes.md` with `master`, then port the wanted
patches one by one in `paper-server/src/minecraft` (patch numbers differ
between the two). Many upstream patches are re-ports of Leaf patches that
`master` already has through 0064-0068; skip those.

`scripts\sync-upstream.bat` wraps the fetch and reports drift (see below). After a
merge or port, apply patches, build, and run the game tests before committing.

## Naming

The project is **FastPaper**. Never call it Paper in user-facing text (README,
console messages, version output, changelogs). Java packages `io.papermc.*`,
the `paper-*` module names, `paper-*.yml` config files and the `paper-api`
artifact keep their names so plugins and existing servers stay compatible; do
not rename them.

## Helper scripts

Each script in `scripts/` is a `.ps1` (all logic) with a `.bat` launcher that
forwards its arguments. Run them from any directory; paths resolve from the
repository root.

| Script | What it does |
|---|---|
| `build-deploy` | Deletes `deploy\*.jar`, applies patches, runs `createPaperclipJar`, copies the jar into `deploy\` and `deploy\cache\` |
| `apply-patches` | `gradlew applyPatches` |
| `rebuild-patches` | `gradlew rebuildPatches` (after committing in `src/minecraft`); `-Fixup` runs `fixupSourcePatches` first |
| `run-server` | Runs the jar from `deploy\` in a server folder |
| `sync-upstream` | Fetches `paper` and `upstream`, reports ahead/behind, optionally merges a ref (`-NoFetch` skips the fetch; never pushes) |
| `fast-build-dirs` | Moves the generated folders (`src/minecraft` and the `build` folders) to a faster drive and leaves links; `-Undo` reverses it. The repository stays in place |
| `clean` | Removes build output (and optionally `deploy\`) |
| `build-loader` | Builds and tests `fastpaper-loader`, copies the jar to `deploy\loader\` |
| `publish-jar` | Uploads a jar to `api.drak.gg` (`POST /api/v1/software/<project>/builds`); token from `DRAKGG_API_TOKEN` (process env, else the stored user/machine value), never printed |
| `publish-server` | `publish-jar` for the server: the jar in `deploy\cache\` with the server code of HEAD, as project `fastpaper`; `-Build` runs `build-deploy` if there is none |
| `publish-loader` | `publish-jar` for the loader as project `fastpaper-loader`, labelled with the newest commit under `fastpaper-loader\`; `-Build` runs `build-loader` first |

```powershell
scripts\build-deploy.bat                 # full build into deploy\
scripts\build-deploy.bat -SkipPatches    # patches already applied
scripts\build-deploy.bat -ForcePatches   # apply the patches even when nothing changed
scripts\build-deploy.bat -Clean          # gradle clean first
scripts\build-deploy.bat -DryRun         # show what would happen

scripts\fast-build-dirs.bat -DryRun      # which folders would move to %LOCALAPPDATA%\FastPaper\build-dirs
scripts\fast-build-dirs.bat -Force
scripts\fast-build-dirs.bat -Undo

scripts\apply-patches.bat
scripts\rebuild-patches.bat
scripts\rebuild-patches.bat -Fixup                    # fold fixup commits first

scripts\run-server.bat                                   # default memory, no GUI
scripts\run-server.bat -Memory 8G -AcceptEula
scripts\run-server.bat -ServerDir C:\Servers\test -Gui

scripts\sync-upstream.bat -DryRun                        # fetch and show what would merge
scripts\sync-upstream.bat -Merge main                    # merge the Paper mirror into the current branch
scripts\sync-upstream.bat -Merge paper/main -Force       # skip the confirmation prompt

scripts\clean.bat -DryRun
scripts\clean.bat -Deploy                                # also empty deploy\

scripts\build-loader.bat                                 # build + test the loader into deploy\loader\
scripts\build-loader.bat -Version 1.1.0 -SkipTests

scripts\publish-jar.bat -DryRun                          # show jar, SHA-256 and fields
scripts\publish-jar.bat                                  # newest deploy\*-server.jar as the next 26.3 build
scripts\publish-jar.bat -Channel beta -Changes "..." -Force
scripts\publish-jar.bat -Project fastpaper-loader        # publish the loader itself

scripts\publish-server.bat -DryRun                       # what would be sent
scripts\publish-server.bat -Build -Force                 # publish the cached jar, building only if none matches
scripts\publish-loader.bat -DryRun
scripts\publish-loader.bat -Build -Force                 # build-loader (with tests), then publish
```

`build-deploy` skips `applyPatches` when the committed patches and the generated tree are exactly as the last apply left
them (`scripts\lib\PatchState.ps1`), and refuses to run beside another build of the same repository. The repository on
`D:` is on a USB hard drive, where applying patches takes many minutes, so its generated folders are links to `C:`.

Published loaders are served at
`https://api.drak.gg/v1/software/server/fastpaper/loader/latest` (302 to the newest
`fastpaper-loader` jar; route in DrakGGUtils `software.routes.ts`). Servers running the
loader pick up a new server build on their next start; the loader asks for the `stable`
channel by default, so a build published only to `beta` is not used by them. A channel includes the more stable
ones: `beta` takes the newest beta or stable build, `experimental` the newest of all three. The API matches a channel
exactly, so the loader asks for each one and compares build numbers (`Updater#fetchBuild`).

Jars over 90 MiB (or any with `-Direct`) skip the multipart upload: Cloudflare in front of api.drak.gg refuses bodies over 100 MB, so `publish-jar` reserves the build (`POST /api/v1/software/<project>/uploads`), PUTs the jar to the signed bucket URL it returns, then calls `.../complete`, where the API hashes the object before publishing. That path requires the master API key in `DRAKGG_API_TOKEN`.

Publishing needs a WAPIC API key with `panel.software.publish` in
`DRAKGG_API_TOKEN`. Never read or print it; ask the user to run the publish
with `! scripts\publish-jar.bat` when it is not set. The API lives in
`C:\Development\DrakGG\DrakGGUtils` (`apps/wapic/src/routes/software.routes.ts`).

## Release order

**ALWAYS publish to at least `experimental` after every big finish**, without being asked: a feature, a round of
optimizations, a large rename or refactor, or an important fix that is done and tested. Do not publish after every little
change (docs, small tweaks, one step of a larger task); commit those, and they go out with the next big finish.

**Publish from the jar cache; do not rebuild to publish.** `build-deploy` keeps the newest 5 jars built from committed code
in `deploy\cache\`, and `publish-server` uploads the one whose server code equals HEAD's, so the jar that was tested is the
jar that ships. Commit before building the jar to test. Commits after it that only touch docs, scripts, `gametests/` or the
loader need no new build. Build again only when `publish-server` says that no cached jar matches; that jar needs testing too.

To publish: commit, push `master` to `origin`, then run
`scripts\publish-server.bat -Channel experimental -Changes "..." -Force`. Servers on `stable` or `beta` do not pick these
builds up. Say which build number was published. If a step fails, say so; do not call the task finished.

`beta` and `stable` still need the user's request. For those, do these steps in this order, and stop at the first step
that fails.

1. **Push** `master` to `origin`, once the change is committed and tested.
2. **Use the tested jar** from `deploy\cache\`. Only if none matches the pushed commit, build one with a clean working
   tree (`scripts\build-deploy.bat`), in the repository on `D:`. That is the master copy; do not build releases from a copy elsewhere.
3. **Publish to `beta`** (`scripts\publish-server.bat -Channel beta -Changes "..."`). Always pass `-Channel`: the
   script defaults to `stable`. Servers running the loader use `stable`, so they do not pick this build up.
4. **Check the beta build on a real server**, by the user or on a test server the user asked for. Report what was
   checked.
5. **Publish to `stable`** only after the user confirms the beta build, using the same jar
   (`scripts\publish-server.bat -Channel stable -Jar <jar> -Changes "..."`). Every loader server installs it on its
   next start.

Skip `beta` only when the user explicitly asks to go straight to `stable`.

## Patch workflow

`CONTRIBUTING.md` is Paper's guide and still applies to how patches are made.
The essentials (on Windows use `.\gradlew.bat`):

1. `applyPatches` builds the patched Minecraft tree in `paper-server/src/minecraft`.
2. Small per-file changes: edit files there, commit them in that repo as a
   fixup (`git commit --fixup`), then `fixupSourcePatches` and
   `rebuildPatches`.
3. Larger features: commit in `src/minecraft` as a new commit, then
   `rebuildPatches` to write it to `paper-server/patches/features/`.
4. Code that is not a Minecraft class lives directly in
   `paper-server/src/main/java` and needs no patch.
5. Always commit the regenerated patch files; `src/minecraft` itself is not
   tracked.

New packets sent to a player go through `VisibilityHooks.filterOutgoing` in `ServerCommonPacketListenerImpl.send`. A
packet that tells the position of a block or entity needs a case in `PacketFilter`, or it shows hidden places.

Console colors come from `paper-server/src/log4jPlugins` (`highlightTime`, `highlightLevel`) and `log4j2.xml`. They match
NeoFastPaper's; keep the two the same.

Every performance change should keep gameplay identical where it can, must
have a `-Dfastpaper.*` (or FastPaper/Leaf/Gale config) switch to turn it off, and
must be documented in `CHANGES.md`. Every optimization is on by default; each
keeps its switch to turn it off, and those that alter observable behavior
(tick order, timing, gameplay, plugin compatibility) are flagged as such in
`CHANGES.md` and in their config comment.

## Testing

Gameplay-parity tests boot a real server and run vanilla GameTests; see
`gametests/README.md` for details and gotchas.

```powershell
.\gradlew.bat :paper-server:runGameTests                              # whole suite (vanilla-parity mode)
.\gradlew.bat :paper-server:runGameTests -PgameTests=fastpaper:hopper*    # one selector
.\gradlew.bat :paper-server:runGameTests -PgameTestJvmArgs=-Dfastpaper.verify=true   # shadow verify
.\gradlew.bat :paper-server:runGameTests -PgameTestJvmArgs="-Dfastpaper.asyncEntities=true -Dfastpaper.asyncEntities.minParallel=1"
.\gradlew.bat :paper-server:runGameTests -PgameTestShippedDefaults=true   # every optimization at its shipped default
.\gradlew.bat :paper-server:runGameTests -PgameTests=fastpaper:secure_seed* -PgameTestSecureSeed=true   # secure seed on, structures on
```

By default the suite pins the optimizations that change gameplay or timing
to vanilla (parallel ticking, async pathfinding, async locate, and the Leaf
options listed in the `runGameTests` task), since it compares against
vanilla; `-PgameTestJvmArgs` overrides the FastPaper ones, and
`-PgameTestShippedDefaults=true` runs with what servers ship with.

`-PgameTestDir=<name>` with `-PgameTestPort=<port>` gives a run its own folder
under `paper-server/build/`, so runs can go side by side (about 3 GB RAM each).

The visibility anti-xray (`io.papermc.paper.fastpaper.visibility`, patch 0118) has its own network test, which boots
the newest jar in `deploy\` on 127.0.0.1 and checks what a client receives. Run it after any change to that package,
patch 0118, or how chunks, blocks, light or entities are sent; `walk` finds what the built scenes do not:

```powershell
node gametests\bots\visibility-selftest.mjs                  # packet ids and decoders, no server
gametests\bots\visibility-check.bat                          # built scenes, feature on
gametests\bots\visibility-check.bat -FeatureOff              # same scenes, everything must be real
gametests\bots\visibility-check.bat -Mode walk -Sites 6      # normal terrain and caves
gametests\bots\visibility-check.bat -Mode stats              # bytes of chunk data
gametests\bots\visibility-check.bat -Port 25605 -WorkDir <dir>   # a second run beside the first
```

Plugin loading (`io.papermc.paper.fastpaper.plugins`, `io.papermc.paper.plugin`, patch 0121) has its own check, which boots
the newest jar in `deploy\` with 43 small plugins. Code that compares or stores `Thread.currentThread()` as the main thread
must use `PluginEnableThread.actingThread()`, since plugins enable on other threads:

```powershell
gametests\plugins\plugin-loading-check.bat                          # async and serial starts must agree
gametests\plugins\plugin-loading-check.bat -Mode async -Repeat 10   # look for races
gametests\plugins\plugin-loading-check.bat -Jar <jar> -DryRun       # another jar; show what would run
```

Chunk generation speed and output (runs on this PC, on 127.0.0.1, about a minute each):

```powershell
gametests\tools\pregen-bench.bat                                   # chunks/s of the newest jar in deploy\, with /pregen
gametests\tools\pregen-bench.bat -ChunkyJar <Chunky.jar>           # the same area with Chunky
gametests\tools\pregen-bench.bat -Cpus 4 -WorkerThreads 1          # imitate a small host
python gametests\tools\compare-worlds.py <region dir> <region dir> # compare two worlds of the same seed
```

Two worlds of the same build differ where neighbouring chunks were decorated in another order, so compare several runs
of each side.
Results go to `paper-server/build/gametest/report.xml` and `result.txt`. Run
the whole suite (and a shadow-verify run) before calling a performance change
done; run parallel-ticking modes several times, since races are probabilistic.
`.\gradlew.bat test` runs the unit tests.

## Performance research docs

Read these before picking the next performance change:

- [Leaf 26.3 Patch Audit](https://claude.ai/artifact/C45J61bVSK5qwPcGPNgsa1)
- [Entity MSPT on 26.3](https://claude.ai/artifact/WzonxN9xEb8z2Kond8cTSV)

## Commits and changelog

Follow the global rules in `{USER HOME}/.claude/CLAUDE.md` for commit message
format, committing after each change, and `UPDATES.md` if one exists. Commit on
`master`, not `main`.

- **Co-author trailer check:** done 2026-12-21; no Claude co-author trailers
  remain in past commits. Skip this check. (The `upstream/*` refs contain some;
  they are upstream's history, not ours.)

## Contributing back to Paper

Anything submitted upstream to PaperMC (issues, pull requests, comments) falls
under Paper's AI policy in `CONTRIBUTING.md`:

- Do not submit code or communication to PaperMC on the user's behalf. The user
  must review the whole change, understand and be able to explain it, verify it
  personally, write the communication in their own words, and approve the
  action explicitly.
- Do not hide or misrepresent AI involvement, and do not present generated text
  as the user's own.
- Help the user understand the change and review feedback instead of speaking
  for them. If asked to submit work they have not reviewed or do not
  understand, refuse and keep helping locally.
