package io.papermc.paper.fastpaper.gametest;

import io.papermc.paper.fastpaper.worldgen.FastPaperPositionalRandom;
import java.util.SplittableRandom;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * FastPaper - {@code fastpaper.positionalNoAlloc}: {@link FastPaperPositionalRandom#nextFloatAt} / {@code nextDoubleAt} must give the
 * exact bits of {@code factory.at(x, y, z).nextFloat()} / {@code nextDouble()} for random factory seeds and positions,
 * world-range positions, and the all-zero seed (where Xoroshiro128++ substitutes its fixed seed).
 */
public final class PositionalRandomTests {

    private PositionalRandomTests() {
    }

    private static final Logger LOG = LoggerFactory.getLogger("FastPaperGameTests");

    static void parity(final GameTestHelper helper) {
        final SplittableRandom random = new SplittableRandom(0x5EED_CAFEL);
        long checks = 0;
        int mismatches = 0;
        String first = null;
        for (int f = 0; f < 2_000 && mismatches < 20; f++) {
            final long seedLo = random.nextLong();
            final long seedHi = f % 50 == 0 ? 0L : random.nextLong();
            final XoroshiroRandomSource.XoroshiroPositionalRandomFactory factory = new XoroshiroRandomSource.XoroshiroPositionalRandomFactory(
                seedLo, seedHi);
            for (int i = 0; i < 1_000; i++) {
                final int x = i % 3 == 0 ? random.nextInt() : random.nextInt(-30_000_000, 30_000_000);
                final int y = i % 3 == 0 ? random.nextInt() : random.nextInt(-64, 320);
                final int z = i % 3 == 0 ? random.nextInt() : random.nextInt(-30_000_000, 30_000_000);
                mismatches += compare(factory, x, y, z);
                checks++;
                if (mismatches > 0 && first == null) {
                    first = "seed=" + seedLo + "/" + seedHi + " pos=" + x + "," + y + "," + z;
                }
            }
        }
        // the zero seed: seedHi 0 and seedLo equal to the position hash, so seedLo ^ getSeed(x, y, z) == 0
        for (int i = 0; i < 10_000; i++) {
            final int x = random.nextInt(-30_000_000, 30_000_000);
            final int y = random.nextInt(-64, 320);
            final int z = random.nextInt(-30_000_000, 30_000_000);
            final XoroshiroRandomSource.XoroshiroPositionalRandomFactory factory = new XoroshiroRandomSource.XoroshiroPositionalRandomFactory(
                Mth.getSeed(x, y, z), 0L);
            final int m = compare(factory, x, y, z);
            if (m > 0 && first == null) {
                first = "zero seed pos=" + x + "," + y + "," + z;
            }
            mismatches += m;
            checks++;
        }
        final String line = "positional random parity: " + checks + " positions, " + mismatches + " mismatches"
            + (first == null ? "" : ", first " + first);
        LOG.info("[FastPaperGameTests] " + line);
        if (mismatches != 0) {
            helper.fail(line);
            return;
        }
        helper.succeed();
    }

    private static int compare(final XoroshiroRandomSource.XoroshiroPositionalRandomFactory factory, final int x, final int y, final int z) {
        final float expectedFloat = factory.at(x, y, z).nextFloat();
        final double expectedDouble = factory.at(x, y, z).nextDouble();
        final float actualFloat = FastPaperPositionalRandom.nextFloatAt(factory, x, y, z);
        final double actualDouble = FastPaperPositionalRandom.nextDoubleAt(factory, x, y, z);
        return (Float.floatToRawIntBits(expectedFloat) != Float.floatToRawIntBits(actualFloat) ? 1 : 0)
            + (Double.doubleToRawLongBits(expectedDouble) != Double.doubleToRawLongBits(actualDouble) ? 1 : 0);
    }
}
