/*
 * FastPaper - direct block fill for all-air chunk sections.
 *
 * Based on FastNoise by ZenXArch, https://codeberg.org/ZenXArch/FastNoise, MPL-2.0
 * (zfastnoise/src/main/java/org/codeberg/zenxarch/fastnoise/noise/FastNoiseGen.java,
 *  FastChunkSection.java, FastNoisePaletteHelper.java,
 *  container/BlockCountingPalettedContainer.java,
 *  mixin/perf/noise/NoiseChunkGeneratorMixin.java).
 * This file is licensed under the Mozilla Public License 2.0.
 */
package io.papermc.paper.fastpaper.worldgen;

import java.util.EnumSet;
import java.util.List;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.Configuration;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LinearPalette;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.ScopedDensityBuffer;

/**
 * FastPaper - FastNoise's fill-from-noise path ({@code NoiseBasedChunkGenerator#doFill} for chunks that are still all air).
 * <p>
 * Replaces the per-block {@link LevelChunkSection#setBlockState} call (palette lookup + incremental counts + two
 * heightmap walks per block) with a plain 4-bit packed write into a scratch storage, and installs the packed
 * container and recomputes the section's Moonrise counts once, at the end.
 * <p>
 * Falls back to the vanilla loop (returns {@code false}, leaving the chunk untouched) whenever the section would
 * need more than 16 distinct block states, which is the only case the direct write cannot represent.
 */
public final class FastPaperFastNoise {

    /**
     * {@code fastpaper.fastNoiseFill} - use the direct block fill for all-air chunks. Default on: the parity harness sees
     * no difference over 482 chunk generations, and the fill step is 3.7% faster on the overworld (10% on the End).
     */
    public static boolean FASTPAPER_FAST_NOISE_FILL = Boolean.parseBoolean(System.getProperty("fastpaper.fastNoiseFill", "true"));
    /**
     * {@code fastpaper.fastNoiseHeightmap} - rebuild the two noise-stage heightmaps with the ported walk instead of priming
     * them. Default off: identical output, but this fork's {@code Heightmap#primeHeightmaps} is faster (measured
     * +37 us/chunk on the overworld fill, +190 us on the End), so the port's own walk is not worth switching on.
     */
    public static boolean FASTPAPER_FAST_NOISE_HEIGHTMAP = Boolean.parseBoolean(System.getProperty("fastpaper.fastNoiseHeightmap", "false"));

    /**
     * {@code fastpaper.uniformSections} - lab/masked-branches: sections whose densities are all > 0 are written as one
     * palette entry (the default block) without a per-block aquifer call, and sections that are all air above the
     * aquifer's sampling line are written per y layer from the (y-only) global fluid. Exact: those are the values
     * {@link Aquifer#computeSubstance} returns there, with no other effect.
     */
    /** {@code fastpaper.fillCounts} - set the section block counts from the fill's own counts instead of rescanning. */
    /** {@code fastpaper.classifyFromProofs} - uniform sections from the lazy density proofs, not a rescan (lab). */
    public static volatile boolean FASTPAPER_CLASSIFY_FROM_PROOFS = Boolean.parseBoolean(System.getProperty("fastpaper.classifyFromProofs", "true"));

    /** {@code fastpaper.fillFastPath} - solid blocks of the noise fill skip the aquifer call. */
    public static volatile boolean FASTPAPER_FILL_FAST_PATH = Boolean.parseBoolean(System.getProperty("fastpaper.fillFastPath", "true"));
    public static volatile boolean FASTPAPER_FILL_COUNTS = Boolean.parseBoolean(System.getProperty("fastpaper.fillCounts", "true"));
    public static volatile boolean FASTPAPER_UNIFORM_SECTIONS = Boolean.parseBoolean(System.getProperty("fastpaper.uniformSections", "true"));

    /**
     * {@code fastpaper.fillColumns} - the noise fill takes 16 blocks of a column at a time: the densities become a bit mask,
     * the solid blocks are written from it, and only the others go through the aquifer. Same blocks and order.
     */
    public static volatile boolean FASTPAPER_FILL_COLUMNS = Boolean.parseBoolean(System.getProperty("fastpaper.fillColumns", "true"));

    /** Marks a fluid picker whose result depends on y only (vanilla's global picker). */
    @FunctionalInterface
    public interface YOnlyFluidPicker extends Aquifer.FluidPicker {
    }

