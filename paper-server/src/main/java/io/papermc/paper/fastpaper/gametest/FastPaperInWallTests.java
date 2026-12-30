package io.papermc.paper.fastpaper.gametest;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * FastPaper - all-air eye box early answer in {@code isInWall} ({@code fastpaper.inWallAirSkip}, patch 0250).
 * <p>
 * {@code isInWall} walks the block under the entity's eye box and asks whether it suffocates. With the switch on, when
 * every chunk section that box overlaps is loaded and holds only air the answer is false without walking anything, which
 * is what the walk could only have answered. The tests pin down:
 * <ul>
 *   <li>{@code eyeOnSectionBoundary}: the eye at y = boundary - 0.01, exactly the boundary and boundary + 0.01, with
 *       stone and with air at the eye block, and with stone only outside the eye box - {@code isInWall()} must be the
 *       same with the switch off and on, and equal to what the block under the eye does;</li>
 *   <li>{@code suffocationTakesDamage}: a mob in a 1-block gap between stone takes in-wall damage (the switch cannot
 *       change that: its eye section has stone), a mob in open air never does, again with the switch off and on.</li>
 * </ul>
 */
public final class FastPaperInWallTests {
    private static final Logger LOG = LoggerFactory.getLogger("FastPaperGameTests");
    private FastPaperInWallTests() {
    }

    /** A no-AI zombie whose eye is exactly at {@code eyeY}. */
    private static Zombie spawnWithEyeAt(final ServerLevel level, final double x, final double eyeY, final double z) {
        final Zombie zombie = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
        final double eyeHeight = zombie.getEyeHeight();
        zombie.snapTo(x, eyeY - eyeHeight, z, 0.0F, 0.0F);
        zombie.setNoAi(true);
        level.addFreshEntity(zombie);
        return zombie;
    }

    // ------------------------------------------------------------------ the eye on a section boundary

    static void eyeOnSectionBoundary(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final BlockPos base = helper.absolutePos(BlockPos.ZERO);
        // an absolute y that is a chunk-section boundary, two sections above the platform (never inside its floor)
        final int boundary = ((base.getY() >> 4) + 2) << 4;
        final double x = base.getX() + 2.5;
        final double z = base.getZ() + 2.5;

        // eye offset from the boundary, the material of the eye block, the material of the block below it (the box is
        // 1e-6 tall, so at most those two blocks are under it), and what isInWall must answer
        final double[] eyeOffsets = {-0.01, -0.01, 0.0, 0.0, 0.01, 0.01, -0.5, -0.5, 0.5, 0.5};
        final boolean[] stoneAtEye = {true, false, true, false, true, false, true, false, true, false};
        final boolean[] stoneBelow = {true, false, true, false, true, false, false, true, false, true};
        final boolean[] expected = {true, false, true, false, true, false, true, false, true, false};

        final Boolean previous = Entity.FASTPAPER_IN_WALL_AIR_SKIP;
        int bad = 0;
        int belowBoundary = 0;
        int atOrAboveBoundary = 0;
        try {
            for (int i = 0; i < eyeOffsets.length; i++) {
                final double eyeY = boundary + eyeOffsets[i];

                // the zombie first, because its eye lands on the near side of the boundary by a floating-point hair;
                // the blocks are then placed at the block the eye is really in
                final Zombie zombie = spawnWithEyeAt(level, x, eyeY, z);
                final BlockPos eyeBlock = BlockPos.containing(zombie.getEyePosition());
                final BlockPos belowBlock = eyeBlock.below();
                final BlockState before = level.getBlockState(eyeBlock);
                final BlockState belowBefore = level.getBlockState(belowBlock);

                level.setBlockAndUpdate(eyeBlock, stoneAtEye[i] ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState());
                level.setBlockAndUpdate(belowBlock, stoneBelow[i] ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState());
                try {
                    Entity.FASTPAPER_IN_WALL_AIR_SKIP = false;
                    final boolean off = zombie.isInWall();
                    Entity.FASTPAPER_IN_WALL_AIR_SKIP = true;
                    final boolean on = zombie.isInWall();
                    if (eyeBlock.getY() != boundary) {
                        belowBoundary++;
                    } else {
                        atOrAboveBoundary++;
                    }
                    LOG.info("[FastPaperGameTests] in_wall boundary eye={} eye block={} (section {}) stone at eye={} below={}: off={} on={} expected={}",
                        eyeY, eyeBlock.getY(), eyeBlock.getY() >> 4, stoneAtEye[i], stoneBelow[i], off, on, expected[i]);
                    if (off != on) {
                        bad++;
                        LOG.error("[FastPaperGameTests] in_wall boundary: switch off={} but switch on={} (stone at eye: {})",
                            off, on, stoneAtEye[i]);
                    }
                    if (off != expected[i]) {
                        bad++;
                        LOG.error("[FastPaperGameTests] in_wall boundary: stone at the eye block={} below={}, so isInWall should be {}",
                            stoneAtEye[i], stoneBelow[i], expected[i]);
                    }
                } finally {
                    zombie.discard();
                    level.setBlockAndUpdate(eyeBlock, before);
                    level.setBlockAndUpdate(belowBlock, belowBefore);
                }
            }

            LOG.info("[FastPaperGameTests] in_wall boundary: {} cases with the eye block below the boundary, {} at or above it",
                belowBoundary, atOrAboveBoundary);
            // the test only straddles the boundary if both sides were actually visited
            helper.assertTrue(belowBoundary > 0 && atOrAboveBoundary > 0,
                "the boundary was not straddled (" + belowBoundary + " below, " + atOrAboveBoundary + " at or above)");
            helper.assertTrue(bad == 0, bad + " boundary cases differed");
            helper.succeed();
        } finally {
            Entity.FASTPAPER_IN_WALL_AIR_SKIP = previous;
        }
    }

