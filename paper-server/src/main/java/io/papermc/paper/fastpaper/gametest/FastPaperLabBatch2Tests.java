package io.papermc.paper.fastpaper.gametest;

import java.lang.reflect.Field;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SpreadingSnowyBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * FastPaper lab batch 2 - two exact random-tick micro-costs.
 * <p>
 * Both tests check the behaviour with the new switch on and with it off (the switches are {@code volatile} for
 * exactly this reason), and compare the two arms where the answer has to be identical.
 * <p>
 * Everything is built in the flat world far away from the test grid, so no fixture is shared with another test: the
 * batch-1 and port stages sit at 2048 and 3210/3900/5000/7000, so this batch uses 6000 (spreading blocks) and
 * 6100/6101 (light reads). The fixtures are removed again at the end of the test.
 */
final class FastPaperLabBatch2Tests {
    private FastPaperLabBatch2Tests() {
    }

    private static final Logger LOG = LoggerFactory.getLogger("FastPaperGameTests");

    /** Ticks between placing a fixture and reading it: the light of a placed glowstone is queued with the update. */
    private static final int LIGHT_SETTLE_TICKS = 4;

    // ------------------------------------------------------------------ B2.1: resolve the base block once

    private static final int SPREAD_ON_X = 6000;
    private static final int SPREAD_OFF_X = 6040;
    private static final int SPREAD_Y = 100;
    private static final int SPREAD_Z = 6000;
    /** Ticks a bright fixture gets: 400 seeded ticks turn all four dirt neighbours into grass (as in leaf2). */
    private static final int BRIGHT_TICKS = 400;
    /** Ticks a fixture under a solid block gets: the first one already replaces it with the base block. */
    private static final int DARK_TICKS = 5;
    private static final long SPREAD_SEED = 0x5EEDL;

    /**
     * {@code fastpaper.spreadBaseBlockCache} (B2.1): {@code SpreadingSnowyBlock#randomTick} resolves its {@code baseBlock}
     * through {@code BuiltInRegistries.BLOCK} on every random tick, and that registry is frozen after bootstrap, so
     * the result can be remembered on the block instance.
     * <p>
     * Grass and mycelium, in a bright spot of a far-away flat area: with seeded random ticks every one of the four
     * dirt neighbours must turn into the spreading block, and the spreading block itself must stay. Without light
     * (a solid block above it) {@code canStayAlive} is false and the block must turn into dirt - the same
     * {@code baseBlock} resolution that the cache replaces is what decides both. The arm with the switch off runs on
     * a second, identical fixture with the same seed and must end in exactly the same block states, and the cache
     * must be used in the on arm and not in the off arm (counters on the class).
     */
    static void spreadBaseBlock(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final Boolean previous = setSwitch(SpreadingSnowyBlock.class, "FASTPAPER_SPREAD_BASE_BLOCK_CACHE", true);
        final boolean ported = previous != null;

        level.getChunk(SPREAD_ON_X >> 4, SPREAD_Z >> 4);
        level.getChunk(SPREAD_OFF_X >> 4, SPREAD_Z >> 4);
        clearSpreadFixture(level, SPREAD_ON_X, SPREAD_Z);
        clearSpreadFixture(level, SPREAD_OFF_X, SPREAD_Z);
        buildSpreadFixture(level, SPREAD_ON_X, SPREAD_Z);
        buildSpreadFixture(level, SPREAD_OFF_X, SPREAD_Z);

        // wait for the light engine (off-thread) to light all four bright spots instead of a fixed delay: under load a fixed
        // 4 ticks was not always enough, and both arms then failed their own brightness precondition
        whenSettled(helper, 60, () -> {
            for (final int x : new int[]{SPREAD_ON_X, SPREAD_OFF_X}) {
                for (final int dz : new int[]{0, 10}) {
                    if (level.getMaxLocalRawBrightness(new BlockPos(x, SPREAD_Y, SPREAD_Z + dz).above()) < 9) {
                        return false;
                    }
                }
            }
            return true;
        }, () -> {
            final StringBuilder fail = new StringBuilder();
            try {
                setSwitch(SpreadingSnowyBlock.class, "FASTPAPER_SPREAD_BASE_BLOCK_CACHE", true);
                final long hitsBefore = counter(SpreadingSnowyBlock.class, "fastPaperSpreadBaseBlockHits");
                final String[] on = tickSpreadFixture(level, SPREAD_ON_X, SPREAD_Z, "switch on", fail);
                final long hitsOn = counter(SpreadingSnowyBlock.class, "fastPaperSpreadBaseBlockHits") - hitsBefore;

                setSwitch(SpreadingSnowyBlock.class, "FASTPAPER_SPREAD_BASE_BLOCK_CACHE", false);
                final long offBefore = counter(SpreadingSnowyBlock.class, "fastPaperSpreadBaseBlockHits");
                final String[] off = tickSpreadFixture(level, SPREAD_OFF_X, SPREAD_Z, "switch off", fail);
                final long hitsOff = counter(SpreadingSnowyBlock.class, "fastPaperSpreadBaseBlockHits") - offBefore;

                LOG.info("[FastPaperGameTests] lab2 spread base block: remembered base block used {} times on, {} times off{}",
                    hitsOn, hitsOff, ported ? "" : " (not ported)");

                if (ported) {
                    if (hitsOn <= 0) {
                        fail.append("\nthe switch-on arm never used the remembered base block");
                    }
                    if (hitsOff != 0) {
                        fail.append("\nthe switch-off arm used the remembered base block ").append(hitsOff)
                            .append(" times");
                    }
                }

                final int differing = firstDifference(on, off);
                if (differing >= 0) {
                    fail.append("\nthe two arms differ at fixture position ").append(differing)
                        .append(": switch on ").append(on[differing]).append(", off ").append(off[differing]);
                }
            } catch (final RuntimeException e) {
                fail.append("\nexception: ").append(e);
            } finally {
                clearSpreadFixture(level, SPREAD_ON_X, SPREAD_Z);
                clearSpreadFixture(level, SPREAD_OFF_X, SPREAD_Z);
                restoreSwitch(SpreadingSnowyBlock.class, "FASTPAPER_SPREAD_BASE_BLOCK_CACHE", previous);
            }
            finish(helper, "lab2 spread base block", fail);
        });
    }

