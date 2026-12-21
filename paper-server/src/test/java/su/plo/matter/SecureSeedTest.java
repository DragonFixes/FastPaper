package su.plo.matter;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import org.dreeam.leaf.config.modules.opt.FastRNG;
import org.dreeam.leaf.util.math.random.FasterRandomSource;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The secure seed random hands out every bit of its BLAKE2b stream exactly once and in order, whatever mix of widths
 * is read, and the worldgen random stays vanilla while only the gameplay half of the faster generator is on.
 */
public class SecureSeedTest {

    @BeforeAll
    static void bootstrap() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
    }

    private static WorldgenCryptoRandom random(final int x, final int z) {
        return new WorldgenCryptoRandom(x, z, Globals.Salt.DECORATION, 7L);
    }

    /** Reads {@code bits} bits one at a time, lowest first. */
    private static long bitByBit(final WorldgenCryptoRandom random, final int bits) {
        long value = 0L;
        for (int i = 0; i < bits; i++) {
            value |= (random.next(1) & 1L) << i;
        }
        return value;
    }

    @Test
    void alignedLongsUseAll64Bits() {
        final WorldgenCryptoRandom random = random(3, -5);
        long or = 0L;
        long and = -1L;
        for (int i = 0; i < 256; i++) {
            final long value = random.nextLong();
            or |= value;
            and &= value;
        }
        Assertions.assertEquals(-1L, or, "some bit is never set");
        Assertions.assertEquals(0L, and, "some bit is always set");
    }

    @Test
    void mixedWidthsMatchTheBitStream() {
        final WorldgenCryptoRandom reader = random(11, 42);
        final WorldgenCryptoRandom reference = random(11, 42);
        final java.util.Random widths = new java.util.Random(1234L);
        for (int i = 0; i < 20_000; i++) {
            if (widths.nextInt(4) == 0) {
                Assertions.assertEquals(bitByBit(reference, 64), reader.nextLong(), "read " + i);
            } else {
                final int bits = 1 + widths.nextInt(32);
                Assertions.assertEquals((int) bitByBit(reference, bits), reader.next(bits), "read " + i + " of " + bits + " bits");
            }
        }
    }

    @Test
    void positionalRandomsDependOnPositionAndParent() {
        final long here = random(1, 1).forkPositional().at(10, 20, 30).nextLong();
        Assertions.assertEquals(here, random(1, 1).forkPositional().at(10, 20, 30).nextLong());
        Assertions.assertNotEquals(here, random(1, 1).forkPositional().at(11, 20, 30).nextLong());
        Assertions.assertNotEquals(here, random(2, 1).forkPositional().at(10, 20, 30).nextLong());
    }

    @Test
    void forkContinuesFromItsParent() {
        Assertions.assertEquals(random(1, 1).fork().nextLong(), random(1, 1).fork().nextLong());
        Assertions.assertNotEquals(random(1, 1).fork().nextLong(), random(2, 1).fork().nextLong());
    }

    @Test
    void dimensionSeedsAreStableAndDistinct() {
        final Globals.DimensionSeed custom = Globals.createDimensionSeed(dimension("custom:one"));
        Assertions.assertEquals(custom, Globals.createDimensionSeed(dimension("custom:one")));
        Assertions.assertNotEquals(custom, Globals.createDimensionSeed(dimension("custom:two")));
        Assertions.assertEquals(3, java.util.stream.Stream.of(Level.OVERWORLD, Level.NETHER, Level.END)
            .map(Globals::createDimensionSeed).distinct().count());
    }

    private static ResourceKey<Level> dimension(final String id) {
        return ResourceKey.create(Registries.DIMENSION, Identifier.parse(id));
    }

    @Test
    void worldgenRandomFollowsTheWorldgenSwitch() {
        final boolean enabled = FastRNG.enabled;
        final boolean worldgen = FastRNG.worldgen;
        try {
            FastRNG.enabled = true;
            FastRNG.worldgen = false;
            Assertions.assertInstanceOf(FasterRandomSource.class, RandomSource.create(99L));
            Assertions.assertEquals(new LegacyRandomSource(99L).nextLong(), RandomSource.createForWorldgen(99L).nextLong());
            FastRNG.worldgen = true;
            Assertions.assertInstanceOf(FasterRandomSource.class, RandomSource.createForWorldgen(99L));
        } finally {
            FastRNG.enabled = enabled;
            FastRNG.worldgen = worldgen;
        }
    }
}
