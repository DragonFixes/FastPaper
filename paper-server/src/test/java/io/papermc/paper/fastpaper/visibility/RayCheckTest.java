package io.papermc.paper.fastpaper.visibility;

import java.util.Random;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Normal
class RayCheckTest {

    private static boolean canSee(final TestWorld world, final double eyeX, final double eyeY, final double eyeZ, final int x, final int y, final int z) {
        return new RayCheck(world).canSee(eyeX, eyeY, eyeZ, x, y, z);
    }

    @Test
    void openAndSealedCells() {
        final TestWorld world = new TestWorld(-2, -2, -2, 4, 4, 4);
        world.set(-20, 5, 9, true);
        assertTrue(canSee(world, 0.5, 5.6, 0.5, -20, 5, 9), "opaque cell in the open");
        assertTrue(canSee(world, 0.5, 5.6, 0.5, 20, -9, 9), "open cell in the open");
        assertTrue(canSee(world, 0.5, 400.0, 0.5, -20, 5, 9), "from above the build height");
        assertTrue(canSee(world, 0.0, 6.0, 0.0, -20, 5, 9), "from a cell corner");
        assertTrue(canSee(world, 0.5, 5.6, 0.5, 0, 5, 0), "cell the eye is in");
        world.fill(-21, 4, 8, -19, 6, 10, true);
        assertFalse(canSee(world, 0.5, 5.6, 0.5, -20, 5, 9), "covered on all sides");
        world.set(-19, 5, 9, false);
        assertTrue(canSee(world, 0.5, 5.6, 9.5, -20, 5, 9), "uncovered side turned to the eye");
        assertFalse(canSee(world, -30.5, 5.6, 9.5, -20, 5, 9), "uncovered side turned away");
        assertTrue(canSee(world, -19.5, 7.5, 9.5, -19, 6, 9), "next to the eye");
    }

    @Test
    void wallHidesWhatTheSweepShows() {
        final TestWorld world = new TestWorld(-2, -2, -2, 4, 4, 4);
        // The passage turns a corner: 1 wide along x, then along z.
        world.fillAll();
        world.fill(0, 5, 0, 10, 5, 0, false);
        world.fill(10, 5, 0, 10, 5, 10, false);
        assertTrue(canSee(world, 0.5, 5.6, 0.5, 11, 5, 0));
        assertFalse(canSee(world, 0.5, 5.6, 0.5, 10, 5, 11));
        final VisibleSet visible = VisibilitySweep.compute(world, new EyeBox(0, 5, 0, 0, 5, 0, 0, 5, 0), 1, -2, 1);
        assertTrue(visible.contains(10, 5, 11));
    }

    @Test
    void lineThroughAnEdge() {
        final TestWorld world = new TestWorld(-2, -2, -2, 4, 4, 4);
        // Every line from the eye to the target's faces must pass the edge at x = 1, z = 1 or one of the two cells at it.
        world.fill(-3, 4, -3, 5, 4, 5, true);
        world.fill(-3, 6, -3, 5, 6, 5, true);
        assertTrue(canSee(world, 0.5, 5.5, 0.5, 2, 5, 2));
        world.set(1, 5, 0, true);
        assertTrue(canSee(world, 0.5, 5.5, 0.5, 2, 5, 2), "one side open");
        world.set(0, 5, 1, true);
        assertFalse(canSee(world, 0.5, 5.5, 0.5, 2, 5, 2), "no gap between two blocks that share an edge");
    }

    /** One check is used for many cells and remembers the sections between them, in every octant around the origin. */
    @Test
    void reusedCheckAgreesWithFreshOnes() {
        final Random random = new Random(13);
        for (int round = 0; round < 20; round++) {
            final TestWorld world = TestWorld.random(random, 0, 0, 5, -5, 10);
            world.fill(-2, -2, -2, 1, 1, 1, false);
            final RayCheck reused = new RayCheck(world);
            for (int i = 0; i < 2000; i++) {
                final int x = random.nextInt(160) - 80;
                final int y = random.nextInt(160) - 80;
                final int z = random.nextInt(160) - 80;
                assertEquals(canSee(world, -0.3, 0.4, -0.6, x, y, z), reused.canSee(-0.3, 0.4, -0.6, x, y, z));
            }
        }
    }

