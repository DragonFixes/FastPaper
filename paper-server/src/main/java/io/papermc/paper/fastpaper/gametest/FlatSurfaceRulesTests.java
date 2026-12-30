package io.papermc.paper.fastpaper.gametest;

import com.mojang.serialization.MapCodec;
import io.papermc.paper.fastpaper.worldgen.FastPaperFlatSurfaceRules;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.SharedConstants;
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
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.biome.TheEndBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import net.minecraft.world.level.levelgen.material.condition.ConditionEvaluator;
import net.minecraft.world.level.levelgen.material.condition.MaterialCondition;
import net.minecraft.world.level.levelgen.material.rule.ConditionRule;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import net.minecraft.world.level.levelgen.material.rule.SequenceRule;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.jspecify.annotations.Nullable;

/**
 * FastPaper - patch 0262 (surface rules compiled to one flat program instead of a tree of lambdas).
 * <p>
 * {@code flat_surface_rules_parity} generates real chunks (biomes, fill, then the surface step) for the overworld, the
 * nether and the end at three seeds and at least 40 chunk positions per dimension, chosen to hit many biomes, and runs
 * the surface step twice on two identical chunks: once with the switch off (the lambda tree) and once with it on (the
 * flat program). Every block state of every section and the two noise-stage heightmaps are compared, and the number of
 * chunks and the biomes they actually contain are reported.
 * <p>
 * {@code flat_surface_rule_condition_order} takes the real overworld surface rule, rewrites its tree so every condition
 * is wrapped in a recorder, and runs a whole chunk's column walk twice - tree then flat program - comparing the recorded
 * {@code test()} calls, which are kept with their block position: same number of calls, same order, same positions, same
 * answers. Conditions cache their answer per column or per block and some read noise lazily, so a different order or a
 * different count would show up here even if the blocks happened to come out the same.
 * <p>
 * The surface step is driven directly ({@code RandomState#surfaceSystem}) because a game test cannot build the
 * {@link net.minecraft.server.level.WorldGenRegion} the generation pipeline passes it; everything else - the generator,
 * the seed, the chunk, the rule source - is the real one. Both arms always start from chunks generated the same way, so
 * the comparison is only ever between the two rule forms.
 */
public final class FlatSurfaceRulesTests {

    private FlatSurfaceRulesTests() {
    }

    private static final long[] SEEDS = {0x5EEDL, 0x0BADC0DEL, -0x5EEDL - 1L};

    /** At least 40 per dimension, as the task asks. */
    private static final int CHUNKS_PER_DIM = 40;

    private static final String[] OVERWORLD_TARGETS = {
        "eroded_badlands", "badlands", "frozen_ocean", "deep_frozen_ocean", "swamp", "mangrove_swamp",
        "jagged_peaks", "frozen_peaks", "deep_dark", "snowy_plains"
    };
    private static final String[] NETHER_TARGETS = {
        "basalt_deltas", "soul_sand_valley", "crimson_forest", "warped_forest", "nether_wastes"
    };
    private static final String[] END_TARGETS = {
        "the_end", "end_highlands", "end_midlands", "small_end_islands", "end_barrens"
    };

    private static final int[] OVERWORLD_YS = {-56, -16, 32, 80, 160, 256};
    private static final int[] NETHER_YS = {32, 64, 96, 128};
    private static final int[] END_YS = {48, 64, 80, 100};

    private static final int GRID_LIMIT = 2400;
    private static final int GRID_STEP = 24;

    private record Dim(
        String name,
        NoiseBasedChunkGenerator generator,
        NoiseGeneratorSettings settings,
        BiomeResolver resolver,
        MaterialRule rule,
        int minY,
        int height,
        String[] targets,
        int[] sampleYs
    ) {
    }

    private static Holder.Reference<NoiseGeneratorSettings> settingsHolder(final RegistryAccess registries, final ResourceKey<NoiseGeneratorSettings> key) {
        return registries.lookupOrThrow(Registries.NOISE_SETTINGS).get(key).orElseThrow();
    }