    private static final byte MIXED = 0;
    private static final byte SOLID = 1;
    private static final byte SKY = 2;
    private static final long ALL_ONES = 0x1111111111111111L;

    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final Palette.Factory PALETTE_FACTORY = LinearPalette::create;
    private static final Configuration FOUR_BITS = new Configuration.Simple(PALETTE_FACTORY, 4);

    private FastPaperFastNoise() {
    }

    /** True when every section of the chunk is still empty, which is what the vanilla path assumes too. */
    public static boolean isAllAir(final ChunkAccess chunk) {
        final LevelChunkSection[] sections = chunk.getSections();
        for (int i = 0; i < sections.length; i++) {
            if (!sections[i].hasOnlyAir()) {
                return false;
            }
        }
        return true;
    }

    /** True when any section carries anti-xray preset values, which the packed install would drop. */
    public static boolean hasPresetValues(final ChunkAccess chunk) {
        final LevelChunkSection[] sections = chunk.getSections();
        for (int i = 0; i < sections.length; i++) {
            if (sections[i].getStates().fastpaper$hasPresetValues()) {
                return true;
            }
        }
        return false;
    }

    /**
     * The direct fill. Returns {@code false} when it gave up (palette overflow); in that case nothing on the chunk
     * has been touched and the caller must run the vanilla loop.
     */
    public static boolean fill(
        final NoiseChunk noiseChunk,
        final ChunkAccess chunk,
        final BlockState defaultBlock,
        final DensityFunction finalDensity
    ) {
        final LevelChunkSection[] sections = chunk.getSections();
        final FastSection[] fastSections = new FastSection[sections.length];

        final Aquifer aquifer = noiseChunk.aquifer();
        final DensityVolume volume = noiseChunk.volume();
        final DensitySampler.Bound densitySampler = noiseChunk.cachingSamplers().get(finalDensity);
        final int minY = chunk.getMinY();
        final BlockPos.MutableBlockPos postProcessingPos = new BlockPos.MutableBlockPos();

        byte[] fastpaper$kinds = null; // FastPaper - uniform sections
        final long fastpaper$t0 = FastPaperFillStats.stats ? System.nanoTime() : 0L;
        final byte[][] fastpaper$proven = new byte[1][]; // FastPaper - lazy density proofs handed to classify
        try (ScopedDensityBuffer densityBuffer = fastpaper$density(densitySampler, volume, minY, sections.length, aquifer, defaultBlock, fastpaper$proven)) {
            final long fastpaper$t1 = FastPaperFillStats.stats ? System.nanoTime() : 0L;
            if (FastPaperFillStats.stats) {
                FastPaperFillStats.densityNanos.add(fastpaper$t1 - fastpaper$t0);
            }
            // FastPaper start - uniform sections (lab/masked-branches)
            final byte[] kinds = FASTPAPER_UNIFORM_SECTIONS ? classify(sections.length, minY, volume, densityBuffer, aquifer, defaultBlock, fastpaper$proven[0]) : null;
            fastpaper$kinds = kinds;
            // FastPaper end - uniform sections
            // FastPaper - noise fill fast path (lab/masked-branches): solid blocks skip the aquifer call. Exact when the
            // default block has no fluid (no post-processing mark) - its flag is rewritten by the next call anyway
            final boolean fastSolid = FASTPAPER_FILL_FAST_PATH && aquifer.fastpaper$solidReturnsNull() && defaultBlock.getFluidState().isEmpty()
                && defaultBlock != AIR;
            final boolean defaultTicking = defaultBlock.isRandomlyTicking();
            // FastPaper start - fill columns
            final boolean byColumns = FASTPAPER_FILL_COLUMNS && fastSolid && !defaultTicking
                && volume.stepBlockX() == 1 && volume.stepBlockY() == 1 && volume.stepBlockZ() == 1 && volume.sizeX() == 16 && volume.sizeZ() == 16
                && ((volume.minBlockY() - minY) & 15) == 0 && (volume.sizeY() & 15) == 0;
            if (byColumns && !fillColumns(chunk, volume, densityBuffer.values, aquifer, defaultBlock, kinds, fastSections, minY, postProcessingPos)) {
                return false;
            }
            // FastPaper end - fill columns
            for (int z = byColumns ? volume.sizeZ() : 0; z < volume.sizeZ(); z++) {
                final int blockZ = volume.blockZ(z);

                for (int x = 0; x < volume.sizeX(); x++) {
                    final int blockX = volume.blockX(x);

                    for (int y = volume.sizeY() - 1; y >= 0; y--) {
                        final int blockY = volume.blockY(y);
                        // FastPaper start - uniform sections: skip to the bottom of a classified section
                        if (kinds != null && kinds[(blockY - minY) >> 4] != MIXED) {
                            y -= (blockY - minY) & 15;
                            continue;
                        }
                        // FastPaper end - uniform sections
                        final float density = densityBuffer.get(volume.indexUnchecked(x, y, z));
                        BlockState state;
                        if (fastSolid && density > 0.0F) {
                            // FastPaper - noise fill fast path: what computeSubstance answers here, without the call
                            state = defaultBlock;
                            final FastSection fast0 = fastSections[(blockY - minY) >> 4];
                            final FastSection fast1 = fast0 != null ? fast0 : (fastSections[(blockY - minY) >> 4] = new FastSection());
                            if (!fast1.setState(x, blockY & 15, z, state)) {
                                return false;
                            }
                            if (defaultTicking) {
                                fast1.addTicking((short) (x | (z << 4) | ((blockY & 15) << 8)));
                            }
                            continue;
                        }
                        state = aquifer.computeSubstance(blockX, blockY, blockZ, density);
                        if (state == null) {
                            state = defaultBlock;
                        }
                        if (state == AIR) {
                            continue;
                        }

                        final int sectionIndex = (blockY - minY) >> 4;
                        FastSection fast = fastSections[sectionIndex];
                        if (fast == null) {
                            fast = (fastSections[sectionIndex] = new FastSection());
                        }
                        if (!fast.setState(x, blockY & 15, z, state)) {
                            return false;
                        }
                        if (state.isRandomlyTicking()) {
                            // vanilla's incremental update adds the position in fill order and the random-tick loop
                            // indexes this list, so the order has to be the vanilla one
                            fast.addTicking((short) (x | (z << 4) | ((blockY & 15) << 8)));
                        }

                        if (aquifer.shouldScheduleFluidUpdate() && !state.getFluidState().isEmpty()) {
                            postProcessingPos.set(blockX, blockY, blockZ);
                            chunk.markPosForPostProcessing(postProcessingPos);
                        }
                    }
                }
            }
            if (FastPaperFillStats.stats) {
                FastPaperFillStats.loopNanos.add(System.nanoTime() - fastpaper$t1);
                FastPaperFillStats.fills.increment();
            }
        }

        // FastPaper start - uniform sections
        if (FASTPAPER_UNIFORM_SECTIONS) {
            materialise(fastSections, minY, defaultBlock, aquifer, fastpaper$kinds);
        }
        // FastPaper end - uniform sections

        for (int i = 0; i < fastSections.length; i++) {
            final FastSection fast = fastSections[i];
            if (fast == null) {
                continue;
            }
            install(sections[i], fast);
        }

        if (FASTPAPER_FAST_NOISE_HEIGHTMAP) {
            FastPaperFastHeightmap.populatePostNoise(chunk);
        } else {
            Heightmap.primeHeightmaps(
                chunk,
                EnumSet.of(Heightmap.Types.OCEAN_FLOOR_WG, Heightmap.Types.WORLD_SURFACE_WG)
            );
        }
        return true;
    }