    /**
     * One bright grass block and one bright mycelium block with four dirt neighbours and a glowstone two blocks away
     * (so the light check does not depend on the time of day), plus a grass and a mycelium block under a stone block.
     */
    /** Runs {@code then} on the first tick {@code ready} holds, or after {@code maxTicks} (the test's own checks then fail). */
    private static void whenSettled(final GameTestHelper helper, final int maxTicks, final java.util.function.BooleanSupplier ready,
                                    final Runnable then) {
        helper.runAfterDelay(1, () -> {
            if (ready.getAsBoolean() || maxTicks <= 1) {
                then.run();
            } else {
                whenSettled(helper, maxTicks - 1, ready, then);
            }
        });
    }

    private static void buildSpreadFixture(final ServerLevel level, final int x, final int z) {
        for (final int dz : new int[]{0, 10}) {
            final BlockPos centre = new BlockPos(x, SPREAD_Y, z + dz);
            level.setBlock(centre, (dz == 0 ? Blocks.GRASS_BLOCK : Blocks.MYCELIUM).defaultBlockState(), 3);
            for (final BlockPos neighbour : neighbours(centre)) {
                level.setBlock(neighbour, Blocks.DIRT.defaultBlockState(), 3);
            }
            level.setBlock(centre.offset(2, 0, 0), Blocks.GLOWSTONE.defaultBlockState(), 3);

            final BlockPos dark = new BlockPos(x + 6, SPREAD_Y, z + dz);
            level.setBlock(dark, (dz == 0 ? Blocks.GRASS_BLOCK : Blocks.MYCELIUM).defaultBlockState(), 3);
            level.setBlock(dark.above(), Blocks.STONE.defaultBlockState(), 3);
        }
    }

