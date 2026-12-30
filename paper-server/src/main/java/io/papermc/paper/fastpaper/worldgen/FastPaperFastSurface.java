/*
 * FastPaper - FastNoise's fast surface column walk.
 *
 * Based on FastNoise by ZenXArch, https://codeberg.org/ZenXArch/FastNoise, MPL-2.0
 * (zfastsurface/src/main/java/org/codeberg/zenxarch/fastsurface/surface/FastSurfaceGen.java,
 *  surface/FastBlockColumn.java, surface/cache/FastColumnIterator.java,
 *  surface/cache/GenericFastColumnIterator.java, surface/cache/FastColumnBitMask.java,
 *  mixin/perf/surface/NoiseChunkGeneratorMixin.java).
 * This file is licensed under the Mozilla Public License 2.0.
 */
package io.papermc.paper.fastpaper.worldgen;

import java.util.Arrays;
import java.util.Set;
import ca.spottedleaf.moonrise.patches.collisions.CollisionUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import net.minecraft.world.level.levelgen.material.MaterialSystem;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import net.minecraft.world.level.levelgen.material.rule.RuleEvaluator;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.dimension.DimensionType;
import org.jspecify.annotations.Nullable;

/**
 * FastPaper - FastNoise's surface builder: the same loop as {@link MaterialSystem#buildSurface}, but every block the loop
 * reads comes out of a per-section classification the chunk pays for once instead of a {@code getBlockState} per
 * position.
 * <p>
 * The vanilla loop walks a column from {@code WORLD_SURFACE_WG + 1} down to the world floor and asks three questions
 * about each block - is it air, is it a fluid, is it "stone" (neither) - through {@code ChunkAccess#getBlockState},
 * which re-resolves the section, the palette and the packed storage for every one of the ~380 positions of every one of
 * the 256 columns. The ported walk resolves the same three answers once per (section, palette entry) into a byte table
 * and then reads one packed id plus one byte per position. Everything the loop computes from those answers
 * ({@code stoneDepthAbove}, {@code stoneDepthBelow}, {@code waterHeight}), the rule evaluation, the heightmap update
 * and the post-processing mark are the vanilla ones, and writes still go through {@code ChunkAccess#setBlockState}, so
 * the Moonrise section counters and the ticking-block list are maintained by the vanilla code the counters live in.
 * <p>
 * Classifications are prefetched from the state the fill left behind, exactly like the mod's bitmask prefetch: the
 * surface rule only ever writes at the position it is being asked about, and every read is of a position the loop has
 * not visited yet, so a written block is never read back. When a small palette grows (the palette object changes, or an
 * id appears that was not in the snapshot) the table is rebuilt or the new id classified on the spot, which is why it
 * is keyed by palette id and never by position.
 * <p>
 * Falls back to the vanilla loop for a chunk with below-zero retrogen, for one whose biomes include the two biomes
 * whose per-column extensions write before the walk (eroded badlands, frozen ocean), for outside biomes this cannot
 * bound, and for anti-xray preset values, which a direct storage read would bypass.
 */
public final class FastPaperFastSurface {

    /** {@code fastpaper.fastSurface} - use the fast surface column walk. Default on: see the port-l notes. */
    public static boolean FASTPAPER_FAST_SURFACE = Boolean.parseBoolean(System.getProperty("fastpaper.fastSurface", "true"));

    private static final int AIR = 0;
    private static final int FLUID = 1;
    private static final int SOLID = 2;
    /** A palette id the snapshot did not classify (the palette grew while the walk was running). */
    private static final byte UNKNOWN = -1;

    private FastPaperFastSurface() {
    }

