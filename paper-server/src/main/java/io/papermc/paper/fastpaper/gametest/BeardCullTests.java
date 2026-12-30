package io.papermc.paper.fastpaper.gametest;

import io.papermc.paper.fastpaper.worldgen.FastPaperLazyDensity;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * FastPaper lab - {@code fastpaper.beardCull}.
 * <p>
 * Random structures (1 to 300 pieces of every terrain adjustment, random ground deltas, 0 to 120 jigsaw junctions)
 * are sampled over random volumes (block steps 1, 4 and 8, volumes inside, across and beyond the affected box) with the
 * switch off and on; every value is compared by its raw float bits. The interval side is checked by brute force: every
 * box the culled path proves to be exactly 0 is sampled point by point with the switch off and must be +0.0F
 * everywhere.
 */
public final class BeardCullTests {

    private BeardCullTests() {
    }

    private static final Logger LOG = LoggerFactory.getLogger("FastPaperGameTests");

    static void parity(final GameTestHelper helper) {
        final Random random = new Random(0xBEA2DL);
        final TerrainAdjustment[] adjustments = TerrainAdjustment.values();
        final boolean previous = Beardifier.FASTPAPER_BEARD_CULL;
        long values = 0;
        long nonZero = 0;
        long zeroBoxes = 0;
        long zeroBoxPoints = 0;
        int mismatches = 0;
        final StringBuilder detail = new StringBuilder();
        try {
            for (int structure = 0; structure < 60; structure++) {
                final int pieceCount = 1 + random.nextInt(structure % 3 == 0 ? 300 : 40);
                final List<Beardifier.Rigid> pieces = new ArrayList<>();
                BoundingBox union = null;
                final int spread = 40 + random.nextInt(200);
                for (int i = 0; i < pieceCount; i++) {
                    final int x = random.nextInt(spread) - spread / 2;
                    final int y = random.nextInt(120) - 40;
                    final int z = random.nextInt(spread) - spread / 2;
                    final BoundingBox box = new BoundingBox(x, y, z, x + random.nextInt(20), y + random.nextInt(16), z + random.nextInt(20));
                    pieces.add(new Beardifier.Rigid(box, adjustments[random.nextInt(adjustments.length)], random.nextInt(14) - 4));
                    union = union == null ? box : BoundingBox.encapsulating(union, box);
                }
                final List<JigsawJunction> junctions = new ArrayList<>();
                final int junctionCount = structure % 2 == 0 ? random.nextInt(120) : 0;
                for (int i = 0; i < junctionCount; i++) {
                    junctions.add(new JigsawJunction(random.nextInt(spread) - spread / 2, random.nextInt(120) - 40,
                        random.nextInt(spread) - spread / 2, 0, StructureTemplatePool.Projection.RIGID));
                }
                final Beardifier beardifier = new Beardifier(pieces, junctions, union.inflatedBy(24));

                for (int v = 0; v < 40; v++) {
                    final int step = switch (random.nextInt(3)) {
                        case 0 -> 1;
                        case 1 -> 4;
                        default -> 8;
                    };
                    final int sizeX = 1 + random.nextInt(step == 1 ? 16 : 5);
                    final int sizeY = 1 + random.nextInt(step == 1 ? 48 : 24);
                    final int sizeZ = 1 + random.nextInt(step == 1 ? 16 : 5);
                    final int minX = random.nextInt(spread + 160) - spread / 2 - 80;
                    final int minY = random.nextInt(200) - 90;
                    final int minZ = random.nextInt(spread + 160) - spread / 2 - 80;
                    final DensityVolume volume = new DensityVolume(sizeX, sizeY, sizeZ, minX, minY, minZ, step, step, step);
                    final DensityBuffer off = DensityBuffer.createUnpooled(volume.size());
                    final DensityBuffer on = DensityBuffer.createUnpooled(volume.size());
                    Beardifier.FASTPAPER_BEARD_CULL = false;
                    beardifier.sampleVolume(null, off, volume);
                    Beardifier.FASTPAPER_BEARD_CULL = true;
                    beardifier.sampleVolume(null, on, volume);
                    for (int i = 0; i < volume.size(); i++) {
                        values++;
                        final float a = off.get(i);
                        final float b = on.get(i);
                        if (a != 0.0F) {
                            nonZero++;
                        }
                        if (Float.floatToRawIntBits(a) != Float.floatToRawIntBits(b)) {
                            mismatches++;
                            if (detail.length() < 400) {
                                detail.append("structure ").append(structure).append(" volume ").append(v).append(" index ")
                                    .append(i).append(": off=").append(a).append(" on=").append(b).append("; ");
                            }
                        }
                    }
                }

                for (int b = 0; b < 30; b++) {
                    final int minX = random.nextInt(spread + 160) - spread / 2 - 80;
                    final int minY = random.nextInt(200) - 90;
                    final int minZ = random.nextInt(spread + 160) - spread / 2 - 80;
                    final DensityVolume box = new DensityVolume(16, 16, 16, minX, minY, minZ);
                    final double[] interval;
                    Beardifier.FASTPAPER_BEARD_CULL = true;
                    try (FastPaperLazyDensity.Env env = new FastPaperLazyDensity.Env(box)) {
                        env.section(minX, minY, minZ, minX + 15, minY + 15, minZ + 15); // inclusive, like the fill
                        interval = beardifier.fastpaper$interval(null, env);
                    }
                    if (interval != null && interval[0] == 0.0 && interval[1] == 0.0) {
                        zeroBoxes++;
                        Beardifier.FASTPAPER_BEARD_CULL = false;
                        for (int x = 0; x < 16; x++) {
                            for (int y = 0; y < 16; y++) {
                                for (int z = 0; z < 16; z++) {
                                    zeroBoxPoints++;
                                    final float value = beardifier.sampleValue(null, minX + x, minY + y, minZ + z);
                                    if (Float.floatToRawIntBits(value) != 0) {
                                        mismatches++;
                                        if (detail.length() < 400) {
                                            detail.append("structure ").append(structure).append(" zero box at ").append(minX)
                                                .append(',').append(minY).append(',').append(minZ).append(" has ").append(value)
                                                .append("; ");
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            Beardifier.FASTPAPER_BEARD_CULL = previous;
        }
        final String line = "beard cull parity: " + values + " values (" + nonZero + " non-zero), " + zeroBoxes
            + " boxes proven 0 (" + zeroBoxPoints + " points checked), " + mismatches + " mismatches";
        LOG.info("[FastPaperGameTests] {} {}", line, detail);
        if (mismatches > 0 || nonZero < 10000 || zeroBoxes < 50) {
            throw new AssertionError(line + ": " + detail);
        }
        helper.succeed();
    }
}
