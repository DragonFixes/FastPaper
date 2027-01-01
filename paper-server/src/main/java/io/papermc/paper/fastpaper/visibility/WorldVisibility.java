package io.papermc.paper.fastpaper.visibility;

import ca.spottedleaf.concurrentutil.map.concurrent.longs.ConcurrentChainedLong2ReferenceHashTable;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.Configuration;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.dimension.LevelStem;
import org.jspecify.annotations.Nullable;

/**
 * The masks of every loaded chunk of one level: which cells block sight, which hold valuables, and which are always
 * visible because they are at or above the ground.
 *
 * <p>The tick thread builds the masks of a chunk when it loads and is the only one to read live chunk data. Other threads
 * only see published masks, which never change: an update stores another array. Changes take this object's monitor, reads
 * take no lock.</p>
 */
final class WorldVisibility implements OpacitySource {

    private static final VarHandle MASKS = MethodHandles.arrayElementVarHandle(long[][].class);

    private static final byte OPAQUE = 1;
    private static final byte VALUABLE = 2;

    private static Predicate<BlockState> valuable = state -> false;
    /** Flags by block state id, built on first use, when every block is registered. */
    private static volatile byte @Nullable [] stateFlags;

    private final BlockState upperReplacement;
    private final BlockState lowerReplacement;
    private final int minSectionY;
    private final int sectionCount;
    private final int minY;
    private final ConcurrentChainedLong2ReferenceHashTable<Column> columns = new ConcurrentChainedLong2ReferenceHashTable<>();
    private volatile int changes;

    WorldVisibility(final ServerLevel level) {
        this.upperReplacement = replacement(level, 0);
        this.lowerReplacement = replacement(level, -1);
        this.minSectionY = level.getMinSectionY();
        this.sectionCount = level.getSectionsCount();
        this.minY = level.getMinY();
        // Takes a while, so it happens at startup and not when the first player joins.
        stateFlags();
    }

    /** Sets which blocks are valuable. Masks that already exist keep the earlier choice, so call it before any level loads. */
    static void setValuables(final Set<Block> blocks) {
        final Set<Block> copy = Set.copyOf(blocks);
        setValuables(state -> copy.contains(state.getBlock()));
    }

    static synchronized void setValuables(final Predicate<BlockState> predicate) {
        valuable = predicate;
        stateFlags = null;
    }

    private static byte[] stateFlags() {
        final byte[] flags = stateFlags;
        return flags != null ? flags : buildStateFlags();
    }

    private static synchronized byte[] buildStateFlags() {
        byte[] flags = stateFlags;
        if (flags == null) {
            flags = new byte[Block.BLOCK_STATE_REGISTRY.size()];
            for (int id = 0; id < flags.length; id++) {
                final BlockState state = Block.BLOCK_STATE_REGISTRY.byId(id);
                if (state != null) {
                    flags[id] = (byte) ((isOpaque(state) ? OPAQUE : 0) | (valuable.test(state) ? VALUABLE : 0));
                }
            }
            stateFlags = flags;
        }
        return flags;
    }

    /**
     * Whether the client can never see through the cell. Leaves are open whatever their properties say, which also keeps
     * them out of the ground height.
     */
    static boolean isOpaque(final BlockState state) {
        return state.canOcclude() && state.isSolidRender() && !(state.getBlock() instanceof LeavesBlock);
    }

    /** The block that hidden cells at this height are sent as. It is the same for a whole section. */
    static BlockState replacement(final Level level, final int y) {
        final ResourceKey<LevelStem> type = level.getTypeKey();
        if (type == LevelStem.NETHER) {
            return Blocks.NETHERRACK.defaultBlockState();
        }
        if (type == LevelStem.END) {
            return Blocks.END_STONE.defaultBlockState();
        }
        return (y < 0 ? Blocks.DEEPSLATE : Blocks.STONE).defaultBlockState();
    }

    BlockState replacement(final int y) {
        return y < 0 ? this.lowerReplacement : this.upperReplacement;
    }

    int changeCount() {
        return this.changes;
    }

    boolean hasChunk(final int cx, final int cz) {
        return this.column(cx, cz) != null;
    }

    @Override
    public long @Nullable [] opaque(final int sx, final int sy, final int sz) {
        final int index = sy - this.minSectionY;
        if (index < 0 || index >= this.sectionCount) {
            return null;
        }
        final Column column = this.column(sx, sz);
        return column == null ? SectionBits.FULL : get(column.opaque, index);
    }

    /** Cells at or above the ground around them; {@code null} for a chunk that is not loaded. */
    long @Nullable [] alwaysVisible(final int sx, final int sy, final int sz) {
        final int index = sy - this.minSectionY;
        final Column column = index < 0 || index >= this.sectionCount ? null : this.column(sx, sz);
        return column == null ? null : get(column.always, index);
    }

