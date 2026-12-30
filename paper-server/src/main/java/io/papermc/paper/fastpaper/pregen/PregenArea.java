package io.papermc.paper.fastpaper.pregen;

import org.jspecify.annotations.NullMarked;

/**
 * The chunks a pregeneration task covers, and the order it visits them in.
 * <p>
 * Cells of 4x4 region files (128x128 chunks) are visited in a square spiral around the centre, each next to the one
 * before. Inside a cell, chunks go row by row across the direction of travel, every row in the same direction. A full
 * chunk needs unfinished chunks up to 11 away. Those ahead of the current row are used by the next rows; those beside
 * the cell are not, and wide cells keep their share small.
 *
 * @param inner blocks around the centre that are left out, in the same shape; 0 leaves nothing out. A chunk that lies
 *     partly within this distance is left out as well.
 */
@NullMarked
record PregenArea(int centerX, int centerZ, int radius, boolean circle, int inner) {
    static final int REGION_SHIFT = 5;
    static final int CELL_SHIFT = REGION_SHIFT + 2;
    static final int CELL_SIZE = 1 << CELL_SHIFT;

    int minChunkZ() {
        return (this.centerZ - this.radius) >> 4;
    }

    int maxChunkZ() {
        return (this.centerZ + this.radius) >> 4;
    }

    /** Half the width, in blocks, of the area along the chunk row; the row must be inside min/maxChunkZ. */
    private long halfWidth(final int chunkZ) {
        if (!this.circle) {
            return this.radius;
        }
        final long low = ((long) chunkZ << 4) - this.centerZ;
        final long dz = Math.max(0L, Math.max(low, -(low + 15L)));
        final long square = (long) this.radius * this.radius - dz * dz;
        return square <= 0L ? 0L : (long) Math.sqrt((double) square);
    }

    int minChunkX(final int chunkZ) {
        return (int) ((this.centerX - this.halfWidth(chunkZ)) >> 4);
    }

    int maxChunkX(final int chunkZ) {
        return (int) ((this.centerX + this.halfWidth(chunkZ)) >> 4);
    }

    /** The part around the centre that is left out; only valid when {@link #inner} is above 0. */
    private PregenArea hole() {
        return new PregenArea(this.centerX, this.centerZ, this.inner - 1, this.circle, 0);
    }

    boolean contains(final int chunkX, final int chunkZ) {
        return this.reaches(chunkX, chunkZ) && (this.inner == 0 || !this.hole().reaches(chunkX, chunkZ));
    }

    /** Whether the outer shape covers the chunk. */
    private boolean reaches(final int chunkX, final int chunkZ) {
        return chunkZ >= this.minChunkZ() && chunkZ <= this.maxChunkZ()
            && chunkX >= this.minChunkX(chunkZ) && chunkX <= this.maxChunkX(chunkZ);
    }

    long totalChunks() {
        long total = 0L;
        for (int z = this.minChunkZ(), max = this.maxChunkZ(); z <= max; ++z) {
            total += this.maxChunkX(z) - this.minChunkX(z) + 1L;
        }
        return this.inner == 0 ? total : total - this.hole().totalChunks();
    }

    /** Lowest chunk of the middle cell along one axis; cells start at region borders and the centre is near its middle. */
    private static int origin(final int center) {
        return ((center >> (4 + REGION_SHIFT)) - (CELL_SIZE >> (REGION_SHIFT + 1))) << REGION_SHIFT;
    }

    /** How many positions the spiral has; some of the outer ones can lie outside the area. */
    long cellCount() {
        final int originX = origin(this.centerX);
        final int originZ = origin(this.centerZ);
        final int minX = (((this.centerX - this.radius) >> 4) - originX) >> CELL_SHIFT;
        final int maxX = (((this.centerX + this.radius) >> 4) - originX) >> CELL_SHIFT;
        final int minZ = (((this.centerZ - this.radius) >> 4) - originZ) >> CELL_SHIFT;
        final int maxZ = (((this.centerZ + this.radius) >> 4) - originZ) >> CELL_SHIFT;
        final long rings = Math.max(Math.max(-minX, maxX), Math.max(-minZ, maxZ));
        return (2L * rings + 1L) * (2L * rings + 1L);
    }

    /** A cell's distance from the middle one, in cells, and the direction of travel through it. */
    private record Cell(int offsetX, int offsetZ, int stepX, int stepZ) {
        static Cell at(final long ordinal) {
            if (ordinal == 0L) {
                return new Cell(0, 0, 0, 1);
            }
            long ring = (long) Math.ceil((Math.sqrt((double) ordinal + 1.0) - 1.0) / 2.0);
            // correct the square root's rounding for very large positions
            while ((2L * ring - 1L) * (2L * ring - 1L) > ordinal) {
                --ring;
            }
            while ((2L * ring + 1L) * (2L * ring + 1L) <= ordinal) {
                ++ring;
            }
            final int n = (int) ring;
            final long inRing = ordinal - (2L * ring - 1L) * (2L * ring - 1L);
            final int along = (int) (inRing % (2L * ring));
            return switch ((int) (inRing / (2L * ring))) {
                case 0 -> new Cell(n, -n + 1 + along, 0, 1);
                case 1 -> new Cell(n - 1 - along, n, -1, 0);
                case 2 -> new Cell(-n, n - 1 - along, 0, -1);
                default -> new Cell(-n + 1 + along, -n, 1, 0);
            };
        }
    }

    /** Whether the rows of a cell follow each other along z; otherwise they do along x. */
    static boolean rowsAlongZ(final long ordinal) {
        return Cell.at(ordinal).stepX() == 0;
    }

    /** Chunk keys of the cell at a spiral position that lie inside the area, in generation order. */
    long[] chunksOf(final long ordinal) {
        final Cell cell = Cell.at(ordinal);
        final int baseX = origin(this.centerX) + (cell.offsetX() << CELL_SHIFT);
        final int baseZ = origin(this.centerZ) + (cell.offsetZ() << CELL_SHIFT);
        final long[] keys = new long[CELL_SIZE * CELL_SIZE];
        int count = 0;
        for (int row = 0; row < CELL_SIZE; ++row) {
            for (int across = 0; across < CELL_SIZE; ++across) {
                final int chunkX = baseX + (cell.stepX() == 0 ? across : cell.stepX() > 0 ? row : CELL_SIZE - 1 - row);
                final int chunkZ = baseZ + (cell.stepZ() == 0 ? across : cell.stepZ() > 0 ? row : CELL_SIZE - 1 - row);
                if (this.contains(chunkX, chunkZ)) {
                    keys[count++] = ca.spottedleaf.moonrise.common.util.CoordinateUtils.getChunkKey(chunkX, chunkZ);
                }
            }
        }
        return count == keys.length ? keys : java.util.Arrays.copyOf(keys, count);
    }
}
