package io.papermc.paper.swift.worldgen;

import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;

/**
 * Swift - {@code swift.positionalNoAlloc} (default on): the first {@code nextFloat()} / {@code nextDouble()} of
 * {@code factory.at(x, y, z)} without creating the {@link XoroshiroRandomSource} (the surface rules asked for one new
 * random object per block). For a Xoroshiro factory the value is computed from the same seed words with the same
 * arithmetic (see {@code XoroshiroPositionalRandomFactory#swift$firstLong}); any other factory (legacy worlds, plugins)
 * keeps the original call.
 */
public final class SwiftPositionalRandom {

    private SwiftPositionalRandom() {
    }

    public static volatile boolean ENABLED = Boolean.parseBoolean(System.getProperty("swift.positionalNoAlloc", "true")); // not final: tests compare both paths

    public static float nextFloatAt(final PositionalRandomFactory factory, final int x, final int y, final int z) {
        if (ENABLED && factory instanceof XoroshiroRandomSource.XoroshiroPositionalRandomFactory xoroshiro) {
            // XoroshiroRandomSource#nextFloat: (float)this.nextBits(24) * 5.9604645E-8F, nextBits(b) = nextLong() >>> 64 - b
            return (float)(xoroshiro.swift$firstLong(x, y, z) >>> 64 - 24) * 5.9604645E-8F;
        }
        return factory.at(x, y, z).nextFloat();
    }

    public static double nextDoubleAt(final PositionalRandomFactory factory, final int x, final int y, final int z) {
        if (ENABLED && factory instanceof XoroshiroRandomSource.XoroshiroPositionalRandomFactory xoroshiro) {
            // XoroshiroRandomSource#nextDouble: this.nextBits(53) * 1.110223E-16F (long * float, float result, widened)
            return (xoroshiro.swift$firstLong(x, y, z) >>> 64 - 53) * 1.110223E-16F;
        }
        return factory.at(x, y, z).nextDouble();
    }
}
