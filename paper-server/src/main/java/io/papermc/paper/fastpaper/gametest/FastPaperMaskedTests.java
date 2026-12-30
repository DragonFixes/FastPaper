package io.papermc.paper.fastpaper.gametest;

import it.unimi.dsi.fastutil.shorts.ShortList;
import java.lang.foreign.MemorySegment;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.biome.TheEndBiomeSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.densityfunction.generator.NoiseFunction;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.synth.GradientNoise;
import net.minecraft.world.level.levelgen.synth.Noise;
import net.minecraft.world.level.levelgen.synth.NoiseStack;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import net.minecraft.world.level.levelgen.synth.PerlinNoise;
import net.minecraft.world.level.levelgen.synth.SmearedPerlinNoise;
import net.minecraft.world.ticks.ProtoChunkTicks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * FastPaper - the C2ME native noise-maths port (batch port-m, DivineMC dv0063).
 * <p>
 * {@code portm_bench_noise} times the kernels the natives replace - Perlin and smeared-Perlin volume
 * fill, the End island window, the BiomeManager corner choice - against the library on this CPU, and
 * the per-chunk "fill from noise" step they sit inside, so the port's worth can be judged before it
 * is written.
 * <p>
 * {@code portm_parity_noise} is the unit harness: the same noise objects from the same seeds, the
 * fork's Java path against the native kernels element by element over large random coordinate
 * volumes, for both {@code NoiseGradients.USE_FMA} arithmetic modes. {@code portm_parity_chunks} is
 * the chunk harness: 300+ {@link ProtoChunk}s generated twice from the same {@link RandomState}, the
 * switch off and on, comparing every block state, biome cell, heightmap, Moonrise counter, block
 * entity, scheduled tick and post-processing offset.
 * <p>
 * Both harnesses read the switches through reflection, so this file compiles and passes on the
 * unmodified fork: while the port is absent every arm runs the Java path and must come out equal.
 */
final class FastPaperMaskedTests {

    private FastPaperMaskedTests() {
    }

    private static final Logger LOG = LoggerFactory.getLogger("FastPaperGameTests");

    // unset: the arms are every worldgen lab switch off (vanilla) vs all on ({@link WorldgenLabSwitches}); set, the
    // arms flip only that one static boolean
    private static final String NATIVE_CLASS = System.getProperty("fastpaper.maskedTest.class");
    private static final String SWITCH_FIELD = System.getProperty("fastpaper.maskedTest.field", NATIVE_CLASS == null ? "all worldgen lab switches" : "enabled");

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
        final FixedBiomeSource source = new FixedBiomeSource(registries.lookupOrThrow(Registries.BIOME).get(net.minecraft.world.level.biome.Biomes.PLAINS).orElseThrow());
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

    private static StructureManager noStructures(final ServerLevel level) {
        return new StructureManager(level, level.worldGenSettings.options(), null) {
            @Override
            public List<StructureStart> startsForStructure(final int sectionX, final int sectionZ, final Predicate<Structure> matcher) {
                return List.of();
            }
        };
    }

    private static void primeClientHeightmaps(final ChunkAccess chunk) {
        Heightmap.primeHeightmaps(chunk, EnumSet.of(
            Heightmap.Types.MOTION_BLOCKING,
            Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
            Heightmap.Types.OCEAN_FLOOR,
            Heightmap.Types.WORLD_SURFACE));
    }

    // ------------------------------------------------------------------ reflection helpers

