package io.papermc.paper.fastpaper.visibility;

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

    private final OpacitySource source;
    private boolean cached;
    private int cachedX;
    private int cachedY;
    private int cachedZ;
    private long @Nullable [] cachedMask;

    private RayCheck(final OpacitySource source) {
        this.source = source;
    }

    /**
     * Whether a straight line from the eye reaches one of nine points on a face of the cell that is turned to the eye,
     * without entering an opaque cell on the way. A line through an edge or corner passes when it can get around it
     * through open cells on either side. The cell the eye is in never blocks, and the target's own opacity is ignored.
     */
    static boolean canSee(final OpacitySource src, final double eyeX, final double eyeY, final double eyeZ, final int x, final int y, final int z) {
        final int cellX = floor(eyeX);
        final int cellY = floor(eyeY);
        final int cellZ = floor(eyeZ);
        if (cellX == x && cellY == y && cellZ == z) {
            return true;
        }
        final RayCheck check = new RayCheck(src);
        final int faceX = eyeX < x ? -1 : eyeX > x + 1.0 ? 1 : 0;
        final int faceY = eyeY < y ? -1 : eyeY > y + 1.0 ? 1 : 0;
        final int faceZ = eyeZ < z ? -1 : eyeZ > z + 1.0 ? 1 : 0;
        // The cell in front of a face is the last one a line to that face crosses.
        final boolean seesX = faceX != 0 && check.passable(x + faceX, y, z, cellX, cellY, cellZ);
        final boolean seesY = faceY != 0 && check.passable(x, y + faceY, z, cellX, cellY, cellZ);
        final boolean seesZ = faceZ != 0 && check.passable(x, y, z + faceZ, cellX, cellY, cellZ);
        for (final double a : SAMPLES) {
            for (final double b : SAMPLES) {
                if (seesX && check.reaches(eyeX, eyeY, eyeZ, faceX < 0 ? x : x + 1.0, y + a, z + b, x + faceX, y, z)
                    || seesY && check.reaches(eyeX, eyeY, eyeZ, x + a, faceY < 0 ? y : y + 1.0, z + b, x, y + faceY, z)
                    || seesZ && check.reaches(eyeX, eyeY, eyeZ, x + a, y + b, faceZ < 0 ? z : z + 1.0, x, y, z + faceZ)) {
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
        while (x != endX || y != endY || z != endZ) {
            final double timeX = crossing(eyeX, toX, x, endX);
            final double timeY = crossing(eyeY, toY, y, endY);
            final double timeZ = crossing(eyeZ, toZ, z, endZ);
            final double limit = Math.min(timeX, Math.min(timeY, timeZ)) + TIE;
            final int dx = timeX <= limit ? stepX : 0;
            final int dy = timeY <= limit ? stepY : 0;
            final int dz = timeZ <= limit ? stepZ : 0;
            if (!this.passes(x, y, z, dx, dy, dz)) {
                return false;
            }
            x += dx;
            y += dy;
            z += dz;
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
        if (!this.cached || sectionX != this.cachedX || sectionY != this.cachedY || sectionZ != this.cachedZ) {
            this.cachedMask = this.source.opaque(sectionX, sectionY, sectionZ);
            this.cachedX = sectionX;
            this.cachedY = sectionY;
            this.cachedZ = sectionZ;
            this.cached = true;
        }
        return SectionBits.get(this.cachedMask, x, y, z);
    }

    private static int floor(final double value) {
        return (int) Math.floor(value);
    }
}
