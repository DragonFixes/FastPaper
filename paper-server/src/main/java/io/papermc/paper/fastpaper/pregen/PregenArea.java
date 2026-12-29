package io.papermc.paper.fastpaper.pregen;

import org.jspecify.annotations.NullMarked;

/**
 * The chunks a pregeneration task covers, and the order it visits them in.
 * <p>
 * Regions (32x32 chunks, one region file) are visited in a square spiral around the centre, each next to the one
 * before. Inside a region, chunks go row by row across the direction of travel. Only the row at the front is then
 * half generated at any moment, so few unfinished chunks are saved and read back later.
 *
 * @param inner blocks around the centre that are left out, in the same shape; 0 leaves nothing out. A chunk that lies
 *     partly within this distance is left out as well.
 */
@NullMarked
record PregenArea(int centerX, int centerZ, int radius, boolean circle, int inner) {
    static final int REGION_SHIFT = 5;
    static final int REGION_SIZE = 1 << REGION_SHIFT;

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

    /** How many positions the spiral has; some of the outer ones can lie outside the area. */
    long regionCount() {
        final int regionX = this.centerX >> (4 + REGION_SHIFT);
        final int regionZ = this.centerZ >> (4 + REGION_SHIFT);
        final int minX = (this.centerX - this.radius) >> (4 + REGION_SHIFT);
        final int maxX = (this.centerX + this.radius) >> (4 + REGION_SHIFT);
        final int minZ = (this.centerZ - this.radius) >> (4 + REGION_SHIFT);
        final int maxZ = (this.centerZ + this.radius) >> (4 + REGION_SHIFT);
        final long rings = Math.max(Math.max(regionX - minX, maxX - regionX), Math.max(regionZ - minZ, maxZ - regionZ));
        return (2L * rings + 1L) * (2L * rings + 1L);
    }

    /** Chunk keys of the region at a spiral position that lie inside the area, in generation order. */
    long[] chunksOf(final long ordinal) {
        int offsetX = 0;
        int offsetZ = 0;
        int stepX = 0;
        int stepZ = 1;
        if (ordinal > 0L) {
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
            switch ((int) (inRing / (2L * ring))) {
                case 0 -> { offsetX = n; offsetZ = -n + 1 + along; }
                case 1 -> { offsetX = n - 1 - along; offsetZ = n; stepX = -1; stepZ = 0; }
                case 2 -> { offsetX = -n; offsetZ = n - 1 - along; stepZ = -1; }
                default -> { offsetX = -n + 1 + along; offsetZ = -n; stepX = 1; stepZ = 0; }
            }
        }
        final int baseX = ((this.centerX >> (4 + REGION_SHIFT)) + offsetX) << REGION_SHIFT;
        final int baseZ = ((this.centerZ >> (4 + REGION_SHIFT)) + offsetZ) << REGION_SHIFT;
        final long[] keys = new long[REGION_SIZE * REGION_SIZE];
        int count = 0;
        for (int row = 0; row < REGION_SIZE; ++row) {
            for (int i = 0; i < REGION_SIZE; ++i) {
                // every other row runs backwards, so consecutive chunks are always neighbours
                final int across = (row & 1) == 0 ? i : REGION_SIZE - 1 - i;
                final int chunkX = baseX + (stepX == 0 ? across : stepX > 0 ? row : REGION_SIZE - 1 - row);
                final int chunkZ = baseZ + (stepZ == 0 ? across : stepZ > 0 ? row : REGION_SIZE - 1 - row);
                if (this.contains(chunkX, chunkZ)) {
                    keys[count++] = ca.spottedleaf.moonrise.common.util.CoordinateUtils.getChunkKey(chunkX, chunkZ);
                }
            }
        }
        return count == keys.length ? keys : java.util.Arrays.copyOf(keys, count);
    }
}
