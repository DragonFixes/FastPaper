/*
 * FastPaper - post-noise OCEAN_FLOOR_WG / WORLD_SURFACE_WG heightmaps.
 *
 * Based on FastNoise by ZenXArch, https://codeberg.org/ZenXArch/FastNoise, MPL-2.0
 * (zfastnoise/src/main/java/org/codeberg/zenxarch/fastnoise/heightmap/HeightmapUtil.java,
 *  mixin/HeightmapAccessor.java).
 * This file is licensed under the Mozilla Public License 2.0.
 */
package io.papermc.paper.fastpaper.worldgen;

import java.util.function.Predicate;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.SingleValuePalette;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * FastPaper - FastNoise's rebuild of the two heightmaps the noise stage owns ({@code OCEAN_FLOOR_WG},
 * {@code WORLD_SURFACE_WG}) from the finished sections, instead of the two downward walks per written block the
 * vanilla loop does.
 * <p>
 * The fork's {@link Heightmap} keeps both a packed storage and a raw {@code char[]} mirror; every write goes through
 * {@link Heightmap#setHeight} so the two stay in step.
 */
public final class FastPaperFastHeightmap {

    private static final Heightmap.Types[] NOISE_HEIGHTMAPS = {
        Heightmap.Types.OCEAN_FLOOR_WG,
        Heightmap.Types.WORLD_SURFACE_WG
    };

    private FastPaperFastHeightmap() {
    }

    public static void populatePostNoise(final ChunkAccess chunk) {
        final LevelChunkSection[] sections = chunk.getSections();
        final SectionData[] sectionCaches = new SectionData[sections.length];
        final int top = sections.length - 1;
        final int minY = chunk.getMinY();

        for (final Heightmap.Types type : NOISE_HEIGHTMAPS) {
            final Heightmap heightmap = chunk.getOrCreateHeightmapUnprimed(type);
            final Predicate<BlockState> predicate = type.isOpaque();
            final StatePredicateCache cache = new StatePredicateCache();

            int nonEmptySection = top;
            for (; nonEmptySection >= 0; nonEmptySection--) {
                final SectionData section = get(sections, sectionCaches, nonEmptySection);
                if (!section.single) {
                    break;
                }
                if (cache.get(section.value, predicate)) {
                    final int raw = (nonEmptySection << 4) + 16;
                    for (int hidx = 0; hidx < 256; hidx++) {
                        heightmap.setHeight(hidx & 15, hidx >>> 4, raw + minY);
                    }
                    nonEmptySection = -2;
                    break;
                }
            }
            if (nonEmptySection == -2) {
                continue;
            }
            if (nonEmptySection == -1) {
                for (int hidx = 0; hidx < 256; hidx++) {
                    heightmap.setHeight(hidx & 15, hidx >>> 4, minY);
                }
                continue;
            }

            for (int hidx = 0; hidx < 256; hidx++) {
                int raw = 0;
                for (int sy = nonEmptySection; sy >= 0; sy--) {
                    final int ly = getLocalY(get(sections, sectionCaches, sy), hidx, cache, predicate);
                    if (ly != -1) {
                        raw = (sy << 4) + ly + 1;
                        break;
                    }
                }
                heightmap.setHeight(hidx & 15, hidx >>> 4, raw + minY);
            }
        }
    }

    private static SectionData get(final LevelChunkSection[] sections, final SectionData[] cache, final int sy) {
        SectionData res = cache[sy];
        if (res != null) {
            return res;
        }
        res = SectionData.create(sections[sy]);
        cache[sy] = res;
        return res;
    }

    private static int getLocalY(
        final SectionData section,
        final int hidx,
        final StatePredicateCache cache,
        final Predicate<BlockState> predicate
    ) {
        if (section.single) {
            return cache.get(section.value, predicate) ? 15 : -1;
        }

        final Palette<BlockState> palette = section.palette;
        if (section.fourBit) {
            final long[] storage = section.data;
            final int shift = (hidx & 0xF) << 2;
            final int offset = hidx >>> 4;

            int idx = (15 << 4) | offset;
            final int last = (int) ((storage[idx] >>> shift) & 0xF);
            if (cache.get(palette.valueFor(last), predicate)) {
                return 15;
            }

            for (int ly = 14; ly >= 0; ly--) {
                idx -= 0x10;
                final int val = (int) ((storage[idx] >>> shift) & 0xF);
                if (val == last) {
                    continue;
                }
                if (cache.get(palette.valueFor(val), predicate)) {
                    return ly;
                }
            }
            return -1;
        }

        for (int ly = 15; ly >= 0; ly--) {
            if (cache.get(palette.valueFor(section.storage.get((ly << 8) + hidx)), predicate)) {
                return ly;
            }
        }
        return -1;
    }

    /** Remembers the last eight block states a heightmap predicate was asked about (the fill writes few). */
    private static final class StatePredicateCache {
        private final BlockState[] states = new BlockState[8];
        private final boolean[] values = new boolean[8];
        private int pointer;

        private boolean get(final BlockState state, final Predicate<BlockState> predicate) {
            if (this.states[this.pointer] == state) {
                return this.values[this.pointer];
            }
            for (int i = 0; i < 8; i++) {
                if (this.states[i] == state) {
                    return this.values[i];
                }
            }
            this.pointer = (this.pointer + 1) & 0x7;
            return this.values[this.pointer] = predicate.test(this.states[this.pointer] = state);
        }
    }

    private record SectionData(BlockState value, boolean single, boolean fourBit, Palette<BlockState> palette, long[] data, BitStorage storage) {
        static SectionData create(final LevelChunkSection section) {
            final PalettedContainer.Data<BlockState> data = section.getStates().data;
            final Palette<BlockState> palette = data.palette();
            if (palette instanceof SingleValuePalette<BlockState> single) {
                return new SectionData(single.valueFor(0), true, false, null, null, null);
            }
            final BitStorage storage = data.storage();
            return new SectionData(null, false, storage.getBits() == 4, palette, storage.getRaw(), storage);
        }
    }
}
