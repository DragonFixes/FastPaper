package io.papermc.paper.fastpaper.gametest;

import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import it.unimi.dsi.fastutil.shorts.ShortList;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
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
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.biome.TheEndBiomeSource;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.ticks.ProtoChunkTicks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * FastPaper - the FastNoise (ZenXArch) surface-building port (batch port-l).
 * <p>
 * {@code portl_bench_surface} times the biome, fill-from-noise and surface-build steps on fresh {@link ProtoChunk}s
 * so the port's worth can be judged before writing it. {@code portl_parity_surface} generates the same chunks twice
 * from the same {@link RandomState} - once with the switches off, once with them on - and compares every block state,
 * biome cell, heightmap, Moonrise section counter and ticking-list entry, block entity, scheduled tick and
 * post-processing offset, printing the first difference with its position.
 * <p>
 * The suite's world is superflat with structures disabled, so the tests build the real overworld / nether / end noise
 * generators from the level's registries and drive them on {@link ProtoChunk}s far from the test grid. The generator's
 * private {@code createNoiseChunk}, {@code doFill} and {@code buildSurface} are called through reflection, in the order
 * {@code buildTerrain} calls them and on a single {@link NoiseChunk}, so no production hook is needed and this file
 * passes on the unmodified tree. The switches are read through reflection for the same reason.
 */
final class FastPaperPortTestsL {

    private FastPaperPortTestsL() {
    }

    private static final Logger LOG = LoggerFactory.getLogger("FastPaperGameTests");

    private static final String SURFACE_CLASS = "io.papermc.paper.fastpaper.worldgen.FastPaperFastSurface";
    private static final String SURFACE_FIELD = "FASTPAPER_FAST_SURFACE";
    private static final String BIOME_CACHE_CLASS = "io.papermc.paper.fastpaper.worldgen.FastPaperSurfaceBiomeCache";
    private static final String BIOME_CACHE_FIELD = "FASTPAPER_FAST_SURFACE_BIOME_CACHE";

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

    private static final String[][] PORT_SWITCHES = {
        {SURFACE_CLASS, SURFACE_FIELD}, {BIOME_CACHE_CLASS, BIOME_CACHE_FIELD}
    };

    /** Sets every port switch at once; returns true when at least one switch exists (i.e. the port is in this tree). */
    private static boolean setAll(final boolean value) {
        boolean any = false;
        for (final String[] entry : PORT_SWITCHES) {
            any |= setSwitch(entry[0], entry[1], value) != null;
        }
        return any;
    }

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

    // ------------------------------------------------------------------ the three generation steps, by reflection

    private static final Method CREATE_NOISE_CHUNK = method("createNoiseChunk",
        ChunkAccess.class, StructureManager.class, Blender.class, RandomState.class, NoiseSettings.class);
    private static final Method DO_FILL = method("doFill", NoiseChunk.class, ChunkAccess.class);
    private static final Method BUILD_SURFACE = method("buildSurface",
        ChunkAccess.class, NoiseChunk.class, RandomState.class, BiomeManager.class, Set.class, MaterialRule.class, ServerLevel.class);