    long @Nullable [] valuables(final int sx, final int sy, final int sz) {
        final int index = sy - this.minSectionY;
        final Column column = index < 0 || index >= this.sectionCount ? null : this.column(sx, sz);
        return column == null ? null : get(column.valuables, index);
    }

    /** Reads the whole chunk. For a chunk that is already known this brings its masks in line with its blocks. */
    synchronized void chunkLoaded(final LevelChunk chunk) {
        final int cx = chunk.getPos().x();
        final int cz = chunk.getPos().z();
        final Column known = this.column(cx, cz);
        final Column column = known != null && known.chunk == chunk ? known : new Column(chunk, cx, cz, this.sectionCount);

        boolean changed = column != known;
        final LevelChunkSection[] sections = chunk.getSections();
        final long[][] masks = new long[2][];
        for (int i = 0; i < this.sectionCount; i++) {
            readSection(sections[i].getStates().data, masks);
            changed |= replace(column.opaque, i, masks[0]);
            changed |= replace(column.valuables, i, masks[1]);
        }

        if (!changed) {
            return;
        }
        final boolean groundChanged = this.scanGround(column) || column != known;
        if (groundChanged) {
            this.refreshAlways(column, 0, 15, 0, 15);
        }
        if (column != known) {
            // The masks are complete at this point, so other threads never see a partly built chunk.
            this.columns.put(ChunkPos.pack(cx, cz), column);
        }
        if (groundChanged) {
            this.refreshNeighbours(cx, cz);
        }
        this.changes++;
    }

    synchronized void chunkUnloaded(final LevelChunk chunk) {
        final int cx = chunk.getPos().x();
        final int cz = chunk.getPos().z();
        final Column column = this.column(cx, cz);
        if (column == null || column.chunk != chunk) {
            return;
        }
        this.columns.remove(ChunkPos.pack(cx, cz));
        this.refreshNeighbours(cx, cz);
        this.changes++;
    }

    /**
     * Updates the masks for one block. Compares with the masks and not with {@code old}, so a repeated or skipped call
     * can not leave a cell wrong.
     */
    synchronized boolean blockChanged(final BlockPos pos, final BlockState old, final BlockState now) {
        final int x = pos.getX();
        final int y = pos.getY();
        final int z = pos.getZ();
        final int section = (y >> 4) - this.minSectionY;
        if (section < 0 || section >= this.sectionCount) {
            return false;
        }
        final Column column = this.column(x >> 4, z >> 4);
        if (column == null) {
            return false;
        }

        final byte flags = stateFlags()[Block.getId(now)];
        final int index = SectionBits.index(x, y, z);
        final boolean opaque = (flags & OPAQUE) != 0;
        final boolean opacityChanged = setBit(column.opaque, section, index, opaque);
        final boolean valuableChanged = setBit(column.valuables, section, index, (flags & VALUABLE) != 0);
        if (!opacityChanged && !valuableChanged) {
            return false;
        }

        if (opacityChanged) {
            final int cell = index & 255;
            final int ground = column.ground[cell];
            final int newGround = opaque ? Math.max(ground, y) : y == ground ? this.groundBelow(column, cell, y - 1) : ground;
            if (newGround != ground) {
                column.ground[cell] = newGround;
                this.refreshAround(x, z);
            }
        }
        this.changes++;
        return true;
    }

    private @Nullable Column column(final int cx, final int cz) {
        return this.columns.get(ChunkPos.pack(cx, cz));
    }

    private static long @Nullable [] get(final long[][] masks, final int index) {
        return (long[]) MASKS.getAcquire(masks, index);
    }

    /** Publishes a mask unless the present one has the same bits. */
    private static boolean replace(final long[][] masks, final int index, final long @Nullable [] mask) {
        if (Arrays.equals(get(masks, index), mask)) {
            return false;
        }
        MASKS.setRelease(masks, index, mask);
        return true;
    }

    private static boolean setBit(final long[][] masks, final int section, final int index, final boolean value) {
        final long[] current = get(masks, section);
        if (SectionBits.get(current, index) == value) {
            return false;
        }
        MASKS.setRelease(masks, section, ChunkReveal.normalize(SectionBits.with(current, index, value)));
        return true;
    }