    /**
     * The per-block loop of {@link #fill}, 16 blocks of a column at a time. The aquifer sees the same blocks in the same
     * order (it is not asked about solid ones either way), and so do the ticking lists and the post-processing marks,
     * which the default block, neither ticking nor fluid here, never enters.
     */
    private static boolean fillColumns(
        final ChunkAccess chunk,
        final DensityVolume volume,
        final float[] densities,
        final Aquifer aquifer,
        final BlockState defaultBlock,
        final byte @org.jspecify.annotations.Nullable [] kinds,
        final FastSection[] fastSections,
        final int minY,
        final BlockPos.MutableBlockPos postProcessingPos
    ) {
        final int sizeY = volume.sizeY();
        final int bottomSection = (volume.minBlockY() - minY) >> 4;
        final int topSection = bottomSection + (sizeY >> 4) - 1;
        for (int column = 0; column < 256; column++) {
            final int x = column & 15;
            final int z = column >> 4;
            final int blockX = volume.minBlockX() + x;
            final int blockZ = volume.minBlockZ() + z;
            for (int s = topSection; s >= bottomSection; s--) {
                if (kinds != null && kinds[s] != MIXED) {
                    continue;
                }
                final int base = column * sizeY + ((s - bottomSection) << 4);
                int solid = 0;
                for (int y = 0; y < 16; y++) {
                    solid |= (densities[base + y] > 0.0F ? 1 : 0) << y;
                }
                FastSection fast = fastSections[s];
                if (solid != 0) {
                    if (fast == null) {
                        fast = fastSections[s] = new FastSection();
                    }
                    if (!fast.setSolid(x, z, solid, defaultBlock)) {
                        return false;
                    }
                }
                final int sectionMinY = minY + (s << 4);
                for (int open = ~solid & 0xFFFF; open != 0; ) {
                    final int y = 31 - Integer.numberOfLeadingZeros(open);
                    open ^= 1 << y;
                    final int blockY = sectionMinY + y;
                    BlockState state = aquifer.computeSubstance(blockX, blockY, blockZ, densities[base + y]);
                    if (state == null) {
                        state = defaultBlock;
                    }
                    if (state == AIR) {
                        continue;
                    }
                    if (fast == null) {
                        fast = fastSections[s] = new FastSection();
                    }
                    if (!fast.setState(x, y, z, state)) {
                        return false;
                    }
                    if (state.isRandomlyTicking()) {
                        fast.addTicking((short) (x | (z << 4) | (y << 8)));
                    }
                    if (aquifer.shouldScheduleFluidUpdate() && !state.getFluidState().isEmpty()) {
                        postProcessingPos.set(blockX, blockY, blockZ);
                        chunk.markPosForPostProcessing(postProcessingPos);
                    }
                }
            }
        }
        return true;
    }

