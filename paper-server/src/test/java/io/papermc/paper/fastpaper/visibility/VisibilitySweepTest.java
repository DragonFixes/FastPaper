package io.papermc.paper.fastpaper.visibility;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Random;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@Normal
class VisibilitySweepTest {

    private static final int[][] DIRECTIONS = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    /** Cell-by-cell version of the sweep, on a grid that includes every layer outside the build height up to the box. */
    private static final class Reference {
        final int minX;
        final int minY;
        final int minZ;
        final int sizeX;
        final int sizeY;
        final int sizeZ;
        final boolean[] reached;

        Reference(final TestWorld world, final EyeBox box, final int radius) {
            this.minX = Math.min((box.eyeX() >> 4) - radius, box.minX() >> 4) << 4;
            this.minZ = Math.min((box.eyeZ() >> 4) - radius, box.minZ() >> 4) << 4;
            this.minY = Math.min(world.minY(), box.minY()) - 2;
            this.sizeX = (Math.max((box.eyeX() >> 4) + radius, box.maxX() >> 4) + 1 << 4) - this.minX;
            this.sizeZ = (Math.max((box.eyeZ() >> 4) + radius, box.maxZ() >> 4) + 1 << 4) - this.minZ;
            this.sizeY = Math.max(world.maxY(), box.maxY()) + 3 - this.minY;
            this.reached = new boolean[this.sizeX * this.sizeY * this.sizeZ];

            final ArrayDeque<int[]> queue = new ArrayDeque<>();
            // The part of the box that is connected to the eye without leaving the box.
            if (world.isOpaque(box.eyeX(), box.eyeY(), box.eyeZ())) {
                for (int y = box.minY(); y <= box.maxY(); y++) {
                    for (int z = box.minZ(); z <= box.maxZ(); z++) {
                        for (int x = box.minX(); x <= box.maxX(); x++) {
                            this.visit(world, queue, x, y, z);
                        }
                    }
                }
            } else {
                this.visit(world, queue, box.eyeX(), box.eyeY(), box.eyeZ());
                final ArrayDeque<int[]> seeds = new ArrayDeque<>(queue);
                while (!queue.isEmpty()) {
                    final int[] cell = queue.poll();
                    for (final int[] step : DIRECTIONS) {
                        final int x = cell[0] + step[0];
                        final int y = cell[1] + step[1];
                        final int z = cell[2] + step[2];
                        if (inBox(box, x, y, z) && this.visit(world, queue, x, y, z)) {
                            seeds.add(new int[]{x, y, z});
                        }
                    }
                }
                queue.addAll(seeds);
            }
            while (!queue.isEmpty()) {
                final int[] cell = queue.poll();
                for (final int[] step : DIRECTIONS) {
                    if (mayStep(cell[0], step[0], box.minX(), box.maxX())
                        && mayStep(cell[1], step[1], box.minY(), box.maxY())
                        && mayStep(cell[2], step[2], box.minZ(), box.maxZ())) {
                        this.visit(world, queue, cell[0] + step[0], cell[1] + step[1], cell[2] + step[2]);
                    }
                }
            }
        }

        private static boolean mayStep(final int from, final int step, final int min, final int max) {
            return step == 0 || (step > 0 ? from >= min : from <= max);
        }

        private int index(final int x, final int y, final int z) {
            final int dx = x - this.minX;
            final int dy = y - this.minY;
            final int dz = z - this.minZ;
            return dx < 0 || dy < 0 || dz < 0 || dx >= this.sizeX || dy >= this.sizeY || dz >= this.sizeZ ? -1 : (dy * this.sizeZ + dz) * this.sizeX + dx;
        }

        private boolean visit(final TestWorld world, final ArrayDeque<int[]> queue, final int x, final int y, final int z) {
            final int index = this.index(x, y, z);
            if (index < 0 || this.reached[index] || world.isOpaque(x, y, z)) {
                return false;
            }
            this.reached[index] = true;
            queue.add(new int[]{x, y, z});
            return true;
        }

        private boolean isReached(final int x, final int y, final int z) {
            final int index = this.index(x, y, z);
            return index >= 0 && this.reached[index];
        }

        boolean isVisible(final int x, final int y, final int z) {
            boolean visible = this.isReached(x, y, z);
            for (final int[] step : DIRECTIONS) {
                visible |= this.isReached(x + step[0], y + step[1], z + step[2]);
            }
            return visible;
        }
    }

    static boolean inBox(final EyeBox box, final int x, final int y, final int z) {
        return x >= box.minX() && x <= box.maxX() && y >= box.minY() && y <= box.maxY() && z >= box.minZ() && z <= box.maxZ();
    }

    static EyeBox boxAround(final int x, final int y, final int z, final int margin) {
        return new EyeBox(x, y, z, x - margin, y - margin, z - margin, x + margin, y + margin, z + margin);
    }

