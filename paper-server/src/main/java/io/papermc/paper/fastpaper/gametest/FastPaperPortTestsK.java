package io.papermc.paper.fastpaper.gametest;

import it.unimi.dsi.fastutil.shorts.ShortList;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.biome.TheEndBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctions;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.ticks.ProtoChunkTicks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * FastPaper - the FastNoise (ZenXArch) world-generation port (batch port-k).
 * <p>
 * {@code portk_bench_*} times the fill-from-noise, biome-fill and heightmap steps on fresh {@link ProtoChunk}s so the
 * port's worth can be judged. {@code portk_parity_*} generates the same chunks twice from the same {@link RandomState}
 * - once with the switches off, once with them on - and compares every block state, biome cell, heightmap, Moonrise
 * section counter, block entity, scheduled tick and post-processing offset, printing the first difference with its
 * position.
 * <p>
 * The suite's world is superflat with structures disabled, so the tests build the real overworld / nether / end noise
 * generators from the level's registries and drive them on {@link ProtoChunk}s far from the test grid. The switches are
 * read through reflection so this file compiles (and the parity harness passes) before the port exists.
 */
final class FastPaperPortTestsK {

    private FastPaperPortTestsK() {
    }

    private static final Logger LOG = LoggerFactory.getLogger("FastPaperGameTests");

    private static final String FILL_CLASS = "io.papermc.paper.fastpaper.worldgen.FastPaperFastNoise";
    private static final String FILL_FIELD = "FASTPAPER_FAST_NOISE_FILL";
    private static final String HEIGHTMAP_FIELD = "FASTPAPER_FAST_NOISE_HEIGHTMAP";
    private static final String BIOME_CLASS = "io.papermc.paper.fastpaper.worldgen.FastPaperFastBiome";
    private static final String BIOME_FIELD = "FASTPAPER_FAST_BIOME_FILL";
    private static final String END_BIOME_FIELD = "FASTPAPER_FAST_END_BIOME";

    private static final long[] SEEDS = {0x5EEDL, -0x5EEDL - 1L};

    private static final int OVERWORLD_MIN_Y = -64;
    private static final int OVERWORLD_HEIGHT = 384;
    private static final int NETHER_MIN_Y = 0;
    private static final int NETHER_HEIGHT = 256;
    private static final int END_MIN_Y = 0;
    private static final int END_HEIGHT = 256;

    private record Dim(String name, NoiseBasedChunkGenerator generator, NoiseGeneratorSettings settings, BiomeResolver resolver, int minY, int height) {
    }

    private static Dim dim(final String name, final NoiseBasedChunkGenerator generator, final NoiseGeneratorSettings settings, final int minY, final int height, final RandomState randomState) {
        // a cached sampler only for the fixture search; caches do not change the values it reports
        final Climate.Sampler sampler = randomState.createClimateSampler(SamplerContext.builder().enableCaches().build());
        return new Dim(name, generator, settings, generator.getBiomeSource().createResolver(sampler), minY, height);
    }

    private static Holder.Reference<NoiseGeneratorSettings> settingsHolder(final RegistryAccess registries, final ResourceKey<NoiseGeneratorSettings> key) {
        return registries.lookupOrThrow(Registries.NOISE_SETTINGS).get(key).orElseThrow();
    }