    /**
     * Ticks the fixture and returns the 12 states it consists of: the two bright centres, their eight neighbours and
     * the two blocks under a solid roof (which must have turned into dirt).
     */
    private static String[] tickSpreadFixture(final ServerLevel level, final int x, final int z,
                                              final String arm, final StringBuilder fail) {
        final String[] snapshot = new String[12];
        int slot = 0;
        for (final int dz : new int[]{0, 10}) {
            final BlockPos centre = new BlockPos(x, SPREAD_Y, z + dz);
            final String what = dz == 0 ? "grass" : "mycelium";

            if (level.getMaxLocalRawBrightness(centre.above()) < 9) {
                fail.append("\n").append(arm).append(": the bright ").append(what)
                    .append(" spot is not bright (light ").append(level.getMaxLocalRawBrightness(centre.above()))
                    .append(")");
            }

            final BlockState state = level.getBlockState(centre);
            final RandomSource random = RandomSource.create(SPREAD_SEED);
            for (int i = 0; i < BRIGHT_TICKS; i++) {
                state.randomTick(level, centre, random);
            }

            if (!level.getBlockState(centre).is(state.getBlock())) {
                fail.append("\n").append(arm).append(": the bright ").append(what).append(" block turned into ")
                    .append(level.getBlockState(centre));
            }
            snapshot[slot++] = level.getBlockState(centre).toString();
            for (final BlockPos neighbour : neighbours(centre)) {
                if (!level.getBlockState(neighbour).is(state.getBlock())) {
                    fail.append("\n").append(arm).append(": a dirt neighbour of the bright ").append(what)
                        .append(" block at ").append(neighbour).append(" is ")
                        .append(level.getBlockState(neighbour));
                }
                snapshot[slot++] = level.getBlockState(neighbour).toString();
            }

            final BlockPos dark = new BlockPos(x + 6, SPREAD_Y, z + dz);
            final BlockState darkState = level.getBlockState(dark);
            final RandomSource darkRandom = RandomSource.create(SPREAD_SEED);
            for (int i = 0; i < DARK_TICKS; i++) {
                darkState.randomTick(level, dark, darkRandom);
            }
            if (!level.getBlockState(dark).is(Blocks.DIRT)) {
                fail.append("\n").append(arm).append(": the ").append(what)
                    .append(" block under a solid block did not turn into dirt (")
                    .append(level.getBlockState(dark)).append(")");
            }
            snapshot[slot++] = level.getBlockState(dark).toString();
        }
        return snapshot;
    }

    private static BlockPos[] neighbours(final BlockPos pos) {
        return new BlockPos[]{pos.north(), pos.south(), pos.east(), pos.west()};
    }

    private static void clearSpreadFixture(final ServerLevel level, final int x, final int z) {
        for (int dx = 0; dx <= 7; dx++) {
            for (int dz = 0; dz <= 11; dz++) {
                for (int dy = 0; dy <= 1; dy++) {
                    level.setBlock(new BlockPos(x + dx, SPREAD_Y + dy, z + dz), Blocks.AIR.defaultBlockState(), 3);
                }
            }
        }
    }

    private static int firstDifference(final String[] a, final String[] b) {
        for (int i = 0; i < a.length; i++) {
            if (!a[i].equals(b[i])) {
                return i;
            }
        }
        return -1;
    }

    // ------------------------------------------------------------------ B2.2: light reads reuse the ticked chunk

    private static final int LIGHT_Y = 120;
    private static final int LIGHT_CHUNK_X = 6100;
    private static final int LIGHT_CHUNK_Z = 6100;
    /** Per section, a handful of positions tick per draw: 20000 draws miss a block with probability below e^-20. */
    private static final int LIGHT_TICK_SPEED = 20000;

