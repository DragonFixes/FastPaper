/*
 * FastPaper - FastNoise's cached surface biome lookup.
 *
 * Based on FastNoise by ZenXArch, https://codeberg.org/ZenXArch/FastNoise, MPL-2.0
 * (zmatcomp/src/main/java/org/codeberg/zenxarch/matcomp/biome/FastPosToBiome.java,
 *  biome/FastBiomeCache.java, biome/FastChunkBiomeCache.java,
 *  mixin/perf/biome/SurfaceBuilderMixin.java).
 * This file is licensed under the Mozilla Public License 2.0.
 */
package io.papermc.paper.fastpaper.worldgen;

import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.jspecify.annotations.Nullable;

/**
 * FastPaper - FastNoise's shortcut for the biome the surface rule asks for, which is the biome zoom: eight corner
 * candidates, each with its own fiddled offset, from which the nearest wins.
 * <p>
 * A block's answer is fixed whenever the eight quart corners around it hold the same biome - whatever the offsets are,
 * the winner is that biome. The shortcut answers such a cube from one of its corners and never runs the zoom, and
 * remembers the cubes where that does not hold (and the cubes it has not seen) so they take the vanilla path.
 * <p>
 * Exact by construction: a corner is only reused when all eight are the *same holder instance* the resolver would have
 * returned, so the value handed back is one the zoom itself could have picked - which matters, because the rule set
 * compares holders with {@code HolderSet#contains}, i.e. by identity.
 */
public final class FastPaperSurfaceBiomeCache {

    /** {@code fastpaper.fastSurfaceBiome} - answer the surface biome from a uniform quart cube. Default on: port-l notes. */
    public static boolean FASTPAPER_FAST_SURFACE_BIOME_CACHE = Boolean.parseBoolean(System.getProperty("fastpaper.fastSurfaceBiome", "true"));

    private FastPaperSurfaceBiomeCache() {
    }

    /**
     * The getter to hand {@code MaterialRuleContext}: {@code manager::getBiome} with the uniform-cube shortcut in front.
     * Returns the plain method reference when the switch is off.
     */
    public static Function<BlockPos, Holder<Biome>> wrap(final BiomeManager manager, final ChunkAccess chunk) {
        if (!FASTPAPER_FAST_SURFACE_BIOME_CACHE) {
            return manager::getBiome;
        }
        final Cache cache = Cache.of(manager, chunk);
        return cache == null ? manager::getBiome : cache;
    }

    /** A uniform-cube cache over the chunk's own quart grid, with the zoom behind it. */
    private static final class Cache implements Function<BlockPos, Holder<Biome>> {

        /** A cube whose corners do not agree: the zoom decides, every time. */
        private static final Object MIXED = new Object();

        private final BiomeManager manager;
        private final BiomeResolver resolver;
        private final Object[] cubes;
        private final int minQuartX;
        private final int minQuartZ;
        private final int minQuartY;

        private Cache(final BiomeManager manager, final BiomeResolver resolver, final Object[] cubes, final int minQuartX, final int minQuartZ, final int minQuartY) {
            this.manager = manager;
            this.resolver = resolver;
            this.cubes = cubes;
            this.minQuartX = minQuartX;
            this.minQuartZ = minQuartZ;
            this.minQuartY = minQuartY;
        }

        private static @Nullable Cache of(final BiomeManager manager, final ChunkAccess chunk) {
            final BiomeResolver resolver = manager.fastpaper$biomeResolver();
            if (resolver == null || chunk.isUpgrading()) {
                return null;
            }
            // a block at x asks about quart x (x - 2) >> 2 and its +1 neighbour, so the chunk needs one quart of margin
            // on each side; y spans the chunk's own column range
            final int minQuartX = (chunk.getPos().getMinBlockX() - 2) >> 2;
            final int minQuartZ = (chunk.getPos().getMinBlockZ() - 2) >> 2;
            final int minQuartY = (chunk.getMinY() - 2) >> 2;
            final int height = (((chunk.getMaxY() - 2) >> 2) - minQuartY) + 2;
            if (height <= 0 || height > 4096) {
                return null;
            }
            return new Cache(manager, resolver, new Object[height * 25], minQuartX, minQuartZ, minQuartY);
        }

        @Override
        public Holder<Biome> apply(final BlockPos pos) {
            return this.getBiome(pos.getX(), pos.getY(), pos.getZ());
        }

        private Holder<Biome> getBiome(final int x, final int y, final int z) {
            final int quartX = (x - 2) >> 2;
            final int quartY = (y - 2) >> 2;
            final int quartZ = (z - 2) >> 2;
            final int ix = quartX - this.minQuartX;
            final int iy = quartY - this.minQuartY;
            final int iz = quartZ - this.minQuartZ;
            if (ix < 0 || ix > 4 || iz < 0 || iz > 4 || iy < 0) {
                return this.manager.getBiome(x, y, z);
            }
            final int index = (iy * 5 + iz) * 5 + ix;
            if (index >= this.cubes.length) {
                return this.manager.getBiome(x, y, z);
            }

            final Object cached = this.cubes[index];
            if (cached != null) {
                return cached == MIXED ? this.manager.getBiome(x, y, z) : (Holder<Biome>) cached;
            }

            final Holder<Biome> corner = this.resolver.getNoiseBiome(quartX, quartY, quartZ);
            for (int cornerIndex = 0; cornerIndex < 8; cornerIndex++) {
                final Holder<Biome> other = this.resolver.getNoiseBiome(
                    (cornerIndex & 4) == 0 ? quartX : quartX + 1,
                    (cornerIndex & 2) == 0 ? quartY : quartY + 1,
                    (cornerIndex & 1) == 0 ? quartZ : quartZ + 1
                );
                if (other != corner) {
                    this.cubes[index] = MIXED;
                    return this.manager.getBiome(x, y, z);
                }
            }

            this.cubes[index] = corner;
            return corner;
        }
    }
}