    private static Dim overworld(final RegistryAccess registries, final long seed) {
        final Holder.Reference<NoiseGeneratorSettings> holder = settingsHolder(registries, NoiseGeneratorSettings.OVERWORLD);
        final MultiNoiseBiomeSource source = MultiNoiseBiomeSource.createFromPreset(
            registries.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST).get(MultiNoiseBiomeSourceParameterLists.OVERWORLD).orElseThrow());
        final NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(source, holder);
        return dim("overworld", generator, holder.value(), OVERWORLD_MIN_Y, OVERWORLD_HEIGHT,
            RandomState.create(registries.lookupOrThrow(Registries.NOISE), seed, holder.value()));
    }

    private static Dim nether(final RegistryAccess registries, final long seed) {
        final Holder.Reference<NoiseGeneratorSettings> holder = settingsHolder(registries, NoiseGeneratorSettings.NETHER);
        final MultiNoiseBiomeSource source = MultiNoiseBiomeSource.createFromPreset(
            registries.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST).get(MultiNoiseBiomeSourceParameterLists.NETHER).orElseThrow());
        final NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(source, holder);
        return dim("nether", generator, holder.value(), NETHER_MIN_Y, NETHER_HEIGHT,
            RandomState.create(registries.lookupOrThrow(Registries.NOISE), seed, holder.value()));
    }

    private static Dim end(final RegistryAccess registries, final long seed) {
        final Holder.Reference<NoiseGeneratorSettings> holder = settingsHolder(registries, NoiseGeneratorSettings.END);
        final TheEndBiomeSource source = TheEndBiomeSource.create(registries.lookupOrThrow(Registries.BIOME));
        final NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(source, holder);
        return dim("end", generator, holder.value(), END_MIN_Y, END_HEIGHT,
            RandomState.create(registries.lookupOrThrow(Registries.NOISE), seed, holder.value()));
    }

    private static Dim fixed(final RegistryAccess registries, final long seed) {
        final Holder.Reference<NoiseGeneratorSettings> holder = settingsHolder(registries, NoiseGeneratorSettings.OVERWORLD);
        final FixedBiomeSource source = new FixedBiomeSource(registries.lookupOrThrow(Registries.BIOME).get(Biomes.PLAINS).orElseThrow());
        final NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(source, holder);
        return dim("fixed", generator, holder.value(), OVERWORLD_MIN_Y, OVERWORLD_HEIGHT,
            RandomState.create(registries.lookupOrThrow(Registries.NOISE), seed, holder.value()));
    }

    private static RandomState randomState(final RegistryAccess registries, final Dim dim, final long seed) {
        return RandomState.create(registries.lookupOrThrow(Registries.NOISE), seed, dim.settings);
    }

    private static ProtoChunk newChunk(final ServerLevel level, final Dim dim, final int cx, final int cz) {
        return new ProtoChunk(
            new ChunkPos(cx, cz),
            UpgradeData.EMPTY,
            LevelHeightAccessor.create(dim.minY, dim.height),
            level.palettedContainerFactory(),
            null
        );
    }

    /** A StructureManager that never reports a start, so the Beardifier stays empty and no flat chunks are loaded. */
    private static StructureManager noStructures(final ServerLevel level) {
        return new StructureManager(level, level.worldGenSettings.options(), null) {
            @Override
            public List<StructureStart> startsForStructure(final int sectionX, final int sectionZ, final Predicate<Structure> matcher) {
                return List.of();
            }
        };
    }

    private static void primeClientHeightmaps(final ChunkAccess chunk) {
        Heightmap.primeHeightmaps(
            chunk,
            EnumSet.of(
                Heightmap.Types.MOTION_BLOCKING,
                Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                Heightmap.Types.OCEAN_FLOOR,
                Heightmap.Types.WORLD_SURFACE
            )
        );
    }

    // ------------------------------------------------------------------ reflection helpers

    private static Boolean setSwitch(final String className, final String fieldName, final boolean value) {
        try {
            final Field field = Class.forName(className).getDeclaredField(fieldName);
            field.setAccessible(true);
            final boolean previous = field.getBoolean(null);
            field.setBoolean(null, value);
            return previous;
        } catch (final ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /** Sets every port switch at once; returns true when at least one switch exists (i.e. the port is in this tree). */
    private static boolean setAll(final boolean value) {
        boolean any = false;
        any |= setSwitch(FILL_CLASS, FILL_FIELD, value) != null;
        any |= setSwitch(FILL_CLASS, HEIGHTMAP_FIELD, value) != null;
        any |= setSwitch(BIOME_CLASS, BIOME_FIELD, value) != null;
        any |= setSwitch(BIOME_CLASS, END_BIOME_FIELD, value) != null;
        return any;
    }

    private static final String[][] PORT_SWITCHES = {
        {FILL_CLASS, FILL_FIELD}, {FILL_CLASS, HEIGHTMAP_FIELD}, {BIOME_CLASS, BIOME_FIELD}, {BIOME_CLASS, END_BIOME_FIELD}
    };

    /** The switches as they were before a test touched them, so the test can leave the server as it found it. */
    private static Boolean[] snapshotSwitches() {
        final Boolean[] values = new Boolean[PORT_SWITCHES.length];
        for (int i = 0; i < values.length; i++) {
            try {
                final Field field = Class.forName(PORT_SWITCHES[i][0]).getDeclaredField(PORT_SWITCHES[i][1]);
                field.setAccessible(true);
                values[i] = field.getBoolean(null);
            } catch (final ReflectiveOperationException | RuntimeException e) {
                values[i] = null;
            }
        }
        return values;
    }

    private static void restoreSwitches(final Boolean[] values) {
        for (int i = 0; i < values.length; i++) {
            if (values[i] != null) {
                setSwitch(PORT_SWITCHES[i][0], PORT_SWITCHES[i][1], values[i]);
            }
        }
    }

    private static int sectionInt(final LevelChunkSection section, final String name) {
        try {
            final Field field = LevelChunkSection.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.getShort(section);
        } catch (final ReflectiveOperationException e) {
            throw new AssertionError("cannot read LevelChunkSection#" + name, e);
        }
    }

    // ------------------------------------------------------------------ biome helpers

    private static Identifier biomeId(final Holder<Biome> biome) {
        return biome.unwrapKey().map(ResourceKey::identifier).orElse(null);
    }

    private static String biomeName(final Holder<Biome> biome) {
        final Identifier id = biomeId(biome);
        return id == null ? "?" : id.getPath();
    }

    /** Collects candidate chunks that carry a biome whose path contains one of {@code needles}. */
    private static List<int[]> selectChunks(
        final Dim dim,
        final String[] needles,
        final int[] sampleYs,
        final int limit,
        final Set<Long> taken
    ) {
        final List<int[]> found = new ArrayList<>();
        final int grid = 1500;
        final int step = 12;
        outer:
        for (int gz = -grid; gz <= grid; gz += step) {
            for (int gx = -grid; gx <= grid; gx += step) {
                final int cx = gx;
                final int cz = gz;
                boolean match = false;
                for (final int y : sampleYs) {
                    for (final String needle : needles) {
                        if (biomePath(dim, cx, cz, y).contains(needle)) {
                            match = true;
                            break;
                        }
                    }
                    if (match) {
                        break;
                    }
                }
                if (match && taken.add(ChunkPos.pack(cx, cz))) {
                    found.add(new int[]{cx, cz});
                    if (found.size() >= limit) {
                        break outer;
                    }
                }
            }
        }
        if (found.isEmpty()) {
            throw new AssertionError("portk parity: no chunk found for biome(s) " + Arrays.toString(needles));
        }
        return found;
    }

    /** Chunks whose sampled quart cells disagree, i.e. chunks that cross a biome border. */
    private static List<int[]> selectBorderChunks(final Dim dim, final int limit, final Set<Long> taken) {
        final List<int[]> found = new ArrayList<>();
        final int[] ys = {-48, -16, 16, 48, 80, 128, 200};
        for (int ring = 0; ring < 80 && found.size() < limit; ring++) {
            final int cx = ring * 23 - 700;
            final int cz = ring * 5 % 47 - 23;
            if (!taken.add(ChunkPos.pack(cx, cz))) {
                continue;
            }
            final Set<Biome> seen = new HashSet<>();
            for (final int y : ys) {
                for (int dx = 0; dx < 4; dx += 3) {
                    for (int dz = 0; dz < 4; dz += 3) {
                        seen.add(dim.resolver.getNoiseBiome(
                            QuartPos.fromBlock(cx * 16 + dx * 4),
                            QuartPos.fromBlock(y),
                            QuartPos.fromBlock(cz * 16 + dz * 4)
                        ).value());
                    }
                }
            }
            if (seen.size() >= 2) {
                found.add(new int[]{cx, cz});
            }
        }
        if (found.isEmpty()) {
            throw new AssertionError("portk parity: no biome-border chunk found");
        }
        return found;
    }

    private static String biomePath(final Dim dim, final int cx, final int cz, final int blockY) {
        final Holder<Biome> biome = dim.resolver.getNoiseBiome(
            QuartPos.fromBlock(cx * 16), QuartPos.fromBlock(blockY), QuartPos.fromBlock(cz * 16));
        final Identifier id = biomeId(biome);
        return id == null ? "?" : id.getPath();
    }

    // ------------------------------------------------------------------ STEP 1: benchmark

    private static final int BENCH_CHUNKS_PER_DIM = 50;

    private record BenchResult(long biomeNanos, long fillNanos, int chunks) {
    }

    private static double[] benchArm(final ServerLevel level, final Dim dim) {
        long biomeNanos = 0;
        long fillNanos = 0;
        int chunks = 0;
        for (int seedIndex = 0; seedIndex < SEEDS.length; seedIndex++) {
            final RandomState randomState = randomState(level.registryAccess(), dim, SEEDS[seedIndex]);
            final StructureManager structures = noStructures(level);
            for (int i = 0; i < BENCH_CHUNKS_PER_DIM; i++) {
                final int cx = (i % 20) * 61 - 610 + seedIndex * 4000;
                final int cz = (i / 20) * 61 - 305 + seedIndex * 4000;

                final ProtoChunk biomeChunk = newChunk(level, dim, cx, cz);
                final long t0 = System.nanoTime();
                dim.generator.createBiomes(randomState, Blender.empty(), structures, biomeChunk).join();
                biomeNanos += System.nanoTime() - t0;

                final ProtoChunk fillChunk = newChunk(level, dim, cx, cz);
                final long t1 = System.nanoTime();
                dim.generator.fastpaper$fillNoiseForTest(fillChunk, randomState, structures);
                fillNanos += System.nanoTime() - t1;
                chunks++;
            }
        }
        return new double[]{biomeNanos / 1000.0 / chunks, fillNanos / 1000.0 / chunks, chunks};
    }

    private static double median(final List<double[]> samples, final int index) {
        final List<Double> values = new ArrayList<>();
        for (final double[] sample : samples) {
            values.add(sample[index]);
        }
        values.sort(Double::compare);
        return values.get(values.size() / 2);
    }

    /**
     * port-k STEP 1: how much of the (measurable) chunk-generation work each ported step is, on this fork, and the
     * speed-up each switch buys. Measurable here = biome fill (createBiomes) + fill from noise (doFill, which owns the
     * two noise-stage heightmaps). The surface and carver steps need a WorldGenRegion the game test cannot build, so
     * they are not timed. Every configuration is measured three times, alternating, and the median reported.
     */
    static void benchNoise(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final RegistryAccess registries = level.registryAccess();
        final Map<String, Dim> dims = new java.util.LinkedHashMap<>();
        dims.put("ow", overworld(registries, SEEDS[0]));
        dims.put("end", end(registries, SEEDS[0]));
        dims.put("fixed", fixed(registries, SEEDS[0]));
        final Boolean[] saved = snapshotSwitches();
        final boolean portPresent = setAll(false);

        final Map<String, Runnable> configs = new java.util.LinkedHashMap<>();
        configs.put("vanilla", () -> setAll(false));
        configs.put("fill", () -> {
            setAll(false);
            setSwitch(FILL_CLASS, FILL_FIELD, true);
        });
        configs.put("fill+hmap", () -> {
            setAll(false);
            setSwitch(FILL_CLASS, FILL_FIELD, true);
            setSwitch(FILL_CLASS, HEIGHTMAP_FIELD, true);
        });
        configs.put("biome", () -> {
            setAll(false);
            setSwitch(BIOME_CLASS, BIOME_FIELD, true);
            setSwitch(BIOME_CLASS, END_BIOME_FIELD, true);
        });
        configs.put("all", () -> setAll(portPresent));

        final Map<String, List<double[]>> samples = new java.util.LinkedHashMap<>();
        for (final String config : configs.keySet()) {
            for (final String dim : dims.keySet()) {
                samples.put(config + "|" + dim, new ArrayList<>());
            }
        }
        int chunks = 0;
        try {
            for (int round = 0; round < 3; round++) {
                for (final Map.Entry<String, Runnable> config : configs.entrySet()) {
                    config.getValue().run();
                    for (final Map.Entry<String, Dim> dim : dims.entrySet()) {
                        final double[] result = benchArm(level, dim.getValue());
                        chunks = (int) result[2];
                        samples.get(config.getKey() + "|" + dim.getKey()).add(result);
                    }
                }
            }
        } finally {
            restoreSwitches(saved);
        }

        final StringBuilder report = new StringBuilder();
        report.append(String.format("    %-9s | %11s %11s | %11s %11s | %11s %11s%n",
            "config", "ow biome", "ow fill", "end biome", "end fill", "fixed bio", "fixed fill"));
        for (final String config : configs.keySet()) {
            report.append(String.format("    %-9s | %11.1f %11.1f | %11.1f %11.1f | %11.1f %11.1f%n", config,
                median(samples.get(config + "|ow"), 0), median(samples.get(config + "|ow"), 1),
                median(samples.get(config + "|end"), 0), median(samples.get(config + "|end"), 1),
                median(samples.get(config + "|fixed"), 0), median(samples.get(config + "|fixed"), 1)));
        }
        report.append(String.format(
            "    percentages: fill from noise is %.1f%% of biome+fill on the overworld (vanilla row); "
            + "overworld total %.0f -> %.0f us, i.e. x%.2f (port present: %s)%n",
            100.0 * median(samples.get("vanilla|ow"), 1) / (median(samples.get("vanilla|ow"), 0) + median(samples.get("vanilla|ow"), 1)),
            median(samples.get("vanilla|ow"), 0) + median(samples.get("vanilla|ow"), 1),
            median(samples.get("all|ow"), 0) + median(samples.get("all|ow"), 1),
            (median(samples.get("vanilla|ow"), 0) + median(samples.get("vanilla|ow"), 1)) / (median(samples.get("all|ow"), 0) + median(samples.get("all|ow"), 1)),
            portPresent));
        LOG.info("[FastPaperGameTests] portk bench_noise ({} chunks per dim per arm, median of 3):\n{}", chunks, report);
        helper.succeed();
    }

    // ------------------------------------------------------------------ STEP 2: parity harness

    private enum Arm {
        OFF,
        FILL_ONLY,
        END_ONLY,
        ALL,
    }

    private static void applyArm(final Arm arm) {
        switch (arm) {
            case OFF -> {
                setSwitch(FILL_CLASS, FILL_FIELD, false);
                setSwitch(FILL_CLASS, HEIGHTMAP_FIELD, false);
                setSwitch(BIOME_CLASS, BIOME_FIELD, false);
                setSwitch(BIOME_CLASS, END_BIOME_FIELD, false);
            }
            case FILL_ONLY -> {
                setSwitch(FILL_CLASS, FILL_FIELD, true);
                setSwitch(FILL_CLASS, HEIGHTMAP_FIELD, false);
                setSwitch(BIOME_CLASS, BIOME_FIELD, false);
                setSwitch(BIOME_CLASS, END_BIOME_FIELD, false);
            }
            case END_ONLY -> {
                setSwitch(FILL_CLASS, FILL_FIELD, false);
                setSwitch(FILL_CLASS, HEIGHTMAP_FIELD, false);
                setSwitch(BIOME_CLASS, BIOME_FIELD, false);
                setSwitch(BIOME_CLASS, END_BIOME_FIELD, true);
            }
            case ALL -> setAll(true);
        }
    }

    private static StructureManager structures;

    private static ProtoChunk generate(final ServerLevel level, final Dim dim, final int cx, final int cz, final long seed, final Arm arm) {
        applyArm(arm);
        final RandomState randomState = randomState(level.registryAccess(), dim, seed);
        final ProtoChunk chunk = newChunk(level, dim, cx, cz);
        dim.generator.createBiomes(randomState, Blender.empty(), structures, chunk).join();
        dim.generator.fastpaper$fillNoiseForTest(chunk, randomState, structures);
        primeClientHeightmaps(chunk);
        return chunk;
    }

    private static final class Difference extends RuntimeException {
        Difference(final String message) {
            super(message);
        }
    }

    private static void compare(final ChunkAccess expected, final ChunkAccess actual, final String label) {
        final LevelChunkSection[] a = expected.getSections();
        final LevelChunkSection[] b = actual.getSections();
        if (a.length != b.length) {
            throw new Difference(label + ": section count " + a.length + " vs " + b.length);
        }
        for (int i = 0; i < a.length; i++) {
            if (a[i].hasOnlyAir() != b[i].hasOnlyAir()) {
                throw new Difference(label + ": section " + i + " hasOnlyAir " + a[i].hasOnlyAir() + " vs " + b[i].hasOnlyAir());
            }
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        final BlockState sa = a[i].getBlockState(x, y, z);
                        final BlockState sb = b[i].getBlockState(x, y, z);
                        if (sa != sb) {
                            throw new Difference(label + ": block at section " + i + " (" + x + "," + y + "," + z + ") " + sa + " vs " + sb);
                        }
                    }
                }
            }
            for (int qy = 0; qy < 4; qy++) {
                for (int qz = 0; qz < 4; qz++) {
                    for (int qx = 0; qx < 4; qx++) {
                        final Holder<Biome> ba = a[i].getNoiseBiome(qx, qy, qz);
                        final Holder<Biome> bb = b[i].getNoiseBiome(qx, qy, qz);
                        if (ba.value() != bb.value()) {
                            throw new Difference(label + ": biome at section " + i + " (" + qx + "," + qy + "," + qz + ") " + biomeName(ba) + " vs " + biomeName(bb));
                        }
                    }
                }
            }
            for (final String field : new String[]{"nonEmptyBlockCount", "fluidCount", "tickingBlockCount", "tickingFluidCount", "specialCollidingBlocks"}) {
                final int va = sectionInt(a[i], field);
                final int vb = sectionInt(b[i], field);
                if (va != vb) {
                    throw new Difference(label + ": section " + i + " " + field + " " + va + " vs " + vb);
                }
            }
            final ca.spottedleaf.moonrise.common.list.ShortList ta = a[i].moonrise$getTickingBlockList();
            final ca.spottedleaf.moonrise.common.list.ShortList tb = b[i].moonrise$getTickingBlockList();
            if (ta.size() != tb.size()) {
                throw new Difference(label + ": section " + i + " ticking block list size " + ta.size() + " vs " + tb.size());
            }
            for (int k = 0; k < ta.size(); k++) {
                // the random-tick loop reads this list by index, so the order is part of the answer
                if (((int) ta.getRaw(k) & 0xFFFF) != ((int) tb.getRaw(k) & 0xFFFF)) {
                    throw new Difference(label + ": section " + i + " ticking block list entry " + k + " "
                        + ((int) ta.getRaw(k) & 0xFFFF) + " vs " + ((int) tb.getRaw(k) & 0xFFFF));
                }
            }
        }

        for (final Heightmap.Types type : Heightmap.Types.values()) {
            final Heightmap ha = heightmap(expected, type);
            final Heightmap hb = heightmap(actual, type);
            if ((ha == null) != (hb == null)) {
                throw new Difference(label + ": heightmap " + type + " present " + (ha != null) + " vs " + (hb != null));
            }
            if (ha == null) {
                continue;
            }
            if (!Arrays.equals(ha.getRawData(), hb.getRawData())) {
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        if (ha.getFirstAvailable(x, z) != hb.getFirstAvailable(x, z)) {
                            throw new Difference(label + ": heightmap " + type + " at (" + x + "," + z + ") " + ha.getFirstAvailable(x, z) + " vs " + hb.getFirstAvailable(x, z));
                        }
                    }
                }
                throw new Difference(label + ": heightmap " + type + " raw data differs at equal column heights");
            }
        }

        if (!expected.getBlockEntitiesPos().equals(actual.getBlockEntitiesPos())) {
            throw new Difference(label + ": block entities " + expected.getBlockEntitiesPos() + " vs " + actual.getBlockEntitiesPos());
        }

        if (expected instanceof ProtoChunk pa && actual instanceof ProtoChunk pb) {
            final List<?> ta = ((ProtoChunkTicks<?>) pa.getBlockTicks()).scheduledTicks();
            final List<?> tb = ((ProtoChunkTicks<?>) pb.getBlockTicks()).scheduledTicks();
            if (!ta.equals(tb)) {
                throw new Difference(label + ": block ticks " + ta + " vs " + tb);
            }
            final List<?> fa = ((ProtoChunkTicks<?>) pa.getFluidTicks()).scheduledTicks();
            final List<?> fb = ((ProtoChunkTicks<?>) pb.getFluidTicks()).scheduledTicks();
            if (!fa.equals(fb)) {
                throw new Difference(label + ": fluid ticks " + fa + " vs " + fb);
            }
        }

        final ShortList[] pppa = expected.getPostProcessing();
        final ShortList[] pppb = actual.getPostProcessing();
        if (pppa.length != pppb.length) {
            throw new Difference(label + ": post-processing array length " + pppa.length + " vs " + pppb.length);
        }
        for (int i = 0; i < pppa.length; i++) {
            final int na = pppa[i] == null ? 0 : pppa[i].size();
            final int nb = pppb[i] == null ? 0 : pppb[i].size();
            if (na != nb) {
                throw new Difference(label + ": post-processing section " + i + " size " + na + " vs " + nb);
            }
            for (int j = 0; j < na; j++) {
                if (pppa[i].getShort(j) != pppb[i].getShort(j)) {
                    throw new Difference(label + ": post-processing section " + i + " offset " + j + " " + pppa[i].getShort(j) + " vs " + pppb[i].getShort(j));
                }
            }
        }
    }

    private static Heightmap heightmap(final ChunkAccess chunk, final Heightmap.Types type) {
        for (final Map.Entry<Heightmap.Types, Heightmap> entry : chunk.getHeightmaps()) {
            if (entry.getKey() == type) {
                return entry.getValue();
            }
        }
        return null;
    }

    private record Gen(Dim dim, int cx, int cz, Arm arm) {
    }

    /** port-k STEP 2: the same chunks twice (switch off, then on) must come out identical in every respect. */
    static void parityChunks(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final Boolean[] saved = snapshotSwitches();
        try {
        final RegistryAccess registries = level.registryAccess();
        structures = noStructures(level);

        final Dim overworld = overworld(registries, SEEDS[0]);
        final Dim nether = nether(registries, SEEDS[0]);
        final Dim end = end(registries, SEEDS[0]);
        final Dim fixed = fixed(registries, SEEDS[0]);

        final Set<Long> taken = new HashSet<>();
        final List<Gen> plan = new ArrayList<>();
        for (final int[] c : selectChunks(overworld, new String[]{"ocean"}, new int[]{40, 55, 62}, 40, taken)) {
            plan.add(new Gen(overworld, c[0], c[1], Arm.ALL));
        }
        for (final int[] c : selectChunks(overworld, new String[]{"peak", "windswept", "slope"}, new int[]{120, 160, 200}, 20, taken)) {
            plan.add(new Gen(overworld, c[0], c[1], Arm.ALL));
        }
        for (final int[] c : selectChunks(overworld, new String[]{"deep_dark"}, new int[]{-60, -48, -32}, 15, taken)) {
            plan.add(new Gen(overworld, c[0], c[1], Arm.ALL));
        }
        for (final int[] c : selectChunks(overworld, new String[]{"mushroom"}, new int[]{62, 63, 64}, 10, taken)) {
            plan.add(new Gen(overworld, c[0], c[1], Arm.ALL));
        }
        for (final int[] c : selectChunks(overworld, new String[]{"badlands"}, new int[]{70, 90, 110}, 10, taken)) {
            plan.add(new Gen(overworld, c[0], c[1], Arm.ALL));
        }
        for (final int[] c : selectBorderChunks(overworld, 30, taken)) {
            plan.add(new Gen(overworld, c[0], c[1], Arm.ALL));
        }

        for (final int[] c : new int[][]{{0, 0}, {30, 30}, {-50, 40}}) {
            plan.add(new Gen(end, c[0], c[1], Arm.ALL));
            plan.add(new Gen(end, c[0], c[1], Arm.END_ONLY));
        }
        final Set<Long> endTaken = new HashSet<>();
        for (final int[] c : selectChunks(end, new String[]{"end_highlands", "end_midlands", "end_barrens"}, new int[]{64, 80}, 20, endTaken)) {
            plan.add(new Gen(end, c[0], c[1], Arm.ALL));
            plan.add(new Gen(end, c[0], c[1], Arm.END_ONLY));
        }
        for (final int[] c : selectChunks(end, new String[]{"small_end_islands"}, new int[]{64, 80}, 10, endTaken)) {
            plan.add(new Gen(end, c[0], c[1], Arm.ALL));
            plan.add(new Gen(end, c[0], c[1], Arm.END_ONLY));
        }

        for (int i = 0; i < 30; i++) {
            plan.add(new Gen(nether, (i % 6) * 37 - 100, (i / 6) * 41 - 90, Arm.ALL));
        }
        for (int i = 0; i < 10; i++) {
            plan.add(new Gen(fixed, i * 53 - 200, i * 29 - 100, Arm.ALL));
            plan.add(new Gen(fixed, i * 53 - 200, i * 29 - 100, Arm.FILL_ONLY));
        }

        int generations = 0;
        int index = 0;
        int tickingSections = 0;
        for (final Gen gen : plan) {
            final String label = gen.dim.name + " (" + gen.cx + "," + gen.cz + ") seed " + SEEDS[0];
            final ProtoChunk off = generate(level, gen.dim, gen.cx, gen.cz, SEEDS[0], Arm.OFF);
            // the harness itself must be deterministic: every so often, regenerate the off arm and require it equal
            if (index % 30 == 0 && setAll(true)) {
                compare(off, generate(level, gen.dim, gen.cx, gen.cz, SEEDS[0], Arm.OFF), label + " [off-vs-off]");
            }
            index++;
            for (final LevelChunkSection section : off.getSections()) {
                if (section.moonrise$getTickingBlockList().size() > 0) {
                    tickingSections++;
                }
            }
            final ProtoChunk on = generate(level, gen.dim, gen.cx, gen.cz, SEEDS[0], gen.arm);
            try {
                compare(off, on, label + " [" + gen.arm + "]");
            } catch (final Difference difference) {
                LOG.error("[FastPaperGameTests] portk parity: FIRST DIFFERENCE {}", difference.getMessage());
                throw difference;
            }
            generations += 2;
        }
        if (tickingSections == 0) {
            throw new AssertionError("portk parity: no section had a ticking-block list, so its order was not checked");
        }

        LOG.info("[FastPaperGameTests] portk parity: {} chunk generations compared over overworld ocean/mountain/deep-dark/mushroom/badlands/borders, nether, end (inner + outer), fixed-biome; "
            + "{} sections carried a ticking-block list (order compared)",
            generations, tickingSections);
        } finally {
            restoreSwitches(saved);
        }
        helper.succeed();
    }

    /** port-k: a chunk whose sections carry anti-xray preset values must fall back to the vanilla fill. */
    static void parityAntiXray(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final Boolean[] saved = snapshotSwitches();
        try {
        final RegistryAccess registries = level.registryAccess();
        structures = noStructures(level);
        final Dim overworld = overworld(registries, SEEDS[0]);
        final BlockState[] presets = {Blocks.DIAMOND_ORE.defaultBlockState(), Blocks.DEEPSLATE_DIAMOND_ORE.defaultBlockState()};

        final PalettedContainer<BlockState> withPresets = new PalettedContainer<>(
            Blocks.AIR.defaultBlockState(), level.palettedContainerFactory().blockStatesStrategy(), presets);
        if (!withPresets.fastpaper$hasPresetValues()) {
            throw new AssertionError("portk parity_antixray: fastpaper$hasPresetValues() is false for a preset container");
        }
        final PalettedContainer<BlockState> withoutPresets = new PalettedContainer<>(
            Blocks.AIR.defaultBlockState(), level.palettedContainerFactory().blockStatesStrategy(), null);
        if (withoutPresets.fastpaper$hasPresetValues()) {
            throw new AssertionError("portk parity_antixray: fastpaper$hasPresetValues() is true for a plain container");
        }

        final int cx = 1234;
        final int cz = -4321;

        // without presets the switch must not change anything either
        final ProtoChunk plainOff = generate(level, overworld, cx, cz, SEEDS[0], Arm.OFF);
        final ProtoChunk plainOn = generate(level, overworld, cx, cz, SEEDS[0], Arm.ALL);
        compare(plainOff, plainOn, "antixray (no presets)");

        // with presets in every section the fast path must refuse, so both arms equal the vanilla fill
        final ChunkAccess[] chunks = new ChunkAccess[2];
        for (int arm = 0; arm < 2; arm++) {
            applyArm(arm == 0 ? Arm.OFF : Arm.ALL);
            final RandomState randomState = randomState(registries, overworld, SEEDS[0]);
            final ProtoChunk chunk = newChunk(level, overworld, cx, cz);
            final LevelChunkSection[] sections = chunk.getSections();
            for (int i = 0; i < sections.length; i++) {
                final PalettedContainer<BlockState> states = new PalettedContainer<>(
                    Blocks.AIR.defaultBlockState(), level.palettedContainerFactory().blockStatesStrategy(), presets);
                final PalettedContainer<Holder<Biome>> biomes = new PalettedContainer<>(
                    level.palettedContainerFactory().defaultBiome(), level.palettedContainerFactory().biomeStrategy(), null);
                sections[i] = new LevelChunkSection(states, biomes);
            }
            overworld.generator.createBiomes(randomState, Blender.empty(), structures, chunk).join();
            overworld.generator.fastpaper$fillNoiseForTest(chunk, randomState, structures);
            primeClientHeightmaps(chunk);
            chunks[arm] = chunk;
        }
        compare(chunks[0], chunks[1], "antixray (presets, must fall back)");
        LOG.info("[FastPaperGameTests] portk parity_antixray: fastpaper$hasPresetValues() true/false honoured, "
            + "{} preset sections fell back to the identical vanilla fill", chunks[0].getSections().length);
        } finally {
            restoreSwitches(saved);
        }
        helper.succeed();
    }

    /** port-k: the End shortcut must refuse a datapack-style replacement of the End erosion function. */
    static void parityEndGuard(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final Boolean[] saved = snapshotSwitches();
        try {
        final RegistryAccess registries = level.registryAccess();
        structures = noStructures(level);

        final Holder.Reference<NoiseGeneratorSettings> holder = settingsHolder(registries, NoiseGeneratorSettings.END);
        if (!io.papermc.paper.fastpaper.worldgen.FastPaperFastBiome.isVanillaEndErosion(holder.value().noiseRouter().erosion())) {
            throw new AssertionError("portk parity_end_guard: the vanilla end/islands erosion was not recognised");
        }

        // a datapack-style replacement: a Y-dependent gradient instead of end/islands
        final DensityFunction gradient = DensityFunctions.yClampedGradient(0, 128, -1.0F, 1.0F);
        if (io.papermc.paper.fastpaper.worldgen.FastPaperFastBiome.isVanillaEndErosion(gradient)) {
            throw new AssertionError("portk parity_end_guard: a Y-dependent gradient was mistaken for end/islands");
        }

        final Dim end = end(registries, SEEDS[0]);
        final Set<Long> taken = new HashSet<>();
        for (final int[] c : selectChunks(end, new String[]{"end_highlands", "end_midlands", "end_barrens", "small_end_islands"}, new int[]{64, 80}, 4, taken)) {
            final ProtoChunk off = generate(level, end, c[0], c[1], SEEDS[0], Arm.OFF);
            final ProtoChunk on = generate(level, end, c[0], c[1], SEEDS[0], Arm.END_ONLY);
            compare(off, on, "end (" + c[0] + "," + c[1] + ") [END_ONLY]");
        }
        LOG.info("[FastPaperGameTests] portk parity_end_guard: the built-in end/islands was recognised, a Y-dependent replacement was refused");
        } finally {
            restoreSwitches(saved);
        }
        helper.succeed();
    }
}
