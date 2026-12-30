package io.papermc.paper.fastpaper.gametest;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.goal.MoveThroughVillageGoal;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * FastPaper - the fluid slope search (0119) and the village spot search (0120) against the code they replace.
 * <p>
 * Both run on fixtures in the flat world far away from the test grid (x = 8000, 8200 and 8500) and remove them again.
 */
final class FluidAndVillageSearchTests {
    private static final Logger LOG = LoggerFactory.getLogger("FastPaperGameTests");

    private FluidAndVillageSearchTests() {
    }

    private static final int FLUID_X = 8000;
    private static final int FLUID_Y = 100;
    private static final int FLUID_Z = 8000;
    private static final int FLUID_RADIUS = 7;
    private static final int LAYOUTS = 400;

    /**
     * Random layouts of walls, partial blocks, fluids and holes around one flowing block. {@code getSpread} must return
     * the same directions and fluids with the switch on and off, for water and lava.
     */
    static void fluidSlope(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final boolean previous = FlowingFluid.FASTPAPER_SLOPE_SEARCH;
        final BlockPos origin = new BlockPos(FLUID_X, FLUID_Y, FLUID_Z);
        final Random random = new Random(0xF10DL);
        final StringBuilder fail = new StringBuilder();
        int compared = 0;
        int partial = 0;
        long fastNanos = 0L;
        long originalNanos = 0L;
        try {
            for (int cx = (FLUID_X - 16) >> 4; cx <= (FLUID_X + 16) >> 4; cx++) {
                for (int cz = (FLUID_Z - 16) >> 4; cz <= (FLUID_Z + 16) >> 4; cz++) {
                    level.getChunk(cx, cz);
                }
            }
            final Method getSpread = FlowingFluid.class.getDeclaredMethod("getSpread", ServerLevel.class, BlockPos.class, BlockState.class);
            getSpread.setAccessible(true);
            for (int layout = 0; layout < LAYOUTS; layout++) {
                buildFluidLayout(level, origin, random, layout);
                for (final FlowingFluid fluid : new FlowingFluid[]{Fluids.FLOWING_WATER, Fluids.FLOWING_LAVA}) {
                    final BlockState state = fluid.getFlowing(6, false).createLegacyBlock();
                    level.setBlock(origin, state, 2 | 16);
                    Map<?, ?> fast = null;
                    Map<?, ?> original = null;
                    // Alternating order, so that neither side always runs on warm caches.
                    for (int pass = 0; pass < 4; pass++) {
                        final boolean on = ((pass + layout) & 1) == 0;
                        FlowingFluid.FASTPAPER_SLOPE_SEARCH = on;
                        final long start = System.nanoTime();
                        final Map<?, ?> result = (Map<?, ?>) getSpread.invoke(fluid, level, origin, state);
                        final long took = System.nanoTime() - start;
                        if (on) {
                            fast = result;
                            fastNanos += took;
                        } else {
                            original = result;
                            originalNanos += took;
                        }
                    }
                    compared++;
                    if (!original.isEmpty() && original.size() < 4) {
                        partial++;
                    }
                    if (!original.equals(fast)) {
                        fail.append("\nlayout ").append(layout).append(' ').append(fluid).append(": on ").append(fast).append(", off ").append(original);
                    }
                }
            }
        } catch (final ReflectiveOperationException e) {
            fail.append("\nexception: ").append(e);
        } finally {
            FlowingFluid.FASTPAPER_SLOPE_SEARCH = previous;
            clearFluidLayout(level, origin);
        }
        LOG.info("[FastPaperGameTests] fluid slope search: {} spreads compared, {} of them picked some directions only; on {} us, off {} us per spread",
            compared, partial, fastNanos / 2000.0 / compared, originalNanos / 2000.0 / compared);
        if (partial < 100) {
            fail.append("\nonly ").append(partial).append(" layouts made the fluid choose, the test proves too little");
        }
        finish(helper, fail);
    }

    private static void buildFluidLayout(final ServerLevel level, final BlockPos origin, final Random random, final int layout) {
        final int walls = layout % 5 * 10;       // percent
        final int holes = layout % 4;            // percent of blocks without floor; 0 = none
        for (int dx = -FLUID_RADIUS; dx <= FLUID_RADIUS; dx++) {
            for (int dz = -FLUID_RADIUS; dz <= FLUID_RADIUS; dz++) {
                final BlockPos pos = origin.offset(dx, 0, dz);
                level.setBlock(pos.below(2), Blocks.STONE.defaultBlockState(), 2 | 16);
                final boolean hole = random.nextInt(100) < holes * 2;
                level.setBlock(pos.below(), (hole ? Blocks.AIR : Blocks.STONE).defaultBlockState(), 2 | 16);
                level.setBlock(pos, random.nextInt(100) < walls ? obstacle(random) : Blocks.AIR.defaultBlockState(), 2 | 16);
            }
        }
    }

