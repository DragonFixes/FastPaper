package io.papermc.paper.swift;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Swift - {@code config/fastpaper-global.yml} (next to Paper's own config files): one place for every Swift and
 * FastPaper switch. A {@code config/swift.yml} from older builds is renamed to it on the first start.
 * <p>
 * Read once at startup, before any server class looks at its switch. Every switch is still a Java system
 * property ({@code -Dswift.*}); a property given on the command line wins over the file. A missing file
 * is written with the defaults; missing keys are added on the next start.
 */
public final class SwiftConfig {
    private SwiftConfig() {
    }

    private record Option(String path, String property, Object def, List<String> comment) {
    }

    private static final List<Option> OPTIONS = List.of(
        // gameplay-identical optimisations (on by default)
        new Option("optimizations.nbt-key-filter", "swift.nbtKeyFilter", true,
            List.of("nbt= selectors and nbt predicates only build the NBT keys they compare (patch 0036).")),
        new Option("optimizations.selector-type-index", "swift.selectorIndex", true,
            List.of("@e[type=...] goes straight to entities of that type (patch 0037).")),
        new Option("optimizations.selector-tag-index", "swift.selectorTagIndex", true,
            List.of("@e[tag=...] goes straight to entities with that tag (patch 0038).")),
        new Option("optimizations.poi-search-bitset", "swift.poiSearchBitset", true,
            List.of("Villager / portal POI searches use a bit array instead of a hash set (patch 0040).")),
        new Option("optimizations.flat-brain-loop", "swift.flatBrainLoop", true,
            List.of("Mob brains loop over a prepared flat list (patch 0041).")),
        new Option("optimizations.poi-retention", "swift.poiRetain", true,
            List.of("Repeated blocking POI loads (e.g. a far-away job site) read a memory copy of the disk data for 30 s instead of the disk (patch 0042).")),
        new Option("optimizations.poi-empty-search-cache", "swift.poiEmptySearchCache", true,
            List.of("Villagers skip bed/job searches that cannot find anything (patch 0043).")),
        new Option("optimizations.spawn-cost-skip", "swift.spawnCostSkip", true,
            List.of("Natural spawning skips biome lookups that can only say \"no cost\" (patch 0044).")),
        new Option("optimizations.spawn-lazy-biome", "swift.spawnLazyBiome", true,
            List.of("Natural spawning looks up the biome only for water ambient mobs, the one category that uses it (patch 0053).")),
        new Option("optimizations.ally-fast-path", "swift.allyFastPath", true,
            List.of("Mob target searches skip the plugin ally-rule lookup while no plugin has added an ally rule (patch 0047).")),
        new Option("optimizations.nearest-first-line-of-sight", "swift.nearestFirstLineOfSight", true,
            List.of("Nearest-target searches trace line of sight nearest-first and stop at the first visible target (patch 0049).")),
        new Option("optimizations.sensor-sort", "swift.sensorSort", true,
            List.of("Brain sensors sort nearby entities by distance on plain numbers, same order (patch 0050).")),
        new Option("optimizations.inside-effect-skip-empty", "swift.insideEffectSkipEmpty", true,
            List.of("Inside-block effects (fire, water, powder snow ...) skip their per-entity flush when nothing was collected (patch 0058).")),
        new Option("optimizations.look-interact-type-first", "swift.lookInteractTypeFirst", true,
            List.of("Villagers and piglins looking for a nearby player check the entity type before the distance (patch 0059).")),
        new Option("optimizations.behavior-rate-cache", "swift.behaviorRateCache", true,
            List.of("Brain behaviours remember their tick-rates.behavior value instead of looking it up every tick (patch 0060).")),
        new Option("optimizations.flat-memory-check", "swift.flatMemoryCheck", true,
            List.of("Brain behaviours check their required memories from a flat array (patch 0061).")),
        new Option("optimizations.gate-index-loop", "swift.gateIndexLoop", true,
            List.of("Grouped brain behaviours loop over their children by index instead of an iterator and stream (patch 0062).")),
        new Option("optimizations.brain-direct-dispatch", "swift.brainDirectDispatch", true,
            List.of("Brain loops call behaviours through their class so the JIT can inline them (patch 0063).")),
        new Option("optimizations.native-region-deflate", "swift.nativeDeflate", true,
            List.of("Chunk/entity/POI region data is (de)compressed by the bundled libdeflate through FFM, about 3.5x",
                "faster; same zlib format, so worlds stay vanilla-readable (patch 0057). Linux/Windows x86_64 only,",
                "anything else uses java.util.zip.")),
        new Option("optimizations.native-region-deflate-level", "swift.nativeDeflate.level", 6,
            List.of("libdeflate level 0-12. 6 = same size as java.util.zip; 1 = about 1.8x faster saves, ~8% bigger files.")),
        new Option("optimizations.small-host-chunk-workers", "swift.smallHostChunkWorkers", true,
            List.of("On a 4-8 core host, use up to cores - 2 chunk workers (Paper uses 1 or 2), keeping cores free for the",
                "main thread and the enabled thread pools; 2.4x chunks/s measured on 5 cores. Ignored when",
                "chunk-system.worker-threads is set in Paper's config.")),
        // parallel entity ticking
        new Option("parallel-entity-ticking.enabled", "swift.asyncEntities", false,
            List.of("Tick mobs on several threads at once, like the Async mod (patch 0045).",
                "CHANGES GAMEPLAY ORDER: which mob acts first within a tick is no longer fixed, and plugins",
                "receive mob events from worker threads (one at a time).")),
        new Option("parallel-entity-ticking.threads", "swift.asyncEntities.threads", 0,
            List.of("Worker threads. 0 = automatic (cores - 1, at most 8).")),
        new Option("parallel-entity-ticking.min-parallel", "swift.asyncEntities.minParallel", 32,
            List.of("A world with fewer mobs than this ticks them serially (not worth the overhead).")),
        new Option("parallel-entity-ticking.sync-entity-types", "swift.asyncEntities.sync", List.of(),
            List.of("Extra entity types that always tick on the main thread, e.g. [minecraft:bee, minecraft:allay].")),
        // parallel entity tracker
        new Option("parallel-entity-tracker.enabled", "swift.asyncTracker", false,
            List.of("Run the entity tracker (who sees which entity, movement/data packets) on the worker threads",
                "(patch 0046). Packets only: gameplay is unchanged. Uses the same threads as parallel-entity-ticking.")),
        new Option("parallel-entity-tracker.min-parallel", "swift.asyncTracker.minParallel", 64,
            List.of("A world tracking fewer entities than this runs the tracker serially.")),
        // async pathfinding
        new Option("async-pathfinding.enabled", "swift.asyncPathfinding", false,
            List.of("Ground mobs search their paths on pathfinding threads instead of the main thread (patch 0051).",
                "CHANGES TIMING: a mob starts following a new path one tick later, and the search may or may not",
                "see a block changed during the rest of that tick.")),
        new Option("async-pathfinding.threads", "swift.asyncPathfinding.threads", 2,
            List.of("Pathfinding threads. If they fall behind, the main thread runs the waiting searches itself.")),
        // async locate
        new Option("async-locate.enabled", "fastpaper.asyncLocate", false,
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
        // debugging
        new Option("debug.shadow-verify", "swift.verify", false,
            List.of("Run the original code next to each optimisation and log any difference. Slow; for testing."))
    );

    public static void load(final File configDir) {
        final File file = new File(configDir, "fastpaper-global.yml");
        final File legacy = new File(configDir, "swift.yml");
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
            if (option.property().equals("swift.asyncEntities.threads") && "0".equals(text)) {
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