    /** The fill's density buffer: the whole volume, or (lazy density) only the sections not proven uniform. */
    private static ScopedDensityBuffer fastpaper$density(final DensitySampler.Bound densitySampler, final DensityVolume volume, final int minY,
                                                     final int sectionCount, final Aquifer aquifer, final BlockState defaultBlock,
                                                     final byte[][] provenOut) {
        if (!FASTPAPER_UNIFORM_SECTIONS || !FastPaperLazyDensity.ENABLED
            || volume.stepBlockX() != 1 || volume.stepBlockY() != 1 || volume.stepBlockZ() != 1 || volume.sizeX() != 16 || volume.sizeZ() != 16) {
            return densitySampler.sampleVolume(volume);
        }
        final Aquifer.FluidPicker picker = aquifer.fastpaper$fluidPicker();
        final int airAbove = aquifer.fastpaper$airUniformAboveY();
        boolean skyOk = picker instanceof YOnlyFluidPicker && airAbove != Integer.MAX_VALUE;
        if (skyOk) {
            // sky sections are only uniform when no layer's fluid is randomly ticking (see classify)
            for (int y = Math.max(airAbove + 1, volume.minBlockY()); y <= volume.maxBlockY() && skyOk; y++) {
                if (picker.computeFluid(0, y, 0).at(y).isRandomlyTicking()) {
                    skyOk = false;
                }
            }
        }
        final ScopedDensityBuffer buffer = densitySampler.context().acquireBuffer(volume);
        final byte[] proven = FastPaperLazyDensity.fill(densitySampler, volume, minY, sectionCount, !defaultBlock.isRandomlyTicking(), skyOk, airAbove, buffer);
        if (FASTPAPER_CLASSIFY_FROM_PROOFS) {
            provenOut[0] = proven;
        }
        return buffer;
    }

