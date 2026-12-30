package io.papermc.paper.fastpaper.feature;

import io.papermc.paper.fastpaper.FastPaperVerify;
import java.util.Arrays;
import java.util.List;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * FastPaper - {@link Heightmap#primeHeightmaps} for a generating chunk, read from the section storage.
 * <p>
 * Sections are walked top down, layer by layer, and each heightmap takes the first block of a column its predicate
 * accepts. The predicates depend on the block state alone, so each palette entry is tested once per section. A column
 * without such a block keeps the height it has, as in the vanilla walk.
 */
public final class FastPaperHeightmapPriming {

    /** One in the lowest bit of each four-bit value of a word. */
    private static final long LOW_BITS_4 = 0x1111111111111111L;

    /** Palettes above this many bits are the global one, whose ids are too many for a table. */
    private static final int MAX_TABLE_BITS = 8;

    private final Heightmap[] heightmaps;
    /** Per column (x | z << 4), a bit for each heightmap that has no height yet. */
    private final byte[] remaining = new byte[256];
    /** Per z, a bit for each x whose column has a heightmap without a height. */
    private final int[] openColumns = new int[16];
    private int openCount = 256;

    private FastPaperHeightmapPriming(final List<Heightmap> heightmaps) {
        this.heightmaps = heightmaps.toArray(new Heightmap[0]);
        Arrays.fill(this.remaining, (byte)((1 << this.heightmaps.length) - 1));
        Arrays.fill(this.openColumns, 0xFFFF);
    }

    public static void prime(final ChunkAccess chunk, final List<Heightmap> heightmaps) {
        new FastPaperHeightmapPriming(heightmaps).run(chunk);
        if (FastPaperVerify.ENABLED) {
            verify(chunk, heightmaps);
        }
    }

    private void run(final ChunkAccess chunk) {
        final LevelChunkSection[] sections = chunk.getSections();
        final byte[] masks = new byte[1 << MAX_TABLE_BITS];
        for (int i = sections.length - 1; i >= 0 && this.openCount != 0; i--) {
            final LevelChunkSection section = sections[i];
            if (section.hasOnlyAir()) {
                continue;
            }
            final PalettedContainer.Data<BlockState> data = section.getStates().data;
            final Palette<BlockState> palette = data.palette();
            final BitStorage storage = data.storage();
            final int bits = storage.getBits();
            final int minY = chunk.getMinY() + (i << 4);
            if (bits == 0) {
                this.uniformSection(this.test(palette.valueFor(0)), minY + 15);
                continue;
            }
            if (bits <= MAX_TABLE_BITS) {
                Arrays.fill(masks, 0, 1 << bits, (byte)-1);
            }
            if (bits == 4) {
                this.fourBitSection(storage.getRaw(), palette, masks, minY);
            } else {
                this.section(storage, bits <= MAX_TABLE_BITS, palette, masks, minY);
            }
        }
    }

    private void uniformSection(final int mask, final int y) {
        if (mask == 0) {
            return;
        }
        for (int z = 0; z < 16; z++) {
            for (int open = this.openColumns[z]; open != 0; open &= open - 1) {
                this.take(Integer.numberOfTrailingZeros(open), z, y, mask);
            }
        }
    }

    /** With four bits per block, one word is one row of 16 blocks along x. */
    private void fourBitSection(final long[] words, final Palette<BlockState> palette, final byte[] masks, final int minY) {
        for (int y = 15; y >= 0; y--) {
            for (int z = 0; z < 16; z++) {
                int open = this.openColumns[z];
                if (open == 0) {
                    continue;
                }
                final long word = words[(y << 4) | z];
                final int first = (int)(word & 15L);
                if (word == first * LOW_BITS_4 && this.mask(palette, masks, first) == 0) {
                    continue;
                }
                for (; open != 0; open &= open - 1) {
                    final int x = Integer.numberOfTrailingZeros(open);
                    final int mask = this.mask(palette, masks, (int)(word >>> (x << 2)) & 15);
                    if (mask != 0) {
                        this.take(x, z, minY + y, mask);
                    }
                }
            }
            if (this.openCount == 0) {
                return;
            }
        }
    }

    private void section(final BitStorage storage, final boolean table, final Palette<BlockState> palette, final byte[] masks, final int minY) {
        for (int y = 15; y >= 0; y--) {
            for (int z = 0; z < 16; z++) {
                for (int open = this.openColumns[z]; open != 0; open &= open - 1) {
                    final int x = Integer.numberOfTrailingZeros(open);
                    final int id = storage.get((y << 8) | (z << 4) | x);
                    final int mask = table ? this.mask(palette, masks, id) : this.test(palette.valueFor(id));
                    if (mask != 0) {
                        this.take(x, z, minY + y, mask);
                    }
                }
            }
            if (this.openCount == 0) {
                return;
            }
        }
    }

    private void take(final int x, final int z, final int y, final int mask) {
        final int column = x | (z << 4);
        final int before = this.remaining[column];
        final int taken = before & mask;
        if (taken == 0) {
            return;
        }
        for (int bits = taken; bits != 0; bits &= bits - 1) {
            this.heightmaps[Integer.numberOfTrailingZeros(bits)].setHeight(x, z, y + 1);
        }
        final int after = before & ~taken;
        this.remaining[column] = (byte)after;
        if (after == 0) {
            this.openColumns[z] &= ~(1 << x);
            this.openCount--;
        }
    }

    /** The heightmaps that accept a palette entry, tested when the entry is first met. */
    private int mask(final Palette<BlockState> palette, final byte[] masks, final int id) {
        int mask = masks[id];
        if (mask < 0) {
            mask = this.test(palette.valueFor(id));
            masks[id] = (byte)mask;
        }
        return mask;
    }

    private int test(final BlockState state) {
        if (state.is(Blocks.AIR)) {
            return 0;
        }
        int mask = 0;
        for (int i = 0; i < this.heightmaps.length; i++) {
            if (this.heightmaps[i].isOpaque().test(state)) {
                mask |= 1 << i;
            }
        }
        return mask;
    }

    private static void verify(final ChunkAccess chunk, final List<Heightmap> heightmaps) {
        final net.minecraft.core.BlockPos.MutableBlockPos pos = new net.minecraft.core.BlockPos.MutableBlockPos();
        final int top = chunk.getHighestSectionPosition() + 15;
        for (final Heightmap heightmap : heightmaps) {
            for (int column = 0; column < 256; column++) {
                final int x = column & 15;
                final int z = column >> 4;
                for (int y = top; y >= chunk.getMinY(); y--) {
                    final BlockState state = chunk.getBlockState(pos.set(x, y, z));
                    if (!state.is(Blocks.AIR) && heightmap.isOpaque().test(state)) {
                        if (heightmap.getFirstAvailable(x, z) != y + 1) {
                            FastPaperVerify.mismatch("heightmap priming", chunk.getPos() + " " + x + "," + z + " expected " + (y + 1)
                                + " got " + heightmap.getFirstAvailable(x, z));
                        }
                        break;
                    }
                }
            }
            FastPaperVerify.checked();
        }
    }
}