    @Test
    void solidSectionAtMinusOneBlocks() {
        final TestWorld world = new TestWorld(-2, -2, -2, 4, 4, 4);
        world.fill(-16, -16, -16, -1, -1, -1, true);
        assertFalse(canSee(world, 2.5, 2.5, 2.5, -18, -18, -18));
    }

    @Test
    void impliesSweepVisibility() {
        final Random random = new Random(11);
        int seen = 0;
        int hidden = 0;
        for (int round = 0; round < 60; round++) {
            final int radius = 1 + random.nextInt(2);
            final TestWorld world = TestWorld.random(random, 0, -1, radius, -1, 2);
            final int eyeX = random.nextInt(16);
            final int eyeY = random.nextInt(5) == 0 ? 16 + random.nextInt(10) : -16 + random.nextInt(32);
            final int eyeZ = -16 + random.nextInt(16);
            world.fill(eyeX - 1, eyeY - 1, eyeZ - 1, eyeX + 1, eyeY + 1, eyeZ + 1, false);
            final EyeBox box = VisibilitySweepTest.boxAround(eyeX, eyeY, eyeZ, 1 + random.nextInt(4));
            final VisibleSet visible = VisibilitySweep.compute(world, box, radius, world.minSectionY, world.maxSectionY());
            for (int i = 0; i < 2000; i++) {
                // One cell off the eye cell in any direction, which is open. Coarse steps make edge and corner hits common.
                final double x = eyeX - 1 + random.nextInt(13) / 4.0;
                final double y = eyeY - 1 + random.nextInt(13) / 4.0;
                final double z = eyeZ - 1 + random.nextInt(13) / 4.0;
                if (x >= eyeX + 2 || y >= eyeY + 2 || z >= eyeZ + 2) {
                    continue;
                }
                final int targetX = world.minX() + random.nextInt(world.sizeX << 4);
                final int targetY = world.minY() + random.nextInt(world.sizeY << 4);
                final int targetZ = world.minZ() + random.nextInt(world.sizeZ << 4);
                if (canSee(world, x, y, z, targetX, targetY, targetZ)) {
                    seen++;
                    assertTrue(visible.contains(targetX, targetY, targetZ), "seen by a ray but not by the sweep");
                } else {
                    hidden++;
                }
            }
        }
        assertTrue(seen > 2_000 && hidden > 2_000, seen + " seen, " + hidden + " hidden");
    }

    /** A line walked in tiny steps that meets only open cells before the target's face proves that the cell is in sight. */
    @Test
    void agreesWithSteppedLines() {
        final Random random = new Random(12);
        int clear = 0;
        for (int round = 0; round < 25; round++) {
            final TestWorld world = TestWorld.random(random, 0, 0, 1, 0, 2);
            world.fill(5, 5, 5, 11, 11, 11, false);
            for (int i = 0; i < 300; i++) {
                final double eyeX = 6 + 4 * random.nextDouble();
                final double eyeY = 6 + 4 * random.nextDouble();
                final double eyeZ = 6 + 4 * random.nextDouble();
                final int x = random.nextInt(32) - 8;
                final int y = random.nextInt(32);
                final int z = random.nextInt(32) - 8;
                // The middle of the face towards -x is one of the points that are tested.
                if (eyeX < x && isClear(world, eyeX, eyeY, eyeZ, x - 1.0E-6, y + 0.5, z + 0.5)) {
                    clear++;
                    assertTrue(canSee(world, eyeX, eyeY, eyeZ, x, y, z), "clear line was refused");
                }
            }
        }
        assertTrue(clear > 200, "only " + clear + " clear lines");
    }

    private static boolean isClear(final TestWorld world, final double x, final double y, final double z, final double toX, final double toY, final double toZ) {
        final int steps = 4000;
        for (int i = 0; i <= steps; i++) {
            final double part = (double) i / steps;
            // The surrounding points keep lines out that slip past an edge between two steps.
            for (int corner = 0; corner < 8; corner++) {
                final double reach = 0.02 * Math.min(1.0, 4.0 * (1.0 - part));
                if (world.isOpaque(
                    (int) Math.floor(Math.min(x + (toX - x) * part + ((corner & 1) == 0 ? -reach : reach), toX)),
                    (int) Math.floor(y + (toY - y) * part + ((corner & 2) == 0 ? -reach : reach)),
                    (int) Math.floor(z + (toZ - z) * part + ((corner & 4) == 0 ? -reach : reach)))) {
                    return false;
                }
            }
        }
        return true;
    }
}
