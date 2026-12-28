package io.papermc.paper.fastpaper.visibility;

import org.jspecify.annotations.Nullable;

/** Result of a {@link VisibilitySweep}: the visible cells of a window of sections. Immutable, bounds are inclusive. */
final class VisibleSet {

    private final int minSectionX;
    private final int minSectionY;
    private final int minSectionZ;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    /** Indexed {@code (y * sizeZ + z) * sizeX + x} relative to the minimum section. */
    private final long[] @Nullable [] sections;

    VisibleSet(
        final int minSectionX, final int minSectionY, final int minSectionZ,
        final int sizeX, final int sizeY, final int sizeZ,
        final long[] @Nullable [] sections
    ) {
        this.minSectionX = minSectionX;
        this.minSectionY = minSectionY;
        this.minSectionZ = minSectionZ;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.sections = sections;
    }

    /** Mask of the visible cells; {@code null} when there are none or the section is outside the window. */
    long @Nullable [] section(final int sectionX, final int sectionY, final int sectionZ) {
        final int x = sectionX - this.minSectionX;
        final int y = sectionY - this.minSectionY;
        final int z = sectionZ - this.minSectionZ;
        if (x < 0 || y < 0 || z < 0 || x >= this.sizeX || y >= this.sizeY || z >= this.sizeZ) {
            return null;
        }
        return this.sections[(y * this.sizeZ + z) * this.sizeX + x];
    }

    /** Whether the cell at these block coordinates is visible. */
    boolean contains(final int x, final int y, final int z) {
        return SectionBits.get(this.section(x >> 4, y >> 4, z >> 4), x, y, z);
    }

    int minSectionX() {
        return this.minSectionX;
    }

    int maxSectionX() {
        return this.minSectionX + this.sizeX - 1;
    }

    int minSectionY() {
        return this.minSectionY;
    }

    int maxSectionY() {
        return this.minSectionY + this.sizeY - 1;
    }

    int minSectionZ() {
        return this.minSectionZ;
    }

    int maxSectionZ() {
        return this.minSectionZ + this.sizeZ - 1;
    }
}