    private static EyeBox randomBox(final Random random, final int x, final int y, final int z) {
        final int margin = random.nextInt(6);
        final int stretch = random.nextInt(4) == 0 ? 20 : 1;
        return new EyeBox(x, y, z,
            x - margin - random.nextInt(stretch), y - margin - random.nextInt(stretch), z - margin - random.nextInt(stretch),
            x + margin + random.nextInt(stretch), y + margin + random.nextInt(stretch), z + margin + random.nextInt(stretch));
    }

    private static VisibleSet compute(final TestWorld world, final EyeBox box, final int radius) {
        return VisibilitySweep.compute(world, box, radius, world.minSectionY, world.maxSectionY());
    }

    private static void assertMatchesReference(final TestWorld world, final EyeBox box, final int radius, final String name) {
        final VisibleSet actual = compute(world, box, radius);
        final Reference expected = new Reference(world, box, radius);
        assertEquals(expected.minX >> 4, actual.minSectionX(), name);
        assertEquals(expected.minZ >> 4, actual.minSectionZ(), name);
        assertEquals((expected.minX + expected.sizeX >> 4) - 1, actual.maxSectionX(), name);
        assertEquals((expected.minZ + expected.sizeZ >> 4) - 1, actual.maxSectionZ(), name);
        assertEquals(world.minSectionY, actual.minSectionY(), name);
        assertEquals(world.maxSectionY(), actual.maxSectionY(), name);
        for (int y = world.minY(); y <= world.maxY(); y++) {
            for (int z = expected.minZ; z < expected.minZ + expected.sizeZ; z++) {
                for (int x = expected.minX; x < expected.minX + expected.sizeX; x++) {
                    if (expected.isVisible(x, y, z) != actual.contains(x, y, z)) {
                        fail(name + ": cell " + x + " " + y + " " + z + " should be " + expected.isVisible(x, y, z) + ", " + box + ", radius " + radius);
                    }
                }
            }
        }
    }

    @Test
    void matchesCellByCellReference() {
        final Random random = new Random(7);
        for (int round = 0; round < 260; round++) {
            // Mostly small windows; radius 2 and up spans more than one long per row.
            final int radius = round % 20 == 0 ? 4 : random.nextInt(4);
            final int centerX = random.nextInt(9) - 4;
            final int centerZ = random.nextInt(9) - 4;
            final TestWorld world = TestWorld.random(random, centerX, centerZ, radius, random.nextInt(5) - 3, 1 + random.nextInt(2));
            final int eyeX = (centerX << 4) + random.nextInt(16);
            final int eyeZ = (centerZ << 4) + random.nextInt(16);
            final int eyeY = switch (random.nextInt(6)) {
                case 0 -> world.maxY() + random.nextInt(30);
                case 1 -> world.minY() - random.nextInt(30);
                default -> world.minY() + random.nextInt(world.sizeY << 4);
            };
            if (random.nextInt(4) != 0) {
                world.set(eyeX, eyeY, eyeZ, false);
            }
            assertMatchesReference(world, randomBox(random, eyeX, eyeY, eyeZ), radius, "round " + round);
        }
    }

    /** Long winding open runs, which need many passes inside the box's ranges. */
    @Test
    void matchesReferenceInMazes() {
        final Random random = new Random(8);
        for (int round = 0; round < 40; round++) {
            final TestWorld world = new TestWorld(-3, 0, -3, 5, 2, 5);
            world.fillAll();
            int x = -8;
            int y = 16;
            int z = -8;
            world.set(x, y, z, false);
            for (int i = 0; i < 700; i++) {
                final int[] step = DIRECTIONS[random.nextInt(6)];
                for (int length = 1 + random.nextInt(4); length > 0; length--) {
                    x = Math.clamp(x + step[0], -48, 31);
                    y = Math.clamp(y + step[1], 0, 31);
                    z = Math.clamp(z + step[2], -48, 31);
                    world.set(x, y, z, false);
                }
            }
            assertMatchesReference(world, boxAround(-8, 16, -8, 3 + random.nextInt(12)), 2, "maze " + round);
        }
    }