    /** Which sections are all solid or all sky (see {@link #FASTPAPER_UNIFORM_SECTIONS}); null when none can be. */
    private static byte[] classify(final int sectionCount, final int minY, final DensityVolume volume, final ScopedDensityBuffer densities,
                                   final Aquifer aquifer, final BlockState defaultBlock, final byte @org.jspecify.annotations.Nullable [] proven) {
        if (volume.stepBlockX() != 1 || volume.stepBlockY() != 1 || volume.stepBlockZ() != 1 || volume.sizeX() != 16 || volume.sizeZ() != 16) {
            return null;
        }
        final boolean solidOk = !defaultBlock.isRandomlyTicking();
        final Aquifer.FluidPicker picker = aquifer.fastpaper$fluidPicker();
        final int airAbove = aquifer.fastpaper$airUniformAboveY();
        final boolean skyOk = picker instanceof YOnlyFluidPicker && airAbove != Integer.MAX_VALUE;
        final byte[] kinds = new byte[sectionCount];
        final float[] values = densities.values;
        final int sizeY = volume.sizeY();
        for (int s = 0; s < sectionCount; s++) {
            final int sectionMinY = minY + (s << 4);
            final int y0 = sectionMinY - volume.minBlockY();
            if (y0 < 0 || y0 + 16 > sizeY) {
                continue;
            }
            // FastPaper - a section the lazy fill proved uniform is classified from the proof (its values are the sentinel);
            // lazy proves solid under the same solidOk and sky under a stricter skyOk (no ticking fluid at any layer above)
            if (proven != null && proven[s] != 0) {
                kinds[s] = proven[s];
                continue;
            }
            final boolean skyCandidate = skyOk && sectionMinY > airAbove;
            if (!solidOk && !skyCandidate) {
                continue;
            }
            boolean allPositive = solidOk;
            boolean allNonPositive = skyCandidate;
            for (int column = 0; column < 256 && (allPositive || allNonPositive); column++) {
                int index = column * sizeY + y0; // indexUnchecked(x, y, z) = y + (x + z * 16) * sizeY
                for (int y = 0; y < 16; y++, index++) {
                    if (values[index] > 0.0F) {
                        allNonPositive = false;
                    } else {
                        allPositive = false;
                    }
                }
            }
            if (allPositive) {
                kinds[s] = SOLID;
            } else if (allNonPositive) {
                // every layer is one state; a randomly ticking one would need vanilla's fill order in the ticking list
                boolean ok = true;
                for (int y = 0; y < 16 && ok; y++) {
                    final int blockY = sectionMinY + y;
                    if (picker.computeFluid(0, blockY, 0).at(blockY).isRandomlyTicking()) {
                        ok = false;
                    }
                }
                if (ok) {
                    kinds[s] = SKY;
                }
            }
        }
        if (FastPaperFillStats.stats) {
            for (final byte kind : kinds) {
                if (kind == SOLID) FastPaperFillStats.solidSections.increment();
                else if (kind == SKY) FastPaperFillStats.skySections.increment();
            }
        }
        return kinds;
    }

    /** Writes the classified sections: one palette entry for solid ones, one state per layer for sky ones. */
    private static void materialise(final FastSection[] fastSections, final int minY, final BlockState defaultBlock, final Aquifer aquifer,
                                    final byte[] kinds) {
        if (kinds == null) {
            return;
        }
        final Aquifer.FluidPicker picker = aquifer.fastpaper$fluidPicker();
        for (int s = 0; s < kinds.length; s++) {
            if (kinds[s] == SOLID) {
                final FastSection fast = new FastSection();
                fast.palette[1] = defaultBlock;
                fast.size = 2;
                fast.counts[1] = 4096;
                java.util.Arrays.fill(fast.storage, ALL_ONES);
                fastSections[s] = fast;
            } else if (kinds[s] == SKY) {
                final int sectionMinY = minY + (s << 4);
                FastSection fast = null;
                for (int y = 0; y < 16; y++) {
                    final BlockState state = picker.computeFluid(0, sectionMinY + y, 0).at(sectionMinY + y);
                    if (state == AIR) {
                        continue;
                    }
                    if (fast == null) {
                        fast = new FastSection();
                    }
                    int id = -1;
                    for (int i = 1; i < fast.size; i++) {
                        if (fast.palette[i] == state) {
                            id = i;
                            break;
                        }
                    }
                    if (id < 0) {
                        fast.palette[fast.size] = state;
                        id = fast.size++;
                    }
                    fast.counts[id] += 256;
                    final long pattern = ALL_ONES * id;
                    for (int z = 0; z < 16; z++) {
                        fast.storage[(y << 4) | z] = pattern;
                    }
                }
                fastSections[s] = fast;
            }
        }
    }

