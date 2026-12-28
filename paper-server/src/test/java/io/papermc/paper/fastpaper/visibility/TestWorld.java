package io.papermc.paper.fastpaper.visibility;

import java.util.Random;
import org.jspecify.annotations.Nullable;

/** Block of sections with settable opacity. Everything beside it is unloaded, everything above and below is open. */
final class TestWorld implements OpacitySource {

    final int minSectionX;
    final int minSectionY;
    final int minSectionZ;
    final int sizeX;
    final int sizeY;
    final int sizeZ;
    private final long[] @Nullable [] masks;

    TestWorld(final int minSectionX, final int minSectionY, final int minSectionZ, final int sizeX, final int sizeY, final int sizeZ) {
        this.minSectionX = minSectionX;
        this.minSectionY = minSectionY;
        this.minSectionZ = minSectionZ;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.masks = new long[sizeX * sizeY * sizeZ][];
    }

    /** Noise of the given density, mixed with solid and open boxes and with sections that are entirely one or the other. */
    static TestWorld random(final Random random, final int centerX, final int centerZ, final int radius, final int minSectionY, final int sizeY) {
        final int size = 2 * radius + 1;
        final TestWorld world = new TestWorld(centerX - radius, minSectionY, centerZ - radius, size, sizeY, size);
        final double density = random.nextInt(5) == 0 ? 0.0 : 0.15 + 0.7 * random.nextDouble();
        for (int i = 0; i < world.masks.length; i++) {
            final int kind = random.nextInt(12);
            if (kind == 0) {
                world.masks[i] = SectionBits.FULL;
            } else if (kind != 1) {
                final long[] mask = new long[SectionBits.LONGS];
                for (int bit = 0; bit < 4096; bit++) {
                    if (random.nextDouble() < density) {
                        mask[bit >> 6] |= 1L << bit;
                    }
                }
                world.masks[i] = mask;
            }
        }
        final int boxes = random.nextInt(25);
        for (int i = 0; i < boxes; i++) {
            final int x = world.minX() + random.nextInt(size << 4);
            final int y = world.minY() + random.nextInt(sizeY << 4);
            final int z = world.minZ() + random.nextInt(size << 4);
            world.fill(x, y, z, x + random.nextInt(20), y + random.nextInt(12), z + random.nextInt(20), random.nextBoolean());
        }
        return world;
    }

    int minX() {
        return this.minSectionX << 4;
    }

    int minY() {
        return this.minSectionY << 4;
    }

    int minZ() {
        return this.minSectionZ << 4;
    }

    int maxY() {
        return (this.minSectionY + this.sizeY << 4) - 1;
    }

    int maxSectionY() {
        return this.minSectionY + this.sizeY - 1;
    }

    private int slot(final int sectionX, final int sectionY, final int sectionZ) {
        final int x = sectionX - this.minSectionX;
        final int y = sectionY - this.minSectionY;
        final int z = sectionZ - this.minSectionZ;
        return x < 0 || y < 0 || z < 0 || x >= this.sizeX || y >= this.sizeY || z >= this.sizeZ ? -1 : (y * this.sizeZ + z) * this.sizeX + x;
    }

    @Override
    public long @Nullable [] opaque(final int sectionX, final int sectionY, final int sectionZ) {
        if (sectionY < this.minSectionY || sectionY > this.maxSectionY()) {
            return null;
        }
        final int slot = this.slot(sectionX, sectionY, sectionZ);
        return slot < 0 ? SectionBits.FULL : this.masks[slot];
    }

    boolean isOpaque(final int x, final int y, final int z) {
        return SectionBits.get(this.opaque(x >> 4, y >> 4, z >> 4), x, y, z);
    }

    /** Sets a cell; cells outside the world are ignored. */
    void set(final int x, final int y, final int z, final boolean opaque) {
        final int slot = this.slot(x >> 4, y >> 4, z >> 4);
        if (slot >= 0) {
            this.masks[slot] = SectionBits.with(this.masks[slot], SectionBits.index(x, y, z), opaque);
        }
    }

    void fill(final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ, final boolean opaque) {
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    this.set(x, y, z, opaque);
                }
            }
        }
    }

    void fillAll() {
        java.util.Arrays.fill(this.masks, SectionBits.FULL);
    }
}