    /**
     * Walks exact lines with integer arithmetic. The eye is at a multiple of 1/1024 anywhere in the open box cells that
     * are connected to the eye cell, not only in the eye cell itself.
     */
    @Test
    void containsEverythingOnStraightLines() {
        final Random random = new Random(9);
        int blocked = 0;
        for (int round = 0; round < 60; round++) {
            final int radius = 1 + random.nextInt(3);
            final TestWorld world = TestWorld.random(random, -1, 0, radius, -1, 2);
            final int eyeX = -16 + random.nextInt(16);
            final int eyeY = random.nextInt(5) == 0 ? 16 + random.nextInt(10) : -16 + random.nextInt(32);
            final int eyeZ = random.nextInt(16);
            world.fill(eyeX - 1, eyeY - 1, eyeZ - 1, eyeX + 1, eyeY + 1, eyeZ + 1, false);
            final EyeBox box = randomBox(random, eyeX, eyeY, eyeZ);
            final VisibleSet visible = compute(world, box, radius);
            // The eye may be in any box cell the eye cell is connected to inside the box.
            final Reference connected = new Reference(world, box, radius);
            for (int line = 0; line < 1500; line++) {
                final int x = box.minX() + random.nextInt(box.maxX() - box.minX() + 1);
                final int y = box.minY() + random.nextInt(box.maxY() - box.minY() + 1);
                final int z = box.minZ() + random.nextInt(box.maxZ() - box.minZ() + 1);
                if (connected.isReached(x, y, z) && walkLine(world, visible, random, x, y, z)) {
                    blocked++;
                }
            }
        }
        assertTrue(blocked > 10_000, "only " + blocked + " lines hit something");
    }

    private static boolean walkLine(final TestWorld world, final VisibleSet visible, final Random random, final int startX, final int startY, final int startZ) {
        final int[] cell = {startX, startY, startZ};
        final long[] direction = new long[3];
        final long[] offset = new long[3];
        for (int axis = 0; axis < 3; axis++) {
            offset[axis] = 1 + random.nextInt(1023);
            direction[axis] = random.nextInt(8) == 0 ? 0 : random.nextInt(20001) - 10000;
        }
        // Distance to the next cell border on each axis in 1/1024 blocks, always positive.
        final long[] distance = new long[3];
        for (int axis = 0; axis < 3; axis++) {
            distance[axis] = direction[axis] > 0 ? 1024 - offset[axis] : offset[axis];
        }
        for (int steps = 0; steps < 400; steps++) {
            if (cell[0] >> 4 < visible.minSectionX() || cell[0] >> 4 > visible.maxSectionX()
                || cell[2] >> 4 < visible.minSectionZ() || cell[2] >> 4 > visible.maxSectionZ()) {
                return false;
            }
            if (cell[1] >= world.minY() && cell[1] <= world.maxY()) {
                assertTrue(visible.contains(cell[0], cell[1], cell[2]), "cell on a line is not visible");
            }
            if (world.isOpaque(cell[0], cell[1], cell[2])) {
                return true;
            }
            int nearest = -1;
            boolean tie = false;
            for (int axis = 0; axis < 3; axis++) {
                if (direction[axis] == 0) {
                    continue;
                }
                final long difference = nearest < 0 ? -1
                    : distance[axis] * Math.abs(direction[nearest]) - distance[nearest] * Math.abs(direction[axis]);
                if (difference < 0) {
                    nearest = axis;
                    tie = false;
                } else if (difference == 0) {
                    tie = true;
                }
            }
            if (nearest < 0 || tie) {
                // A line through an edge enters no cell beside it, so it is not followed further.
                return false;
            }
            cell[nearest] += Long.signum(direction[nearest]);
            distance[nearest] += 1024;
        }
        return false;
    }

    @Test
    void sealedRoomShowsOnceOpened() {
        final TestWorld world = new TestWorld(-3, -4, -3, 7, 8, 7);
        world.fill(-48, -64, -48, 63, 20, 63, true);
        world.fill(4, 5, 4, 10, 9, 10, false);
        final EyeBox box = boxAround(7, 23, 7, 2);
        VisibleSet visible = compute(world, box, 3);
        assertTrue(visible.contains(7, 20, 7));
        assertFalse(visible.contains(7, 19, 7));
        for (int y = 4; y <= 10; y++) {
            for (int z = 3; z <= 11; z++) {
                for (int x = 3; x <= 11; x++) {
                    assertFalse(visible.contains(x, y, z));
                }
            }
        }
        world.fill(7, 11, 7, 7, 20, 7, false);
        visible = compute(world, box, 3);
        assertTrue(visible.contains(7, 10, 7), "the block left in the shaft");
        assertFalse(visible.contains(7, 9, 7));
        world.set(7, 10, 7, false);
        visible = compute(world, box, 3);
        assertTrue(visible.contains(7, 9, 7));
        assertTrue(visible.contains(7, 4, 7), "the floor");
    }

    @Test
    void eyeFarOutsideTheBuildHeightSeesTerrain() {
        final TestWorld world = new TestWorld(-2, -4, -2, 5, 24, 5);
        world.fill(-32, -64, -32, 47, 60, 47, true);
        for (final int eyeY : new int[]{321, 400, 30_000_000}) {
            final VisibleSet visible = compute(world, boxAround(3, eyeY, 3, 4), 2);
            assertTrue(visible.contains(-32, 60, 47));
            assertTrue(visible.contains(3, 319, 3));
            assertFalse(visible.contains(3, 59, 3));
        }
        for (final int eyeY : new int[]{-66, -200, -30_000_000}) {
            final VisibleSet visible = compute(world, boxAround(3, eyeY, 3, 4), 2);
            assertTrue(visible.contains(-32, -64, 47));
            assertFalse(visible.contains(3, -63, 3));
            assertFalse(visible.contains(3, 60, 3));
        }
    }

