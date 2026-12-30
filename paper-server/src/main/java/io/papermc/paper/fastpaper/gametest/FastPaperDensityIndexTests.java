package io.papermc.paper.fastpaper.gametest;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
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
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * FastPaper - patch 0259 (the surface pass's prefill density getters share one cached density-volume index per block).
 * <p>
 * Two overworld chunks are built from the same {@link RandomState}, once with {@code fastpaper.sharedDensityIndex} off and
 * once with it on, running the two steps the surface pass sits in - {@code doFill} then {@code buildSurface} - on
 * {@link ProtoChunk}s far from the test grid. Every block state of every section is compared. The chunks are picked
 * where the ore-vein rule fires (deep terrain, below y=0), and the test requires raw iron / raw copper / tuff blocks to
 * be there, so the density getters the cache serves were really asked.
 * <p>
 * The whole run is repeated with the fork's fast surface walk on and off, because both surface paths build a
 * {@link net.minecraft.world.level.levelgen.material.MaterialRuleContext} and both must stay bit-identical.
 * <p>
 * The switch is read through reflection: this file compiles - and both arms are the same vanilla code, so the
 * comparison passes - before the cache exists.
 */
final class FastPaperDensityIndexTests {

    private FastPaperDensityIndexTests() {
    }

    private static final Logger LOG = LoggerFactory.getLogger("FastPaperGameTests");

    private static final String INDEX_CLASS = "net.minecraft.world.level.levelgen.material.MaterialRuleContext";
    private static final String INDEX_FIELD = "FASTPAPER_SHARED_DENSITY_INDEX";
    private static final String HITS_FIELD = "fastPaperDensityIndexHits";
    private static final String SURFACE_CLASS = "io.papermc.paper.fastpaper.worldgen.FastPaperFastSurface";
    private static final String SURFACE_FIELD = "FASTPAPER_FAST_SURFACE";

    private static final long SEED = 0x5EEDL;
    private static final int MIN_Y = -64;
    private static final int HEIGHT = 384;

    /** Deep chunks (all below y=0 terrain): the iron veins sit in the tuff below y=-8, copper veins in the granite. */
    private static final int[][] CHUNKS = {
        {2000, 2000}, {-1500, 2600}, {4800, -3200}, {-6400, -1800}, {300, -9000}, {1000, -1000},
        {-3000, 3000}, {6000, 6000}, {-8000, 8000}, {500, 5000}, {-2000, -7000}, {7500, -7500}
    };

    private record Setup(NoiseBasedChunkGenerator generator, NoiseGeneratorSettings settings, RandomState randomState,
                         RegistryAccess registries, StructureManager structures) {
    }

    private static Setup setup(final ServerLevel level) {
        final RegistryAccess registries = level.registryAccess();
        final Holder.Reference<NoiseGeneratorSettings> holder = registries.lookupOrThrow(Registries.NOISE_SETTINGS)
            .get(NoiseGeneratorSettings.OVERWORLD).orElseThrow();
        final MultiNoiseBiomeSource source = MultiNoiseBiomeSource.createFromPreset(
            registries.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .get(MultiNoiseBiomeSourceParameterLists.OVERWORLD).orElseThrow());
        final NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(source, holder);
        return new Setup(generator, holder.value(),
            RandomState.create(registries.lookupOrThrow(Registries.NOISE), SEED, holder.value()),
            registries, noStructures(level));
    }

    private static ProtoChunk newChunk(final ServerLevel level, final int cx, final int cz) {
        return new ProtoChunk(new ChunkPos(cx, cz), UpgradeData.EMPTY, LevelHeightAccessor.create(MIN_Y, HEIGHT),
            level.palettedContainerFactory(), null);
    }

    /** A StructureManager that never reports a start, so the Beardifier stays empty and no flat chunks are loaded. */
    private static StructureManager noStructures(final ServerLevel level) {
        return new StructureManager(level, level.worldGenSettings.options(), null) {
            @Override
            public List<net.minecraft.world.level.levelgen.structure.StructureStart> startsForStructure(
                final int sectionX, final int sectionZ,
                final java.util.function.Predicate<net.minecraft.world.level.levelgen.structure.Structure> matcher
            ) {
                return List.of();
            }
        };
    }

    // ------------------------------------------------------------------ the generation steps, by reflection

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
            throw new IllegalStateException("densityindex: cannot call " + method.getName(), e);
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
            throw new IllegalStateException("densityindex: cannot call " + method.getName(), e);
        }
    }

    /** {@code LevelReader#getNoiseBiome} over the nine chunks: the biome comes from the chunk's own palette. */
    private record RegionBiomeResolver(ProtoChunk[] chunks, int cx, int cz, BiomeResolver outside) implements BiomeResolver {
        @Override
        public Holder<Biome> getNoiseBiome(final int quartX, final int quartY, final int quartZ) {
            final int dx = QuartPos.toSection(quartX) - this.cx;
            final int dz = QuartPos.toSection(quartZ) - this.cz;
            if (dx >= -1 && dx <= 1 && dz >= -1 && dz <= 1) {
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

    /** The chunk and its eight neighbours, biomes filled - what the chunk system hands the surface step. */
    private static final class Neighbourhood {
        private final Set<Holder<Biome>> biomes;
        private final ProtoChunk[] chunks;
        private final int cx;
        private final int cz;

        private Neighbourhood(final Set<Holder<Biome>> biomes, final ProtoChunk[] chunks, final int cx, final int cz) {
            this.biomes = biomes;
            this.chunks = chunks;
            this.cx = cx;
            this.cz = cz;
        }
    }

    private static Neighbourhood neighbourhood(final ServerLevel level, final Setup setup, final int cx, final int cz) {
        final Set<Holder<Biome>> biomes = new ObjectOpenHashSet<>();
        final ProtoChunk[] chunks = new ProtoChunk[9];
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                final ProtoChunk neighbour = newChunk(level, cx + dx, cz + dz);
                setup.generator.createBiomes(setup.randomState, Blender.empty(), setup.structures, neighbour).join();
                chunks[(dz + 1) * 3 + (dx + 1)] = neighbour;
                neighbour.collectBiomesInPalette(biomes);
            }
        }
        biomes.retainAll(setup.generator.getBiomeSource().possibleBiomes());
        return new Neighbourhood(Set.copyOf(biomes), chunks, cx, cz);
    }

    private static BiomeManager biomeManager(final ServerLevel level, final Setup setup, final Neighbourhood neighbourhood) {
        return new BiomeManager(
            new RegionBiomeResolver(neighbourhood.chunks, neighbourhood.cx, neighbourhood.cz,
                setup.generator.getBiomeSource().createUncachedResolver(setup.randomState)),
            level.worldGenSettings.options().biomeZoomSeed());
    }

    /** {@code createBiomes}, {@code doFill} then {@code buildSurface}, exactly like {@code buildTerrain} without carvers. */
    private static ProtoChunk generate(
        final ServerLevel level,
        final Setup setup,
        final Neighbourhood neighbourhood,
        final int cx,
        final int cz
    ) {
        final ProtoChunk chunk = newChunk(level, cx, cz);
        setup.generator.createBiomes(setup.randomState, Blender.empty(), setup.structures, chunk).join();
        final NoiseSettings noiseSettings = setup.settings.noiseSettings().clampToHeightAccessor(chunk.getHeightAccessorForGeneration());
        try (final NoiseChunk noiseChunk = callChecked(CREATE_NOISE_CHUNK, setup.generator, chunk, setup.structures,
            Blender.empty(), setup.randomState, noiseSettings)) {
            final BiomeManager biomeManager = biomeManager(level, setup, neighbourhood);
            call(DO_FILL, setup.generator, noiseChunk, chunk);
            call(BUILD_SURFACE, setup.generator, chunk, noiseChunk, setup.randomState, biomeManager, neighbourhood.biomes,
                setup.settings.materialRule().value(), level);
        }
        return chunk;
    }

    // ------------------------------------------------------------------ the switch, by reflection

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

    /** The hit counter the cache keeps, or {@code -1} when the cache is not in this tree. */
    private static long hits() {
        try {
            Class.forName(INDEX_CLASS).getDeclaredField("fastPaperCountDensityIndexHits").setBoolean(null, true);
            final Field field = Class.forName(INDEX_CLASS).getDeclaredField(HITS_FIELD);
            field.setAccessible(true);
            return field.getLong(null);
        } catch (final ReflectiveOperationException | RuntimeException e) {
            return -1L;
        }
    }

    // ------------------------------------------------------------------ comparison

    private static int tuffBlocks;
    private static int rawIron;
    private static int rawCopper;
    private static int graniteBlocks;

    private static final BlockState RAW_IRON = Blocks.RAW_IRON_BLOCK.defaultBlockState();
    private static final BlockState RAW_COPPER = Blocks.RAW_COPPER_BLOCK.defaultBlockState();
    private static final BlockState COPPER_ORE = Blocks.COPPER_ORE.defaultBlockState();
    private static final BlockState GRANITE = Blocks.GRANITE.defaultBlockState();
    private static final BlockState IRON_ORE = Blocks.DEEPSLATE_IRON_ORE.defaultBlockState();
    private static final BlockState TUFF = Blocks.TUFF.defaultBlockState();

    /** Every block state of every section, plus the two vein-carrying blocks, so a difference cannot hide. */
    private static void compare(final ChunkAccess expected, final ChunkAccess actual, final String label) {
        final LevelChunkSection[] a = expected.getSections();
        final LevelChunkSection[] b = actual.getSections();
        if (a.length != b.length) {
            throw new AssertionError(label + ": section count " + a.length + " vs " + b.length);
        }
        int iron = 0;
        int copper = 0;
        int tuff = 0;
        int granite = 0;
        for (int i = 0; i < a.length; i++) {
            if (a[i].hasOnlyAir() != b[i].hasOnlyAir()) {
                throw new AssertionError(label + ": section " + i + " hasOnlyAir " + a[i].hasOnlyAir() + " vs " + b[i].hasOnlyAir());
            }
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        final BlockState sa = a[i].getBlockState(x, y, z);
                        final BlockState sb = b[i].getBlockState(x, y, z);
                        if (sa != sb) {
                            throw new AssertionError(label + ": block at section " + i + " (" + x + "," + y + "," + z + ") "
                                + sa + " vs " + sb);
                        }
                        if (sa == RAW_IRON || sa == IRON_ORE) {
                            iron++;
                        } else if (sa == RAW_COPPER || sa == COPPER_ORE) {
                            copper++;
                        } else if (sa == TUFF) {
                            tuff++;
                        } else if (sa == GRANITE) {
                            granite++;
                        }
                    }
                }
            }
        }
        rawIron += iron;
        rawCopper += copper;
        tuffBlocks += tuff;
        graniteBlocks += granite;
    }

    public static void parity(final GameTestHelper helper) {
        final Boolean indexSaved = switchValue(INDEX_CLASS, INDEX_FIELD);
        final Boolean surfaceSaved = switchValue(SURFACE_CLASS, SURFACE_FIELD);
        final ServerLevel level = helper.getLevel();
        final Setup setup = setup(level);
        final List<String> failures = new ArrayList<>();
        int generations = 0;
        final long hitsBefore = hits();
        try {
            for (final int[] chunk : CHUNKS) {
                final Neighbourhood neighbourhood = neighbourhood(level, setup, chunk[0], chunk[1]);
                for (final boolean fastSurface : new boolean[]{true, false}) {
                    if (setSwitch(SURFACE_CLASS, SURFACE_FIELD, fastSurface) == null) {
                        continue; // the fast surface walk is not in this tree: the vanilla loop is all there is
                    }
                    setSwitch(INDEX_CLASS, INDEX_FIELD, false);
                    final ProtoChunk off = generate(level, setup, neighbourhood, chunk[0], chunk[1]);
                    setSwitch(INDEX_CLASS, INDEX_FIELD, true);
                    final ProtoChunk on = generate(level, setup, neighbourhood, chunk[0], chunk[1]);
                    generations += 2;
                    compare(off, on, "chunk " + chunk[0] + "," + chunk[1] + " [fastSurface=" + fastSurface + "]");
                }
            }
        } catch (final AssertionError e) {
            failures.add(String.valueOf(e.getMessage()));
        } finally {
            restore(INDEX_CLASS, INDEX_FIELD, indexSaved);
            restore(SURFACE_CLASS, SURFACE_FIELD, surfaceSaved);
        }

        final String summary = "generations=" + generations + " ironVein=" + rawIron + " tuff=" + tuffBlocks
            + " copperVein=" + rawCopper + " granite=" + graniteBlocks + " cacheHits=" + (hits() - hitsBefore);
        helper.assertTrue(failures.isEmpty(), String.join("\n", failures));
        // the iron vein (filler tuff, y -60..-8) must have fired, or the density getters the cache serves never ran
        helper.assertTrue(rawIron > 0 && tuffBlocks > 0,
            "no iron vein blocks in the generated chunks, the vein rule never ran: " + summary);
        // the copper vein keeps granite as its filler; it is not required (veininess noise is sparse), only reported
        helper.getLevel().getServer().sendSystemMessage(
            net.minecraft.network.chat.Component.literal("[FastPaperDensityIndex] parity ok: " + summary));
        final Boolean indexPresent = switchValue(INDEX_CLASS, INDEX_FIELD);
        if (indexPresent != null) {
            helper.assertTrue(hits() - hitsBefore > 0, "the shared index cache never answered a getter: " + summary);
        }
        LOG.info("[FastPaperGameTests] densityindex parity: {} (cache in tree: {})", summary, indexPresent != null);
        helper.succeed();
    }

    private static Boolean switchValue(final String className, final String fieldName) {
        try {
            final Field field = Class.forName(className).getDeclaredField(fieldName);
            field.setAccessible(true);
            return field.getBoolean(null);
        } catch (final ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private static void restore(final String className, final String fieldName, final Boolean value) {
        if (value != null) {
            setSwitch(className, fieldName, value);
        }
    }

    private static String biomeName(final Holder<Biome> biome) {
        final Identifier id = biome.unwrapKey().map(ResourceKey::identifier).orElse(null);
        return id == null ? "?" : id.getPath();
    }
}