    // ------------------------------------------------------------------ in-wall damage

    private static final int TICKS = 41;
    // platform relative: floor y=1, the mob stands in the gap at y=2, the ceiling is y=3
    private static final BlockPos GAP_FLOOR = new BlockPos(3, 1, 3);
    private static final BlockPos GAP_CEILING = new BlockPos(3, 3, 3);
    private static final BlockPos GAP_MOB = new BlockPos(3, 2, 3);
    private static final BlockPos OPEN_MOB = new BlockPos(6, 1, 6);

    static void suffocationTakesDamage(final GameTestHelper helper) {
        final BlockPos base = helper.absolutePos(BlockPos.ZERO);
        final int boundary = ((base.getY() >> 4) + 2) << 4;
        final Boolean previous = Entity.FASTPAPER_IN_WALL_AIR_SKIP;
        helper.setBlock(GAP_FLOOR, Blocks.STONE);
        helper.setBlock(GAP_CEILING, Blocks.STONE);

        // the gap arm: the eye is inside the stone ceiling, so the early answer cannot fire; the damage must match
        Entity.FASTPAPER_IN_WALL_AIR_SKIP = false;
        final Zombie gapOff = helper.spawn(EntityTypes.ZOMBIE, GAP_MOB);
        gapOff.setNoAi(true);
        helper.runAfterDelay(TICKS, () -> {
            final float gapOffHealth = gapOff.getHealth();
            gapOff.discard();

            Entity.FASTPAPER_IN_WALL_AIR_SKIP = true;
            final Zombie gapOn = helper.spawn(EntityTypes.ZOMBIE, GAP_MOB);
            gapOn.setNoAi(true);
            helper.runAfterDelay(TICKS, () -> {
                final float gapOnHealth = gapOn.getHealth();
                gapOn.discard();

                // the open-air arm: isInWall must say false on every tick, which is what it would take to be hurt by
                // the wall damage at all (LivingEntity#baseTick hurts only when isInWall is true). Health is not used
                // here: with several structures' tests running side by side another test can hurt a mob, and that says
                // nothing about this switch.
                final int[] openAirBad = {0};
                Entity.FASTPAPER_IN_WALL_AIR_SKIP = false;
                final Zombie openOff = helper.spawn(EntityTypes.ZOMBIE, OPEN_MOB);
                openOff.setNoAi(true);
                checkOpenAir(helper, openOff, false, OPEN_AIR_SAMPLES, openAirBad, () -> {
                    final float openOffHealth = openOff.getHealth();

                    // and high above the platform, where the whole section around the eye holds only air: this is the
                    // case the early answer is for, so it is checked on its own (the platform's own section holds stone)
                    checkHighOpenAir(helper, false, boundary, openAirBad);
                    checkHighOpenAir(helper, true, boundary, openAirBad);

                    Entity.FASTPAPER_IN_WALL_AIR_SKIP = true;
                    final Zombie openOn = helper.spawn(EntityTypes.ZOMBIE, OPEN_MOB);
                    openOn.setNoAi(true);
                    checkOpenAir(helper, openOn, true, OPEN_AIR_SAMPLES, openAirBad, () -> {
                        final float openOnHealth = openOn.getHealth();
                        Entity.FASTPAPER_IN_WALL_AIR_SKIP = previous;
                        helper.setBlock(GAP_CEILING, Blocks.AIR);

                        LOG.info("[FastPaperGameTests] in_wall damage after {} ticks: gap off={} on={}; open air health off={} on={},"
                                + " {} of {} isInWall samples said true",
                            TICKS, gapOffHealth, gapOnHealth, openOffHealth, openOnHealth, openAirBad[0], 4 * OPEN_AIR_SAMPLES);

                        int bad = 0;
                        if (gapOffHealth != gapOnHealth) {
                            bad++;
                            LOG.error("[FastPaperGameTests] in_wall damage: the gap mob lost {} with the switch off and {} with it on",
                                20.0F - gapOffHealth, 20.0F - gapOnHealth);
                        }
                        if (!(gapOffHealth < 20.0F)) {
                            bad++;
                            LOG.error("[FastPaperGameTests] in_wall damage: the mob in the gap did not suffocate (health {})", gapOffHealth);
                        }
                        if (openAirBad[0] != 0) {
                            bad++;
                            LOG.error("[FastPaperGameTests] in_wall damage: isInWall said true {} times for a mob in open air",
                                openAirBad[0]);
                        }
                        if (bad == 0) {
                            helper.succeed();
                        } else {
                            helper.fail(bad + " in-wall damage checks failed");
                        }
                    });
                });
            });
        });
    }