    /** Full, partial and one-sided blocks, so that some faces let the fluid through and others do not. */
    private static BlockState obstacle(final Random random) {
        final Direction facing = Direction.from2DDataValue(random.nextInt(4));
        return switch (random.nextInt(8)) {
            case 0 -> Blocks.OAK_STAIRS.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, facing);
            case 1 -> Blocks.STONE_SLAB.defaultBlockState();
            case 2 -> Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, facing).setValue(BlockStateProperties.OPEN, true);
            case 3 -> Blocks.WATER.defaultBlockState();
            case 4 -> Fluids.FLOWING_WATER.getFlowing(1 + random.nextInt(7), false).createLegacyBlock();
            case 5 -> Fluids.FLOWING_LAVA.getFlowing(1 + random.nextInt(7), false).createLegacyBlock();
            case 6 -> Blocks.OAK_FENCE.defaultBlockState();
            default -> Blocks.STONE.defaultBlockState();
        };
    }

    private static final int VILLAGE_X = 8200;
    private static final int VILLAGE_Z = 8200;
    private static final int HIGH_X = 8500;
    private static final int SEARCHES = 600;

    /**
     * A zombie at many places around occupied village beds, with solid blocks, water and lava between them. With the same
     * random seed both searches must pick the same spot and leave the mob's random at the same point.
     */
    static void villageSpot(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final boolean previous = MoveThroughVillageGoal.FASTPAPER_VILLAGE_CHECK_FIRST;
        final Random random = new Random(0x7111A6EL);
        final List<BlockPos> placed = new ArrayList<>();
        final StringBuilder fail = new StringBuilder();
        int found = 0;
        int nothing = 0;
        int movedUp = 0;
        Zombie zombie = null;
        try {
            for (int cx = (VILLAGE_X - 96) >> 4; cx <= (VILLAGE_X + 96) >> 4; cx++) {
                for (int cz = (VILLAGE_Z - 96) >> 4; cz <= (VILLAGE_Z + 96) >> 4; cz++) {
                    level.getChunk(cx, cz);
                }
            }
            final int ground = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, VILLAGE_X, VILLAGE_Z);
            for (int i = 0; i < 900; i++) {
                final BlockPos pos = new BlockPos(VILLAGE_X - 45 + random.nextInt(90), ground + random.nextInt(3), VILLAGE_Z - 45 + random.nextInt(90));
                final BlockState state = switch (random.nextInt(4)) {
                    case 0 -> Blocks.WATER.defaultBlockState();
                    case 1 -> Blocks.LAVA.defaultBlockState();
                    default -> Blocks.STONE.defaultBlockState();
                };
                level.setBlock(pos, state, 2 | 16);
                placed.add(pos);
            }
            final PoiManager poi = level.getPoiManager();
            for (int i = 0; i < 3; i++) {
                final BlockPos bed = new BlockPos(VILLAGE_X - 10 + i * 10, ground + 4, VILLAGE_Z - 6 + i * 6);
                level.setBlock(bed, Blocks.BED.pick(net.minecraft.world.item.DyeColor.RED).defaultBlockState().setValue(BlockStateProperties.BED_PART, net.minecraft.world.level.block.state.properties.BedPart.HEAD), 2 | 16);
                placed.add(bed);
                if (poi.take(type -> type.is(PoiTypes.HOME), (type, p) -> p.equals(bed), bed, 1).isEmpty()) {
                    fail.append("\nbed ").append(bed).append(" could not be claimed");
                }
            }

            // A bed above a block of stone two sections deep: a spot starts below the village and moves up into it.
            // It is far from the beds above, whose village would reach down there.
            for (int cx = (HIGH_X - 32) >> 4; cx <= (HIGH_X + 32) >> 4; cx++) {
                for (int cz = (VILLAGE_Z - 32) >> 4; cz <= (VILLAGE_Z + 32) >> 4; cz++) {
                    level.getChunk(cx, cz);
                }
            }
            final BlockPos highBed = new BlockPos(HIGH_X, -16, VILLAGE_Z);
            for (final BlockPos pos : BlockPos.betweenClosed(HIGH_X - 16, -45, VILLAGE_Z - 16, HIGH_X + 16, -26, VILLAGE_Z + 16)) {
                level.setBlock(pos, Blocks.STONE.defaultBlockState(), 2 | 16);
                placed.add(pos.immutable());
            }
            level.setBlock(highBed, Blocks.BED.pick(net.minecraft.world.item.DyeColor.RED).defaultBlockState().setValue(BlockStateProperties.BED_PART, net.minecraft.world.level.block.state.properties.BedPart.HEAD), 2 | 16);
            placed.add(highBed);
            if (poi.take(type -> type.is(PoiTypes.HOME), (type, p) -> p.equals(highBed), highBed, 1).isEmpty()) {
                fail.append("\nbed ").append(highBed).append(" could not be claimed");
            }

            zombie = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
            zombie.setOnGround(true);
            final MoveThroughVillageGoal goal = new MoveThroughVillageGoal(zombie, 1.0, false, 4, () -> false);
            final Method search = MoveThroughVillageGoal.class.getDeclaredMethod("fastpaper$findLandPos", ServerLevel.class, BlockPos.class);
            search.setAccessible(true);
            // The shared entity random ignores seeds, so the zombie gets one of its own.
            final java.lang.reflect.Field randomField = net.minecraft.world.entity.Entity.class.getDeclaredField("random");
            randomField.setAccessible(true);
            for (int i = 0; i < SEARCHES; i++) {
                final boolean below = i % 3 == 0;
                if (below) {
                    zombie.setPos(HIGH_X - 4 + random.nextInt(9) + 0.5, -38, VILLAGE_Z - 4 + random.nextInt(9) + 0.5);
                } else {
                    zombie.setPos(VILLAGE_X - 50 + random.nextInt(100) + 0.5, ground, VILLAGE_Z - 50 + random.nextInt(100) + 0.5);
                }
                final Vec3[] spots = new Vec3[2];
                final long[] next = new long[2];
                for (int side = 0; side < 2; side++) {
                    MoveThroughVillageGoal.FASTPAPER_VILLAGE_CHECK_FIRST = side == 0;
                    randomField.set(zombie, net.minecraft.util.RandomSource.create(0x5EEDL + i));
                    spots[side] = (Vec3) search.invoke(goal, level, zombie.blockPosition());
                    next[side] = zombie.getRandom().nextLong();
                }
                if (spots[1] == null) {
                    nothing++;
                } else {
                    found++;
                    movedUp += below ? 1 : 0;
                }
                if (!java.util.Objects.equals(spots[0], spots[1]) || next[0] != next[1]) {
                    fail.append("\nsearch ").append(i).append(" at ").append(zombie.blockPosition()).append(": on ").append(spots[0]).append(", off ").append(spots[1]);
                }
            }
        } catch (final ReflectiveOperationException e) {
            fail.append("\nexception: ").append(e);
        } finally {
            MoveThroughVillageGoal.FASTPAPER_VILLAGE_CHECK_FIRST = previous;
            for (final BlockPos pos : placed) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2 | 16);
            }
            if (zombie != null) {
                zombie.discard();
            }
        }
        LOG.info("[FastPaperGameTests] village spot search: {} searches found a spot, {} found none, {} moved up into the village", found, nothing, movedUp);
        if (found < 50 || nothing < 50 || movedUp < 20) {
            fail.append("\nfound ").append(found).append(", none ").append(nothing).append(", moved up ").append(movedUp).append(": the test needs all of these");
        }
        finish(helper, fail);
    }

    private static final int BENCH_ROUNDS = 12;
    private static final int BENCH_WARMUP_ROUNDS = 4;

    /** Median time of one search with each switch on and off, in alternating rounds after a warm-up. Never fails. */
    static void bench(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final boolean previousSlope = FlowingFluid.FASTPAPER_SLOPE_SEARCH;
        final boolean previousVillage = MoveThroughVillageGoal.FASTPAPER_VILLAGE_CHECK_FIRST;
        final BlockPos origin = new BlockPos(FLUID_X, FLUID_Y, FLUID_Z);
        final BlockState water = Fluids.FLOWING_WATER.getFlowing(6, false).createLegacyBlock();
        final StringBuilder fail = new StringBuilder();
        try {
            final Method getSpread = FlowingFluid.class.getDeclaredMethod("getSpread", ServerLevel.class, BlockPos.class, BlockState.class);
            getSpread.setAccessible(true);
            for (final int layout : new int[]{0, 5, 1, 3, 12}) { // open floor twice as a control, then holes and walls
                buildFluidLayout(level, origin, new Random(0xBE7CL + layout), layout);
                level.setBlock(origin, water, 2 | 16);
                report("fluid spread, layout " + layout + " (" + layout % 5 * 10 + "% walls, " + layout % 4 * 2 + "% holes)", on -> {
                    FlowingFluid.FASTPAPER_SLOPE_SEARCH = on;
                    for (int i = 0; i < 4000; i++) {
                        getSpread.invoke(Fluids.FLOWING_WATER, level, origin, water);
                    }
                    return 4000;
                });
            }
            clearFluidLayout(level, origin);

            final Zombie zombie = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
            zombie.setOnGround(true);
            final java.lang.reflect.Field randomField = net.minecraft.world.entity.Entity.class.getDeclaredField("random");
            randomField.setAccessible(true);
            final MoveThroughVillageGoal goal = new MoveThroughVillageGoal(zombie, 1.0, false, 4, () -> false);
            final Method search = MoveThroughVillageGoal.class.getDeclaredMethod("fastpaper$findLandPos", ServerLevel.class, BlockPos.class);
            search.setAccessible(true);
            final int ground = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, VILLAGE_X, VILLAGE_Z);
            level.getChunk(VILLAGE_X >> 4, VILLAGE_Z >> 4);
            zombie.setPos(VILLAGE_X + 0.5, ground, VILLAGE_Z + 0.5);
            for (int cx = (VILLAGE_X - 32) >> 4; cx <= (VILLAGE_X + 32) >> 4; cx++) {
                for (int cz = (VILLAGE_Z - 32) >> 4; cz <= (VILLAGE_Z + 32) >> 4; cz++) {
                    level.getChunk(cx, cz);
                }
            }
            report("village spot, no village within reach", on -> {
                MoveThroughVillageGoal.FASTPAPER_VILLAGE_CHECK_FIRST = on;
                randomField.set(zombie, net.minecraft.util.RandomSource.create(0xBE7CL));
                for (int i = 0; i < 4000; i++) {
                    search.invoke(goal, level, zombie.blockPosition());
                }
                return 4000;
            });
        } catch (final ReflectiveOperationException e) {
            fail.append("\nexception: ").append(e);
        } finally {
            FlowingFluid.FASTPAPER_SLOPE_SEARCH = previousSlope;
            MoveThroughVillageGoal.FASTPAPER_VILLAGE_CHECK_FIRST = previousVillage;
            clearFluidLayout(level, origin);
        }
        finish(helper, fail);
    }

    private interface BenchRound {
        int run(boolean on) throws ReflectiveOperationException;
    }

    private static void report(final String what, final BenchRound round) throws ReflectiveOperationException {
        final double[][] micros = new double[2][BENCH_ROUNDS - BENCH_WARMUP_ROUNDS];
        for (int i = 0; i < BENCH_ROUNDS; i++) {
            for (int side = 0; side < 2; side++) {
                final boolean on = (side + i & 1) == 0;
                final long start = System.nanoTime();
                final int operations = round.run(on);
                final double took = (System.nanoTime() - start) / 1000.0 / operations;
                if (i >= BENCH_WARMUP_ROUNDS) {
                    micros[on ? 0 : 1][i - BENCH_WARMUP_ROUNDS] = took;
                }
            }
        }
        java.util.Arrays.sort(micros[0]);
        java.util.Arrays.sort(micros[1]);
        final int middle = micros[0].length / 2;
        LOG.info("[FastPaperGameTests] BENCH {}: on {} us, off {} us, {}x", what, String.format("%.2f", micros[0][middle]),
            String.format("%.2f", micros[1][middle]), String.format("%.2f", micros[1][middle] / micros[0][middle]));
    }

    private static void clearFluidLayout(final ServerLevel level, final BlockPos origin) {
        for (final BlockPos pos : BlockPos.betweenClosed(origin.offset(-FLUID_RADIUS, -2, -FLUID_RADIUS), origin.offset(FLUID_RADIUS, 0, FLUID_RADIUS))) {
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2 | 16);
        }
    }

    private static void finish(final GameTestHelper helper, final StringBuilder fail) {
        if (fail.isEmpty()) {
            helper.succeed();
        } else {
            helper.fail(Component.literal(fail.length() > 2000 ? fail.substring(0, 2000) : fail.toString()));
        }
    }
}