    /** Stores the opaque mask in {@code out[0]} and the mask of valuables in {@code out[1]}. */
    private static void readSection(final PalettedContainer.Data<BlockState> data, final long[][] out) {
        final byte[] flags = stateFlags();
        final BitStorage storage = data.storage();
        final int bits = storage.getBits();
        final byte[] lookup;
        if (data.configuration() instanceof Configuration.Global) {
            // Stored values are state ids here.
            lookup = flags;
        } else {
            final Palette<BlockState> palette = data.palette();
            final int size = palette.getSize();
            lookup = new byte[Math.max(size, 1 << bits)];
            byte and = OPAQUE | VALUABLE;
            byte or = 0;
            for (int i = 0; i < size; i++) {
                final byte flag = flags[Block.getId(palette.valueFor(i))];
                lookup[i] = flag;
                and &= flag;
                or |= flag;
            }
            if (and == or) {
                out[0] = (or & OPAQUE) != 0 ? SectionBits.FULL : null;
                out[1] = (or & VALUABLE) != 0 ? SectionBits.FULL : null;
                return;
            }
        }

        final long[] opaque = new long[SectionBits.LONGS];
        final long[] valuables = new long[SectionBits.LONGS];
        if (bits == 4) {
            readNibbles(storage.getRaw(), lookup, opaque, valuables);
            out[0] = ChunkReveal.normalize(opaque);
            out[1] = ChunkReveal.normalize(valuables);
            return;
        }
        final int perLong = 64 / bits;
        final long valueMask = (1L << bits) - 1L;
        int index = 0;
        long opaqueWord = 0L;
        long valuableWord = 0L;
        for (long packed : storage.getRaw()) {
            for (int i = 0; i < perLong && index < 4096; i++) {
                final long flag = lookup[(int) (packed & valueMask)];
                packed >>>= bits;
                opaqueWord |= (flag & OPAQUE) << index;
                valuableWord |= (flag >>> 1) << index;
                if ((++index & 63) == 0) {
                    opaque[(index >> 6) - 1] = opaqueWord;
                    valuables[(index >> 6) - 1] = valuableWord;
                    opaqueWord = 0L;
                    valuableWord = 0L;
                }
            }
        }
        out[0] = ChunkReveal.normalize(opaque);
        out[1] = ChunkReveal.normalize(valuables);
    }

    /**
     * The masks of a section with four bits per cell, which most sections have. It looks up two cells at a time; every
     * {@code long} holds 16 cells, so four of them make up one word of a mask.
     */
    private static void readNibbles(final long[] raw, final byte[] lookup, final long[] opaque, final long[] valuables) {
        // Bits 0 and 1: whether the lower and the upper cell are opaque. Bits 16 and 17: whether they are valuable.
        final int[] pairs = new int[256];
        for (int pair = 0; pair < 256; pair++) {
            final int low = lookup[pair & 15];
            final int high = lookup[pair >> 4];
            pairs[pair] = low & OPAQUE | (high & OPAQUE) << 1 | (low & VALUABLE) << 15 | (high & VALUABLE) << 16;
        }
        for (int i = 0; i < 256; i++) {
            final long packed = raw[i];
            final int flags = pairs[(int) packed & 255]
                | pairs[(int) (packed >>> 8) & 255] << 2
                | pairs[(int) (packed >>> 16) & 255] << 4
                | pairs[(int) (packed >>> 24) & 255] << 6
                | pairs[(int) (packed >>> 32) & 255] << 8
                | pairs[(int) (packed >>> 40) & 255] << 10
                | pairs[(int) (packed >>> 48) & 255] << 12
                | pairs[(int) (packed >>> 56)] << 14;
            opaque[i >> 2] |= (flags & 0xFFFFL) << (i << 4);
            valuables[i >> 2] |= (long) (flags >>> 16) << (i << 4);
        }
    }

    /** Finds the highest opaque cell of all 256 columns; true if any differs from before. */
    private boolean scanGround(final Column column) {
        final int[] ground = new int[256];
        Arrays.fill(ground, this.minY - 1);
        final long[] open = {-1L, -1L, -1L, -1L};
        for (int section = this.sectionCount - 1; section >= 0 && (open[0] | open[1] | open[2] | open[3]) != 0L; section--) {
            final long[] mask = get(column.opaque, section);
            if (mask == null) {
                continue;
            }
            final int baseY = this.minSectionY + section << 4;
            for (int y = 15; y >= 0; y--) {
                for (int word = 0; word < 4; word++) {
                    long hits = mask[y << 2 | word] & open[word];
                    open[word] &= ~hits;
                    for (; hits != 0L; hits &= hits - 1L) {
                        ground[word << 6 | Long.numberOfTrailingZeros(hits)] = baseY + y;
                    }
                }
            }
        }
        if (Arrays.equals(ground, column.ground)) {
            return false;
        }
        System.arraycopy(ground, 0, column.ground, 0, 256);
        return true;
    }

    /** The highest opaque cell of one column at or below {@code fromY}. */
    private int groundBelow(final Column column, final int cell, final int fromY) {
        int y = fromY;
        while (y >= this.minY) {
            final long[] mask = get(column.opaque, (y >> 4) - this.minSectionY);
            if (mask == null) {
                y = (y & ~15) - 1;
            } else if (SectionBits.get(mask, (y & 15) << 8 | cell)) {
                return y;
            } else {
                y--;
            }
        }
        return this.minY - 1;
    }

