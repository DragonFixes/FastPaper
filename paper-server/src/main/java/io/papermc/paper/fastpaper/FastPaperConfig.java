package io.papermc.paper.fastpaper;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * FastPaper - {@code config/fastpaper-global.yml} (next to Paper's own config files): one place for every FastPaper and
 * FastPaper switch. A {@code config/fastpaper.yml} from older builds is renamed to it on the first start.
 * <p>
 * Read once at startup, before any server class looks at its switch. Every switch is still a Java system
 * property ({@code -Dfastpaper.*}); a property given on the command line wins over the file. A missing file
 * is written with the defaults; missing keys are added on the next start.
 */
public final class FastPaperConfig {
    private FastPaperConfig() {
    }

    private record Option(String path, String property, Object def, List<String> comment) {
    }

    private static final List<Option> OPTIONS = List.of(
        // Every optimisation is on by default; set its key to false to turn it off.
        // gameplay-identical optimisations
        new Option("optimizations.nbt-key-filter", "fastpaper.nbtKeyFilter", true,
            List.of("nbt= selectors and nbt predicates only build the NBT keys they compare (patch 0036).")),
        new Option("optimizations.selector-type-index", "fastpaper.selectorIndex", true,
            List.of("@e[type=...] goes straight to entities of that type (patch 0037).")),
        new Option("optimizations.selector-tag-index", "fastpaper.selectorTagIndex", true,
            List.of("@e[tag=...] goes straight to entities with that tag (patch 0038).")),
        new Option("optimizations.poi-search-bitset", "fastpaper.poiSearchBitset", true,
            List.of("Villager / portal POI searches use a bit array instead of a hash set (patch 0040).")),
        new Option("optimizations.flat-brain-loop", "fastpaper.flatBrainLoop", true,
            List.of("Mob brains loop over a prepared flat list (patch 0041).")),
        new Option("optimizations.poi-retention", "fastpaper.poiRetain", true,
            List.of("Repeated blocking POI loads (e.g. a far-away job site) read a memory copy of the disk data for 30 s instead of the disk (patch 0042).")),
        new Option("optimizations.poi-empty-search-cache", "fastpaper.poiEmptySearchCache", true,
            List.of("Villagers skip bed/job searches that cannot find anything (patch 0043).")),
        new Option("optimizations.spawn-cost-skip", "fastpaper.spawnCostSkip", true,
            List.of("Natural spawning skips biome lookups that can only say \"no cost\" (patch 0044).")),
        new Option("optimizations.spawn-lazy-biome", "fastpaper.spawnLazyBiome", true,
            List.of("Natural spawning looks up the biome only for water ambient mobs, the one category that uses it (patch 0053).")),
        new Option("optimizations.ally-fast-path", "fastpaper.allyFastPath", true,
            List.of("Mob target searches skip the plugin ally-rule lookup while no plugin has added an ally rule (patch 0047).")),
        new Option("optimizations.nearest-first-line-of-sight", "fastpaper.nearestFirstLineOfSight", true,
            List.of("Nearest-target searches trace line of sight nearest-first and stop at the first visible target (patch 0049).")),
        new Option("optimizations.sensor-sort", "fastpaper.sensorSort", true,
            List.of("Brain sensors sort nearby entities by distance on plain numbers, same order (patch 0050).")),
        new Option("optimizations.inside-effect-skip-empty", "fastpaper.insideEffectSkipEmpty", true,
            List.of("Inside-block effects (fire, water, powder snow ...) skip their per-entity flush when nothing was collected (patch 0058).")),
        new Option("optimizations.look-interact-type-first", "fastpaper.lookInteractTypeFirst", true,
            List.of("Villagers and piglins looking for a nearby player check the entity type before the distance (patch 0059).")),
        new Option("optimizations.behavior-rate-cache", "fastpaper.behaviorRateCache", true,
            List.of("Brain behaviours remember their tick-rates.behavior value instead of looking it up every tick (patch 0060).")),
        new Option("optimizations.flat-memory-check", "fastpaper.flatMemoryCheck", true,
            List.of("Brain behaviours check their required memories from a flat array (patch 0061).")),
        new Option("optimizations.gate-index-loop", "fastpaper.gateIndexLoop", true,
            List.of("Grouped brain behaviours loop over their children by index instead of an iterator and stream (patch 0062).")),
        new Option("optimizations.brain-direct-dispatch", "fastpaper.brainDirectDispatch", true,
            List.of("Brain loops call behaviours through their class so the JIT can inline them (patch 0063).")),
        new Option("optimizations.native-region-deflate", "fastpaper.nativeDeflate", true,
            List.of("Chunk/entity/POI region data is (de)compressed by the bundled libdeflate through FFM, about 3.5x",
                "faster; same zlib format, so worlds stay vanilla-readable (patch 0057). Linux/Windows x86_64 only,",
                "anything else uses java.util.zip.")),
        new Option("optimizations.native-region-deflate-level", "fastpaper.nativeDeflate.level", 6,
            List.of("libdeflate level 0-12. 6 = same size as java.util.zip; 1 = about 1.8x faster saves, ~8% bigger files.")),
        new Option("optimizations.small-host-chunk-workers", "fastpaper.smallHostChunkWorkers", true,
            List.of("On a 4-8 core host, use up to cores - 2 chunk workers (Paper uses 1 or 2), keeping cores free for the",
                "main thread and the enabled thread pools; 2.4x chunks/s measured on 5 cores. Ignored when",
                "chunk-system.worker-threads is set in Paper's config.")),
        new Option("optimizations.adaptive-chunk-workers", "fastpaper.adaptiveChunkWorkers", true,
            List.of("Adds chunk workers while chunks are waiting and ticks use under 40% of their time, and drops back to the",
                "normal count at 60%. Up to 2 workers on 2-3 cores, cores - 1 up to 8 cores, half the cores (7 to 16) above.",
                "Ignored when chunk-system.worker-threads is set in Paper's config.")),
        new Option("optimizations.teleport-chunk-lookup", "fastpaper.teleportChunkLookup", true,
            List.of("Random teleports (chorus fruit, endermen) read the target column's chunk once; same result (DivineMC dv0024).")),
        new Option("optimizations.nitwit-job-search", "fastpaper.nitwitJobSearch", true,
            List.of("Villagers skip the job-site POI search when its predicate can never match; same result (DivineMC dv0073).")),
        new Option("optimizations.level-array-iteration", "fastpaper.levelArrayIteration", true,
            List.of("The per-tick level loops walk an array snapshot of the level map instead of an iterator; same levels and order.")),
        new Option("optimizations.ticket-update-thread-local", "fastpaper.ticketUpdateThreadLocal", true,
            List.of("processTicketUpdates reads its block-ticket-updates ThreadLocal once per call instead of twice; same value.")),
        new Option("optimizations.in-wall-air-skip", "fastpaper.inWallAirSkip", true,
            List.of("isInWall answers false at once when every chunk section its eye box overlaps is loaded and all-air;",
                "the block loop could only have returned false there.")),
        new Option("optimizations.tracker-visibility-fast", "fastpaper.trackerVisibilityFast", true,
            List.of("The entity tracker answers player visibility from the entity's visibleByDefault field while the player",
                "has no hide/show override, so the entity's Bukkit wrapper is not built for it; same answer.")),
        new Option("optimizations.skip-unchanged-entity-writes", "fastpaper.skipUnchangedEntityWrites", true,
            List.of("A shared-flag write whose bit already has the requested value is skipped; SynchedEntityData#set did",
                "nothing for an equal value, so only the lookup disappears.")),
        new Option("optimizations.entity-class-presence", "fastpaper.entityClassPresence", true,
            List.of("Class-filtered entity box searches (e.g. 'any boat/minecart/item here?') return at once when the level",
                "holds no entity of that class; per-class counts fall back to the full search if touched off-thread.")),
        new Option("optimizations.spread-base-block-cache", "fastpaper.spreadBaseBlockCache", true,
            List.of("Grass and mycelium resolve the dirt block they decay to once instead of on every random tick.")),
        new Option("optimizations.random-tick-light-chunk", "fastpaper.randomTickLightChunk", true,
            List.of("Snow and ice random ticks read light from the chunk being ticked instead of looking it up again.")),
        new Option("optimizations.mob-type-map-chunk-memo", "fastpaper.mobTypeMapChunkMemo", true,
            List.of("With per-player mob spawns, consecutive mobs in the same chunk reuse one nearby-player lookup for the",
                "per-player mob count; same players, same counts.")),
        new Option("optimizations.fluid-slope-search", "fastpaper.fluidSlopeSearch", true,
            List.of("Flowing water and lava check each block once when looking for the nearest drop; same flow (patch 0119).")),
        new Option("optimizations.village-check-first", "fastpaper.villageCheckFirst", true,
            List.of("Zombies picking a spot in a village check that it is in one before the slower block checks; same spot",
                "(patch 0120).")),
        new Option("optimizations.async-heartbeat-skip", "fastpaper.asyncHeartbeatSkip", true,
            List.of("The async scheduler's management thread is only woken when a task can be due; same tasks, same ticks.")),
        // world generation (the FastNoise port, native noise and noise lab): every step gives the same chunks
        new Option("optimizations.fast-noise-fill", "fastpaper.fastNoiseFill", true,
            List.of("Fill a still-air chunk's blocks straight from the noise/density buffer (FastNoise); same blocks.",
                "Falls back for anti-xray preset values, below-zero retrogen and any chunk that is not all air.")),
        new Option("optimizations.fast-biome-fill", "fastpaper.fastBiomeFill", true,
            List.of("Fill a fixed-biome world's chunk sections with the single biome directly (FastNoise); same biomes.")),
        new Option("optimizations.fast-end-biome", "fastpaper.fastEndBiome", true,
            List.of("Sample the End's biomes once per quart-y layer instead of once per cell (FastNoise); same biomes.",
                "Only taken while the End erosion function is the built-in minecraft:end/islands.")),
        new Option("optimizations.fast-surface", "fastpaper.fastSurface", true,
            List.of("Walk a surface column from each section's palette instead of a getBlockState per block (FastNoise);",
                "same blocks, heightmaps and counters. Falls back for eroded badlands / frozen ocean biomes,",
                "below-zero retrogen and anti-xray preset values.")),
        new Option("optimizations.fast-surface-biome", "fastpaper.fastSurfaceBiome", true,
            List.of("Answer the surface rule's biome from a quart cube whose eight corners agree instead of running the",
                "biome zoom (FastNoise); the same biome the zoom would have picked.")),
        new Option("optimizations.native-noise-maths", "fastpaper.nativeNoise", true,
            List.of("Compute chunk-generation noise with the bundled C2ME native kernels (DivineMC). Bit-for-bit the Java",
                "result (same FMA sequence as Moonrise). Linux/Windows x86_64 only; a failing self test falls back to Java.")),
        new Option("optimizations.aquifer-anchor-cache", "fastpaper.aquiferAnchorCache", true,
            List.of("Reuse the 12 decoded aquifer neighbour locations while the grid anchor stays the same; same locations",
                "and order.")),
        new Option("optimizations.aquifer-top2-lazy", "fastpaper.aquiferTop2Lazy", true,
            List.of("The aquifer picks its nearest two neighbours in one branch-free pass and the third and fourth only when",
                "it reads them; the same order vanilla's insertion gives.")),
        new Option("optimizations.palette-last-hit", "fastpaper.paletteLastHit", true,
            List.of("LinearPalette#idFor tests the index it answered last before scanning the palette; same answer.")),
        new Option("optimizations.shared-density-index", "fastpaper.sharedDensityIndex", true,
            List.of("The surface pass's density getters share one DensityVolume#indexOfBlock answer per block.")),
        new Option("optimizations.ore-height-hoist", "fastpaper.oreHeightHoist", true,
            List.of("Ore placement reads the build height once per vein and per section access.")),
        new Option("optimizations.ore-sphere-tables", "fastpaper.oreSphereTables", true,
            List.of("Ore blobs compute the squared y and z terms once per row; same doubles, same blocks and random draws.")),
        new Option("optimizations.ore-vein-sections", "fastpaper.oreVeinSections", true,
            List.of("The ore vein surface rule skips sections whose density is proven <= 0.")),
        new Option("optimizations.ore-vein-columns", "fastpaper.oreVeinColumns", true,
            List.of("The ore vein surface rule only samples the column ranges whose density can be positive.")),
        new Option("optimizations.flat-surface-rules", "fastpaper.flatSurfaceRules", true,
            List.of("Run a surface rule as one flat instruction array instead of a tree of lambdas; same blocks and the same",
                "order of condition tests.")),
        new Option("optimizations.surface-rule-bytecode", "fastpaper.surfaceRuleBytecode", true,
            List.of("Run flat surface programs as generated bytecode (one hidden class per program shape); same blocks.")),
        new Option("optimizations.surface-direct-writes", "fastpaper.surfaceDirectWrites", true,
            List.of("Surface writes below the worldgen heightmaps go straight to the section; same blocks and heightmaps.")),
        new Option("optimizations.surface-test-once", "fastpaper.surfaceTestOnce", true,
            List.of("Compiled surface programs compute their y conditions directly instead of through the memo; same answers.")),
        new Option("optimizations.surface-deep-layers", "fastpaper.surfaceDeepLayers", true,
            List.of("Below the preliminary surface, surface rules are resolved once per layer instead of once per block; same",
                "blocks. Needs fast-surface and flat-surface-rules.")),
        new Option("optimizations.ore-vein-lazy-richness", "fastpaper.oreVeinLazyRichness", true,
            List.of("The richness of ore veins is only sampled in chunks that read it; same veins.")),
        new Option("optimizations.aquifer-column-run", "fastpaper.aquiferColumnRun", true,
            List.of("A block well inside one aquifer cell answers for the blocks below it; same fluids. Needs",
                "aquifer-anchor-cache and aquifer-top2-lazy.")),
        new Option("optimizations.interpolate-columns", "fastpaper.interpolateColumns", true,
            List.of("Interpolated density steps four columns side by side; same values.")),
        new Option("optimizations.ore-fast-place", "fastpaper.oreFastPlace", true,
            List.of("Ore blobs look up the section once per row and test the surface height per chunk; same blocks and random",
                "draws.")),
        new Option("optimizations.biome-filter-skip", "fastpaper.biomeFilterSkip", true,
            List.of("Features skip the biome lookup when every nearby biome has the feature; same features.")),
        new Option("optimizations.feature-index-cache", "fastpaper.featureIndexCache", true,
            List.of("The feature order per biome and the structures per step are built once per generator.")),
        new Option("optimizations.multiface-loops", "fastpaper.multifaceLoops", true,
            List.of("Glow lichen and sculk veins spread with loops instead of streams; same directions and order.")),
        new Option("optimizations.direct-section-nbt", "fastpaper.directSectionNbt", true,
            List.of("Block states and biomes are saved without their codecs; same saved data.")),
        new Option("optimizations.deflate-buffer-reuse", "fastpaper.deflateBufferReuse", true,
            List.of("Each thread reuses the buffer that collects a chunk before compression; same bytes.")),
        new Option("optimizations.light-edge-shortcut", "fastpaper.lightEdgeShortcut", true,
            List.of("Light checks at chunk edges skip blocks that cannot receive light; same light.")),
        new Option("optimizations.light-source-scan", "fastpaper.lightSourceScan", true,
            List.of("Light sources of a new chunk are found by palette index; same light.")),
        new Option("optimizations.lazy-visibility-masks", "fastpaper.lazyVisibilityMasks", true,
            List.of("The visibility anti-xray reads a chunk once a player comes near; an unread chunk counts as opaque.")),
        new Option("optimizations.fast-heightmap-priming", "fastpaper.fastHeightmapPriming", true,
            List.of("Heightmaps of a generating chunk are read from section storage a row at a time; same heights.")),
        new Option("optimizations.lazy-region-attributes", "fastpaper.lazyRegionAttributes", true,
            List.of("Generation regions build their environment attributes only when something asks for them; same values.")),
        new Option("optimizations.uniform-block-counts", "fastpaper.uniformBlockCounts", true,
            List.of("Loading a section counts storage words that hold one block state in one step; same counts.")),
        new Option("optimizations.climate-columns", "fastpaper.climateColumns", true,
            List.of("The biome tree is searched once per column of a chunk; same biomes, ties included.")),
        new Option("optimizations.fill-columns", "fastpaper.fillColumns", true,
            List.of("The noise fill writes solid blocks 16 at a time; same blocks.")),
        new Option("optimizations.aquifer-anchor-table", "fastpaper.aquiferAnchorTable", true,
            List.of("Aquifer cell locations are kept for the whole chunk; same fluids.")),
        new Option("optimizations.surface-unlocked-writes", "fastpaper.surfaceUnlockedWrites", true,
            List.of("Surface blocks are written without locking the section; same blocks.")),
        new Option("optimizations.uniform-sections", "fastpaper.uniformSections", true,
            List.of("Noise-fill sections whose densities are all positive (or all air above the aquifer line) are written",
                "without a per-block aquifer call; the values the aquifer returns there.")),
        new Option("optimizations.lazy-density", "fastpaper.lazyDensity", true,
            List.of("Sections whose density an interval proof shows to be uniform skip the per-block density sampling.")),
        new Option("optimizations.classify-from-proofs", "fastpaper.classifyFromProofs", true,
            List.of("Uniform noise-fill sections come from the lazy density proofs instead of a rescan.")),
        new Option("optimizations.fill-counts", "fastpaper.fillCounts", true,
            List.of("Section block counts come from the noise fill's own counts instead of a 4096-block rescan.")),
        new Option("optimizations.fill-fast-path", "fastpaper.fillFastPath", true,
            List.of("Solid blocks of the noise fill skip the aquifer call.")),
        new Option("optimizations.corner-share", "fastpaper.cornerShare", true,
            List.of("Noise corner columns are shared between neighbouring chunks.")),
        new Option("optimizations.beard-cull", "fastpaper.beardCull", true,
            List.of("Structure terrain adaptation (the beardifier) only loops over the pieces whose reach meets the volume;",
                "every skipped term is +0.0, so the densities are bit for bit the same.")),
        new Option("optimizations.climate-flat-bounds", "fastpaper.climateFlatBounds", true,
            List.of("The biome climate tree is searched over flat child bounds; same biomes, ties included.")),
        new Option("optimizations.climate-resolver-state", "fastpaper.climateResolverState", true,
            List.of("A chunk's biome resolver looks up its per-thread warm-start state once instead of once per quart.")),
        new Option("optimizations.positional-random-no-alloc", "fastpaper.positionalNoAlloc", true,
            List.of("Positional worldgen randoms answer their first draw without allocating a random source; same numbers.")),
        // parallel entity ticking
        new Option("parallel-entity-ticking.enabled", "fastpaper.asyncEntities", true,
            List.of("Tick mobs on several threads at once, like the Async mod (patch 0045).",
                "CHANGES GAMEPLAY ORDER: which mob acts first within a tick is no longer fixed, and plugins",
                "receive mob events from worker threads (one at a time).")),
        new Option("parallel-entity-ticking.threads", "fastpaper.asyncEntities.threads", 0,
            List.of("Worker threads. 0 = automatic (cores - 1, at most 8).")),
        new Option("parallel-entity-ticking.min-parallel", "fastpaper.asyncEntities.minParallel", 32,
            List.of("A world with fewer mobs than this ticks them serially (not worth the overhead).")),
        new Option("parallel-entity-ticking.sync-entity-types", "fastpaper.asyncEntities.sync", List.of(),
            List.of("Extra entity types that always tick on the main thread, e.g. [minecraft:bee, minecraft:allay].")),
        // parallel entity tracker
        new Option("parallel-entity-tracker.enabled", "fastpaper.asyncTracker", true,
            List.of("Run the entity tracker (who sees which entity, movement/data packets) on the worker threads",
                "(patch 0046). Packets only: gameplay is unchanged. Uses the same threads as parallel-entity-ticking.")),
        new Option("parallel-entity-tracker.min-parallel", "fastpaper.asyncTracker.minParallel", 64,
            List.of("A world tracking fewer entities than this runs the tracker serially.")),
        // async pathfinding
        new Option("async-pathfinding.enabled", "fastpaper.asyncPathfinding", true,
            List.of("Ground mobs search their paths on pathfinding threads instead of the main thread (patch 0051).",
                "CHANGES TIMING: a mob starts following a new path one tick later, and the search may or may not",
                "see a block changed during the rest of that tick. While parallel-entity-ticking runs a mob on a",
                "worker thread, that mob's search stays on the worker, so the two never stack.")),
        new Option("async-pathfinding.threads", "fastpaper.asyncPathfinding.threads", 2,
            List.of("Pathfinding threads. If they fall behind, the main thread runs the waiting searches itself.")),
        // async locate
        new Option("async-locate.enabled", "fastpaper.asyncLocate", true,
            List.of("Structure and biome searches (/locate, eyes of ender, dolphin treasure) run on locate threads",
                "instead of freezing the main thread (FastPaper, like the Async Locator mod).",
                "CHANGES TIMING: the answer arrives a few ticks later. /locate typed by a player or the console",
                "replies when the search is done; command blocks, functions and execute store still search",
                "on the main thread, since they read the result at once.")),
        new Option("async-locate.locate-command", "fastpaper.asyncLocate.command", true,
            List.of("/locate structure and /locate biome typed by players and the console. /locate poi stays on the main thread.")),
        new Option("async-locate.eye-of-ender", "fastpaper.asyncLocate.eyeOfEnder", true,
            List.of("Eyes of ender are thrown once the stronghold is found (if still held), not on the click.")),
        new Option("async-locate.dolphins", "fastpaper.asyncLocate.dolphins", true,
            List.of("Dolphins fed fish wait in place until their treasure search is done.")),
        new Option("async-locate.threads", "fastpaper.asyncLocate.threads", 2,
            List.of("Locate threads.")),
        new Option("async-locate.max-queued", "fastpaper.asyncLocate.maxQueued", 64,
            List.of("Searches waiting for a thread; more than this are refused (\"try again\" for /locate).")),
        // plugin loading
        new Option("plugins.timings", "fastpaper.plugins.timings", true,
            List.of("Log which plugins took the longest to load once the server has started.")),
        new Option("plugins.parallel-prepare", "fastpaper.plugins.parallelPrepare", true,
            List.of("Read plugin files and resolve plugin libraries on several threads. Load order is unchanged.")),
        new Option("plugins.class-cache", "fastpaper.plugins.classCache", true,
            List.of("Keep the converted classes of Bukkit plugins in cache/fastpaper-plugins, so later starts skip that work.")),
        new Option("plugins.async.try-all", "fastpaper.plugins.async.tryAll", true,
            List.of("Enable all plugins on several threads at startup. A plugin still waits for the plugins it depends on.",
                "CHANGES TIMING: plugins that do not depend on each other enable in no fixed order, and a plugin that",
                "assumes onEnable runs on the main server thread can break. List such plugins in sync-plugins.")),
        new Option("plugins.async.sync-plugins", "fastpaper.plugins.async.syncPlugins", List.of(),
            List.of("Plugins that are always enabled on the main thread, e.g. [SomePlugin, AnotherPlugin].")),
        new Option("plugins.async.threads", "fastpaper.plugins.async.threads", 0,
            List.of("Threads that enable plugins. 0 = automatic (cores - 1, at most 8).")),
        // world pregeneration (/pregen)
        new Option("pregen.max-mspt", "fastpaper.pregen.maxMspt", 45,
            List.of("/pregen slows down while the average tick takes longer than this many milliseconds. 0 = never.")),
        new Option("pregen.max-chunks-per-second", "fastpaper.pregen.maxChunksPerSecond", 0,
            List.of("Speed limit of new /pregen tasks. 0 = unlimited. /pregen speed changes it for a running task.")),
        new Option("pregen.max-in-flight", "fastpaper.pregen.maxInFlight", 0,
            List.of("Most chunks /pregen requests at once. 0 = automatic (from the measured speed and the heap size).")),
        new Option("pregen.extra-workers", "fastpaper.pregen.extraWorkers", true,
            List.of("While /pregen runs and ticks are short, chunk workers may use every core. Ignored when",
                "chunk-system.worker-threads is set in Paper's config.")),
        new Option("pregen.keep-front-loaded", "fastpaper.pregen.keepFrontLoaded", true,
            List.of("/pregen keeps its last two rows of chunks loaded, so the unfinished chunks ahead of them stay in memory",
                "until the next row needs them.")),
        new Option("pregen.drop-early-chunks", "fastpaper.pregen.dropEarlyChunks", true,
            List.of("While /pregen runs in a world, chunks that only hold structure starts and biomes are not saved when",
                "they unload; they are generated again, with the same result, if needed.")),
        new Option("pregen.min-free-disk-gb", "fastpaper.pregen.minFreeDiskGb", 2,
            List.of("/pregen pauses while the world's disk has less free space than this. 0 = never.")),
        new Option("pregen.max-server-folder-gb", "fastpaper.pregen.maxServerFolderGb", 0,
            List.of("/pregen pauses while the server folder is larger than this. Set it on hosts with a disk quota: the",
                "server sees the whole machine's free space there, not the quota. 0 = never.")),
        new Option("pregen.min-free-heap-percent", "fastpaper.pregen.minFreeHeapPercent", 10,
            List.of("/pregen pauses while less than this share of the heap is free after garbage collection. 0 = never.")),
        new Option("pregen.log-interval-seconds", "fastpaper.pregen.logIntervalSeconds", 10,
            List.of("How often /pregen logs its progress, at least 5. 0 = never.")),
        new Option("pregen.resume-on-start", "fastpaper.pregen.resumeOnStart", true,
            List.of("Continue unfinished /pregen tasks after a restart. false = they start paused.")),
        // debugging
        new Option("debug.shadow-verify", "fastpaper.verify", false,
            List.of("Run the original code next to each optimisation and log any difference. Slow; for testing."))
    );

    public static void load(final File configDir) {
        final File file = new File(configDir, "fastpaper-global.yml");
        final File legacy = new File(configDir, "fastpaper.yml");
        if (!file.exists() && legacy.isFile()) {
            if (legacy.renameTo(file)) {
                System.out.println("[FastPaper] renamed " + legacy.getPath() + " to " + file.getName());
            } else {
                System.err.println("[FastPaper] could not rename " + legacy.getPath() + " to " + file.getName() + "; its settings are not read");
            }
        }
        final YamlConfiguration yaml = file.isFile() ? YamlConfiguration.loadConfiguration(file) : new YamlConfiguration();
        boolean changed = !file.isFile();
        yaml.options().setHeader(List.of(
            "FastPaper settings. Restart the server to apply changes.",
            "Each setting is also a Java system property (shown in the comment); -D<property>=... on the",
            "command line overrides this file.",
            "Details: CHANGES.md in the FastPaper repository."));
        yaml.options().parseComments(true);

        final List<String> applied = new ArrayList<>();
        for (final Option option : OPTIONS) {
            if (!yaml.contains(option.path())) {
                yaml.set(option.path(), option.def());
                changed = true;
            }
            final List<String> comment = new ArrayList<>(option.comment());
            comment.add("(-D" + option.property() + ")");
            yaml.setComments(option.path(), comment);

            final Object value = yaml.get(option.path());
            final String text;
            if (value instanceof List<?> list) {
                text = String.join(",", list.stream().map(String::valueOf).toList());
            } else {
                text = String.valueOf(value);
            }
            if (option.property().equals("fastpaper.asyncEntities.threads") && "0".equals(text)) {
                continue; // automatic
            }
            if (System.getProperty(option.property()) != null) {
                applied.add(option.property() + "=" + System.getProperty(option.property()) + " (command line)");
                continue;
            }
            System.setProperty(option.property(), text);
            if (!String.valueOf(option.def() instanceof List<?> l ? String.join(",", l.stream().map(String::valueOf).toList()) : option.def()).equals(text)) {
                applied.add(option.property() + "=" + text);
            }
        }
        if (changed) {
            try {
                configDir.mkdirs();
                yaml.save(file);
            } catch (final Exception e) {
                System.err.println("[FastPaper] could not write " + file + ": " + e);
            }
        }
        System.out.println("[FastPaper] loaded " + file.getPath() + (applied.isEmpty() ? " (all defaults)" : ", non-default: " + String.join(", ", applied)));
    }
}