    private static Method method(final String name, final Class<?>... parameterTypes) {
        try {
            final Method method = NoiseBasedChunkGenerator.class.getDeclaredMethod(name, parameterTypes);
            method.setAccessible(true);
            return method;
        } catch (final ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static void call(final Method method, final Object receiver, final Object... arguments) {
        try {
            method.invoke(receiver, arguments);
        } catch (final ReflectiveOperationException e) {
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("portl: cannot call " + method.getName(), e);
        }
    }

    private static <T> T callChecked(final Method method, final Object receiver, final Object... arguments) {
        try {
            @SuppressWarnings("unchecked")
            final T value = (T) method.invoke(receiver, arguments);
            return value;
        } catch (final ReflectiveOperationException e) {
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("portl: cannot call " + method.getName(), e);
        }
    }

    private static NoiseChunk createNoiseChunk(final ServerLevel level, final Dim dim, final ChunkAccess chunk, final RandomState randomState, final StructureManager structures) {
        final NoiseSettings noiseSettings = dim.settings.noiseSettings().clampToHeightAccessor(chunk.getHeightAccessorForGeneration());
        return callChecked(CREATE_NOISE_CHUNK, dim.generator, chunk, structures, Blender.empty(), randomState, noiseSettings);
    }

    private static NoiseChunk createNoiseChunk(final ServerLevel level, final Dim dim, final ChunkAccess chunk, final RandomState randomState, final StructureManager structures, final Blender blender) {
        final NoiseSettings noiseSettings = dim.settings.noiseSettings().clampToHeightAccessor(chunk.getHeightAccessorForGeneration());
        return callChecked(CREATE_NOISE_CHUNK, dim.generator, chunk, structures, blender, randomState, noiseSettings);
    }

    /**
     * The two production steps the surface builder sits after, in {@code buildTerrain}'s order on one NoiseChunk:
     * {@code doFill} then {@code buildSurface}. The carver step is skipped (it needs a WorldGenRegion this harness
     * cannot build, and it is not part of this batch).
     */
    private static void fillAndSurface(final ServerLevel level, final Dim dim, final ChunkAccess chunk, final RandomState randomState, final StructureManager structures, final Neighbourhood neighbourhood, final boolean @org.jspecify.annotations.Nullable [] guardOut) {
        try (final NoiseChunk noiseChunk = createNoiseChunk(level, dim, chunk, randomState, structures)) {
            final BiomeManager biomeManager = biomeManager(level, dim, randomState, neighbourhood);
            call(DO_FILL, dim.generator, noiseChunk, chunk);
            if (guardOut != null) {
                guardOut[0] = fastPathTaken(chunk, neighbourhood.biomes);
            }
            call(BUILD_SURFACE, dim.generator, chunk, noiseChunk, randomState, biomeManager, neighbourhood.biomes,
                dim.settings.materialRule().value(), level);
        }
    }

    /**
     * The chunk and its eight neighbours, biomes filled - what the chunk system hands {@code buildTerrain}.
     * <p>
     * Production's {@code possibleBiomes} is {@code collectPossibleBiomes(region, 1)}, which reads the biome palette
     * of exactly these nine chunks and keeps only the generator's own biomes; production's {@code BiomeManager} is
     * {@code region.getBiomeManager()}, whose resolver is {@code LevelReader#getNoiseBiome}: the biome read straight
     * out of the chunk that contains the quart position (falling back to an uncached sample outside the region). Both
     * are reproduced here, so the surface step asks the same questions of the same data at the same cost. The
     * neighbours only ever have their biomes filled, so they cost almost nothing to keep.
     */
    private record Neighbourhood(Set<Holder<Biome>> biomes, ProtoChunk[] chunks, int cx, int cz) {
    }

    /** {@code LevelReader#getNoiseBiome} over the nine chunks: the biome comes from the chunk's own palette. */
    private record RegionBiomeResolver(ProtoChunk[] chunks, int cx, int cz, BiomeResolver outside) implements BiomeResolver {
        @Override
        public Holder<Biome> getNoiseBiome(final int quartX, final int quartY, final int quartZ) {
            final int dx = QuartPos.toSection(quartX) - this.cx;
            final int dz = QuartPos.toSection(quartZ) - this.cz;
            if (dx >= -1 && dx <= 1 && dz >= -1 && dz <= 1) {
                // ChunkAccess#getNoiseBiome reads the section palette; the only difference is that it refuses a chunk
                // whose sections are all air ("asking for biomes before we have biomes") and these neighbours are
                // biomes-only. Same clamping, same palette read.
                final ProtoChunk chunk = this.chunks[(dz + 1) * 3 + (dx + 1)];
                final LevelChunkSection[] sections = chunk.getSections();
                int sectionY = (quartY >> QuartPos.BITS) - chunk.getMinSectionY();
                int rel = quartY & QuartPos.MASK;
                if (sectionY < 0) {
                    sectionY = 0;
                    rel = 0;
                } else if (sectionY >= sections.length) {
                    sectionY = sections.length - 1;
                    rel = QuartPos.MASK;
                }
                return sections[sectionY].getNoiseBiome(quartX & QuartPos.MASK, rel, quartZ & QuartPos.MASK);
            }
            return this.outside.getNoiseBiome(quartX, quartY, quartZ);
        }
    }

    private static Neighbourhood neighbourhood(final ServerLevel level, final Dim dim, final RandomState randomState, final StructureManager structures, final int cx, final int cz) {
        final Set<Holder<Biome>> biomes = new ObjectOpenHashSet<>();
        final ProtoChunk[] chunks = new ProtoChunk[9];
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                final ProtoChunk neighbour = newChunk(level, dim, cx + dx, cz + dz);
                dim.generator.createBiomes(randomState, Blender.empty(), structures, neighbour).join();
                chunks[(dz + 1) * 3 + (dx + 1)] = neighbour;
                neighbour.collectBiomesInPalette(biomes);
            }
        }
        biomes.retainAll(dim.generator.getBiomeSource().possibleBiomes());
        return new Neighbourhood(Set.copyOf(biomes), chunks, cx, cz);
    }