    /**
     * Whether the ported walk may run on this chunk. Conservative on purpose: each of these makes the ported walk either
     * read a block the vanilla loop would have read after a write (the two biome extensions), or write blocks directly
     * (below-zero retrogen, anti-xray), or read biomes the guard cannot bound.
     */
    public static boolean canUseSurface(final ChunkAccess chunk, final @Nullable Set<Holder<Biome>> possibleBiomes) {
        if (possibleBiomes == null) {
            return false;
        }
        if (possibleBiomes.size() > 64) {
            return false;
        }
        for (final Holder<Biome> biome : possibleBiomes) {
            // MaterialSystem writes into the column before the walk for these two, so the prefetched classes would be
            // stale. The surface biome of a column is sampled from the chunks possibleBiomes was collected from, so it
            // is one of these.
            if (biome.is(Biomes.ERODED_BADLANDS) || biome.is(Biomes.FROZEN_OCEAN) || biome.is(Biomes.DEEP_FROZEN_OCEAN)) {
                return false;
            }
        }
        if (chunk.isUpgrading()) {
            return false;
        }
        final LevelChunkSection[] sections = chunk.getSections();
        for (int i = 0; i < sections.length; i++) {
            if (sections[i].getStates().fastpaper$hasPresetValues()) {
                return false;
            }
        }
        return true;
    }

    /**
     * The ported {@link MaterialSystem#buildSurface}. {@code allocator} is the caller's pooled density buffer allocator;
     * passing it through keeps the ore-vein density prefill on the same road as the vanilla method.
     */
    public static void buildSurface(
        final MaterialSystem system,
        final RandomState randomState,
        final BiomeManager biomeManager,
        final WorldGenerationContext generationContext,
        final ChunkAccess protoChunk,
        final NoiseChunk noiseChunk,
        final MaterialRule ruleSource,
        final Set<Holder<Biome>> possibleBiomes,
        final ca.spottedleaf.moonrise.patches.chunk_gen.buffer_alloc.@Nullable ThreadLocalFixedDensityBufferCache allocator
    ) {
        final BlockPos.MutableBlockPos columnPos = new BlockPos.MutableBlockPos();
        final ChunkPos chunkPos = protoChunk.getPos();
        final int minBlockX = chunkPos.getMinBlockX();
        final int minBlockZ = chunkPos.getMinBlockZ();
        final LevelHeightAccessor heightAccessor = protoChunk.getHeightAccessorForGeneration();
        final int minY = heightAccessor.getMinY();
        final int maxY = heightAccessor.getMaxY();
        final int highestFilledSectionIndex = protoChunk.getHighestFilledSectionIndex();
        final int maxBlockY = protoChunk.getSectionYFromSectionIndex(highestFilledSectionIndex) * 16 + 15;
        final DensityVolume fullVolume = noiseChunk.volume();
        final DensityVolume narrowedVolume = new DensityVolume(
            fullVolume.sizeX(),
            Math.max(maxBlockY - fullVolume.minBlockY() + 1, 1),
            fullVolume.sizeZ(),
            fullVolume.minBlockX(),
            fullVolume.minBlockY(),
            fullVolume.minBlockZ()
        );
        final MaterialRuleContext context = new MaterialRuleContext(
            system, randomState, narrowedVolume, noiseChunk.cachingSamplers(),
            FastPaperSurfaceBiomeCache.wrap(biomeManager, protoChunk), generationContext, possibleBiomes
        );
        context.moonrise$setDensityBufferAllocator(allocator);
        // FastPaper start - surface rules as one flat program (0262)
        final FastPaperFlatSurfaceRules.@Nullable Flat flat = FASTPAPER_SURFACE_DEEP_LAYERS && FastPaperFlatSurfaceRules.FASTPAPER_FLAT_SURFACE_RULES
            ? FastPaperFlatSurfaceRules.compileFlat(ruleSource, context) : null;
        final RuleEvaluator rule = flat != null ? flat.evaluator : FastPaperFlatSurfaceRules.compile(ruleSource, context);
        // FastPaper end - surface rules as one flat program
        final BlockPos.MutableBlockPos blockPos = new BlockPos.MutableBlockPos();
        final ColumnClasses classes = new ColumnClasses(protoChunk, minY);
        final int endY = protoChunk.getMinY();
        // FastPaper start - direct section writes below the worldgen heightmaps (fastpaper.surfaceDirectWrites)
        final boolean directWrites = FASTPAPER_SURFACE_DIRECT_WRITES && protoChunk.getClass() == ProtoChunk.class
            && !protoChunk.getPersistedStatus().isOrAfter(ChunkStatus.INITIALIZE_LIGHT);
        // FastPaper end

        final @Nullable DeepLayers deep = flat != null && endY == minY ? DeepLayers.create(flat, protoChunk, minY, Math.min(maxY, maxBlockY)) : null;

        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                final int blockX = minBlockX + x;
                final int blockZ = minBlockZ + z;
                final int height = protoChunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) + 1;
                columnPos.setX(blockX).setZ(blockZ);
                final int gradientX = getSurfaceGradientX(protoChunk, x, z);
                final int gradientZ = getSurfaceGradientZ(protoChunk, x, z);
                context.updateXZ(blockX, blockZ, gradientX, gradientZ);
                int stoneAboveDepth = 0;
                int waterHeight = Integer.MIN_VALUE;
                int nextCeilingStoneY = Integer.MAX_VALUE;
                int heightmapFloor = directWrites ? heightmapFloor(protoChunk, x, z) : Integer.MIN_VALUE; // FastPaper