    /**
     * {@code fastpaper.randomTickLightChunk} (B2.2): {@code SnowLayerBlock#randomTick} and {@code IceBlock#randomTick}
     * read {@code LightLayer.BLOCK} through StarLight, which looks the chunk up in the chunk map although
     * {@code ServerLevel#tickChunk} already holds it.
     * <p>
     * A snow layer and an ice block next to a glowstone (block light above the melting threshold) must melt while
     * the chunk is random-ticked, and the same blocks 14 blocks away and in the neighbouring chunk must not. The tick
     * goes through the production entry point, {@code ServerLevel#tickChunk(chunk, speed)} with a high speed, so the
     * remembered-chunk field has the same value it has during a real tick. Both arms (switch on, then off) must end
     * in exactly the same blocks, and the fast path is counted so the off arm is shown not to use it.
     */
    static void randomTickLight(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final Boolean previous = setSwitch(ServerLevel.class, "FASTPAPER_RANDOM_TICK_LIGHT_CHUNK", true);
        final boolean ported = previous != null;

        final ChunkPos a = new ChunkPos(LIGHT_CHUNK_X, LIGHT_CHUNK_Z);
        final ChunkPos b = new ChunkPos(LIGHT_CHUNK_X + 1, LIGHT_CHUNK_Z);
        final LevelChunk chunkA = level.getChunk(a.x(), a.z());
        final LevelChunk chunkB = level.getChunk(b.x(), b.z());
        final LightFixture fixture = new LightFixture(
            new BlockPos(a.getMinBlockX() + 1, LIGHT_Y, a.getMinBlockZ() + 8),
            new BlockPos(a.getMinBlockX() + 2, LIGHT_Y, a.getMinBlockZ() + 8),
            new BlockPos(a.getMinBlockX() + 2, LIGHT_Y, a.getMinBlockZ() + 11),
            new BlockPos(a.getMinBlockX() + 15, LIGHT_Y, a.getMinBlockZ() + 8),
            new BlockPos(a.getMinBlockX() + 15, LIGHT_Y, a.getMinBlockZ() + 11),
            new BlockPos(b.getMinBlockX() + 2, LIGHT_Y, b.getMinBlockZ() + 8),
            new BlockPos(b.getMinBlockX() + 2, LIGHT_Y, b.getMinBlockZ() + 11));

        clearLightFixture(level, a);
        clearLightFixture(level, b);
        placeLightFixture(level, fixture);

        helper.runAfterDelay(LIGHT_SETTLE_TICKS, () -> {
            final StringBuilder fail = new StringBuilder();
            try {
                setSwitch(ServerLevel.class, "FASTPAPER_RANDOM_TICK_LIGHT_CHUNK", true);
                final long hitsBefore = counter(ServerLevel.class, "fastPaperRandomTickLightChunkHits");
                runLightArm(level, chunkA, chunkB, fixture, "switch on", fail);
                final long hitsOn = counter(ServerLevel.class, "fastPaperRandomTickLightChunkHits") - hitsBefore;

                setSwitch(ServerLevel.class, "FASTPAPER_RANDOM_TICK_LIGHT_CHUNK", false);
                placeLightFixture(level, fixture);
                final long offBefore = counter(ServerLevel.class, "fastPaperRandomTickLightChunkHits");
                runLightArm(level, chunkA, chunkB, fixture, "switch off", fail);
                final long hitsOff = counter(ServerLevel.class, "fastPaperRandomTickLightChunkHits") - offBefore;

                LOG.info("[FastPaperGameTests] lab2 random tick light: remembered-chunk reads {} on, {} off{}",
                    hitsOn, hitsOff, ported ? "" : " (not ported)");

                if (ported) {
                    if (hitsOn <= 0) {
                        fail.append("\nthe switch-on arm never read the light of the chunk being ticked");
                    }
                    if (hitsOff != 0) {
                        fail.append("\nthe switch-off arm read the remembered chunk ").append(hitsOff).append(" times");
                    }
                }
            } catch (final RuntimeException e) {
                fail.append("\nexception: ").append(e);
            } finally {
                clearLightFixture(level, a);
                clearLightFixture(level, b);
                restoreSwitch(ServerLevel.class, "FASTPAPER_RANDOM_TICK_LIGHT_CHUNK", previous);
            }
            finish(helper, "lab2 random tick light", fail);
        });
    }

    private record LightFixture(BlockPos glow, BlockPos litSnow, BlockPos litIce, BlockPos darkSnow, BlockPos darkIce,
                                BlockPos otherSnow, BlockPos otherIce) {
    }

    private static void placeLightFixture(final ServerLevel level, final LightFixture fixture) {
        level.setBlock(fixture.glow(), Blocks.GLOWSTONE.defaultBlockState(), 3);
        level.setBlock(fixture.litSnow(), Blocks.SNOW.defaultBlockState(), 3);
        level.setBlock(fixture.litIce(), Blocks.ICE.defaultBlockState(), 3);
        level.setBlock(fixture.darkSnow(), Blocks.SNOW.defaultBlockState(), 3);
        level.setBlock(fixture.darkIce(), Blocks.ICE.defaultBlockState(), 3);
        level.setBlock(fixture.otherSnow(), Blocks.SNOW.defaultBlockState(), 3);
        level.setBlock(fixture.otherIce(), Blocks.ICE.defaultBlockState(), 3);
    }

