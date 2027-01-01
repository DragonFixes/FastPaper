package io.papermc.paper.fastpaper.visibility;

import java.util.Arrays;
import net.minecraft.core.SectionPos;
import org.jspecify.annotations.Nullable;

/**
 * Exact line of sight from one eye position to one cell, for cells that must not be revealed by the wider
 * {@link VisibilitySweep}.
 */
final class RayCheck {

    /** Where the rays end on a face, along both of its axes. Kept off the edges, where two cells would share the point. */
    private static final double[] SAMPLES = {0.5, 0.02, 0.98};

    /** Two cell borders that a ray crosses less than this part of its length apart count as crossed at once. */
    private static final double TIE = 1.0E-9;

    /** Sections remembered, a power of two: 8x8x8 neighbouring ones have a place each. */
    private static final int CACHE_SIZE = 512;
    /** Marks an empty cache slot. Every packed section position is valid, so the keys can not tell. */
    private static final long[] UNREAD = {};

    private final OpacitySource source;
    private final long[] @Nullable [] cache = new long[CACHE_SIZE][];
    /** Packed section coordinates by cache slot. */
    private final long[] cacheKeys = new long[CACHE_SIZE];
    private int lastX;
    private int lastY;
    private int lastZ;
    private boolean hasLast;
    private long @Nullable [] lastMask;

    /** Keeps the masks it reads, so it should only live as long as one round of checks. Not thread-safe. */
    RayCheck(final OpacitySource source) {
        this.source = source;
        Arrays.fill(this.cache, UNREAD);
    }

    /**
     * Whether a straight line from the eye reaches one of nine points on a face of the cell that is turned to the eye,
     * without entering an opaque cell on the way. A line through an edge or corner passes when it can get around it
     * through open cells on either side. The cell the eye is in never blocks, and the target's own opacity is ignored.
     */
    boolean canSee(final double eyeX, final double eyeY, final double eyeZ, final int x, final int y, final int z) {
        final int cellX = floor(eyeX);
        final int cellY = floor(eyeY);
        final int cellZ = floor(eyeZ);
        if (cellX == x && cellY == y && cellZ == z) {
            return true;
        }
        final int faceX = eyeX < x ? -1 : eyeX > x + 1.0 ? 1 : 0;
        final int faceY = eyeY < y ? -1 : eyeY > y + 1.0 ? 1 : 0;
        final int faceZ = eyeZ < z ? -1 : eyeZ > z + 1.0 ? 1 : 0;
        // The cell in front of a face is the last one a line to that face crosses.
        final boolean seesX = faceX != 0 && this.passable(x + faceX, y, z, cellX, cellY, cellZ);
        final boolean seesY = faceY != 0 && this.passable(x, y + faceY, z, cellX, cellY, cellZ);
        final boolean seesZ = faceZ != 0 && this.passable(x, y, z + faceZ, cellX, cellY, cellZ);
        for (final double a : SAMPLES) {
            for (final double b : SAMPLES) {
                if (seesX && this.reaches(eyeX, eyeY, eyeZ, faceX < 0 ? x : x + 1.0, y + a, z + b, x + faceX, y, z)
                    || seesY && this.reaches(eyeX, eyeY, eyeZ, x + a, faceY < 0 ? y : y + 1.0, z + b, x, y + faceY, z)
                    || seesZ && this.reaches(eyeX, eyeY, eyeZ, x + a, y + b, faceZ < 0 ? z : z + 1.0, x, y, z + faceZ)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Follows the line from the eye to a point on the border of the end cell. The number of borders to cross on each
     * axis is fixed up front, so rounding can only change their order and never makes the walk miss the end cell.
     */
    private boolean reaches(
        final double eyeX, final double eyeY, final double eyeZ,
        final double toX, final double toY, final double toZ,
        final int endX, final int endY, final int endZ
    ) {
        int x = floor(eyeX);
        int y = floor(eyeY);
        int z = floor(eyeZ);
        final int stepX = Integer.signum(endX - x);
        final int stepY = Integer.signum(endY - y);
        final int stepZ = Integer.signum(endZ - z);
        double timeX = crossing(eyeX, toX, x, endX);
        double timeY = crossing(eyeY, toY, y, endY);
        double timeZ = crossing(eyeZ, toZ, z, endZ);
        while (x != endX || y != endY || z != endZ) {
            final double limit = Math.min(timeX, Math.min(timeY, timeZ)) + TIE;
            final int dx = timeX <= limit ? stepX : 0;
            final int dy = timeY <= limit ? stepY : 0;
            final int dz = timeZ <= limit ? stepZ : 0;
            if (!this.passes(x, y, z, dx, dy, dz)) {
                return false;
            }
            if (dx != 0) {
                x += dx;
                timeX = crossing(eyeX, toX, x, endX);
            }
            if (dy != 0) {
                y += dy;
                timeY = crossing(eyeY, toY, y, endY);
            }
            if (dz != 0) {
                z += dz;
                timeZ = crossing(eyeZ, toZ, z, endZ);
            }
        }
        return true;
    }

    /** Part of the line, 0 to 1, after which it leaves the cell on this axis; infinite when it is in the end cell's range. */
    private static double crossing(final double from, final double to, final int cell, final int end) {
        if (cell == end) {
            return Double.POSITIVE_INFINITY;
        }
        return ((cell < end ? cell + 1.0 : cell) - from) / (to - from);
    }

    /** Whether some order of single-axis steps leads through open cells only, including the last one. */
    private boolean passes(final int x, final int y, final int z, final int dx, final int dy, final int dz) {
        if (this.isOpaque(x + dx, y + dy, z + dz)) {
            return false;
        }
        final int axes = Math.abs(dx) + Math.abs(dy) + Math.abs(dz);
        if (axes == 1) {
            return true;
        }
        // Undo each axis in turn: the cell before the last one must be open and itself be reachable.
        return dx != 0 && this.passes(x, y, z, 0, dy, dz)
            || dy != 0 && this.passes(x, y, z, dx, 0, dz)
            || dz != 0 && this.passes(x, y, z, dx, dy, 0);
    }

    private boolean passable(final int x, final int y, final int z, final int eyeX, final int eyeY, final int eyeZ) {
        return x == eyeX && y == eyeY && z == eyeZ || !this.isOpaque(x, y, z);
    }

    private boolean isOpaque(final int x, final int y, final int z) {
        final int sectionX = x >> 4;
        final int sectionY = y >> 4;
        final int sectionZ = z >> 4;
        if (sectionX != this.lastX || sectionY != this.lastY || sectionZ != this.lastZ || !this.hasLast) {
            this.lastMask = this.mask(sectionX, sectionY, sectionZ);
            this.lastX = sectionX;
            this.lastY = sectionY;
            this.lastZ = sectionZ;
            this.hasLast = true;
        }
        return SectionBits.get(this.lastMask, x, y, z);
    }

    private long @Nullable [] mask(final int sectionX, final int sectionY, final int sectionZ) {
        final int slot = (sectionX & 7) << 6 | (sectionY & 7) << 3 | sectionZ & 7;
        final long key = SectionPos.asLong(sectionX, sectionY, sectionZ);
        if (this.cacheKeys[slot] != key || this.cache[slot] == UNREAD) {
            this.cache[slot] = this.source.opaque(sectionX, sectionY, sectionZ);
            this.cacheKeys[slot] = key;
        }
        return this.cache[slot];
    }

    private static int floor(final double value) {
        return (int) Math.floor(value);
    }
}
