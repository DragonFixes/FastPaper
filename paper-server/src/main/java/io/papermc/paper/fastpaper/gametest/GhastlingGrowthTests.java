package io.papermc.paper.fastpaper.gametest;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.animal.happyghast.HappyGhast;
import net.minecraft.world.entity.ai.control.FlyingMoveControl;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/** A ghastling whose growing timer runs out becomes a full happy ghast: size, AI, movement and harness slot. */
final class GhastlingGrowthTests {
    private GhastlingGrowthTests() {
    }

    /**
     * Stands on a pad above the test structure: inside it, the barriers leave an adult no destination with the one
     * block of clearance its move control asks for.
     */
    static void onGround(final GameTestHelper helper) {
        BlockPos.betweenClosed(0, 14, 0, 8, 14, 8).forEach(pos -> helper.setBlock(pos, Blocks.STONE));
        grow(helper, 15, 60);
    }

    static void inAir(final GameTestHelper helper) {
        grow(helper, 12, 60);
    }

    private static void grow(final GameTestHelper helper, final int y, final int ticksUntilAdult) {
        final HappyGhast ghast = helper.spawn(EntityTypes.HAPPY_GHAST, new BlockPos(4, y, 4));
        ghast.setPersistenceRequired();
        ghast.setAge(-ticksUntilAdult);
        helper.assertTrue(ghast.isBaby() && ghast.getBbWidth() < 1.0F, "starts as a ghastling");
        final Vec3[] grownAt = new Vec3[1];
        helper.runAfterDelay(ticksUntilAdult + 5, () -> {
            log(ghast, "grown");
            grownAt[0] = ghast.position();
            helper.assertTrue(!ghast.isBaby(), "still a baby, age " + ghast.getAge());
            helper.assertTrue(Math.abs(ghast.getBbWidth() - 4.0F) < 0.01F, "width " + ghast.getBbWidth());
            helper.assertTrue(Math.abs(ghast.getBoundingBox().getXsize() - 4.0) < 0.01, "box " + ghast.getBoundingBox());
            helper.assertTrue(ghast.canUseSlot(EquipmentSlot.BODY), "takes a harness");
            helper.assertTrue(!(ghast.getMoveControl() instanceof FlyingMoveControl), "has the adult move control");
            helper.assertTrue(ghast.getGoalSelector().getAvailableGoals().size() == 3, "goals " + ghast.getGoalSelector().getAvailableGoals().size());
        });
        helper.runAfterDelay(ticksUntilAdult + 200, () -> {
            log(ghast, "later");
            helper.assertTrue(ghast.isAlive(), "alive");
            helper.assertTrue(ghast.position().distanceTo(grownAt[0]) > 1.0, "flies around as an adult, moved " + ghast.position().distanceTo(grownAt[0]));
            ghast.discard();
            BlockPos.betweenClosed(0, 14, 0, 8, 14, 8).forEach(pos -> helper.setBlock(pos, Blocks.AIR));
            helper.succeed();
        });
    }

    /** A ghastling that grows up while climbing keeps none of the baby move control's steering input. */
    static void dropsBabySteering(final GameTestHelper helper) {
        final HappyGhast ghast = helper.spawn(EntityTypes.HAPPY_GHAST, new BlockPos(4, 12, 4));
        ghast.setPersistenceRequired();
        ghast.setAge(-10);
        final double targetY = ghast.getY() + 40.0;
        helper.onEachTick(() -> {
            if (ghast.isBaby()) {
                ghast.getMoveControl().setWantedPosition(ghast.getX(), targetY, ghast.getZ(), 1.0);
            }
        });
        helper.runAfterDelay(15, () -> {
            log(ghast, "climbing");
            helper.assertTrue(!ghast.isBaby(), "grown up");
            helper.assertTrue(ghast.yya == 0.0F, "vertical steering left over from the baby: " + ghast.yya);
            ghast.discard();
            helper.succeed();
        });
    }

    /** A watching client is told about the growth, and the grown ghast stays an adult across a save and load. */
    static void clientAndSave(final GameTestHelper helper) {
        final FastPaperFakePlayer watcher = FastPaperFakePlayer.join(helper, "Ghast", new BlockPos(1, 1, 1), false);
        final HappyGhast ghast = helper.spawn(EntityTypes.HAPPY_GHAST, new BlockPos(4, 12, 4));
        ghast.setPersistenceRequired();
        ghast.setAge(-40);
        helper.runAfterDelay(30, watcher::drainPackets);
        helper.runAfterDelay(50, () -> {
            try {
                final java.util.List<Object> values = new java.util.ArrayList<>();
                for (final net.minecraft.network.protocol.Packet<?> packet : watcher.drainPackets()) {
                    if (packet instanceof net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket data && data.id() == ghast.getId()) {
                        data.packedItems().forEach(v -> values.add(v.id() + "=" + v.value()));
                    }
                }
                log(ghast, "watched, data " + values);
                helper.assertTrue(!ghast.isBaby(), "grown up");
                helper.assertTrue(values.contains(babyDataId(ghast) + "=false"), "the client was not told, got " + values);
                final net.minecraft.world.level.storage.TagValueOutput out = net.minecraft.world.level.storage.TagValueOutput.createWithContext(net.minecraft.util.ProblemReporter.DISCARDING, helper.getLevel().registryAccess());
                ghast.saveWithoutId(out);
                final HappyGhast loaded = EntityTypes.HAPPY_GHAST.create(helper.getLevel(), net.minecraft.world.entity.EntitySpawnReason.LOAD);
                loaded.load(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING, helper.getLevel().registryAccess(), out.buildResult()));
                log(loaded, "loaded");
                helper.assertTrue(!loaded.isBaby() && Math.abs(loaded.getBbWidth() - 4.0F) < 0.01F, "loads as an adult");
            } finally {
                FastPaperFakePlayer.leaveAll(helper);
                ghast.discard();
            }
            helper.succeed();
        });
    }

    private static int babyDataId(final HappyGhast ghast) {
        try {
            final java.lang.reflect.Field field = net.minecraft.world.entity.AgeableMob.class.getDeclaredField("DATA_BABY_ID");
            field.setAccessible(true);
            return ((net.minecraft.network.syncher.EntityDataAccessor<?>) field.get(null)).id();
        } catch (final ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    private static void log(final HappyGhast g, final String when) {
        com.mojang.logging.LogUtils.getLogger().info("[ghastling] {} pos={} age={} w={} box={} motion={} noGravity={} still={} goals={} move={} health={} yya={}", when, g.position(), g.getAge(),
            g.getBbWidth(), g.getBoundingBox(), g.getDeltaMovement(), g.isNoGravity(), g.isOnStillTimeout(), g.getGoalSelector().getAvailableGoals().size(), g.getMoveControl().getClass().getSimpleName(), g.getHealth(), g.yya);
    }
}