    private static final int OPEN_AIR_SAMPLES = 10;

    /**
     * A zombie held four blocks above a section boundary: the section that holds its eye box is all air, so the early
     * answer is what decides. It is placed (and re-placed, so gravity cannot carry it out of the section) for each
     * sample, and {@code isInWall()} must say false every time.
     */
    private static void checkHighOpenAir(final GameTestHelper helper, final boolean skip, final int boundary, final int[] bad) {
        final ServerLevel level = helper.getLevel();
        final BlockPos base = helper.absolutePos(BlockPos.ZERO);
        final double x = base.getX() + 6.5;
        final double z = base.getZ() + 6.5;
        final double eyeY = boundary + 4;
        final Zombie zombie = spawnWithEyeAt(level, x, eyeY, z);
        final Boolean before = Entity.FASTPAPER_IN_WALL_AIR_SKIP;
        try {
            Entity.FASTPAPER_IN_WALL_AIR_SKIP = skip;
            for (int i = 0; i < OPEN_AIR_SAMPLES; i++) {
                zombie.snapTo(x, eyeY - zombie.getEyeHeight(), z, 0.0F, 0.0F);
                if (zombie.isInWall()) {
                    bad[0]++;
                }
            }
        } finally {
            Entity.FASTPAPER_IN_WALL_AIR_SKIP = before;
            zombie.discard();
        }
    }

    /** Samples {@code mob.isInWall()} every second tick, counts the trues, then discards the mob and runs {@code then}. */
    private static void checkOpenAir(
        final GameTestHelper helper, final Zombie mob, final boolean skip, final int left, final int[] bad, final Runnable then
    ) {
        if (left == 0) {
            mob.discard();
            then.run();
            return;
        }
        Entity.FASTPAPER_IN_WALL_AIR_SKIP = skip;
        if (mob.isInWall()) {
            bad[0]++;
        }
        helper.runAfterDelay(2, () -> checkOpenAir(helper, mob, skip, left - 1, bad, then));
    }
}