    private static Dim dim(
        final String name,
        final RegistryAccess registries,
        final NoiseBasedChunkGenerator generator,
        final Holder.Reference<NoiseGeneratorSettings> holder,
        final int minY,
        final int height,
        final String[] targets,
        final int[] sampleYs,
        final RandomState randomState
    ) {
        // a cached sampler only for the fixture search; caches do not change the values it reports
        final net.minecraft.world.level.biome.Climate.Sampler sampler =
            randomState.createClimateSampler(SamplerContext.builder().enableCaches().build());
        return new Dim(name, generator, holder.value(), generator.getBiomeSource().createResolver(sampler),
            holder.value().materialRule().value(), minY, height, targets, sampleYs);
    }

    private static Dim overworld(final RegistryAccess registries, final long seed) {
        final Holder.Reference<NoiseGeneratorSettings> holder = settingsHolder(registries, NoiseGeneratorSettings.OVERWORLD);
        final MultiNoiseBiomeSource source = MultiNoiseBiomeSource.createFromPreset(
            registries.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .get(MultiNoiseBiomeSourceParameterLists.OVERWORLD).orElseThrow());
        final NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(source, holder);
        return dim("overworld", registries, generator, holder, -64, 384, OVERWORLD_TARGETS, OVERWORLD_YS,
            RandomState.create(registries.lookupOrThrow(Registries.NOISE), seed, holder.value()));
    }

    private static Dim nether(final RegistryAccess registries, final long seed) {
        final Holder.Reference<NoiseGeneratorSettings> holder = settingsHolder(registries, NoiseGeneratorSettings.NETHER);
        final MultiNoiseBiomeSource source = MultiNoiseBiomeSource.createFromPreset(
            registries.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .get(MultiNoiseBiomeSourceParameterLists.NETHER).orElseThrow());
        final NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(source, holder);
        return dim("nether", registries, generator, holder, 0, 256, NETHER_TARGETS, NETHER_YS,
            RandomState.create(registries.lookupOrThrow(Registries.NOISE), seed, holder.value()));
    }

    private static Dim end(final RegistryAccess registries, final long seed) {
        final Holder.Reference<NoiseGeneratorSettings> holder = settingsHolder(registries, NoiseGeneratorSettings.END);
        final TheEndBiomeSource source = TheEndBiomeSource.create(registries.lookupOrThrow(Registries.BIOME));
        final NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(source, holder);
        return dim("end", registries, generator, holder, 0, 256, END_TARGETS, END_YS,
            RandomState.create(registries.lookupOrThrow(Registries.NOISE), seed, holder.value()));
    }