    /** Open section layers above and below solid and cave layers, as in the sky and under a floating island. */
    @Test
    void matchesReferenceWithOpenSectionLayers() {
        final Random random = new Random(11);
        for (int round = 0; round < 60; round++) {
            final int radius = 1 + random.nextInt(2);
            final TestWorld world = TestWorld.random(random, 0, 0, radius, -2, 6);
            for (int sectionY = -2; sectionY <= 3; sectionY++) {
                if (random.nextInt(3) != 0) {
                    world.fill(world.minX(), sectionY << 4, world.minZ(), -world.minX() + 15, (sectionY << 4) + 15, -world.minZ() + 15, false);
                }
            }
            final int eyeX = random.nextInt(16);
            final int eyeY = world.minY() - 10 + random.nextInt(116);
            final int eyeZ = random.nextInt(16);
            assertMatchesReference(world, randomBox(random, eyeX, eyeY, eyeZ), radius, "round " + round);
        }
    }

    @Test
    void sharesEqualMasksWithThePreviousResult() {
        final Random random = new Random(12);
        for (int round = 0; round < 40; round++) {
            final TestWorld world = TestWorld.random(random, 0, 0, 3, -1, 3);
            final VisibleSet previous = compute(world, boxAround(5, 12, 5, 4), 2);
            final long[][] before = new long[75][];
            for (int i = 0; i < before.length; i++) {
                final long[] mask = previous.section(i % 5 - 2, i / 25 - 1, i / 5 % 5 - 2);
                before[i] = mask == null ? null : mask.clone();
            }
            world.fill(4, 6, 4, 7, 14, 7, round % 2 == 0);
            // Another window too, so that sections have to be looked up by position.
            final EyeBox box = boxAround(5 + round % 3 * 8, 12, 5, 4);
            final VisibleSet expected = compute(world, box, 2);
            final VisibleSet actual = VisibilitySweep.compute(world, box, 2, -1, 1, previous);
            for (int y = -1; y <= 1; y++) {
                for (int z = expected.minSectionZ(); z <= expected.maxSectionZ(); z++) {
                    for (int x = expected.minSectionX(); x <= expected.maxSectionX(); x++) {
                        final long[] mask = actual.section(x, y, z);
                        assertArrayEquals(expected.section(x, y, z), mask);
                        if (mask != null && Arrays.equals(mask, previous.section(x, y, z))) {
                            assertSame(previous.section(x, y, z), mask);
                        }
                    }
                }
            }
            for (int i = 0; i < before.length; i++) {
                assertArrayEquals(before[i], previous.section(i % 5 - 2, i / 25 - 1, i / 5 % 5 - 2), "a published mask was written to");
            }
        }
    }

    @Test
    void openWorldUsesSharedFullMasks() {
        final TestWorld world = new TestWorld(-1, 0, -1, 3, 2, 3);
        final VisibleSet visible = compute(world, boxAround(3, 8, 3, 4), 1);
        for (int y = 0; y < 2; y++) {
            for (int z = -1; z <= 1; z++) {
                for (int x = -1; x <= 1; x++) {
                    assertSame(SectionBits.FULL, visible.section(x, y, z));
                }
            }
        }
        assertNull(visible.section(2, 0, 0));
        assertNull(visible.section(0, -1, 0));
        assertNull(visible.section(0, 2, 0));
        assertFalse(visible.contains(0, -1, 0));
    }

    @Test
    void solidWorldShowsNothing() {
        final TestWorld world = new TestWorld(-1, 0, -1, 3, 2, 3);
        world.fillAll();
        final VisibleSet visible = compute(world, boxAround(3, 8, 3, 4), 1);
        for (int z = -1; z <= 1; z++) {
            for (int x = -1; x <= 1; x++) {
                assertNull(visible.section(x, 0, z));
                assertNull(visible.section(x, 1, z));
            }
        }
    }

    @Test
    void recoversAfterFailingSource() {
        final TestWorld world = TestWorld.random(new Random(10), 0, 0, 2, 0, 2);
        final EyeBox box = boxAround(5, 12, 5, 4);
        final int[] calls = {0};
        try {
            VisibilitySweep.compute((x, y, z) -> {
                if (++calls[0] > 30) {
                    throw new IllegalStateException();
                }
                return world.opaque(x, y, z);
            }, box, 2, 0, 1);
            fail("exception was lost");
        } catch (final IllegalStateException expected) {
            assertMatchesReference(world, box, 2, "after failure");
        }
    }
}