    private static Boolean setSwitch(final boolean value) {
        if (NATIVE_CLASS == null) {
            final boolean previous = WorldgenLabSwitches.save()[0];
            WorldgenLabSwitches.setAll(value);
            return previous;
        }
        try {
            final Field field = Class.forName(NATIVE_CLASS).getDeclaredField(SWITCH_FIELD);
            field.setAccessible(true);
            final boolean previous = field.getBoolean(null);
            field.setBoolean(null, value);
            return previous;
        } catch (final ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private static Boolean switchValue() {
        if (NATIVE_CLASS == null) {
            return WorldgenLabSwitches.save()[0];
        }
        try {
            final Field field = Class.forName(NATIVE_CLASS).getDeclaredField(SWITCH_FIELD);
            field.setAccessible(true);
            return field.getBoolean(null);
        } catch (final ReflectiveOperationException | RuntimeException e) {
            return null;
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

    /** {@code GradientNoise.perms}: the 256-byte permutation table the native kernels read. */
    private static byte[] perms(final GradientNoise noise) {
        try {
            final Field field = GradientNoise.class.getDeclaredField("perms");
            field.setAccessible(true);
            return (byte[]) field.get(noise);
        } catch (final ReflectiveOperationException e) {
            throw new AssertionError("cannot read GradientNoise#perms", e);
        }
    }

    /** {@code GradientNoise.offsetX/Y/Z}. */
    private static double[] offsets(final GradientNoise noise) {
        try {
            final double[] result = new double[3];
            for (int i = 0; i < 3; i++) {
                final Field field = GradientNoise.class.getDeclaredField(new String[]{"offsetX", "offsetY", "offsetZ"}[i]);
                field.setAccessible(true);
                result[i] = field.getDouble(noise);
            }
            return result;
        } catch (final ReflectiveOperationException e) {
            throw new AssertionError("cannot read GradientNoise#offset*", e);
        }
    }

    /** {@code NoiseStack.layers}: the Perlin layers a stack adds one after another. */
    private static Noise[] layers(final Noise noise) {
        if (!(noise instanceof NoiseStack stack)) {
            return new Noise[]{noise};
        }
        try {
            final Field field = NoiseStack.class.getDeclaredField("layers");
            field.setAccessible(true);
            final Object[] layers = (Object[]) field.get(stack);
            final Noise[] result = new Noise[layers.length];
            for (int i = 0; i < layers.length; i++) {
                result[i] = stack.getLayer(i);
            }
            return result;
        } catch (final ReflectiveOperationException e) {
            throw new AssertionError("cannot read NoiseStack#layers", e);
        }
    }

    private static String useFmaBranch() {
        try {
            final Field field = Class.forName("ca.spottedleaf.moonrise.patches.chunk_gen.noise.NoiseGradients")
                .getDeclaredField("USE_FMA");
            field.setAccessible(true);
            return Boolean.toString(field.getBoolean(null));
        } catch (final ReflectiveOperationException | RuntimeException e) {
            return "?";
        }
    }

    // ------------------------------------------------------------------ noise fixtures

    private record Fixture(Noise noise, double xzScale, double yScale, String label) {
    }

    /**
     * The noise layer sets a dimension really uses: every {@code NoiseFunction} in its final-density tree,
     * plus the smeared (legacy-nether-biome) noise, which the nether's biome source builds and the router
     * never mentions.
     */
    private static List<Fixture> fixtures(final RegistryAccess registries, final Dim dim, final long seed) {
        final RandomState randomState = randomState(registries, dim, seed);
        final List<Fixture> fixtures = new ArrayList<>();
        for (final NoiseFunction function : noiseFunctions(dim.settings.noiseRouter().finalDensity())) {
            fixtures.add(new Fixture(randomState.getOrCreateNoise(function.noise().unwrapKey().orElseThrow()),
                function.xzScale(), function.yScale(), function.noise().unwrapKey().map(key -> key.identifier().getPath()).orElse("?")));
        }
        // the smeared noise: a real SmearedPerlinNoise with the three fudge scales the nether uses
        var random = randomState.getOrCreateRandomFactory(net.minecraft.resources.Identifier.withDefaultNamespace("bench_smeared"));
        for (final double fudge : new double[]{0.1, 0.5, 1.0}) {
            fixtures.add(new Fixture(new SmearedPerlinNoise(random.fromHashOf("smeared_" + fudge), fudge),
                0.25, 0.5, "smeared(fudge " + fudge + ")"));
        }
        return fixtures;
    }

    private static DensityVolume chunkVolume(final Dim dim, final int cx, final int cz) {
        return new DensityVolume(16, dim.height, 16, cx << 4, dim.minY, cz << 4);
    }

// ------------------------------------------------------------------ STEP 1: benchmark

    private static double median(final List<Double> values) {
        values.sort(Double::compare);
        return values.get(values.size() / 2);
    }

    /**
     * The volume the noise layers actually receive in production: {@code InterpolatedFunction} wraps the
     * whole final density and subsamples it on a cell lattice ({@code sampleWithBlockStep}), so a
     * 16 x height x 16 block volume becomes cellCountXZ x cellCountY x cellCountXZ cells with steps
     * (cellSizeXz, cellSizeY, cellSizeXz). Benchmarking a step-1 volume instead measured 80x the work
     * production does, which is why this is derived from the router itself.
     */
    private static DensityVolume productionVolume(final Dim dim, final int cx, final int cz) {
        int cellSizeXz = 4;
        int cellSizeY = 8;
        final var finalDensity = dim.settings.noiseRouter().finalDensity();
        if (finalDensity instanceof net.minecraft.world.level.levelgen.densityfunction.op.InterpolatedFunction interpolated) {
            cellSizeXz = Math.max(1, interpolated.cellSizeXz());
            cellSizeY = Math.max(1, interpolated.cellSizeY());
        }
        final int minBlockX = cx << 4;
        final int minBlockY = dim.minY;
        final int minBlockZ = cz << 4;
        final int maxBlockX = minBlockX + 15;
        final int maxBlockY = minBlockY + dim.height - 1;
        final int maxBlockZ = minBlockZ + 15;
        final int minCellX = Math.floorDiv(minBlockX, cellSizeXz);
        final int minCellY = Math.floorDiv(minBlockY, cellSizeY);
        final int minCellZ = Math.floorDiv(minBlockZ, cellSizeXz);
        final int cellCountX = Math.floorDiv(maxBlockX, cellSizeXz) - minCellX + 1;
        final int cellCountY = Math.floorDiv(maxBlockY, cellSizeY) - minCellY + 1;
        final int cellCountZ = Math.floorDiv(maxBlockZ, cellSizeXz) - minCellZ + 1;
        return new DensityVolume(
            Math.floorMod(maxBlockX, cellSizeXz) == 0 ? cellCountX : cellCountX + 1,
            Math.floorMod(maxBlockY, cellSizeY) == 0 ? cellCountY : cellCountY + 1,
            Math.floorMod(maxBlockZ, cellSizeXz) == 0 ? cellCountZ : cellCountZ + 1,
            minCellX * cellSizeXz, minCellY * cellSizeY, minCellZ * cellSizeXz,
            cellSizeXz, cellSizeY, cellSizeXz);
    }

    /** Every distinct {@code NoiseFunction} in the final-density tree, i.e. every noise layer set the fill runs. */
    private static List<NoiseFunction> noiseFunctions(final net.minecraft.world.level.levelgen.densityfunction.DensityFunction root) {
        final List<NoiseFunction> found = new ArrayList<>();
        final java.util.IdentityHashMap<Object, Boolean> seen = new java.util.IdentityHashMap<>();
        final java.util.ArrayDeque<net.minecraft.world.level.levelgen.densityfunction.DensityFunction> queue = new java.util.ArrayDeque<>();
        queue.add(root);
        seen.put(root, Boolean.TRUE);
        final net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule collector = function -> {
            if (seen.put(function, Boolean.TRUE) == null) {
                queue.add(function);
            }
            return function;
        };
        while (!queue.isEmpty()) {
            final var function = queue.poll();
            if (function instanceof NoiseFunction noiseFunction) {
                found.add(noiseFunction);
            }
            function.rewriteChildren(collector);
        }
        return found;
    }

    /**
     * port-m STEP 1: kernel speed-up at the volume production uses, the per-chunk steps the kernels sit
     * inside, and the share of that work which is noise-layer cells. Rounds alternate the arm order and
     * the reported number is the median of five.
     */
    static void benchNoise(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final RegistryAccess registries = level.registryAccess();
        final Map<String, Dim> dims = new LinkedHashMap<>();
        dims.put("ow", overworld(registries, SEEDS[0]));
        dims.put("nether", nether(registries, SEEDS[0]));
        dims.put("end", end(registries, SEEDS[0]));

        if (!io.papermc.paper.fastpaper.worldgen.FastPaperNativeNoise.available()) {
            throw new AssertionError("portm bench_noise: the native noise library is not loaded ("
                + io.papermc.paper.fastpaper.worldgen.FastPaperNativeNoise.status() + ")");
        }
        final Boolean saved = setSwitch(false);
        final int rounds = 5;

        try {
            final StringBuilder report = new StringBuilder();
            report.append(String.format("    NoiseGradients.USE_FMA = %s, native %s%n", useFmaBranch(),
                io.papermc.paper.fastpaper.worldgen.FastPaperNativeNoise.status()));

            for (final Map.Entry<String, Dim> entry : dims.entrySet()) {
                final Dim dim = entry.getValue();
                final DensityVolume volume = productionVolume(dim, 0, 0);
                final int cells = volume.sizeX() * volume.sizeY() * volume.sizeZ();

                report.append(String.format("    [%s] cell volume %dx%dx%d = %d cells, steps %d/%d/%d%n",
                    entry.getKey(), volume.sizeX(), volume.sizeY(), volume.sizeZ(), cells,
                    volume.stepBlockX(), volume.stepBlockY(), volume.stepBlockZ()));
                final RandomState randomState = randomState(registries, dim, SEEDS[0]);

                // ---- the steps the kernels sit inside, per chunk
                final List<Double> fillSamples = new ArrayList<>();
                final List<Double> doFillSamples = new ArrayList<>();
                final List<Double> biomeSamples = new ArrayList<>();
                for (int round = 0; round < rounds; round++) {
                    final int cx = 40 + round * 23;
                    final int cz = -30 - round * 19;
                    fillSamples.add(fillNanos(level, dim, cx, cz) / 1000.0);
                    doFillSamples.add(doFillNanos(level, dim, cx, cz) / 1000.0);
                    biomeSamples.add(biomeFillNanos(level, dim, cx, cz) / 1000.0);
                }
                final double fillUs = median(fillSamples);
                final double doFillUs = median(doFillSamples);

                final StringBuilder rows = new StringBuilder();
                rows.append(String.format("    %-30s %10s %10s %7s%n", "path", "java us", "native us", "x"));
                rows.append(String.format("    %-30s %10.1f %10s %7s    (density buffer sample)%n",
                    "fill from noise", fillUs, "", ""));
                rows.append(String.format("    %-30s %10.1f %10s %7s    (blocks from the buffer)%n",
                    "doFill", doFillUs, "", ""));
                rows.append(String.format("    %-30s %10.1f %10s %7s%n", "biome fill", median(biomeSamples), "", ""));

                // ---- the noise stage only: the density buffer sample, switch off vs on, per-chunk pairs.
                // ---- Each pair times the SAME chunk both ways, so the reported number is the median of the
                // ---- per-pair ratios: drift and contention cancel, and the machine is shared.
                if (setSwitch(false) != null) {
                    for (int i = 0; i < 6; i++) {
                        fillNanos(level, dim, 9000 + i, -9000 - i);
                    }
                    final List<Double> ratios = new ArrayList<>();
                    for (int i = 0; i < 32; i++) {
                        final int cx = 900 + i * 7;
                        final int cz = -900 - i * 5;
                        final boolean offFirst = (i & 1) == 0;
                        setSwitch(false);
                        final double a = fillNanos(level, dim, cx, cz);
                        setSwitch(true);
                        final double b = fillNanos(level, dim, cx, cz);
                        ratios.add(offFirst ? b / a : a / b);
                    }
                    setSwitch(false);
                    final double medianRatio = median(ratios);
                    report.append(String.format(
                        "    MEASURED fill from noise only (32 chunk pairs, median of on/off ratios): %.2f%s "
                            + "(off is %.0f%% %s; saving %.1f%%)%n",
                        medianRatio, "x", 100.0 * Math.abs(1.0 - medianRatio),
                        medianRatio > 1.0 ? "slower" : "faster", 100.0 * (1.0 - 1.0 / medianRatio)));
                }

                // ---- the measured end-to-end effect: the same chunks with the switch off and on, per-chunk pairs
                final int measuredChunks = 16;
                if (setSwitch(false) != null) {
                    for (int i = 0; i < 6; i++) {
                        final RandomState rs = randomState(level.registryAccess(), dim, SEEDS[0]);
                        final ProtoChunk warm = newChunk(level, dim, 5000 + i, -5000 - i);
                        dim.generator.createBiomes(rs, Blender.empty(), noStructures(level), warm).join();
                        dim.generator.fastpaper$fillNoiseForTest(warm, rs, noStructures(level));
                    }
                    final List<Double> ratios = new ArrayList<>();
                    double offTotal = 0;
                    double onTotal = 0;
                    for (int i = 0; i < measuredChunks; i++) {
                        final int cx = 700 + i * 13;
                        final int cz = -700 - i * 17;
                        final RandomState rs = randomState(level.registryAccess(), dim, SEEDS[0]);
                        final ProtoChunk chunk = newChunk(level, dim, cx, cz);
                        final boolean offFirst = (i & 1) == 0;
                        setSwitch(false);
                        final double a = chunkGenerationNanos(level, chunk, dim, rs);
                        setSwitch(true);
                        final double b = chunkGenerationNanos(level, chunk, dim, rs);
                        ratios.add(offFirst ? b / a : a / b);
                        if (offFirst) {
                            offTotal += a;
                            onTotal += b;
                        } else {
                            offTotal += b;
                            onTotal += a;
                        }
                    }
                    setSwitch(false);
                    ratios.sort(Double::compare);
                    report.append(String.format(
                        "    MEASURED whole chunk (biome fill + doFill, %d pairs): total on/off %.3fx (saving %.1f%%), "
                            + "median of pair ratios %.3fx, pairs %.2f-%.2fx%n",
                        measuredChunks, onTotal / offTotal, 100.0 * (1.0 - onTotal / offTotal),
                        ratios.get(ratios.size() / 2), ratios.get(0), ratios.get(ratios.size() - 1)));
                }

                report.append(rows);

                // ---- End island window: the reference's transcription of the fork vs the library
                final List<Double> endJava = new ArrayList<>();
                final List<Double> endNative = new ArrayList<>();
                final byte[] islandPerms = perms(new net.minecraft.world.level.levelgen.synth.SimplexNoise(
                    randomState.getOrCreateRandomFactory(net.minecraft.resources.Identifier.withDefaultNamespace("bench_islands"))
                        .fromHashOf("islands"), true));
                final int columns = volume.sizeX() * volume.sizeZ();
                for (int round = 0; round < rounds; round++) {
                    final boolean javaFirst = (round & 1) == 0;
                    for (int pass = 0; pass < 2; pass++) {
                        final boolean runJava = javaFirst == (pass == 0);
                        final long t0 = System.nanoTime();
                        if (runJava) {
                            endIslandsJava(islandPerms, columns);
                        } else {
                            endIslandsNative(islandPerms, columns);
                        }
                        final double us = (System.nanoTime() - t0) / 1000.0;
                        (runJava ? endJava : endNative).add(us);
                    }
                }
                report.append(String.format("    %-30s %10.1f %10.1f %7.2f    (%d columns = one chunk's cell volume)%n",
                    "end islands", median(endJava), median(endNative), median(endJava) / median(endNative), columns));

                // ---- biome corner choice: the reference vs the library
                final List<Double> biomeJava = new ArrayList<>();
                final List<Double> biomeNative = new ArrayList<>();
                for (int round = 0; round < rounds; round++) {
                    final boolean javaFirst = (round & 1) == 0;
                    for (int pass = 0; pass < 2; pass++) {
                        final boolean runJava = javaFirst == (pass == 0);
                        final long t0 = System.nanoTime();
                        long checksum = 0;
                        for (int i = 0; i < 200_000; i++) {
                            final int x = (i * 37) & 0xFFFF;
                            final int y = (i * 13) & 0xFF;
                            final int z = (i * 61) & 0xFFFF;
                            checksum += runJava
                                ? io.papermc.paper.fastpaper.worldgen.FastPaperNoiseReference.biomeAccess(0x5EEDL, x, y, z)
                                : io.papermc.paper.fastpaper.worldgen.FastPaperNativeNoise.biomeAccessSample(0x5EEDL, x, y, z);
                        }
                        if (checksum == -1) {
                            throw new AssertionError("unreachable");
                        }
                        final double us = (System.nanoTime() - t0) / 1000.0;
                        (runJava ? biomeJava : biomeNative).add(us);
                    }
                }
                report.append(String.format("    %-30s %10.1f %10.1f %7.2f    (200k positions, %.1f -> %.1f ns/call)%n",
                    "biome corner", median(biomeJava), median(biomeNative), median(biomeJava) / median(biomeNative),
                    median(biomeJava) * 1000.0 / 200_000, median(biomeNative) * 1000.0 / 200_000));
            }

            LOG.info("[FastPaperGameTests] portm bench_noise (median of {}, alternating arm order):\n{}", rounds, report);
        } finally {
            if (saved != null) {
                setSwitch(saved);
            }
        }
        helper.succeed();
    }


    /** Keeps the filled buffer live so the JIT cannot drop the stores (a dead array made the first run read 1000x fast). */
    private static volatile double SINK;
    private static DensityBuffer KEEP_BUFFER;

    private static DensityBuffer buffer(final DensityVolume volume) {
        final DensityBuffer buffer = DensityBuffer.createUnpooled(volume.sizeX() * volume.sizeY() * volume.sizeZ());
        buffer.fill(0.0F);
        return buffer;
    }

    private static void nativeAddToVolume(final Noise layer, final MemorySegment segment, final DensityVolume volume,
                                          final double xzScale, final double yScale, final float amplitude,
                                          final boolean useFma) {
        final GradientNoise noise = (GradientNoise) layer;
        final MemorySegment perms = MemorySegment.ofArray(perms(noise));
        final double[] origin = offsets(noise);
        if (layer instanceof SmearedPerlinNoise smeared) {
            io.papermc.paper.fastpaper.worldgen.FastPaperNativeNoise.noisePerlinLegacyArea(perms,
                origin[0], origin[1], origin[2], fudgeYScale(smeared), segment,
                volume.sizeX(), volume.sizeY(), volume.sizeZ(),
                volume.minBlockX(), volume.minBlockY(), volume.minBlockZ(),
                volume.stepBlockX(), volume.stepBlockY(), volume.stepBlockZ(),
                xzScale, yScale, amplitude, useFma);
        } else {
            io.papermc.paper.fastpaper.worldgen.FastPaperNativeNoise.noisePerlinBaseArea(perms,
                origin[0], origin[1], origin[2], segment,
                volume.sizeX(), volume.sizeY(), volume.sizeZ(),
                volume.minBlockX(), volume.minBlockY(), volume.minBlockZ(),
                volume.stepBlockX(), volume.stepBlockY(), volume.stepBlockZ(),
                xzScale, yScale, amplitude, useFma);
        }
    }

    private static double fudgeYScale(final SmearedPerlinNoise noise) {
        try {
            final Field field = SmearedPerlinNoise.class.getDeclaredField("fudgeYScale");
            field.setAccessible(true);
            return field.getDouble(noise);
        } catch (final ReflectiveOperationException e) {
            throw new AssertionError("cannot read SmearedPerlinNoise#fudgeYScale", e);
        }
    }


    /** One chunk's biome fill plus doFill, in nanoseconds. */
    private static double chunkGenerationNanos(final ServerLevel level, final ProtoChunk chunk, final Dim dim,
                                               final RandomState randomState) {
        final StructureManager structures = noStructures(level);
        final long t0 = System.nanoTime();
        dim.generator.createBiomes(randomState, Blender.empty(), structures, chunk).join();
        dim.generator.fastpaper$fillNoiseForTest(chunk, randomState, structures);
        return System.nanoTime() - t0;
    }

    /** The density buffer sample the fill makes, one per chunk. */
    private static double fillNanos(final ServerLevel level, final Dim dim, final int cx, final int cz) {
        final RandomState randomState = randomState(level.registryAccess(), dim, SEEDS[0]);
        final DensityVolume volume = new DensityVolume(16, dim.height, 16, cx << 4, dim.minY, cz << 4);
        final DensitySampler.Bound sampler = randomState.getSampler(dim.settings.noiseRouter().finalDensity())
            .bind(SamplerContext.builder().enableCaches().build());
        sampler.sampleVolume(volume).close();
        final long t0 = System.nanoTime();
        try (var buffer = sampler.sampleVolume(volume)) {
            if (buffer.size() != volume.size()) {
                throw new AssertionError("unexpected density buffer size " + buffer.size());
            }
        }
        return System.nanoTime() - t0;
    }

    /** The whole {@code doFill} noise stage on a fresh chunk. */
    /** Bench only: one RandomState per settings, as a level has (a new one per chunk would time the sampler compile). */
    private static final boolean CONTIGUOUS = Boolean.getBoolean("fastpaper.maskedBench.contiguous");
    private static final java.util.Map<Object, RandomState> BENCH_STATES = new java.util.IdentityHashMap<>();

    private static double doFillNanos(final ServerLevel level, final Dim dim, final int cx, final int cz) {
        final RandomState randomState = BENCH_STATES.computeIfAbsent(dim.settings, k -> randomState(level.registryAccess(), dim, SEEDS[0]));
        final ProtoChunk chunk = newChunk(level, dim, cx, cz);
        final long t0 = System.nanoTime();
        dim.generator.fastpaper$fillNoiseForTest(chunk, randomState, noStructures(level));
        return System.nanoTime() - t0;
    }

    private static double biomeFillNanos(final ServerLevel level, final Dim dim, final int cx, final int cz) {
        final RandomState randomState = randomState(level.registryAccess(), dim, SEEDS[0]);
        final ProtoChunk chunk = newChunk(level, dim, cx, cz);
        final long t0 = System.nanoTime();
        dim.generator.createBiomes(randomState, Blender.empty(), noStructures(level), chunk).join();
        return System.nanoTime() - t0;
    }

    private static void endIslandsJava(final byte[] perms, final int columns) {
        float sink = 0.0F;
        for (int i = 0; i < columns; i++) {
            sink += io.papermc.paper.fastpaper.worldgen.FastPaperNoiseReference.endIslands(perms, (i * 7 % 16) * 4, (i * 11 % 16) * 4);
        }
        if (sink == Float.POSITIVE_INFINITY) {
            throw new AssertionError("unreachable");
        }
    }

    private static void endIslandsNative(final byte[] perms, final int columns) {
        final MemorySegment segment = MemorySegment.ofArray(perms);
        float sink = 0.0F;
        for (int i = 0; i < columns; i++) {
            sink += io.papermc.paper.fastpaper.worldgen.FastPaperNativeNoise.endIslandsSample(segment, (i * 7 % 16) * 4, (i * 11 % 16) * 4);
        }
        if (sink == Float.POSITIVE_INFINITY) {
            throw new AssertionError("unreachable");
        }
    }
    // ------------------------------------------------------------------ STEP 2: unit parity

    private static final class Difference extends RuntimeException {
        Difference(final String message) {
            super(message);
        }
    }

    /**
     * port-m STEP 2 (unit level): the same noise objects from the same seeds, the fork's Java path and
     * the library, element by element over large random coordinate volumes. Both
     * {@code USE_FMA} modes are covered on the native and reference side; the fork's own Java path can
     * only run the mode the JVM started with, which is reported and is what the
     * {@code -Dfastpaper.moonriseFma=false} run of this test switches.
     */
    static void parityNoise(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final Boolean saved = setSwitch(false);
        try {
            final boolean nativeAvailable = io.papermc.paper.fastpaper.worldgen.FastPaperNativeNoise.available();
            if (!nativeAvailable) {
                throw new AssertionError("masked parity_noise: the native noise library is not loaded");
            }
            final RegistryAccess registries = level.registryAccess();
            final boolean useFma = Boolean.parseBoolean(useFmaBranch());
            final Random random = new Random(0x5EED_0FL);

            final Map<String, Dim> dims = new LinkedHashMap<>();
            dims.put("overworld", overworld(registries, SEEDS[0]));
            dims.put("nether", nether(registries, SEEDS[0]));
            dims.put("end", end(registries, SEEDS[0]));
            dims.put("fixed", fixed(registries, SEEDS[1]));

            int comparisons = 0;
            long cells = 0;
            int perlinLayers = 0;
            int smearedLayers = 0;
            int referenceChecks = 0;

            for (final Map.Entry<String, Dim> entry : dims.entrySet()) {
                for (final Fixture fixture : fixtures(registries, entry.getValue(), SEEDS[0])) {
                    for (final Noise layer : layers(fixture.noise)) {
                        if (!(layer instanceof GradientNoise noise)) {
                            continue;
                        }
                        if (layer instanceof SmearedPerlinNoise) {
                            smearedLayers++;
                        } else if (layer instanceof PerlinNoise) {
                            perlinLayers++;
                        } else {
                            throw new AssertionError("unexpected noise layer " + layer.getClass());
                        }
                        final byte[] perms = perms(noise);
                        final MemorySegment segment = MemorySegment.ofArray(perms);
                        final double fudge = layer instanceof SmearedPerlinNoise smeared ? fudgeYScale(smeared) : 0.0;

                        for (int volumeIndex = 0; volumeIndex < 24; volumeIndex++) {
                            final DensityVolume volume = randomVolume(random);
                            final double xzScale = 0.02 + random.nextInt(50) * 0.005;
                            final double yScale = volumeIndex % 3 == 0 ? 0.0 : 0.01 + random.nextInt(40) * 0.01;
                            final float amplitude = 0.25F + random.nextInt(16) * 0.5F;

                            // the fork's Java path (the switch is off)
                            final DensityBuffer javaBuffer = buffer(volume);
                            layer.addToVolume(javaBuffer, volume, xzScale, yScale, amplitude);

                            // the library, with the fork's own arithmetic mode
                            final DensityBuffer nativeBuffer = buffer(volume);
                            nativeAddToVolume(layer, MemorySegment.ofArray(nativeBuffer.values), volume, xzScale, yScale,
                                amplitude, useFma);
                            compareFloats(javaBuffer.values, nativeBuffer.values, volume.size(),
                                entry.getKey() + "/" + fixture.label + "/" + layer.getClass().getSimpleName()
                                    + " volume " + volumeIndex + " (java vs native)");
                            comparisons++;
                            cells += volume.size();

                            // the reference implementation, in both modes, against the library
                            for (final boolean mode : new boolean[]{false, true}) {
                                final DensityBuffer referenceBuffer = buffer(volume);
                                final double[] origin = offsets(noise);
                                io.papermc.paper.fastpaper.worldgen.FastPaperNoiseReference.perlinArea(perms,
                                    origin[0], origin[1], origin[2], fudge, referenceBuffer.values,
                                    volume.sizeX(), volume.sizeY(), volume.sizeZ(),
                                    volume.minBlockX(), volume.minBlockY(), volume.minBlockZ(),
                                    volume.stepBlockX(), volume.stepBlockY(), volume.stepBlockZ(),
                                    xzScale, yScale, amplitude, mode);
                                final DensityBuffer modeBuffer = buffer(volume);
                                nativeAddToVolume(layer, MemorySegment.ofArray(modeBuffer.values), volume, xzScale, yScale,
                                    amplitude, mode);
                                compareFloats(referenceBuffer.values, modeBuffer.values, volume.size(),
                                    entry.getKey() + "/" + fixture.label + " volume " + volumeIndex
                                        + " (reference vs native, useFma=" + mode + ")");
                                referenceChecks++;
                            }
                        }
                    }
                }
            }

            // End islands and the biome corner, on random positions
            final var simplex = new net.minecraft.world.level.levelgen.synth.SimplexNoise(
                randomState(registries, dims.get("end"), SEEDS[0]).getOrCreateRandomFactory(
                    net.minecraft.resources.Identifier.withDefaultNamespace("portm_islands")).fromHashOf("islands"), true);
            final byte[] islandPerms = perms(simplex);
            final MemorySegment islandSegment = MemorySegment.ofArray(islandPerms);
            for (int i = 0; i < 4096; i++) {
                final int x = random.nextInt(1 << 16) - (1 << 15);
                final int z = random.nextInt(1 << 16) - (1 << 15);
                final float expected = io.papermc.paper.fastpaper.worldgen.FastPaperNoiseReference.endIslands(islandPerms, x, z);
                final float actual = io.papermc.paper.fastpaper.worldgen.FastPaperNativeNoise.endIslandsSample(islandSegment, x, z);
                if (Float.floatToRawIntBits(expected) != Float.floatToRawIntBits(actual)) {
                    throw new Difference("end islands at (" + x + ", " + z + ") " + expected + " vs " + actual);
                }
            }
            for (int i = 0; i < 200_000; i++) {
                final long seed = random.nextLong();
                final int x = random.nextInt(1 << 16) - (1 << 15);
                final int y = random.nextInt(512) - 64;
                final int z = random.nextInt(1 << 16) - (1 << 15);
                final int expected = io.papermc.paper.fastpaper.worldgen.FastPaperNoiseReference.biomeAccess(seed, x, y, z);
                final int actual = io.papermc.paper.fastpaper.worldgen.FastPaperNativeNoise.biomeAccessSample(seed, x, y, z);
                if (expected != actual) {
                    throw new Difference("biome corner at seed " + seed + " (" + x + ", " + y + ", " + z + ") "
                        + expected + " vs " + actual);
                }
            }

            LOG.info("[FastPaperGameTests] masked parity_noise: {} perlin layers and {} smeared layers, {} java-vs-native volume "
                + "comparisons ({} cells), {} reference-vs-native comparisons in both FMA modes, 4096 end-island and "
                + "200000 biome-corner positions: 0 differences. USE_FMA of this JVM = {}",
                perlinLayers, smearedLayers, comparisons, cells, referenceChecks, useFma);
        } finally {
            if (saved != null) {
                setSwitch(saved);
            }
        }
        helper.succeed();
    }

    private static DensityVolume randomVolume(final Random random) {
        final int sizeX = 1 + random.nextInt(8);
        final int sizeY = 1 + random.nextInt(9);
        final int sizeZ = 1 + random.nextInt(8);
        final int stepX = 1 + random.nextInt(5);
        final int stepY = 1 + random.nextInt(3);
        final int stepZ = 1 + random.nextInt(5);
        final int minX = random.nextInt(1 << 22) - (1 << 21);
        final int minY = random.nextInt(400) - 200;
        final int minZ = random.nextInt(1 << 22) - (1 << 21);
        return new DensityVolume(sizeX, sizeY, sizeZ, minX, minY, minZ, stepX, stepY, stepZ);
    }

    private static void compareFloats(final float[] expected, final float[] actual, final int size, final String label) {
        for (int i = 0; i < size; i++) {
            if (Float.floatToRawIntBits(expected[i]) != Float.floatToRawIntBits(actual[i])) {
                throw new Difference(label + ": cell " + i + " " + expected[i] + " vs " + actual[i]);
            }
        }
    }

    // ------------------------------------------------------------------ STEP 2: chunk parity

    private record Gen(Dim dim, int cx, int cz) {
    }

    private static ProtoChunk generate(final ServerLevel level, final Dim dim, final int cx, final int cz,
                                       final long seed, final boolean nativeNoise) {
        if (setSwitch(nativeNoise) == null) {
            throw new AssertionError("masked parity_chunks: the switch " + SWITCH_FIELD + " does not exist");
        }
        // one RandomState per settings and seed, as a level has (shared sampler nodes, so per-node caches line up)
        final RandomState randomState = PARITY_STATES.computeIfAbsent(java.util.List.of(dim.settings, seed),
            k -> randomState(level.registryAccess(), dim, seed));
        final ProtoChunk chunk = newChunk(level, dim, cx, cz);
        dim.generator.createBiomes(randomState, Blender.empty(), structures, chunk).join();
        dim.generator.fastpaper$fillNoiseForTest(chunk, randomState, structures);
        primeClientHeightmaps(chunk);
        return chunk;
    }

    private static StructureManager structures;
    private static final java.util.Map<Object, RandomState> PARITY_STATES = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * port-m STEP 2 (chunk level): 300+ chunks from the same {@link RandomState}, generated with the
     * switch off and with it on, compared in every respect. With the port absent both arms are the
     * Java path, so this has to be green before the hooks exist.
     */
    static void parityChunks(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final Boolean saved = switchValue();
        try {
            final RegistryAccess registries = level.registryAccess();
            structures = noStructures(level);
            final Dim overworld = overworld(registries, SEEDS[0]);
            final Dim nether = nether(registries, SEEDS[0]);
            final Dim end = end(registries, SEEDS[0]);

            final List<Gen> plan = new ArrayList<>();
            // 200 overworld chunks on a scattered grid: this covers oceans, mountains, deep dark, badlands,
            // mushroom fields and borders without hunting biomes (each chunk is ~1/6 of the plan's time)
            for (int i = 0; i < 200; i++) {
                final int cx = (i % 20) * 61 - 610 + (i / 100) * 8000;
                final int cz = (i / 20) * 61 - 305;
                plan.add(new Gen(overworld, cx, cz));
            }
            // a contiguous 12x12 block in raster order: every chunk has generated west and north neighbours
            for (int i = 0; i < 144; i++) {
                plan.add(new Gen(overworld, 3000 + i % 12, -2000 + i / 12));
            }
            for (int i = 0; i < 60; i++) {
                plan.add(new Gen(nether, (i % 10) * 37 - 180, (i / 10) * 41 - 120));
            }
            for (int i = 0; i < 60; i++) {
                // the centre island and a ring of outer islands
                plan.add(new Gen(end, (i % 10) * 173 - 800, (i / 10) * 149 - 400));
            }

            int generations = 0;
            int index = 0;
            int tickingSections = 0;
            for (final Gen gen : plan) {
                final String label = gen.dim.name + " (" + gen.cx + "," + gen.cz + ") seed " + SEEDS[0];
                final ProtoChunk off = generate(level, gen.dim, gen.cx, gen.cz, SEEDS[0], false);
                // the harness itself must be deterministic: every so often, regenerate the off arm
                if (index % 40 == 0) {
                    compare(off, generate(level, gen.dim, gen.cx, gen.cz, SEEDS[0], false), label + " [off-vs-off]");
                }
                index++;
                for (final LevelChunkSection section : off.getSections()) {
                    if (section.moonrise$getTickingBlockList().size() > 0) {
                        tickingSections++;
                    }
                }
                final ProtoChunk on = generate(level, gen.dim, gen.cx, gen.cz, SEEDS[0], true);
                try {
                    compare(off, on, label);
                } catch (final Difference difference) {
                    LOG.error("[FastPaperGameTests] masked parity: FIRST DIFFERENCE {}", difference.getMessage());
                    throw difference;
                }
                generations += 2;
            }
            if (tickingSections == 0) {
                throw new AssertionError("masked parity: no section had a ticking-block list, so its order was not checked");
            }

            LOG.info("[FastPaperGameTests] masked parity_chunks: {} chunk generations compared (overworld, nether, end), "
                + "{} sections carried a ticking-block list (order compared), switches on/off: 0 differences",
                generations, tickingSections);
        } finally {
            if (saved != null) {
                setSwitch(saved);
            }
        }
        helper.succeed();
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
                            throw new Difference(label + ": biome at section " + i + " (" + qx + "," + qy + "," + qz + ") "
                                + biomeName(ba) + " vs " + biomeName(bb));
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
                            throw new Difference(label + ": heightmap " + type + " at (" + x + "," + z + ") "
                                + ha.getFirstAvailable(x, z) + " vs " + hb.getFirstAvailable(x, z));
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
                    throw new Difference(label + ": post-processing section " + i + " offset " + j + " "
                        + pppa[i].getShort(j) + " vs " + pppb[i].getShort(j));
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

    private static String biomeName(final Holder<Biome> biome) {
        return biome.unwrapKey().map(key -> key.identifier().getPath()).orElse("?");
    }

    // ------------------------------------------------------------------ lab/masked-branches

    private static Dim variant(final RegistryAccess registries, final long seed, final ResourceKey<NoiseGeneratorSettings> key, final String name) {
        final Holder.Reference<NoiseGeneratorSettings> holder = settingsHolder(registries, key);
        final MultiNoiseBiomeSource source = MultiNoiseBiomeSource.createFromPreset(
            registries.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST).get(MultiNoiseBiomeSourceParameterLists.OVERWORLD).orElseThrow());
        final NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(source, holder);
        return dim(name, generator, holder.value(), holder.value().noiseSettings().minY(), holder.value().noiseSettings().height(),
            RandomState.create(registries.lookupOrThrow(Registries.NOISE), seed, holder.value()));
    }

    private static List<Dim> allDims(final RegistryAccess registries, final long seed) {
        return List.of(
            overworld(registries, seed),
            nether(registries, seed),
            end(registries, seed),
            variant(registries, seed, NoiseGeneratorSettings.AMPLIFIED, "amplified"),
            variant(registries, seed, NoiseGeneratorSettings.LARGE_BIOMES, "large_biomes"),
            variant(registries, seed, NoiseGeneratorSettings.CAVES, "caves"),
            variant(registries, seed, NoiseGeneratorSettings.FLOATING_ISLANDS, "floating_islands"));
    }

    /**
     * In-process A/B of the whole noise fill ({@code doFill}) on fresh chunks: ABBA rounds, the switch flipped between
     * blocks, median ns per chunk per arm and their ratio. Also prints the branch counters for the "on" arm.
     */
    static void benchFill(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final Boolean saved = switchValue();
        final StringBuilder report = new StringBuilder();
        try {
            final RegistryAccess registries = level.registryAccess();
            for (final Dim dim : List.of(overworld(registries, SEEDS[0]), nether(registries, SEEDS[0]), end(registries, SEEDS[0]), variant(registries, SEEDS[0], NoiseGeneratorSettings.AMPLIFIED, "amplified"))) {
                final int chunks = Integer.getInteger("fastpaper.maskedBench.chunks", 48);
                io.papermc.paper.fastpaper.worldgen.FastPaperLazyDensity.INTERVAL_NANOS.reset();
                io.papermc.paper.fastpaper.worldgen.FastPaperLazyDensity.SAMPLE_NANOS.reset();
                io.papermc.paper.fastpaper.worldgen.FastPaperLazyDensity.TIMED_FILLS.reset();
                final int rounds = Integer.getInteger("fastpaper.maskedBench.rounds", 8);
                // warm-up both arms
                for (int w = 0; w < 2; w++) {
                    for (final boolean arm : new boolean[]{false, true}) {
                        setSwitch(arm);
                        for (int i = 0; i < chunks; i++) {
                            doFillNanos(level, dim, 4000 + i * 7, -3000 + w * 31);
                        }
                    }
                }
                final double[] offRounds = new double[rounds];
                final double[] onRounds = new double[rounds];
                for (int r = 0; r < rounds; r++) {
                    final boolean[] order = (r % 2 == 0) ? new boolean[]{false, true} : new boolean[]{true, false};
                    for (final boolean arm : order) {
                        setSwitch(arm);
                        // both arms fill the same chunks: without this the second arm reads the first arm's border corners
                        io.papermc.paper.fastpaper.worldgen.FastPaperLazyDensity.CornerShare.clear();
                        double total = 0;
                        for (int i = 0; i < chunks; i++) {
                            // the same chunks in both arms of a round, different chunks each round
                            total += CONTIGUOUS
                                ? doFillNanos(level, dim, i % 8 - 200 + r * 1000, i / 8 - 150) // raster order, neighbours adjacent
                                : doFillNanos(level, dim, (i % 8) * 53 - 200 + r * 1000, (i / 8) * 47 - 150);
                        }
                        (arm ? onRounds : offRounds)[r] = total / chunks;
                    }
                }
                // fill split with the switch(es) on
                io.papermc.paper.fastpaper.worldgen.FastPaperFillStats.resetStats();
                io.papermc.paper.fastpaper.worldgen.FastPaperFillStats.stats = true;
                setSwitch(true);
                for (int i = 0; i < chunks; i++) {
                    doFillNanos(level, dim, (i % 8) * 53 - 200, (i / 8) * 47 - 150);
                }
                io.papermc.paper.fastpaper.worldgen.FastPaperFillStats.stats = false;
                final double[] ratios = new double[rounds];
                for (int r = 0; r < rounds; r++) {
                    ratios[r] = onRounds[r] / offRounds[r];
                }
                Arrays.sort(ratios);
                Arrays.sort(offRounds);
                Arrays.sort(onRounds);
                report.append(String.format(java.util.Locale.ROOT, "  %-10s doFill off %.0f us, on %.0f us per chunk (median of %d); on/off ratio median %.3f [min %.3f, max %.3f]%n    %s%n",
                    dim.name, offRounds[rounds / 2] / 1000.0, onRounds[rounds / 2] / 1000.0, rounds, ratios[rounds / 2], ratios[0], ratios[rounds - 1],
                    io.papermc.paper.fastpaper.worldgen.FastPaperFillStats.statsLine()));
                report.append(io.papermc.paper.fastpaper.worldgen.FastPaperLazyDensity.nodeReport());
            }
            LOG.info("[FastPaperGameTests] masked bench_fill:\n{}", report);
        } finally {
            if (saved != null) {
                setSwitch(saved);
            }
        }
        helper.succeed();
    }

    /** Density split: finalDensity over the block volume vs over the cell-corner grid only (same chunks, fresh caches). */
    static void benchDensitySplit(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final StringBuilder report = new StringBuilder();
        final RegistryAccess registries = level.registryAccess();
        for (final Dim dim : List.of(overworld(registries, SEEDS[0]), end(registries, SEEDS[0]))) {
            final RandomState randomState = randomState(registries, dim, SEEDS[0]);
            final DensitySampler sampler = randomState.getSampler(dim.settings.noiseRouter().finalDensity());
            final int cellH = dim.name.equals("end") ? 4 : 8;
            final int cellW = dim.name.equals("end") ? 8 : 4;
            final double[][] times = new double[2][15];
            for (int r = 0; r < 17; r++) {
                for (int arm = 0; arm < 2; arm++) {
                    long total = 0;
                    for (int i = 0; i < 32; i++) {
                        final int cx = (i % 8) * 31 + r * 300;
                        final int cz = (i / 8) * 29;
                        final DensityVolume volume = arm == 0
                            ? new DensityVolume(16, dim.height, 16, cx << 4, dim.minY, cz << 4)
                            : new DensityVolume(16 / cellW + 1, dim.height / cellH + 1, 16 / cellW + 1, cx << 4, dim.minY, cz << 4, cellW, cellH, cellW);
                        final SamplerContext context = SamplerContext.builder().enableCaches().build();
                        final long t0 = System.nanoTime();
                        sampler.bind(context).sampleVolume(volume).close();
                        total += System.nanoTime() - t0;
                    }
                    if (r >= 2) {
                        times[arm][r - 2] = total / 32.0;
                    }
                }
            }
            Arrays.sort(times[0]);
            Arrays.sort(times[1]);
            report.append(String.format(java.util.Locale.ROOT, "  %-10s finalDensity block volume %.0f us, corner grid only %.0f us per chunk (median)%n",
                dim.name, times[0][7] / 1000.0, times[1][7] / 1000.0));
        }
        LOG.info("[FastPaperGameTests] masked bench_density_split:\n{}", report);
        helper.succeed();
    }

    /** Prints the finalDensity sampler tree down to the interpolated nodes (their inputs elided). */
    static void dumpTree(final GameTestHelper helper) {
        final RegistryAccess registries = helper.getLevel().registryAccess();
        for (final Dim dim : List.of(overworld(registries, SEEDS[0]), nether(registries, SEEDS[0]), end(registries, SEEDS[0]))) {
            final RandomState randomState = randomState(registries, dim, SEEDS[0]);
            final StringBuilder out = new StringBuilder();
            tree(randomState.getSampler(dim.settings.noiseRouter().finalDensity()), 0, out);
            LOG.info("[FastPaperGameTests] masked tree {}:\n{}", dim.name, out);
        }
        helper.succeed();
    }

    private static void tree(final Object node, final int depth, final StringBuilder out) {
        out.append("  ".repeat(depth)).append(node.getClass().getName().substring(node.getClass().getName().lastIndexOf('.') + 1));
        final Class<?> type = node.getClass();
        if (!type.isRecord()) {
            out.append(" (not a record)\n");
            return;
        }
        final StringBuilder scalars = new StringBuilder();
        final List<Object> children = new ArrayList<>();
        for (final java.lang.reflect.RecordComponent component : type.getRecordComponents()) {
            try {
                final java.lang.reflect.Method accessor = component.getAccessor();
                accessor.setAccessible(true);
                final Object value = accessor.invoke(node);
                if (value instanceof DensitySampler) {
                    children.add(value);
                } else {
                    scalars.append(' ').append(component.getName()).append('=').append(String.valueOf(value).replaceAll("@[0-9a-f]+", ""));
                }
            } catch (final ReflectiveOperationException e) {
                scalars.append(" ?");
            }
        }
        out.append(scalars.length() > 160 ? scalars.substring(0, 160) + "..." : scalars).append('\n');
        if (type.getName().contains("InterpolatedFunction") && !Boolean.getBoolean("fastpaper.maskedTest.expand")) {
            out.append("  ".repeat(depth + 1)).append("(cell-grid input elided)\n");
            return;
        }
        for (final Object child : children) {
            tree(child, depth + 1, out);
        }
    }
}