    private static RandomState randomStateFor(final RegistryAccess registries, final Dim dim, final long seed) {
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

    /** A StructureManager that never reports a start, so the Beardifier stays empty and no chunks are loaded. */
    private static StructureManager noStructures(final ServerLevel level) {
        return new StructureManager(level, level.worldGenSettings.options(), null) {
            @Override
            public List<StructureStart> startsForStructure(final int sectionX, final int sectionZ, final Predicate<Structure> matcher) {
                return List.of();
            }
        };
    }

    private static ProtoChunk generate(final ServerLevel level, final Dim dim, final RandomState randomState, final StructureManager structures, final int cx, final int cz) {
        final ProtoChunk chunk = newChunk(level, dim, cx, cz);
        dim.generator.createBiomes(randomState, Blender.empty(), structures, chunk).join();
        dim.generator.fastpaper$fillNoiseForTest(chunk, randomState, structures);
        return chunk;
    }

    /** The fluid picker {@code NoiseBasedChunkGenerator#createFluidPicker} hands to the aquifer. */
    private static Aquifer.FluidPicker fluidPicker(final NoiseGeneratorSettings settings) {
        final Aquifer.FluidStatus lavaStatus = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
        final int seaLevel = settings.seaLevel();
        final Aquifer.FluidStatus seaStatus = new Aquifer.FluidStatus(seaLevel, settings.defaultFluid());
        final Aquifer.FluidStatus emptyStatus = new Aquifer.FluidStatus(
            net.minecraft.world.level.dimension.DimensionType.MIN_Y * 2, Blocks.AIR.defaultBlockState());
        return (x, y, z) -> {
            if (SharedConstants.DEBUG_DISABLE_FLUID_GENERATION) {
                return emptyStatus;
            }
            return y < Math.min(-54, seaLevel) ? lavaStatus : seaStatus;
        };
    }

    /** Runs the real surface step ({@code MaterialSystem#buildSurface}) on one chunk. */
    private static void buildSurface(
        final ServerLevel level,
        final Dim dim,
        final RandomState randomState,
        final BiomeManager biomeManager,
        final ProtoChunk chunk,
        final MaterialRule rule,
        final Set<Holder<Biome>> possibleBiomes
    ) {
        final NoiseSettings noiseSettings = dim.settings.noiseSettings().clampToHeightAccessor(chunk.getHeightAccessorForGeneration());
        final net.minecraft.world.level.levelgen.densityfunction.DensityVolume volume =
            new net.minecraft.world.level.levelgen.densityfunction.DensityVolume(
                16, noiseSettings.height(), 16,
                chunk.getPos().getMinBlockX(), noiseSettings.minY(), chunk.getPos().getMinBlockZ());
        try (NoiseChunk noiseChunk = new NoiseChunk(randomState, null, dim.settings, fluidPicker(dim.settings), Blender.empty(), volume)) {
            final WorldGenerationContext context = new WorldGenerationContext(dim.generator, chunk.getHeightAccessorForGeneration(), level);
            randomState.surfaceSystem().buildSurface(randomState, biomeManager, context, chunk, noiseChunk, rule, possibleBiomes);
        }
    }

    /** The biomes the chunk really holds, which is what the pipeline hands the surface step as "possible biomes". */
    private static Set<Holder<Biome>> chunkBiomes(final ProtoChunk chunk) {
        final Set<Holder<Biome>> biomes = new LinkedHashSet<>();
        for (final LevelChunkSection section : chunk.getSections()) {
            for (int qy = 0; qy < 4; qy++) {
                for (int qz = 0; qz < 4; qz++) {
                    for (int qx = 0; qx < 4; qx++) {
                        biomes.add(section.getNoiseBiome(qx, qy, qz));
                    }
                }
            }
        }
        return biomes;
    }

    private static String biomePath(final Dim dim, final int cx, final int cz, final int y) {
        final Holder<Biome> biome = dim.resolver.getNoiseBiome(
            QuartPos.fromBlock(cx * 16 + 8), QuartPos.fromBlock(y), QuartPos.fromBlock(cz * 16 + 8));
        final Identifier id = biome.unwrapKey().map(ResourceKey::identifier).orElse(null);
        return id == null ? "?" : id.getPath();
    }

    /**
     * {@code CHUNKS_PER_DIM} positions, spread over the dimension's target biomes: one grid pass assigns every candidate
     * to the first target that still needs a chunk, and unused candidates top the list up when a target never shows up
     * in the search window at this seed.
     */
    private static List<int[]> selectChunks(final Dim dim) {
        final Map<String, Integer> remaining = new LinkedHashMap<>();
        final int quota = Math.max(1, CHUNKS_PER_DIM / dim.targets.length + 1);
        for (final String target : dim.targets) {
            remaining.put(target, quota);
        }
        final List<int[]> found = new ArrayList<>();
        final List<int[]> spare = new ArrayList<>();

        outer:
        for (int cz = -GRID_LIMIT; cz <= GRID_LIMIT; cz += GRID_STEP) {
            for (int cx = -GRID_LIMIT; cx <= GRID_LIMIT; cx += GRID_STEP) {
                boolean assigned = false;
                for (final int y : dim.sampleYs) {
                    final String path = biomePath(dim, cx, cz, y);
                    final Integer left = remaining.get(path);
                    if (left != null && left > 0) {
                        remaining.put(path, left - 1);
                        assigned = true;
                        break;
                    }
                }
                if (assigned) {
                    found.add(new int[]{cx, cz});
                } else {
                    spare.add(new int[]{cx, cz});
                }
                if (found.size() >= CHUNKS_PER_DIM) {
                    break outer;
                }
            }
        }
        for (final int[] candidate : spare) {
            if (found.size() >= CHUNKS_PER_DIM) {
                break;
            }
            found.add(candidate);
        }
        if (found.size() < CHUNKS_PER_DIM) {
            throw new AssertionError("flat surface parity: only " + found.size() + " chunk positions found for the " + dim.name);
        }
        return found;
    }

    /** First difference in block states or noise-stage heightmaps between the two arms, or {@code null}. */
    private static @Nullable String compare(final ProtoChunk off, final ProtoChunk on) {
        final LevelChunkSection[] a = off.getSections();
        final LevelChunkSection[] b = on.getSections();
        if (a.length != b.length) {
            return "section count " + a.length + " vs " + b.length;
        }
        for (int i = 0; i < a.length; i++) {
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        final BlockState sa = a[i].getBlockState(x, y, z);
                        final BlockState sb = b[i].getBlockState(x, y, z);
                        if (sa != sb) {
                            return "block at section " + i + " (" + x + "," + (i * 16 + y + off.getMinY()) + "," + z + "): "
                                + sa + " vs " + sb;
                        }
                    }
                }
            }
        }
        for (final Heightmap.Types type : new Heightmap.Types[]{Heightmap.Types.WORLD_SURFACE_WG, Heightmap.Types.OCEAN_FLOOR_WG}) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    final int ha = off.getHeight(type, x, z);
                    final int hb = on.getHeight(type, x, z);
                    if (ha != hb) {
                        return type + " at " + x + "," + z + ": " + ha + " vs " + hb;
                    }
                }
            }
        }
        return null;
    }

    private static void restoreSwitch(final boolean value) {
        FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES = value;
        setOther(true);
        if (OTHER_CLASS == null) {
            WorldgenLabSwitches.setAll(true); // the defaults
        }
    }

    // FastPaper - lab: -Dfastpaper.surfaceTest.class/.field make the parity test compare another static boolean switch (off vs
    // on) with the flat program on in both arms; unset, the off arm is vanilla (flat program and every worldgen lab
    // switch off, WorldgenLabSwitches) and the on arm is everything on
    private static final String OTHER_CLASS = System.getProperty("fastpaper.surfaceTest.class");
    private static final String OTHER_FIELD = System.getProperty("fastpaper.surfaceTest.field");

    private static void setArm(final boolean on) {
        if (OTHER_CLASS == null) {
            FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES = on;
            WorldgenLabSwitches.setAll(on);
        } else {
            FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES = true;
            setOther(on);
        }
    }

    private static void setOther(final boolean on) {
        if (OTHER_CLASS == null) {
            return;
        }
        try {
            final java.lang.reflect.Field field = Class.forName(OTHER_CLASS).getDeclaredField(OTHER_FIELD);
            field.setAccessible(true);
            field.setBoolean(null, on);
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ test 1: full parity

    public static void parity(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final RegistryAccess registries = level.registryAccess();
        final StructureManager structures = noStructures(level);
        final long zoomSeed = level.worldGenSettings.options().biomeZoomSeed();
        final List<String> failures = new ArrayList<>();
        final Set<String> biomesSeen = new java.util.TreeSet<>();
        int chunks = 0;
        long blocks = 0;
        final boolean previous = FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES;

        try {
            for (final long seed : SEEDS) {
                for (final Dim dim : List.of(overworld(registries, seed), nether(registries, seed), end(registries, seed))) {
                    final RandomState randomState = randomStateFor(registries, dim, seed);
                    final BiomeManager biomeManager = new BiomeManager(dim.resolver, zoomSeed);
                    final List<int[]> positions = selectChunks(dim);

                    for (final int[] pos : positions) {
                        if (failures.size() >= 5) {
                            break;
                        }
                        // vanilla arm: biomes and noise also with every worldgen lab switch off (unless one switch is under test)
                        final ProtoChunk off;
                        final ProtoChunk on;
                        try {
                            if (OTHER_CLASS == null) {
                                WorldgenLabSwitches.setAll(false);
                            }
                            off = generate(level, dim, randomState, structures, pos[0], pos[1]);
                        } finally {
                            if (OTHER_CLASS == null) {
                                WorldgenLabSwitches.setAll(true);
                            }
                        }
                        on = generate(level, dim, randomState, structures, pos[0], pos[1]);
                        final Set<Holder<Biome>> possibleBiomes = chunkBiomes(off);
                        for (final Holder<Biome> biome : possibleBiomes) {
                            biome.unwrapKey().map(key -> key.identifier().getPath()).ifPresent(biomesSeen::add);
                        }

                        final boolean insidePrevious = FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES;
                        try {
                            setArm(false);
                            buildSurface(level, dim, randomState, biomeManager, off, dim.rule, possibleBiomes);
                            setArm(true);
                            buildSurface(level, dim, randomState, biomeManager, on, dim.rule, possibleBiomes);
                        } finally {
                            restoreSwitch(insidePrevious);
                        }

                        final String bad = compare(off, on);
                        chunks++;
                        blocks += (long) off.getSections().length * 4096L;
                        if (bad != null) {
                            failures.add(dim.name + " seed " + seed + " chunk " + pos[0] + "," + pos[1] + ": " + bad);
                        }
                    }
                }
            }
        } finally {
            restoreSwitch(previous);
        }

        helper.assertTrue(failures.isEmpty(), String.join("\n", failures));
        helper.assertTrue(chunks >= SEEDS.length * 3 * CHUNKS_PER_DIM,
            "only " + chunks + " chunks were compared, the sweep did not run");
        helper.assertTrue(biomesSeen.size() >= 15,
            "only " + biomesSeen.size() + " distinct biomes were covered: " + biomesSeen);
        final String summary = chunks + " chunk pairs (" + (chunks * 2) + " chunk generations), " + biomesSeen.size()
            + " distinct biomes, " + blocks + " blocks compared; biomes: " + String.join(", ", biomesSeen);
        level.getServer().sendSystemMessage(net.minecraft.network.chat.Component.literal("[FastPaperFlatSurfaceRules] parity ok: " + summary));
        helper.succeed();
    }

    // ------------------------------------------------------------------ test 2: condition call order

    /** A recorded {@code test()} call: block position, condition id, answer. */
    private static final class Recorder {
        private long[] positions = new long[1 << 16];
        private int[] ids = new int[1 << 16];
        private boolean[] answers = new boolean[1 << 16];
        private int size;

        private void add(final long position, final int id, final boolean answer) {
            if (this.size == this.positions.length) {
                final int length = this.size << 1;
                this.positions = Arrays.copyOf(this.positions, length);
                this.ids = Arrays.copyOf(this.ids, length);
                this.answers = Arrays.copyOf(this.answers, length);
            }
            this.positions[this.size] = position;
            this.ids[this.size] = id;
            this.answers[this.size] = answer;
            this.size++;
        }

        private int size() {
            return this.size;
        }

        private void clear() {
            this.size = 0;
        }

        private long[] takePositions() {
            return Arrays.copyOf(this.positions, this.size);
        }

        private int[] takeIds() {
            return Arrays.copyOf(this.ids, this.size);
        }

        private boolean[] takeAnswers() {
            return Arrays.copyOf(this.answers, this.size);
        }

        private String firstDifference(final long[] otherPositions, final int[] otherIds, final boolean[] otherAnswers) {
            final int shared = Math.min(this.size, otherPositions.length);
            for (int i = 0; i < shared; i++) {
                if (this.ids[i] != otherIds[i] || this.answers[i] != otherAnswers[i] || this.positions[i] != otherPositions[i]) {
                    return "call " + i + " at " + net.minecraft.core.BlockPos.of(this.positions[i])
                        + ": tree cond=" + this.ids[i] + " answer=" + this.answers[i]
                        + ", flat cond=" + otherIds[i] + " at " + net.minecraft.core.BlockPos.of(otherPositions[i])
                        + " answer=" + otherAnswers[i];
                }
            }
            if (this.size != otherPositions.length) {
                return "test() call count: tree=" + this.size + ", flat=" + otherPositions.length;
            }
            return null;
        }
    }

    /** Wraps one condition of the rewritten tree so every {@code test()} call it makes is recorded. */
    private record RecordingCondition(MaterialCondition delegate, int id, Recorder recorder) implements MaterialCondition {
        @Override
        public ConditionEvaluator compile(final MaterialRuleContext context) {
            final ConditionEvaluator inner = this.delegate.compile(context);
            return () -> {
                final boolean answer = inner.test();
                this.recorder.add(net.minecraft.core.BlockPos.asLong(context.blockX(), context.blockY(), context.blockZ()), this.id, answer);
                return answer;
            };
        }

        @Override
        public MapCodec<? extends MaterialCondition> codec() {
            throw new UnsupportedOperationException("test-only condition");
        }
    }

    /**
     * Rebuilds the rule tree with every condition of every {@code ConditionRule} wrapped in a recorder. The shape, the
     * children and the order the compiler sees are unchanged; only the condition objects differ.
     */
    private static MaterialRule rewrite(final MaterialRule rule, final int[] nextId, final Recorder recorder) {
        if (rule instanceof SequenceRule sequence) {
            final List<MaterialRule> children = new ArrayList<>(sequence.sequence().size());
            for (final MaterialRule child : sequence.sequence()) {
                children.add(rewrite(child, nextId, recorder));
            }
            return new SequenceRule(children);
        }
        if (rule instanceof ConditionRule condition) {
            return new ConditionRule(
                new RecordingCondition(condition.ifTrue(), nextId[0]++, recorder),
                rewrite(condition.thenRun(), nextId, recorder)
            );
        }
        if (rule instanceof MaterialRule.HolderHolder holder) {
            return rewrite(holder.holder().value(), nextId, recorder);
        }
        return rule;
    }

    public static void conditionOrder(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final RegistryAccess registries = level.registryAccess();
        final StructureManager structures = noStructures(level);
        final long zoomSeed = level.worldGenSettings.options().biomeZoomSeed();
        final boolean previous = FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES;

        final List<String> failures = new ArrayList<>();
        int chunks = 0;
        int conditions = 0;
        long calls = 0;
        try {
            final long seed = SEEDS[0];
            final Dim dim = overworld(registries, seed);
            final RandomState randomState = randomStateFor(registries, dim, seed);
            final BiomeManager biomeManager = new BiomeManager(dim.resolver, zoomSeed);

            final int[][] positions = {{160, 160}, {-96, 288}, {416, -208}};
            for (final int[] pos : positions) {
                final Recorder recorder = new Recorder();
                final int[] nextId = {0};
                final MaterialRule wrapped = rewrite(dim.rule, nextId, recorder);
                conditions = nextId[0];

                final ProtoChunk off = generate(level, dim, randomState, structures, pos[0], pos[1]);
                final ProtoChunk on = generate(level, dim, randomState, structures, pos[0], pos[1]);
                final Set<Holder<Biome>> possibleBiomes = chunkBiomes(off);

                final boolean insidePrevious = FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES;
                final long[] treePositions;
                final int[] treeIds;
                final boolean[] treeAnswers;
                try {
                    FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES = false;
                    recorder.clear();
                    buildSurface(level, dim, randomState, biomeManager, off, wrapped, possibleBiomes);
                    treePositions = recorder.takePositions();
                    treeIds = recorder.takeIds();
                    treeAnswers = recorder.takeAnswers();

                    FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES = true;
                    recorder.clear();
                    buildSurface(level, dim, randomState, biomeManager, on, wrapped, possibleBiomes);
                } finally {
                    restoreSwitch(insidePrevious);
                }

                final String bad = recorder.firstDifference(treePositions, treeIds, treeAnswers);
                calls += treePositions.length;
                chunks++;
                if (bad != null) {
                    failures.add("chunk " + pos[0] + "," + pos[1] + ": " + bad);
                }
                final String blocksBad = compare(off, on);
                if (blocksBad != null) {
                    failures.add("chunk " + pos[0] + "," + pos[1] + " blocks: " + blocksBad);
                }
                if (treePositions.length < 1000) {
                    failures.add("chunk " + pos[0] + "," + pos[1] + ": only " + treePositions.length
                        + " condition tests, the walk is too small to prove anything");
                }
            }
        } finally {
            restoreSwitch(previous);
        }

        helper.assertTrue(failures.isEmpty(), String.join("\n", failures));
        helper.assertTrue(conditions > 20, "the overworld rule has only " + conditions + " conditions to compare");
        final String summary = chunks + " overworld chunks walked, " + conditions + " recorded conditions, "
            + calls + " test() calls compared position by position (tree vs flat)";
        level.getServer().sendSystemMessage(net.minecraft.network.chat.Component.literal("[FastPaperFlatSurfaceRules] condition order ok: " + summary));
        helper.succeed();
    }
}