    /**
     * Checks the light preconditions, random-ticks both chunks through {@code tickChunk}, and asserts that the two
     * lit blocks melted while the four dark blocks did not.
     */
    private static void runLightArm(final ServerLevel level, final LevelChunk chunkA, final LevelChunk chunkB,
                                    final LightFixture fixture, final String arm, final StringBuilder fail) {
        final int snowLight = level.getBrightness(LightLayer.BLOCK, fixture.litSnow());
        final BlockState ice = level.getBlockState(fixture.litIce());
        final int iceLight = level.getBrightness(LightLayer.BLOCK, fixture.litIce());
        boolean sound = true;
        if (snowLight <= 11) {
            fail.append("\n").append(arm).append(": the lit snow layer has block light ").append(snowLight);
            sound = false;
        }
        if (iceLight <= 11 - ice.getLightDampening()) {
            fail.append("\n").append(arm).append(": the lit ice has block light ").append(iceLight)
                .append(" (dampening ").append(ice.getLightDampening()).append(")");
            sound = false;
        }
        for (final BlockPos dark : new BlockPos[]{fixture.darkSnow(), fixture.darkIce(), fixture.otherSnow(),
            fixture.otherIce()}) {
            final int light = level.getBrightness(LightLayer.BLOCK, dark);
            // glowstone emits 15: 14 blocks away the light is still 1, so "dark" here means "at or below the
            // melting threshold", not "0"
            if (light > 11) {
                fail.append("\n").append(arm).append(": ").append(dark).append(" is supposed to be dark, light ")
                    .append(light);
                sound = false;
            }
        }
        if (!sound) {
            return;
        }

        level.tickChunk(chunkA, LIGHT_TICK_SPEED);
        level.tickChunk(chunkB, LIGHT_TICK_SPEED);

        if (!level.getBlockState(fixture.litSnow()).isAir()) {
            fail.append("\n").append(arm).append(": the lit snow layer did not melt (")
                .append(level.getBlockState(fixture.litSnow())).append(")");
        }
        if (!level.getBlockState(fixture.litIce()).is(Blocks.WATER)) {
            fail.append("\n").append(arm).append(": the lit ice did not melt into water (")
                .append(level.getBlockState(fixture.litIce())).append(")");
        }
        if (!level.getBlockState(fixture.darkSnow()).is(Blocks.SNOW)) {
            fail.append("\n").append(arm).append(": the snow layer 14 blocks from the glowstone melted (")
                .append(level.getBlockState(fixture.darkSnow())).append(")");
        }
        if (!level.getBlockState(fixture.darkIce()).is(Blocks.ICE)) {
            fail.append("\n").append(arm).append(": the ice 14 blocks from the glowstone melted (")
                .append(level.getBlockState(fixture.darkIce())).append(")");
        }
        if (!level.getBlockState(fixture.otherSnow()).is(Blocks.SNOW)) {
            fail.append("\n").append(arm).append(": the snow layer in the neighbouring chunk melted (")
                .append(level.getBlockState(fixture.otherSnow())).append(")");
        }
        if (!level.getBlockState(fixture.otherIce()).is(Blocks.ICE)) {
            fail.append("\n").append(arm).append(": the ice in the neighbouring chunk melted (")
                .append(level.getBlockState(fixture.otherIce())).append(")");
        }

        // the melt drops snowballs: do not leave item entities behind
        for (final ItemEntity item : level.getEntitiesOfClass(ItemEntity.class,
            new net.minecraft.world.phys.AABB(fixture.litSnow()).inflate(24.0))) {
            item.discard();
        }
    }

    private static void clearLightFixture(final ServerLevel level, final ChunkPos pos) {
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 8; dz <= 11; dz++) {
                level.setBlock(new BlockPos(pos.getMinBlockX() + dx, LIGHT_Y, pos.getMinBlockZ() + dz),
                    Blocks.AIR.defaultBlockState(), 3);
            }
        }
    }

    // ------------------------------------------------------------------ reflection helpers

    private static void finish(final GameTestHelper helper, final String label, final StringBuilder fail) {
        if (fail.length() > 0) {
            helper.fail(label + ":" + fail);
        } else {
            helper.succeed();
        }
    }

    /** Sets a static switch when the field exists; returns the previous value, or {@code null}. */
    private static Boolean setSwitch(final Class<?> owner, final String fieldName, final boolean value) {
        try {
            final Field field = owner.getDeclaredField(fieldName);
            field.setAccessible(true);
            final boolean previous = field.getBoolean(null);
            field.setBoolean(null, value);
            return previous;
        } catch (final ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private static void restoreSwitch(final Class<?> owner, final String fieldName, final Boolean previous) {
        if (previous != null) {
            setSwitch(owner, fieldName, previous);
        }
    }

    /** Reads a static long counter, or returns {@code -1} when the field does not exist yet. */
    private static long counter(final Class<?> owner, final String name) {
        try {
            final Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return field.getLong(null);
        } catch (final ReflectiveOperationException | RuntimeException e) {
            return -1L;
        }
    }
}