    private static BiomeManager biomeManager(final ServerLevel level, final Dim dim, final RandomState randomState, final Neighbourhood neighbourhood) {
        return new BiomeManager(
            new RegionBiomeResolver(neighbourhood.chunks, neighbourhood.cx, neighbourhood.cz,
                dim.generator.getBiomeSource().createUncachedResolver(randomState)),
            level.worldGenSettings.options().biomeZoomSeed());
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
            throw new AssertionError("portl parity: no chunk found for biome(s) " + Arrays.toString(needles));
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
            throw new AssertionError("portl parity: no biome-border chunk found");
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

    private record BenchCase(Dim dim, int cx, int cz, long seed, Neighbourhood neighbourhood) {
    }

    private static final int BENCH_CHUNKS_PER_DIM_SEED = 100;

    private static List<BenchCase> benchCases(final ServerLevel level, final RegistryAccess registries) {
        final List<BenchCase> cases = new ArrayList<>();
        final StructureManager structures = noStructures(level);
        for (int seedIndex = 0; seedIndex < SEEDS.length; seedIndex++) {
            final long seed = SEEDS[seedIndex];
            for (final boolean isEnd : new boolean[]{false, true}) {
                final Dim dim = isEnd ? end(registries, seed) : overworld(registries, seed);
                final RandomState randomState = randomState(registries, dim, seed);
                for (int i = 0; i < BENCH_CHUNKS_PER_DIM_SEED; i++) {
                    final int cx = (i % 10) * 97 - 500 + seedIndex * 3000 + (isEnd ? 20000 : 0);
                    final int cz = (i / 10) * 89 - 440 + seedIndex * 3000;
                    cases.add(new BenchCase(dim, cx, cz, seed,
                        neighbourhood(level, dim, randomState, structures, cx, cz)));
                }
            }
        }
        return cases;
    }

    /** Per-step microseconds per chunk, plus how often the surface rule asked for a biome. */
    private record BenchResult(double biomeMicros, double fillMicros, double surfaceMicros, double biomeLookups, int chunks) {
    }

    /**
     * Counts the biome lookups the surface step makes. {@code MaterialRuleContext} is handed
     * {@code biomeManager::getBiome}, so every one of them passes through here; the answers are untouched.
     */
    private static final class CountingBiomeManager extends BiomeManager {
        private long calls;

        CountingBiomeManager(final BiomeResolver resolver, final long seed) {
            super(resolver, seed);
        }

        @Override
        public Holder<Biome> getBiome(final BlockPos pos) {
            this.calls++;
            return super.getBiome(pos);
        }
    }

    private static CountingBiomeManager countingBiomeManager(final ServerLevel level, final Dim dim, final RandomState randomState, final Neighbourhood neighbourhood) {
        return new CountingBiomeManager(
            new RegionBiomeResolver(neighbourhood.chunks, neighbourhood.cx, neighbourhood.cz,
                dim.generator.getBiomeSource().createUncachedResolver(randomState)),
            level.worldGenSettings.options().biomeZoomSeed());
    }

    /** One BenchResult per dimension name, plus an "all" entry. */
    private static Map<String, BenchResult> benchArm(final ServerLevel level, final List<BenchCase> cases) {
        final StructureManager structures = noStructures(level);
        final Map<String, long[]> perDim = new LinkedHashMap<>();
        for (final BenchCase benchCase : cases) {
            final Dim dim = benchCase.dim;
            final RandomState randomState = randomState(level.registryAccess(), dim, benchCase.seed);
            final long[] totals = perDim.computeIfAbsent(dim.name, key -> new long[6]);

            final ProtoChunk biomeChunk = newChunk(level, dim, benchCase.cx, benchCase.cz);
            final long t0 = System.nanoTime();
            dim.generator.createBiomes(randomState, Blender.empty(), structures, biomeChunk).join();
            totals[0] += System.nanoTime() - t0;

            final ProtoChunk chunk = newChunk(level, dim, benchCase.cx, benchCase.cz);
            dim.generator.createBiomes(randomState, Blender.empty(), structures, chunk).join();
            final CountingBiomeManager biomeManager = countingBiomeManager(level, dim, randomState, benchCase.neighbourhood);
            try (final NoiseChunk noiseChunk = createNoiseChunk(level, dim, chunk, randomState, structures)) {
                final long t1 = System.nanoTime();
                call(DO_FILL, dim.generator, noiseChunk, chunk);
                final long t2 = System.nanoTime();
                call(BUILD_SURFACE, dim.generator, chunk, noiseChunk, randomState, biomeManager, benchCase.neighbourhood.biomes,
                    dim.settings.materialRule().value(), level);
                final long t3 = System.nanoTime();
                totals[1] += t2 - t1;
                totals[2] += t3 - t2;
                totals[3] += biomeManager.calls;
                totals[4] += 1;
            }
        }

        final Map<String, BenchResult> result = new LinkedHashMap<>();
        final long[] all = new long[6];
        for (final Map.Entry<String, long[]> entry : perDim.entrySet()) {
            final long[] totals = entry.getValue();
            result.put(entry.getKey(), new BenchResult(totals[0] / 1000.0 / totals[4], totals[1] / 1000.0 / totals[4],
                totals[2] / 1000.0 / totals[4], totals[3] / (double) totals[4], (int) totals[4]));
            for (int i = 0; i < 6; i++) {
                all[i] += totals[i];
            }
        }
        result.put("all", new BenchResult(all[0] / 1000.0 / all[4], all[1] / 1000.0 / all[4],
            all[2] / 1000.0 / all[4], all[3] / (double) all[4], (int) all[4]));
        return result;
    }

    private static double median(final List<BenchResult> samples, final int index) {
        final List<Double> values = new ArrayList<>();
        for (final BenchResult sample : samples) {
            values.add(switch (index) {
                case 0 -> sample.biomeMicros;
                case 1 -> sample.fillMicros;
                case 2 -> sample.surfaceMicros;
                default -> sample.biomeLookups;
            });
        }
        values.sort(Double::compare);
        return values.get(values.size() / 2);
    }

    /**
     * port-l STEP 1 + STEP 3: how much of the measurable chunk-generation work the surface step is on this fork, and
     * the speed-up each switch buys. Measurable here = biome fill (createBiomes) + fill from noise (doFill) + surface
     * build (MaterialSystem#buildSurface). The carver step needs a WorldGenRegion the game test cannot build and is not
     * part of this batch. Every configuration is measured three times, alternating, and the median reported.
     */
    static void benchSurface(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final RegistryAccess registries = level.registryAccess();
        final Boolean[] saved = snapshotSwitches();
        final boolean portPresent = setAll(false);
        final List<BenchCase> cases = benchCases(level, registries);

        final Map<String, Runnable> configs = new LinkedHashMap<>();
        configs.put("vanilla", () -> setAll(false));
        configs.put("surface", () -> {
            setAll(false);
            setSwitch(SURFACE_CLASS, SURFACE_FIELD, true);
        });
        configs.put("surface+bio", () -> {
            setAll(false);
            setSwitch(SURFACE_CLASS, SURFACE_FIELD, true);
            setSwitch(BIOME_CACHE_CLASS, BIOME_CACHE_FIELD, true);
        });
        configs.put("all", () -> setAll(portPresent));

        final Map<String, List<BenchResult>> samples = new LinkedHashMap<>();
        for (final String config : configs.keySet()) {
            for (final String dim : new String[]{"overworld", "end", "all"}) {
                samples.put(config + "|" + dim, new ArrayList<>());
            }
        }
        int chunks = 0;
        try {
            // a warm-up arm, so every round measures compiled code, and a collection before each arm: the arms
            // allocate a fresh chunk per case, which otherwise lands in a different config's round
            setAll(false);
            benchArm(level, cases.subList(0, Math.min(40, cases.size())));
            final List<Map.Entry<String, Runnable>> order = new ArrayList<>(configs.entrySet());
            for (int round = 0; round < 5; round++) {
                // alternate the order every round, so a drift inside a round is not attributed to the later configs
                final List<Map.Entry<String, Runnable>> roundOrder = (round & 1) == 0 ? order : new ArrayList<>(order.reversed());
                for (final Map.Entry<String, Runnable> config : roundOrder) {
                    config.getValue().run();
                    System.gc();
                    final Map<String, BenchResult> result = benchArm(level, cases);
                    for (final Map.Entry<String, BenchResult> entry : result.entrySet()) {
                        samples.get(config.getKey() + "|" + entry.getKey()).add(entry.getValue());
                        chunks = entry.getValue().chunks;
                    }
                }
            }
        } finally {
            restoreSwitches(saved);
        }

        final StringBuilder report = new StringBuilder();
        report.append(String.format("    %-12s %-10s | %10s %10s %10s | %10s %10s%n",
            "config", "dim", "biome us", "fill us", "surface us", "total us", "biome lookups"));
        report.append(String.format("    (%d rounds, median)%n", 5));
        for (final String config : configs.keySet()) {
            for (final String dim : new String[]{"overworld", "end", "all"}) {
                final List<BenchResult> rows = samples.get(config + "|" + dim);
                final double biome = median(rows, 0);
                final double fill = median(rows, 1);
                final double surface = median(rows, 2);
                report.append(String.format("    %-12s %-10s | %10.1f %10.1f %10.1f | %10.1f %10.1f%n", config, dim,
                    biome, fill, surface, biome + fill + surface, median(rows, 3)));
            }
        }

        final List<BenchResult> vanilla = samples.get("vanilla|all");
        final List<BenchResult> vanillaOverworld = samples.get("vanilla|overworld");
        final List<BenchResult> all = samples.get("all|all");
        final double vanillaSurface = median(vanilla, 2);
        final double vanillaTotal = median(vanilla, 0) + median(vanilla, 1) + vanillaSurface;
        final double allSurface = median(all, 2);
        final double allTotal = median(all, 0) + median(all, 1) + allSurface;
        report.append(String.format(
            "    surface is %.1f%% of biome+fill+surface on this fork (overworld %.1f%%; %d chunks per dim per seed, "
            + "2 seeds); surface %.0f -> %.0f us (x%.2f), total %.0f -> %.0f us (x%.2f); port present: %s%n",
            100.0 * vanillaSurface / vanillaTotal,
            100.0 * median(vanillaOverworld, 2) / (median(vanillaOverworld, 0) + median(vanillaOverworld, 1) + median(vanillaOverworld, 2)),
            chunks, vanillaSurface, allSurface, vanillaSurface / allSurface,
            vanillaTotal, allTotal, vanillaTotal / allTotal, portPresent));
        LOG.info("[FastPaperGameTests] portl bench_surface ({} chunks per arm, median of 5):\n{}", chunks, report);
        helper.succeed();
    }


    // ------------------------------------------------------------------ STEP 2: parity harness

    private static void compare(final ChunkAccess expected, final ChunkAccess actual, final String label) {
        final LevelChunkSection[] a = expected.getSections();
        final LevelChunkSection[] b = actual.getSections();
        if (a.length != b.length) {
            throw new AssertionError(label + ": section count " + a.length + " vs " + b.length);
        }
        for (int i = 0; i < a.length; i++) {
            if (a[i].hasOnlyAir() != b[i].hasOnlyAir()) {
                throw new AssertionError(label + ": section " + i + " hasOnlyAir " + a[i].hasOnlyAir() + " vs " + b[i].hasOnlyAir());
            }
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        if (a[i].getBlockState(x, y, z) != b[i].getBlockState(x, y, z)) {
                            throw new AssertionError(label + ": block at section " + i + " (" + x + "," + y + "," + z + ") "
                                + a[i].getBlockState(x, y, z) + " vs " + b[i].getBlockState(x, y, z));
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
                            throw new AssertionError(label + ": biome at section " + i + " (" + qx + "," + qy + "," + qz + ") "
                                + biomeName(ba) + " vs " + biomeName(bb));
                        }
                    }
                }
            }
            for (final String field : new String[]{"nonEmptyBlockCount", "fluidCount", "tickingBlockCount", "tickingFluidCount", "specialCollidingBlocks"}) {
                final int va = sectionInt(a[i], field);
                final int vb = sectionInt(b[i], field);
                if (va != vb) {
                    throw new AssertionError(label + ": section " + i + " " + field + " " + va + " vs " + vb);
                }
            }
            final ca.spottedleaf.moonrise.common.list.ShortList ta = a[i].moonrise$getTickingBlockList();
            final ca.spottedleaf.moonrise.common.list.ShortList tb = b[i].moonrise$getTickingBlockList();
            if (ta.size() != tb.size()) {
                throw new AssertionError(label + ": section " + i + " ticking block list size " + ta.size() + " vs " + tb.size());
            }
            for (int k = 0; k < ta.size(); k++) {
                // the random-tick loop reads this list by index, so the order is part of the answer
                if (((int) ta.getRaw(k) & 0xFFFF) != ((int) tb.getRaw(k) & 0xFFFF)) {
                    throw new AssertionError(label + ": section " + i + " ticking block list entry " + k + " "
                        + ((int) ta.getRaw(k) & 0xFFFF) + " vs " + ((int) tb.getRaw(k) & 0xFFFF));
                }
            }
        }

        for (final Heightmap.Types type : Heightmap.Types.values()) {
            final Heightmap ha = heightmap(expected, type);
            final Heightmap hb = heightmap(actual, type);
            if ((ha == null) != (hb == null)) {
                throw new AssertionError(label + ": heightmap " + type + " present " + (ha != null) + " vs " + (hb != null));
            }
            if (ha == null) {
                continue;
            }
            if (!Arrays.equals(ha.getRawData(), hb.getRawData())) {
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        if (ha.getFirstAvailable(x, z) != hb.getFirstAvailable(x, z)) {
                            throw new AssertionError(label + ": heightmap " + type + " at (" + x + "," + z + ") "
                                + ha.getFirstAvailable(x, z) + " vs " + hb.getFirstAvailable(x, z));
                        }
                    }
                }
                throw new AssertionError(label + ": heightmap " + type + " raw data differs at equal column heights");
            }
        }

        if (!expected.getBlockEntitiesPos().equals(actual.getBlockEntitiesPos())) {
            throw new AssertionError(label + ": block entities " + expected.getBlockEntitiesPos() + " vs " + actual.getBlockEntitiesPos());
        }

        if (expected instanceof ProtoChunk pa && actual instanceof ProtoChunk pb) {
            final List<?> ta = ((ProtoChunkTicks<?>) pa.getBlockTicks()).scheduledTicks();
            final List<?> tb = ((ProtoChunkTicks<?>) pb.getBlockTicks()).scheduledTicks();
            if (!ta.equals(tb)) {
                throw new AssertionError(label + ": block ticks " + ta + " vs " + tb);
            }
            final List<?> fa = ((ProtoChunkTicks<?>) pa.getFluidTicks()).scheduledTicks();
            final List<?> fb = ((ProtoChunkTicks<?>) pb.getFluidTicks()).scheduledTicks();
            if (!fa.equals(fb)) {
                throw new AssertionError(label + ": fluid ticks " + fa + " vs " + fb);
            }
        }

        final ShortList[] pppa = expected.getPostProcessing();
        final ShortList[] pppb = actual.getPostProcessing();
        if (pppa.length != pppb.length) {
            throw new AssertionError(label + ": post-processing array length " + pppa.length + " vs " + pppb.length);
        }
        for (int i = 0; i < pppa.length; i++) {
            final int na = pppa[i] == null ? 0 : pppa[i].size();
            final int nb = pppb[i] == null ? 0 : pppb[i].size();
            if (na != nb) {
                throw new AssertionError(label + ": post-processing section " + i + " size " + na + " vs " + nb);
            }
            for (int j = 0; j < na; j++) {
                if (pppa[i].getShort(j) != pppb[i].getShort(j)) {
                    throw new AssertionError(label + ": post-processing section " + i + " offset " + j + " "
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

    private record Gen(Dim dim, int cx, int cz, Neighbourhood neighbourhood) {
    }

    private static ProtoChunk generate(final ServerLevel level, final Gen gen, final long seed, final boolean @org.jspecify.annotations.Nullable [] guardOut) {
        final RandomState randomState = randomState(level.registryAccess(), gen.dim, seed);
        final StructureManager structures = noStructures(level);
        final ProtoChunk chunk = newChunk(level, gen.dim, gen.cx, gen.cz);
        gen.dim.generator.createBiomes(randomState, Blender.empty(), structures, chunk).join();
        fillAndSurface(level, gen.dim, chunk, randomState, structures, gen.neighbourhood, guardOut);
        primeClientHeightmaps(chunk);
        return chunk;
    }

    /**
     * port-l STEP 2: the same chunks twice (all switches off, then on) must come out identical in every respect.
     * The plan covers at least 300 chunks: overworld ocean / mountains / deep dark / mushroom fields / badlands /
     * biome borders, the End's centre island and outer islands, and the nether.
     */
    static void paritySurface(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final Boolean[] saved = snapshotSwitches();
        final boolean portPresent = setAll(false);
        try {
            final RegistryAccess registries = level.registryAccess();
            final StructureManager structures = noStructures(level);

            final Dim overworld = overworld(registries, SEEDS[0]);
            final Dim nether = nether(registries, SEEDS[0]);
            final Dim end = end(registries, SEEDS[0]);

            final Set<Long> taken = new HashSet<>();
            final List<Gen> plan = new ArrayList<>();
            final List<int[]> positions = new ArrayList<>();
            positions.addAll(selectChunks(overworld, new String[]{"ocean"}, new int[]{40, 55, 62}, 40, taken));
            positions.addAll(selectChunks(overworld, new String[]{"peak", "windswept", "slope"}, new int[]{120, 160, 200}, 20, taken));
            positions.addAll(selectChunks(overworld, new String[]{"deep_dark"}, new int[]{-60, -48, -32}, 15, taken));
            positions.addAll(selectChunks(overworld, new String[]{"mushroom"}, new int[]{62, 63, 64}, 10, taken));
            positions.addAll(selectChunks(overworld, new String[]{"badlands"}, new int[]{70, 90, 110}, 10, taken));
            positions.addAll(selectBorderChunks(overworld, 30, taken));
            final RandomState overworldState = randomState(registries, overworld, SEEDS[0]);
            for (final int[] c : positions) {
                plan.add(new Gen(overworld, c[0], c[1], neighbourhood(level, overworld, overworldState, structures, c[0], c[1])));
            }

            final Set<Long> endTaken = new HashSet<>();
            final List<int[]> endPositions = new ArrayList<>(List.of(new int[]{0, 0}, new int[]{30, 30}, new int[]{-50, 40}));
            endTaken.add(ChunkPos.pack(0, 0));
            endTaken.add(ChunkPos.pack(30, 30));
            endTaken.add(ChunkPos.pack(-50, 40));
            endPositions.addAll(selectChunks(end, new String[]{"end_highlands", "end_midlands", "end_barrens"}, new int[]{64, 80}, 20, endTaken));
            endPositions.addAll(selectChunks(end, new String[]{"small_end_islands"}, new int[]{64, 80}, 10, endTaken));
            final RandomState endState = randomState(registries, end, SEEDS[0]);
            for (final int[] c : endPositions) {
                plan.add(new Gen(end, c[0], c[1], neighbourhood(level, end, endState, structures, c[0], c[1])));
            }

            final RandomState netherState = randomState(registries, nether, SEEDS[0]);
            for (int i = 0; i < 30; i++) {
                final int cx = (i % 6) * 37 - 100;
                final int cz = (i / 6) * 41 - 90;
                plan.add(new Gen(nether, cx, cz, neighbourhood(level, nether, netherState, structures, cx, cz)));
            }

            int generations = 0;
            int index = 0;
            int tickingSections = 0;
            int fastPathChunks = 0;
            int fallbackChunks = 0;
            for (final Gen gen : plan) {
                final String label = gen.dim.name + " (" + gen.cx + "," + gen.cz + ") seed " + SEEDS[0];
                setAll(false);
                final ProtoChunk off = generate(level, gen, SEEDS[0], null);
                // the harness itself must be deterministic: every so often, regenerate the off arm and require it equal
                if (index % 30 == 0) {
                    compare(off, generate(level, gen, SEEDS[0], null), label + " [off-vs-off]");
                }
                index++;
                for (final LevelChunkSection section : off.getSections()) {
                    if (section.moonrise$getTickingBlockList().size() > 0) {
                        tickingSections++;
                    }
                }
                setAll(true);
                final boolean[] guard = new boolean[1];
                final ProtoChunk on = generate(level, gen, SEEDS[0], guard);
                if (guard[0]) {
                    fastPathChunks++;
                } else {
                    fallbackChunks++;
                }
                try {
                    compare(off, on, label + " [ALL]");
                } catch (final AssertionError difference) {
                    LOG.error("[FastPaperGameTests] portl parity: FIRST DIFFERENCE {}", difference.getMessage());
                    throw difference;
                }
                generations += 2;
            }
            if (tickingSections == 0) {
                throw new AssertionError("portl parity: no section had a ticking-block list, so its order was not checked");
            }
            if (portPresent && fastPathChunks == 0) {
                // a harness where the switch is never taken proves nothing
                throw new AssertionError("portl parity: not one chunk took the ported surface path, so nothing was compared");
            }

            LOG.info("[FastPaperGameTests] portl parity: {} chunk generations compared over overworld ocean/mountain/deep-dark/mushroom/badlands/borders, nether, end (inner + outer); "
                + "{} sections carried a ticking-block list (order compared); {} chunks took the ported surface path, "
                + "{} fell back to the vanilla loop (guard)",
                generations, tickingSections, fastPathChunks, fallbackChunks);
        } finally {
            restoreSwitches(saved);
        }
        helper.succeed();
    }

    /**
     * Whether the ported surface builder would take this chunk (its own guard), so the harness reports how much of the
     * plan the port actually covers. Reads the guard through reflection; false before the port exists.
     */
    private static boolean fastPathTaken(final ChunkAccess chunk, final Set<Holder<Biome>> possibleBiomes) {
        try {
            final Method method = Class.forName(SURFACE_CLASS)
                .getDeclaredMethod("canUseSurface", ChunkAccess.class, Set.class);
            method.setAccessible(true);
            return callChecked(method, null, chunk, possibleBiomes);
        } catch (final ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }
}