    /** Updates the border columns of the eight chunks around a chunk that appeared, went away or changed its ground. */
    private void refreshNeighbours(final int cx, final int cz) {
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                final Column column = (dx | dz) == 0 ? null : this.column(cx + dx, cz + dz);
                if (column != null) {
                    this.refreshAlways(column, dx < 0 ? 15 : 0, dx > 0 ? 0 : 15, dz < 0 ? 15 : 0, dz > 0 ? 0 : 15);
                }
            }
        }
    }

    /** Updates the 3x3 columns around a column whose ground changed. */
    private void refreshAround(final int x, final int z) {
        for (int cz = z - 1 >> 4; cz <= z + 1 >> 4; cz++) {
            for (int cx = x - 1 >> 4; cx <= x + 1 >> 4; cx++) {
                final Column column = this.column(cx, cz);
                if (column != null) {
                    this.refreshAlways(
                        column,
                        Math.max(x - 1 - (cx << 4), 0), Math.min(x + 1 - (cx << 4), 15),
                        Math.max(z - 1 - (cz << 4), 0), Math.min(z + 1 - (cz << 4), 15)
                    );
                }
            }
        }
    }

    /** Recomputes from which height the given local columns are always visible, and the masks if any height changed. */
    private void refreshAlways(final Column column, final int minX, final int maxX, final int minZ, final int maxZ) {
        final Column[] around = new Column[9];
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                around[(dz + 1) * 3 + dx + 1] = (dx | dz) == 0 ? column : this.column(column.cx + dx, column.cz + dz);
            }
        }

        boolean changed = false;
        for (int z = minZ; z <= maxZ; z++) {
            for (int x = minX; x <= maxX; x++) {
                int lowest = Integer.MAX_VALUE;
                for (int nz = z - 1; nz <= z + 1; nz++) {
                    for (int nx = x - 1; nx <= x + 1; nx++) {
                        // A missing chunk adds nothing to the minimum, as if its ground were level with this column's.
                        final Column neighbour = around[((nz >> 4) + 1) * 3 + (nx >> 4) + 1];
                        if (neighbour != null) {
                            lowest = Math.min(lowest, neighbour.ground[(nz & 15) << 4 | nx & 15]);
                        }
                    }
                }
                if (column.visibleFrom[z << 4 | x] != lowest) {
                    column.visibleFrom[z << 4 | x] = lowest;
                    changed = true;
                }
            }
        }
        if (changed) {
            this.buildAlways(column);
        }
    }

    private void buildAlways(final Column column) {
        int lowest = Integer.MAX_VALUE;
        int highest = Integer.MIN_VALUE;
        for (final int y : column.visibleFrom) {
            lowest = Math.min(lowest, y);
            highest = Math.max(highest, y);
        }

        boolean changed = false;
        for (int section = 0; section < this.sectionCount; section++) {
            final int baseY = this.minSectionY + section << 4;
            final long[] mask;
            if (baseY >= highest) {
                mask = SectionBits.FULL;
            } else if (baseY + 15 < lowest) {
                mask = null;
            } else {
                mask = new long[SectionBits.LONGS];
                for (int cell = 0; cell < 256; cell++) {
                    final int y = Math.max(column.visibleFrom[cell] - baseY, 0);
                    if (y < 16) {
                        mask[y << 2 | cell >> 6] |= 1L << cell;
                    }
                }
                // Each layer holds the columns that start there; everything above a start is visible too.
                for (int i = 4; i < SectionBits.LONGS; i++) {
                    mask[i] |= mask[i - 4];
                }
            }
            changed |= replace(column.always, section, mask);
        }
        if (changed) {
            this.changes++;
        }
    }

    /** The masks of one chunk. The int arrays are only used while holding the monitor of the level's masks. */
    private static final class Column {
        final LevelChunk chunk;
        final int cx;
        final int cz;
        final long[][] opaque;
        final long[][] valuables;
        final long[][] always;
        /** Height of the highest opaque cell, by {@code z << 4 | x}. */
        final int[] ground = new int[256];
        /** Lowest ground of the 3x3 columns around, by {@code z << 4 | x}. */
        final int[] visibleFrom = new int[256];

        Column(final LevelChunk chunk, final int cx, final int cz, final int sections) {
            this.chunk = chunk;
            this.cx = cx;
            this.cz = cz;
            this.opaque = new long[sections][];
            this.valuables = new long[sections][];
            this.always = new long[sections][];
            // No column has this height, so the first refresh always builds the masks.
            Arrays.fill(this.visibleFrom, Integer.MAX_VALUE);
        }
    }
}