    private static void install(final LevelChunkSection section, final FastSection fast) {
        final BlockState[] entries = new BlockState[fast.size];
        System.arraycopy(fast.palette, 0, entries, 0, fast.size);

        final PalettedContainer<BlockState> container = section.getStates();
        container.data = new PalettedContainer.Data<>(
            FOUR_BITS,
            new SimpleBitStorage(4, 4096, fast.storage),
            PALETTE_FACTORY.create(4, List.of(entries))
        );
        // Moonrise keeps block/fluid/ticking counts, the ticking-block list and the special-collision count on the
        // section; the direct write bypassed the incremental updates, so recompute them the way the fork does.
        if (FASTPAPER_FILL_COUNTS) {
            int written = 0;
            for (int i = 1; i < fast.size; i++) {
                written += fast.counts[i];
            }
            fast.counts[0] = 4096 - written; // air: never written
            section.fastpaper$setCountsFromFill(fast.palette, fast.counts, fast.size);
            if (FastPaperLazyDensity.VERIFY) {
                final String direct = section.fastpaper$countsKey();
                section.recalcBlockCounts();
                if (!direct.equals(section.fastpaper$countsKey()) || section.moonrise$getTickingBlockList().size() != fast.tickingSize) {
                    FastPaperLazyDensity.VERIFY_FAILS.increment();
                    org.slf4j.LoggerFactory.getLogger(FastPaperFastNoise.class).error("[FastPaper] fill counts {} != recalc {}", direct, section.fastpaper$countsKey());
                }
            }
        } else {
            section.recalcBlockCounts();
        }
        if (fast.tickingSize > 0) {
            // recalcBlockCounts finds the same positions but groups them by palette entry; the random-tick loop reads
            // the list by index, so put them back in the fill order the vanilla incremental path uses.
            final ca.spottedleaf.moonrise.common.list.ShortList ticking = section.moonrise$getTickingBlockList();
            ticking.clear();
            for (int i = 0; i < fast.tickingSize; i++) {
                ticking.add(fast.ticking[i]);
            }
        }
    }

    /** A 16-entry, 4-bit packed scratch copy of one section. AIR is id 0, so untouched cells read back as air. */
    private static final class FastSection {
        private final long[] storage = new long[256];
        private final BlockState[] palette = new BlockState[16];
        private final int[] counts = new int[16];
        private BlockState lastState;
        private int lastId;
        private int size;
        private short[] ticking;
        private int tickingSize;

        private FastSection() {
            this.palette[0] = AIR;
            this.size = 1;
        }

        private void addTicking(final short packed) {
            if (this.ticking == null) {
                this.ticking = new short[4];
            } else if (this.tickingSize == this.ticking.length) {
                this.ticking = java.util.Arrays.copyOf(this.ticking, this.tickingSize * 2);
            }
            this.ticking[this.tickingSize++] = packed;
        }

        private int solidId;

        /** Sets the blocks of one column whose bit is set in {@code solid}; false when the palette is full. */
        private boolean setSolid(final int x, final int z, final int solid, final BlockState defaultBlock) {
            int id = this.solidId;
            if (id == 0) {
                for (int i = 1; i < this.size; i++) {
                    if (this.palette[i] == defaultBlock) {
                        id = i;
                        break;
                    }
                }
                if (id == 0) {
                    if (this.size >= 16) {
                        return false;
                    }
                    this.palette[this.size] = defaultBlock;
                    id = this.size++;
                }
                this.solidId = id;
            }
            final long[] storage = this.storage;
            final int shift = x << 2;
            for (int y = 0; y < 16; y++) {
                storage[(y << 4) | z] |= (long) (id * (solid >>> y & 1)) << shift;
            }
            this.counts[id] += Integer.bitCount(solid);
            return true;
        }

        /** Returns false when the palette would need more than 16 entries (the direct write cannot go on). */
        private boolean setState(final int x, final int y, final int z, final BlockState state) {
            int id = -1;
            if (state == this.lastState) {
                id = this.lastId;
            } else
            for (int i = 1; i < this.size; i++) {
                if (this.palette[i] == state) {
                    id = i;
                    break;
                }
            }
            if (id < 0) {
                if (this.size >= 16) {
                    return false;
                }
                this.palette[this.size] = state;
                id = this.size++;
            }
            this.lastState = state;
            this.lastId = id;
            this.storage[(y << 4) | z] |= ((long) id) << (x << 2);
            this.counts[id]++;
            return true;
        }
    }
}
