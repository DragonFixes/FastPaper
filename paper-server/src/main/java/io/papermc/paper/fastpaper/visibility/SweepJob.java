package io.papermc.paper.fastpaper.visibility;

import ca.spottedleaf.concurrentutil.map.concurrent.longs.ConcurrentChainedLong2ReferenceHashTable;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongArrays;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Works out what to reveal to one player, on a worker thread. It reads nothing but published masks. The tick thread reads
 * the results once {@link #isDone()} is true.
 *
 * <p>With an {@link EyeBox} it sweeps and then tests the valuables the sweep reached. Without one it only tests the given
 * valuables again from a new eye position.</p>
 */
final class SweepJob implements Runnable {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Valuables tested per job, which takes about 5 ms. The rest comes first in the next one. */
    private static final int MAX_RAY_TESTS = 1024;
    /** Distance from the eye to the centre of a cell, squared, up to which valuables are shown without a test. */
    private static final double NEAR_DISTANCE_SQUARED = 4.9 * 4.9;

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    /** Buffers of one worker, so that a job only allocates what it hands over. */
    private static final class Scratch {
        final LongArrayList reached = new LongArrayList();
        final LongArrayList failed = new LongArrayList();
        long[] sorting = {};
    }

    /** Newly visible cells of one section. */
    record Cells(int sectionX, int sectionY, int sectionZ, long[] mask) {
    }

    private final LevelVisibility level;
    private final ConcurrentChainedLong2ReferenceHashTable<ChunkView> views;
    /** The player's last result, which most masks are shared with. */
    private final @Nullable VisibleSet previous;
    private final double eyeX;
    private final double eyeY;
    private final double eyeZ;
    final @Nullable EyeBox box;
    private final int sweepRadius;
    private final int viewRadius;
    /** {@link PlayerVisibility}'s count of immediate sweeps when the job was made. */
    final int nearSequence;

    @Nullable VisibleSet visible;
    /** Valuables without a line of sight so far, as packed block positions. */
    LongArrayList valuables;
    /** Whether some of {@link #valuables} have not been tested from this eye position. */
    boolean untested;
    /** Closest first. */
    List<Cells> found = List.of();
    boolean failed;
    private volatile boolean done;

    SweepJob(
        final LevelVisibility level, final ConcurrentChainedLong2ReferenceHashTable<ChunkView> views,
        final double eyeX, final double eyeY, final double eyeZ,
        final @Nullable EyeBox box, final int sweepRadius, final int viewRadius, final int nearSequence, final LongArrayList valuables,
        final @Nullable VisibleSet previous
    ) {
        this.level = level;
        this.views = views;
        this.eyeX = eyeX;
        this.eyeY = eyeY;
        this.eyeZ = eyeZ;
        this.box = box;
        this.sweepRadius = sweepRadius;
        this.viewRadius = viewRadius;
        this.nearSequence = nearSequence;
        this.valuables = valuables;
        this.previous = previous;
    }

    boolean isDone() {
        return this.done;
    }

    @Override
    public void run() {
        try {
            final Long2ObjectOpenHashMap<long[]> cells = new Long2ObjectOpenHashMap<>();
            if (this.box != null) {
                this.sweep(this.box, cells);
            }
            this.testValuables(cells);
            this.found = this.sorted(cells);
        } catch (final Throwable throwable) {
            LOGGER.error("Failed to update what a player can see", throwable);
            this.failed = true;
        } finally {
            this.done = true;
        }
    }

    private void sweep(final EyeBox box, final Long2ObjectOpenHashMap<long[]> cells) {
        final VisibleSet visible = VisibilitySweep.compute(this.level.world, box, this.sweepRadius, this.level.minSectionY, this.level.maxSectionY, this.previous);
        this.visible = visible;
        final Scratch scratch = SCRATCH.get();
        final LongArrayList reached = scratch.reached;
        reached.clear();
        // Chunks beyond the sweep's window still gain cells when their ground changes or a neighbour chunk loads.
        final int centerX = box.eyeX() >> 4;
        final int centerZ = box.eyeZ() >> 4;
        for (int cz = centerZ - this.viewRadius; cz <= centerZ + this.viewRadius; cz++) {
            for (int cx = centerX - this.viewRadius; cx <= centerX + this.viewRadius; cx++) {
                final ChunkView view = this.views.get(CoordinateUtils.getChunkKey(cx, cz));
                if (view == null) {
                    continue;
                }
                for (int sy = this.level.minSectionY; sy <= this.level.maxSectionY; sy++) {
                    final long[] missing = missing(
                        this.level.world, visible, cx, sy, cz, view.reveal.revealed(sy - this.level.minSectionY),
                        this.eyeX, this.eyeY, this.eyeZ, reached
                    );
                    if (missing != null) {
                        cells.put(SectionPos.asLong(cx, sy, cz), missing);
                    }
                }
            }
        }
        final int count = reached.size();
        if (scratch.sorting.length < count) {
            scratch.sorting = new long[reached.elements().length];
        }
        // The merge sort works from a copy of the elements.
        System.arraycopy(reached.elements(), 0, scratch.sorting, 0, count);
        LongArrays.mergeSort(
            reached.elements(), 0, count,
            (final long a, final long b) -> Double.compare(this.distanceToSquared(a), this.distanceToSquared(b)), scratch.sorting
        );
        this.valuables = reached;
    }

    /**
     * The cells of a section that are in sight and not revealed; {@code null} if there are none. Valuables that need a line
     * of sight are left out and added to {@code untested}.
     */
    static long @Nullable [] missing(
        final WorldVisibility world, final @Nullable VisibleSet visible, final int sx, final int sy, final int sz,
        final long @Nullable [] revealed, final double eyeX, final double eyeY, final double eyeZ, final @Nullable LongArrayList untested
    ) {
        if (revealed == SectionBits.FULL) {
            return null;
        }
        final long[] always = world.alwaysVisible(sx, sy, sz);
        if (always == SectionBits.FULL) {
            return SectionBits.andNot(always, revealed); // a new array, or FULL
        }
        final long[] seen = visible == null ? null : visible.section(sx, sy, sz);
        if (always == null && seen == null) {
            return null;
        }
        final long[] valuables = seen == null ? null : world.valuables(sx, sy, sz);
        long[] result = null;
        for (int word = 0; word < SectionBits.LONGS; word++) {
            final long hidden = revealed == null ? -1L : ~revealed[word];
            final long shown = always == null ? 0L : always[word];
            final long reached = seen == null ? 0L : seen[word];
            final long valuable = valuables == null ? 0L : valuables[word];
            long add = (shown | reached & ~valuable) & hidden;
            for (long bits = reached & valuable & ~shown & hidden; bits != 0L; bits &= bits - 1L) {
                final int index = word << 6 | Long.numberOfTrailingZeros(bits);
                final int x = (sx << 4) + (index & 15);
                final int y = (sy << 4) + (index >> 8);
                final int z = (sz << 4) + (index >> 4 & 15);
                final double dx = x + 0.5 - eyeX;
                final double dy = y + 0.5 - eyeY;
                final double dz = z + 0.5 - eyeZ;
                if (dx * dx + dy * dy + dz * dz <= NEAR_DISTANCE_SQUARED) {
                    add |= bits & -bits;
                } else if (untested != null) {
                    untested.add(BlockPos.asLong(x, y, z));
                }
            }
            if (add != 0L) {
                if (result == null) {
                    result = new long[SectionBits.LONGS];
                }
                result[word] = add;
            }
        }
        return result;
    }

    private void testValuables(final Long2ObjectOpenHashMap<long[]> cells) {
        final LongArrayList candidates = this.valuables;
        final int count = candidates.size();
        if (count == 0) {
            this.valuables = new LongArrayList(0);
            this.untested = false;
            return;
        }
        final RayCheck rays = new RayCheck(this.level.world);
        final LongArrayList failed = SCRATCH.get().failed;
        failed.clear();
        int tests = 0;
        int i = 0;
        for (; i < count && tests < MAX_RAY_TESTS; i++) {
            final long pos = candidates.getLong(i);
            final int x = BlockPos.getX(pos);
            final int y = BlockPos.getY(pos);
            final int z = BlockPos.getZ(pos);
            final ChunkView view = this.views.get(CoordinateUtils.getChunkKey(x >> 4, z >> 4));
            if (view == null || view.reveal.isRevealed(x, y, z)) {
                continue;
            }
            tests++;
            if (rays.canSee(this.eyeX, this.eyeY, this.eyeZ, x, y, z)) {
                final int index = SectionBits.index(x, y, z);
                final long[] mask = cells.computeIfAbsent(SectionPos.asLong(x >> 4, y >> 4, z >> 4), key -> new long[SectionBits.LONGS]);
                // Masks from missing() are this job's own, except for the shared full one.
                if (mask != SectionBits.FULL) {
                    mask[index >> 6] |= 1L << index;
                }
            } else {
                failed.add(pos);
            }
        }
        this.untested = i < count;
        // The list may be the scratch one, so what is left always goes into a new one. The untested come first.
        final long[] remaining = new long[count - i + failed.size()];
        candidates.getElements(i, remaining, 0, count - i);
        failed.getElements(0, remaining, count - i, failed.size());
        this.valuables = LongArrayList.wrap(remaining);
    }

    private List<Cells> sorted(final Long2ObjectOpenHashMap<long[]> cells) {
        if (cells.isEmpty()) {
            return List.of();
        }
        final List<Cells> result = new ArrayList<>(cells.size());
        for (final Long2ObjectMap.Entry<long[]> entry : cells.long2ObjectEntrySet()) {
            final long key = entry.getLongKey();
            result.add(new Cells(SectionPos.x(key), SectionPos.y(key), SectionPos.z(key), entry.getValue()));
        }
        result.sort(Comparator.comparingDouble(this::distanceSquared));
        return result;
    }

    private double distanceToSquared(final long pos) {
        final double dx = BlockPos.getX(pos) + 0.5 - this.eyeX;
        final double dy = BlockPos.getY(pos) + 0.5 - this.eyeY;
        final double dz = BlockPos.getZ(pos) + 0.5 - this.eyeZ;
        return dx * dx + dy * dy + dz * dz;
    }

    private double distanceSquared(final Cells cells) {
        final double dx = (cells.sectionX << 4) + 8 - this.eyeX;
        final double dy = (cells.sectionY << 4) + 8 - this.eyeY;
        final double dz = (cells.sectionZ << 4) + 8 - this.eyeZ;
        return dx * dx + dy * dy + dz * dz;
    }
}