                // blocks below the preliminary surface are left to the deep layers, which need no stone or water depth
                final int walkEndY = deep == null ? endY : Math.max(endY, Math.min(context.getMinSurfaceLevel(), deep.topY + 1));

                for (int y = height; y >= walkEndY; y--) {
                    final int classification = classes.classAt(y, x, z);
                    if (classification == AIR) {
                        stoneAboveDepth = 0;
                        waterHeight = Integer.MIN_VALUE;
                    } else if (classification == FLUID) {
                        if (waterHeight == Integer.MIN_VALUE) {
                            waterHeight = y + 1;
                        }
                    } else {
                        if (nextCeilingStoneY >= y) {
                            nextCeilingStoneY = DimensionType.WAY_BELOW_MIN_Y;

                            for (int lookaheadY = y - 1; lookaheadY >= endY - 1; lookaheadY--) {
                                if (classes.classAt(lookaheadY, x, z) != SOLID) {
                                    nextCeilingStoneY = lookaheadY + 1;
                                    break;
                                }
                            }
                        }

                        stoneAboveDepth++;
                        final int stoneBelowDepth = y - nextCeilingStoneY + 1;
                        context.updateY(stoneAboveDepth, stoneBelowDepth, waterHeight, y);
                        if (y >= minY && y <= maxY) {
                            final BlockState state = rule.tryApply(blockX, y, blockZ);
                            if (state != null) {
                                // FastPaper start - below every worldgen heightmap's first available - 1, ProtoChunk#setBlockState
                                // is the section write alone: Heightmap#update returns at y <= firstAvailable - 2 and the
                                // light branch needs INITIALIZE_LIGHT
                                if (y < heightmapFloor && !protoChunk.isOutsideBuildHeight(y)) {
                                    final LevelChunkSection section = protoChunk.getSection(protoChunk.getSectionIndex(y));
                                    if (!(section.hasOnlyAir() && state.is(Blocks.AIR))) {
                                        section.setBlockState(x, y & 15, z, state, !FASTPAPER_SURFACE_UNLOCKED_WRITES);
                                    }
                                } else {
                                    protoChunk.setBlockState(columnPos.setY(y), state);
                                    if (directWrites) {
                                        heightmapFloor = heightmapFloor(protoChunk, x, z);
                                    }
                                }
                                // FastPaper end
                                if (!state.getFluidState().isEmpty()) {
                                    protoChunk.markPosForPostProcessing(columnPos);
                                }
                            }
                        }
                    }
                }
                if (deep != null) {
                    deep.endY[(z << 4) | x] = walkEndY;
                    deep.floor[(z << 4) | x] = directWrites ? heightmapFloor(protoChunk, x, z) : Integer.MIN_VALUE;
                }
            }
        }
        if (deep != null) {
            deep.apply(context);
        }
    }

    /**
     * {@code fastpaper.surfaceDeepLayers} - below the preliminary surface the surface rules are resolved per layer, and a
     * layer's common state (deepslate) is written 16 blocks at a time. Same blocks, heightmaps and counters.
     */
    public static volatile boolean FASTPAPER_SURFACE_DEEP_LAYERS = Boolean.parseBoolean(System.getProperty("fastpaper.surfaceDeepLayers", "true")); // not final: parity tests flip it

    /**
     * Whether the deep layers may place {@code state}: solid, dry and not randomly ticking. Such a write over another
     * solid block changes no heightmap, needs no post-processing mark and adds nothing to the ticking list, so it does
     * not matter that it happens after the walk of every column instead of within its own column.
     */
    public static boolean deepState(final BlockState state) {
        return !state.isAir() && state.getFluidState().isEmpty() && !state.isRandomlyTicking()
            && Heightmap.Types.WORLD_SURFACE_WG.isOpaque().test(state) && Heightmap.Types.OCEAN_FLOOR_WG.isOpaque().test(state);
    }

    /**
     * The part of a chunk below its preliminary surface. The rules left there depend on the block position alone, so
     * {@link FastPaperFlatSurfaceRules.Flat#layer} resolves them once per layer: nothing to do for stone above deepslate,
     * one state for deepslate, a random test per block in the gradients, and the vein rule inside a column's vein range.
     * <p>
     * Every block is read before anything writes to it: the column walk stops above this part and only reads it, and
     * each block here is visited once.
     */
    private static final class DeepLayers {

        private static final long LANES = 0x1111111111111111L;

        private final ChunkAccess chunk;
        private final int minY;
        /** The highest layer that resolved, with every layer under it resolved too. */
        private final int topY;
        private final FastPaperFlatSurfaceRules.Layer[] layers;
        /** Per column (z, x): the lowest y the walk handled. */
        private final int[] endY = new int[256];
        /** Per column (z, x): {@link #heightmapFloor}. */
        private final int[] floor = new int[256];

        private DeepLayers(final ChunkAccess chunk, final int minY, final int topY, final FastPaperFlatSurfaceRules.Layer[] layers) {
            this.chunk = chunk;
            this.minY = minY;
            this.topY = topY;
            this.layers = layers;
        }

        private static @Nullable DeepLayers create(final FastPaperFlatSurfaceRules.Flat flat, final ChunkAccess chunk, final int minY, final int maxY) {
            if ((minY & 15) != 0 || maxY < minY) {
                return null;
            }
            final FastPaperFlatSurfaceRules.Layer[] layers = new FastPaperFlatSurfaceRules.Layer[maxY - minY + 1];
            int count = 0;
            while (count < layers.length) {
                final FastPaperFlatSurfaceRules.Layer layer = flat.layer(minY + count);
                if (layer == null) {
                    break;
                }
                layers[count++] = layer;
            }
            if (count < 16) { // the nether resolves only its lowest bedrock layer
                return null;
            }
            // replacing a randomly ticking solid block edits the ticking list, whose order the walk's write order decides
            final LevelChunkSection[] sections = chunk.getSections();
            for (int s = 0; s <= (count - 1) >> 4; s++) {
                final Palette<BlockState> palette = sections[s].getStates().data.palette();
                for (int id = 0; id < palette.getSize(); id++) {
                    final BlockState state = palette.valueFor(id);
                    if (state.isRandomlyTicking() && SectionClasses.classify(state) == SOLID) {
                        return null;
                    }
                }
            }
            return new DeepLayers(chunk, minY, minY + count - 1, layers);
        }

        private void apply(final MaterialRuleContext context) {
            int lowestEnd = Integer.MAX_VALUE;
            int highestEnd = Integer.MIN_VALUE;
            int lowestFloor = Integer.MAX_VALUE;
            for (int column = 0; column < 256; column++) {
                lowestEnd = Math.min(lowestEnd, this.endY[column]);
                highestEnd = Math.max(highestEnd, this.endY[column]);
                lowestFloor = Math.min(lowestFloor, this.floor[column]);
            }
            final LevelChunkSection[] sections = this.chunk.getSections();
            final long[] done = new long[256];
            for (int s = (highestEnd - 1 - this.minY) >> 4; s >= 0; s--) {
                final LevelChunkSection section = sections[s];
                if (section.hasOnlyAir()) {
                    continue;
                }
                final int baseY = this.minY + (s << 4);
                final int layerCount = Math.min(16, this.layers.length - (s << 4));
                final boolean wroteSteps = this.applySteps(context, section, s, layerCount, done);
                for (int y = 0; y < layerCount && this.layers[(s << 4) + y] != null; y++) {
                    final BlockState state = this.layers[(s << 4) + y].otherwise;
                    if (state != null && baseY + y < highestEnd) {
                        this.fillLayer(section, baseY + y, state, done, baseY + y < lowestEnd, baseY + y < lowestFloor);
                    }
                }
                if (wroteSteps) {
                    Arrays.fill(done, 0L);
                }
            }
        }

        /** Runs the positional steps of a section; blocks they place are marked in {@code done}, four bits per block. */
        private boolean applySteps(final MaterialRuleContext context, final LevelChunkSection section, final int s, final int layerCount, final long[] done) {
            final RuleEvaluator[] rules = new RuleEvaluator[8];
            int ruleCount = 0;
            boolean allBlocks = false;
            boolean any = false;
            for (int y = 0; y < layerCount; y++) {
                final FastPaperFlatSurfaceRules.Layer layer = this.layers[(s << 4) + y];
                if (layer == null) {
                    break;
                }
                next:
                for (final RuleEvaluator rule : layer.rules) {
                    any = true;
                    if (rule == null) {
                        continue;
                    }
                    for (int i = 0; i < ruleCount; i++) {
                        if (rules[i] == rule) {
                            continue next;
                        }
                    }
                    if (ruleCount == rules.length) {
                        allBlocks = true;
                    } else {
                        rules[ruleCount++] = rule;
                    }
                }
            }
            if (!any) {
                return false;
            }
            // the snapshot stays right for blocks not visited yet, also after a write replaced the storage
            final SectionClasses classes = SectionClasses.create(section.getStates().data);
            final int baseY = this.minY + (s << 4);
            final int minBlockX = this.chunk.getPos().getMinBlockX();
            final int minBlockZ = this.chunk.getPos().getMinBlockZ();
            boolean wrote = false;
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    final int blockX = minBlockX + x;
                    final int blockZ = minBlockZ + z;
                    int lowest = allBlocks ? Integer.MIN_VALUE : Integer.MAX_VALUE;
                    int highest = allBlocks ? Integer.MAX_VALUE : Integer.MIN_VALUE;
                    for (int i = 0; i < ruleCount; i++) {
                        lowest = Math.min(lowest, rules[i].fastpaper$columnMinY(blockX, blockZ));
                        highest = Math.max(highest, rules[i].fastpaper$columnMaxY(blockX, blockZ));
                    }
                    final int columnEnd = this.endY[(z << 4) | x];
                    for (int y = layerCount - 1; y >= 0; y--) {
                        final int blockY = baseY + y;
                        final FastPaperFlatSurfaceRules.Layer layer = this.layers[(s << 4) + y];
                        if (blockY >= columnEnd || layer == null || layer.rules.length == 0
                            || !layer.hasConditions && (blockY < lowest || blockY > highest)) {
                            continue;
                        }
                        if (classes.classAt(classes.idAt(x, y, z)) != SOLID) {
                            continue;
                        }
                        context.fastpaper$moveTo(blockX, blockY, blockZ);
                        final BlockState state = layer.apply(blockX, blockY, blockZ);
                        if (state != layer.otherwise) {
                            this.write(section, x, blockY, z, state);
                            done[(y << 4) | z] |= 0xFL << (x << 2);
                            wrote = true;
                        }
                    }
                }
            }
            return wrote;
        }

        /** Sets the layer's solid blocks that no step placed to {@code state}. */
        private void fillLayer(final LevelChunkSection section, final int blockY, final BlockState state, final long[] done,
                               final boolean wholeLayer, final boolean belowHeightmaps) {
            final int y = blockY & 15;
            final PalettedContainer<BlockState> container = section.getStates();
            PalettedContainer.Data<BlockState> data = container.data;
            SectionFill fill = SectionFill.create(data, state);
            for (int z = 0; z < 16; z++) {
                if (belowHeightmaps && fill.wordWrites) {
                    final long[] raw = data.storage().getRaw();
                    final int row = (y << 4) | z;
                    final long word = raw[row];
                    long lanes = fill.solidLanes(word) & ~done[row];
                    if (!wholeLayer) {
                        for (int x = 0; x < 16; x++) {
                            if (blockY >= this.endY[(z << 4) | x]) {
                                lanes &= ~(1L << (x << 2));
                            }
                        }
                    }
                    if (lanes == 0L) {
                        continue;
                    }
                    if (fill.stateId < 0) {
                        final int id = container.data.palette().idFor(state, container);
                        if (container.data != data) {
                            // the palette was full: the storage was replaced by a wider one, start the row over
                            data = container.data;
                            fill = SectionFill.create(data, state);
                            z--;
                            continue;
                        }
                        fill.stateId = id;
                    }
                    final long mask = lanes * 0xFL;
                    raw[row] = word & ~mask | lanes * fill.stateId;
                    continue;
                }
                for (int x = 0; x < 16; x++) {
                    if (blockY >= this.endY[(z << 4) | x] || (done[(y << 4) | z] >>> (x << 2) & 1L) != 0L) {
                        continue;
                    }
                    if (SectionClasses.classify(section.getBlockState(x, y, z)) == SOLID) {
                        this.write(section, x, blockY, z, state);
                    }
                }
            }
        }

        private void write(final LevelChunkSection section, final int x, final int blockY, final int z, final BlockState state) {
            if (blockY < this.floor[(z << 4) | x]) {
                section.setBlockState(x, blockY & 15, z, state, !FASTPAPER_SURFACE_UNLOCKED_WRITES);
            } else {
                final ChunkPos pos = this.chunk.getPos();
                this.chunk.setBlockState(new BlockPos(pos.getMinBlockX() + x, blockY, pos.getMinBlockZ() + z), state);
            }
        }
    }

    /** How one section's packed words take a layer state. */
    private static final class SectionFill {

        /**
         * The storage has four bits per block and replacing any of its solid blocks with the state leaves every section
         * counter alone: both are not air, dry, not randomly ticking and alike in Moonrise's special-collision count.
         */
        private boolean wordWrites;
        /** The palette ids that are solid, and how many there are. */
        private final int[] solidIds = new int[16];
        private int solidCount;
        private int stateId = -1;

        private static SectionFill create(final PalettedContainer.Data<BlockState> data, final BlockState state) {
            final SectionFill fill = new SectionFill();
            if (data.storage().getBits() != 4 || data.palette().getSize() > 16) {
                return fill;
            }
            fill.wordWrites = true;
            final boolean special = CollisionUtil.isSpecialCollidingBlock(state);
            final Palette<BlockState> palette = data.palette();
            for (int id = 0; id < palette.getSize(); id++) {
                final BlockState old = palette.valueFor(id);
                if (old == state) {
                    fill.stateId = id; // already the state: nothing to write
                } else if (SectionClasses.classify(old) == SOLID) {
                    fill.solidIds[fill.solidCount++] = id;
                    if (old.isRandomlyTicking() || CollisionUtil.isSpecialCollidingBlock(old) != special) {
                        fill.wordWrites = false;
                    }
                }
            }
            return fill;
        }

        /** The low bit of every four-bit lane that holds one of the solid ids. */
        private long solidLanes(final long word) {
            long lanes = 0L;
            for (int i = 0; i < this.solidCount; i++) {
                final long difference = word ^ (DeepLayers.LANES * this.solidIds[i]);
                final long folded = difference | difference >>> 2;
                lanes |= ~(folded | folded >>> 1) & DeepLayers.LANES;
            }
            return lanes;
        }
    }

    /**
     * {@code fastpaper.surfaceUnlockedWrites} - direct section writes do not take the block container's monitor. The terrain
     * step is the chunk's only writer. The readers that take the monitor are packets and packing for a save: packets are
     * built from full chunks, a chunk with a running generation task is not unloaded, autosave skips proto chunks, and a
     * shutdown save packs a copy that is made without the monitor. The finished chunk is published by the scheduler, and
     * a palette that grows takes the monitor itself.
     */
    public static volatile boolean FASTPAPER_SURFACE_UNLOCKED_WRITES = Boolean.parseBoolean(System.getProperty("fastpaper.surfaceUnlockedWrites", "true")); // not final: parity tests flip it

    /** {@code fastpaper.surfaceDirectWrites} - surface writes below the worldgen heightmaps go straight to the section. Same blocks and heightmaps. */
    public static volatile boolean FASTPAPER_SURFACE_DIRECT_WRITES = Boolean.parseBoolean(System.getProperty("fastpaper.surfaceDirectWrites", "true")); // not final: parity tests flip it

    /**
     * The lowest y at which a write can still change one of the heightmaps {@code ProtoChunk#setBlockState} updates for
     * this column: writes strictly below it are no-ops for every one of them. A missing heightmap (it would be primed by
     * the write) returns {@link Integer#MIN_VALUE}, so every write takes the full path.
     */
    private static int heightmapFloor(final ChunkAccess chunk, final int x, final int z) {
        int floor = Integer.MAX_VALUE;
        for (final Heightmap.Types type : chunk.getPersistedStatus().heightmapsAfter()) {
            final Heightmap heightmap = chunk.heightmaps.get(type);
            if (heightmap == null) {
                return Integer.MIN_VALUE;
            }
            floor = Math.min(floor, heightmap.getFirstAvailable(x, z) - 1);
        }
        return floor;
    }

    private static int getSurfaceGradientX(final ChunkAccess protoChunk, final int x, final int z) {
        return protoChunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, Math.min(x + 1, 15), z)
            - protoChunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, Math.max(x - 1, 0), z);
    }

    private static int getSurfaceGradientZ(final ChunkAccess protoChunk, final int x, final int z) {
        return protoChunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, Math.min(z + 1, 15))
            - protoChunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, Math.max(z - 1, 0));
    }

    /**
     * The three questions the surface loop asks of a block, answered per (section, palette id) instead of per position.
     */
    private static final class ColumnClasses {

        private final LevelChunkSection[] sections;
        private final int minY;
        private final SectionClasses[] cache;

        private int cursorSection = Integer.MIN_VALUE;
        private @Nullable SectionClasses cursor;
        private @Nullable Palette<BlockState> cursorPalette;

        private ColumnClasses(final ChunkAccess chunk, final int minY) {
            this.sections = chunk.getSections();
            this.minY = minY;
            this.cache = new SectionClasses[this.sections.length];
        }

        /**
         * void air (air, and therefore not stone) for a position outside the world, {@link Blocks#AIR}
         * for an all-air section: which is what {@code ChunkAccess#getBlockState} hands the vanilla loop for both.
         */
        private int classAt(final int y, final int x, final int z) {
            final int sectionIndex = (y - this.minY) >> 4;
            if (sectionIndex < 0 || sectionIndex >= this.sections.length) {
                return AIR;
            }

            SectionClasses sectionClasses;
            if (sectionIndex != this.cursorSection) {
                final LevelChunkSection section = this.sections[sectionIndex];
                if (section.hasOnlyAir()) {
                    this.cursorSection = Integer.MIN_VALUE;
                    return AIR;
                }
                final PalettedContainer.Data<BlockState> data = section.getStates().data;
                final Palette<BlockState> palette = data.palette();
                sectionClasses = this.cache[sectionIndex];
                if (sectionClasses == null || sectionClasses.palette != palette) {
                    sectionClasses = this.cache[sectionIndex] = SectionClasses.create(data);
                }
                this.cursorSection = sectionIndex;
                this.cursor = sectionClasses;
                this.cursorPalette = palette;
            } else {
                sectionClasses = this.cursor;
                if (sectionClasses == null) {
                    return AIR;
                }
            }

            final int id = sectionClasses.idAt(x, y & 0xF, z);
            final byte classification = sectionClasses.classAt(id);
            if (classification != UNKNOWN) {
                return classification;
            }
            // the palette grew while the walk was running: classify the new id against the palette in place
            return sectionClasses.classifyLater(this.cursorPalette, id);
        }
    }

    /** The classification of one section's palette entries, plus the read path into its packed storage. */
    private static final class SectionClasses {

        private final Palette<BlockState> palette;
        private final BitStorage storage;
        /** The raw words of a four-bit storage, whose layout makes one id a plain mask and shift away. */
        private final long @Nullable [] rawFourBit;
        private byte[] classes;

        private SectionClasses(final Palette<BlockState> palette, final BitStorage storage, final long @Nullable [] rawFourBit, final byte[] classes) {
            this.palette = palette;
            this.storage = storage;
            this.rawFourBit = rawFourBit;
            this.classes = classes;
        }

        private static SectionClasses create(final PalettedContainer.Data<BlockState> data) {
            final Palette<BlockState> palette = data.palette();
            final byte[] classes = new byte[Math.max(palette.getSize(), 16)];
            Arrays.fill(classes, UNKNOWN);
            for (int i = 0; i < palette.getSize(); i++) {
                classes[i] = classify(palette.valueFor(i));
            }
            final BitStorage storage = data.storage();
            return new SectionClasses(palette, storage, storage.getBits() == 4 ? storage.getRaw() : null, classes);
        }

        private int idAt(final int x, final int y, final int z) {
            final long[] raw = this.rawFourBit;
            if (raw != null) {
                return (int) ((raw[(y << 4) | z] >>> (x << 2)) & 0xFL);
            }
            return this.storage.get((y << 8) | (z << 4) | x);
        }

        private byte classAt(final int id) {
            final byte[] classes = this.classes;
            return id >= 0 && id < classes.length ? classes[id] : UNKNOWN;
        }

        /** A palette id the snapshot did not cover: classify it against the palette now and remember it. */
        private byte classifyLater(final @Nullable Palette<BlockState> palette, final int id) {
            final byte classification = classify((palette == null ? this.palette : palette).valueFor(id));
            if (id >= this.classes.length) {
                final int previous = this.classes.length;
                this.classes = Arrays.copyOf(this.classes, id + 1);
                Arrays.fill(this.classes, previous, this.classes.length, UNKNOWN);
            }
            this.classes[id] = classification;
            return classification;
        }

        private static byte classify(final BlockState state) {
            if (state.isAir()) {
                return AIR;
            }
            return state.getFluidState().isEmpty() ? (byte) SOLID : (byte) FLUID;
        }
    }
}
