package io.papermc.paper.fastpaper.gametest;

import io.papermc.paper.fastpaper.async.FastPaperAsync;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.minecart.MinecartHopper;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.ComposterBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.ComparatorBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.Vec3;

/**
 * Hoppers that go to sleep must act on the same tick as hoppers that never do.
 * <p>
 * Each test writes down what the containers hold whenever that changes ({@code tick=state}) and compares the result
 * with the trace of a server with {@code performance.sleeping-block-entity} off
 * ({@code -PgameTestSleepingBlockEntity=false}), so both settings have to produce exactly the same ticks.
 */
public final class HopperSleepTests {

    private HopperSleepTests() {
    }

    private static void trace(final GameTestHelper helper, final int ticks, final IntConsumer actions, final Supplier<String> state, final String expected) {
        final StringBuilder trace = new StringBuilder();
        final String[] last = {""};
        final int[] tick = {0};
        // One runnable per tick: the order of several runnables on the same tick is not defined.
        helper.onEachTick(() -> {
            final int now = tick[0]++;
            if (now > ticks) {
                return;
            }
            final String current = state.get();
            if (!current.equals(last[0])) {
                last[0] = current;
                trace.append(trace.isEmpty() ? "" : " ").append(now).append('=').append(current);
            }
            if (now == ticks) {
                helper.assertTrue(expected.contentEquals(trace), "expected trace\n" + expected + "\nbut got\n" + trace);
                helper.succeed();
                return;
            }
            actions.accept(now);
        });
    }

    private static Container container(final GameTestHelper helper, final BlockPos pos) {
        return (Container) helper.getLevel().getBlockEntity(helper.absolutePos(pos));
    }

    private static int count(final Container container, final Item item) {
        int count = 0;
        for (int i = 0; i < container.getContainerSize(); i++) {
            if (container.getItem(i).is(item)) {
                count += container.getItem(i).getCount();
            }
        }
        return count;
    }

    private static void fill(final Container container, final Item item) {
        for (int i = 0; i < container.getContainerSize(); i++) {
            container.setItem(i, new ItemStack(item, item.getDefaultMaxStackSize()));
        }
    }

    private static void hopper(final GameTestHelper helper, final BlockPos pos, final Direction facing) {
        helper.setBlock(pos, Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING, facing));
    }

    private static ItemEntity floatingItem(final GameTestHelper helper, final Item item, final BlockPos pos) {
        final ItemEntity entity = helper.spawnItem(item, new Vec3(pos.getX() + 0.5, pos.getY() + 0.2, pos.getZ() + 0.5));
        entity.setNoGravity(true);
        entity.setDeltaMovement(Vec3.ZERO);
        return entity;
    }

    // Chest above three hoppers in a row into a chest. The last two items go in after the chain has fallen asleep.
    static void chainTiming(final GameTestHelper helper) {
        final BlockPos source = new BlockPos(2, 2, 4);
        final BlockPos target = new BlockPos(5, 1, 4);
        helper.setBlock(target, Blocks.CHEST);
        for (int x = 4; x >= 2; x--) {
            hopper(helper, new BlockPos(x, 1, 4), Direction.EAST);
        }
        helper.setBlock(source, Blocks.CHEST);
        trace(helper, 160, tick -> {
            if (tick == 5) {
                container(helper, source).setItem(3, new ItemStack(Items.DIAMOND, 4));
            } else if (tick == 101) {
                container(helper, source).setItem(0, new ItemStack(Items.DIAMOND, 2));
            }
        }, () -> {
            final StringBuilder state = new StringBuilder().append(count(container(helper, source), Items.DIAMOND));
            for (int x = 2; x <= 5; x++) {
                state.append('/').append(count(container(helper, new BlockPos(x, 1, 4)), Items.DIAMOND));
            }
            return state.toString();
        }, CHAIN);
    }

    // The item above cannot enter the hopper until its stack becomes one that fits, and then grows in place.
    static void itemStackChanges(final GameTestHelper helper) {
        final BlockPos pos = new BlockPos(4, 1, 4);
        hopper(helper, pos, Direction.DOWN);
        final Container hopper = container(helper, pos);
        for (int i = 0; i < 4; i++) {
            hopper.setItem(i, new ItemStack(Items.STONE, 64));
        }
        hopper.setItem(4, new ItemStack(Items.DIRT, 60));
        final ItemEntity item = floatingItem(helper, Items.EMERALD, pos.above());
        trace(helper, 100, tick -> {
            if (tick == 30) {
                item.getItem().grow(3);
            } else if (tick == 41) {
                item.setItem(new ItemStack(Items.DIRT, 2));
            } else if (tick == 60) {
                floatingItem(helper, Items.DIRT, pos.above()).setItem(new ItemStack(Items.DIRT, 5));
            } else if (tick == 75) {
                hopper.setItem(4, ItemStack.EMPTY);
            }
        }, () -> {
            int waiting = 0;
            for (final ItemEntity entity : helper.getEntities(EntityTypes.ITEM)) {
                waiting += entity.getItem().getCount();
            }
            return count(hopper, Items.DIRT) + "/" + waiting;
        }, ITEM_CHANGES);
    }

    // An item reaches the empty source, and later a slot opens in the full target.
    static void containersChange(final GameTestHelper helper) {
        final BlockPos hopperPos = new BlockPos(4, 2, 4);
        hopper(helper, hopperPos, Direction.DOWN);
        helper.setBlock(hopperPos.above(), Blocks.BARREL);
        helper.setBlock(hopperPos.below(), Blocks.CHEST);
        final Container source = container(helper, hopperPos.above());
        final Container target = container(helper, hopperPos.below());
        fill(target, Items.STONE);
        trace(helper, 120, tick -> {
            if (tick == 33) {
                source.setItem(20, new ItemStack(Items.DIAMOND, 3));
            } else if (tick == 82) {
                target.setItem(13, ItemStack.EMPTY);
            }
        }, () -> count(source, Items.DIAMOND) + "/" + count(container(helper, hopperPos), Items.DIAMOND) + "/" + count(target, Items.DIAMOND), CONTAINERS_CHANGE);
    }

    // A powered hopper holds its items, starts when the power goes, and stops when it comes back.
    static void redstoneLock(final GameTestHelper helper) {
        final BlockPos hopperPos = new BlockPos(4, 2, 4);
        final BlockPos power = hopperPos.east();
        helper.setBlock(power, Blocks.REDSTONE_BLOCK);
        hopper(helper, hopperPos, Direction.DOWN);
        helper.setBlock(hopperPos.above(), Blocks.CHEST);
        helper.setBlock(hopperPos.below(), Blocks.CHEST);
        final Container source = container(helper, hopperPos.above());
        final Container hopper = container(helper, hopperPos);
        final Container target = container(helper, hopperPos.below());
        source.setItem(0, new ItemStack(Items.DIAMOND, 4));
        hopper.setItem(0, new ItemStack(Items.DIAMOND, 2));
        trace(helper, 120, tick -> {
            if (tick == 31 || tick == 70) {
                helper.setBlock(power, Blocks.AIR);
            } else if (tick == 45) {
                helper.setBlock(power, Blocks.REDSTONE_BLOCK);
            }
        }, () -> count(source, Items.DIAMOND) + "/" + count(hopper, Items.DIAMOND) + "/" + count(target, Items.DIAMOND), REDSTONE);
    }

    // Paper puts a hopper on cooldown when its target is full. Four hoppers get a free slot at different points of it.
    static void fullTargetCooldown(final GameTestHelper helper) {
        final int[] freedAt = {40, 42, 45, 47};
        final Container[] hoppers = new Container[4];
        final Container[] targets = new Container[4];
        for (int i = 0; i < 4; i++) {
            final BlockPos pos = new BlockPos(1 + i * 2, 2, 4);
            hopper(helper, pos, Direction.DOWN);
            helper.setBlock(pos.below(), Blocks.BARREL);
            hoppers[i] = container(helper, pos);
            targets[i] = container(helper, pos.below());
            // Slots differ from the diamonds, but none is full, so the hopper tries each time and fails.
            for (int slot = 0; slot < targets[i].getContainerSize(); slot++) {
                targets[i].setItem(slot, new ItemStack(Items.STONE, 63));
            }
            hoppers[i].setItem(2, new ItemStack(Items.DIAMOND, 2));
        }
        trace(helper, 80, tick -> {
            for (int i = 0; i < 4; i++) {
                if (tick == freedAt[i]) {
                    targets[i].setItem(5, ItemStack.EMPTY);
                }
            }
        }, () -> {
            final StringBuilder state = new StringBuilder();
            for (int i = 0; i < 4; i++) {
                state.append(i == 0 ? "" : ",").append(count(targets[i], Items.DIAMOND));
            }
            return state.toString();
        }, FULL_TARGET);
    }

    // Comparators read a single and a double chest while hoppers below pull unstackable items out of them.
    static void comparatorOutput(final GameTestHelper helper) {
        final BlockPos single = new BlockPos(4, 2, 2);
        final BlockPos left = new BlockPos(3, 2, 6);
        final BlockPos right = new BlockPos(4, 2, 6);
        final BlockState chest = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH);
        hopper(helper, single.below(), Direction.DOWN);
        hopper(helper, left.below(), Direction.DOWN);
        helper.setBlock(single, chest);
        helper.setBlock(left, chest.setValue(ChestBlock.TYPE, ChestType.LEFT));
        helper.setBlock(right, chest.setValue(ChestBlock.TYPE, ChestType.RIGHT));
        fill(container(helper, single), Items.DIAMOND_SWORD);
        fill(container(helper, left), Items.DIAMOND_SWORD);
        fill(container(helper, right), Items.DIAMOND_SWORD);
        for (final BlockPos pos : List.of(single, right)) {
            helper.setBlock(pos.east().below(), Blocks.STONE);
            helper.setBlock(pos.east(), Blocks.COMPARATOR.defaultBlockState().setValue(ComparatorBlock.FACING, Direction.WEST));
        }
        trace(helper, 140, tick -> {
            if (tick == 90) {
                container(helper, single.below()).clearContent();
                container(helper, left.below()).clearContent();
            } else if (tick == 105) {
                container(helper, right).clearContent();
            }
        }, () -> count(container(helper, single), Items.DIAMOND_SWORD) + ":" + signal(helper, single.east()) + "/"
            + count(container(helper, left), Items.DIAMOND_SWORD) + ":" + signal(helper, right.east()), COMPARATOR);
    }

    private static int signal(final GameTestHelper helper, final BlockPos pos) {
        return helper.getBlockEntity(pos, ComparatorBlockEntity.class).getOutputSignal();
    }

    // A hopper minecart arrives on the rail above a sleeping hopper, below a full chest.
    static void hopperMinecart(final GameTestHelper helper) {
        final BlockPos hopperPos = new BlockPos(4, 1, 4);
        final BlockPos target = hopperPos.east();
        final BlockPos source = hopperPos.above(2);
        helper.setBlock(target, Blocks.CHEST);
        hopper(helper, hopperPos, Direction.EAST);
        helper.setBlock(hopperPos.above(), Blocks.RAIL);
        helper.setBlock(source, Blocks.CHEST);
        container(helper, source).setItem(0, new ItemStack(Items.DIAMOND, 6));
        final MinecartHopper[] cart = {null};
        trace(helper, 110, tick -> {
            if (tick == 30) {
                cart[0] = helper.spawn(EntityTypes.HOPPER_MINECART, hopperPos.above());
            }
        }, () -> count(container(helper, source), Items.DIAMOND) + "/" + (cart[0] == null ? "-" : count(cart[0], Items.DIAMOND)) + "/"
            + count(container(helper, hopperPos), Items.DIAMOND) + "/" + count(container(helper, target), Items.DIAMOND), MINECART);
    }

    // A sleeping hopper's source and target become other blocks, with neighbour updates in one lane and without in the other.
    static void containersReplaced(final GameTestHelper helper) {
        final int[] flags = {
            Block.UPDATE_ALL | Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS,
            Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS
        };
        final BlockPos[] hoppers = {new BlockPos(2, 2, 4), new BlockPos(6, 2, 4)};
        for (final BlockPos pos : hoppers) {
            hopper(helper, pos, Direction.DOWN);
            helper.setBlock(pos.above(), Blocks.CHEST);
            helper.setBlock(pos.below(), Blocks.CHEST);
            fill(container(helper, pos.below()), Items.STONE);
            container(helper, pos).setItem(0, new ItemStack(Items.DIAMOND, 2));
        }
        trace(helper, 140, tick -> {
            for (int i = 0; i < 2; i++) {
                final BlockPos pos = hoppers[i];
                final BlockPos above = helper.absolutePos(pos.above());
                final BlockPos below = helper.absolutePos(pos.below());
                if (tick == 30) {
                    helper.getLevel().setBlock(below, Blocks.GLASS.defaultBlockState(), flags[i]);
                } else if (tick == 50) {
                    helper.getLevel().setBlock(below, Blocks.BARREL.defaultBlockState(), flags[i]);
                } else if (tick == 83) {
                    helper.getLevel().setBlock(above, Blocks.BARREL.defaultBlockState(), flags[i]);
                } else if (tick == 90) {
                    container(helper, pos.above()).setItem(1, new ItemStack(Items.EMERALD, 2));
                }
            }
        }, () -> {
            final StringBuilder state = new StringBuilder();
            for (final BlockPos pos : hoppers) {
                final Container target = container(helper, pos.below());
                state.append(state.isEmpty() ? "" : ",").append(count(container(helper, pos), Items.DIAMOND)).append('/')
                    .append(target == null ? "-" : count(target, Items.DIAMOND) + "/" + count(target, Items.EMERALD));
            }
            return state.toString();
        }, REPLACED);
    }

    // Mobs tick on other threads. What they change beside a sleeping hopper has to wake it as well.
    static void changedByEntityWorker(final GameTestHelper helper) {
        final BlockPos compostHopper = new BlockPos(2, 1, 2);
        final BlockPos composter = compostHopper.above();
        final BlockPos itemHopper = new BlockPos(6, 1, 6);
        hopper(helper, compostHopper, Direction.DOWN);
        helper.setBlock(composter, Blocks.COMPOSTER);
        hopper(helper, itemHopper, Direction.DOWN);
        final Container fullHopper = container(helper, itemHopper);
        fill(fullHopper, Items.STONE);
        fullHopper.setItem(4, new ItemStack(Items.DIRT, 1));
        final ItemEntity item = floatingItem(helper, Items.EMERALD, itemHopper.above());
        final List<Entity> mobs = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            final Mob mob = helper.spawn(EntityTypes.PIG, new BlockPos(4, 1, 4));
            mob.setNoAi(true);
            mobs.add(mob);
        }
        helper.runAfterDelay(40, () -> {
            final AtomicBoolean claimed = new AtomicBoolean();
            final AtomicBoolean done = new AtomicBoolean();
            final int minBefore = FastPaperAsync.minParallel;
            FastPaperAsync.minParallel = 1;
            try {
                FastPaperAsync.tickEntities(helper.getLevel(), mobs, mob -> {
                    if (FastPaperAsync.isWorker() && claimed.compareAndSet(false, true)) {
                        helper.getLevel().setBlockAndUpdate(helper.absolutePos(composter), Blocks.COMPOSTER.defaultBlockState().setValue(ComposterBlock.LEVEL, 8));
                        final boolean held = FastPaperAsync.lock();
                        try {
                            item.setItem(new ItemStack(Items.DIRT, 1));
                        } finally {
                            FastPaperAsync.unlock(held);
                        }
                        done.set(true);
                        return;
                    }
                    // The main thread helps with the list, so it leaves the change to a worker.
                    final long deadline = System.nanoTime() + 2_000_000_000L;
                    while (!done.get() && System.nanoTime() < deadline) {
                        Thread.onSpinWait();
                    }
                });
            } finally {
                FastPaperAsync.minParallel = minBefore;
            }
            mobs.forEach(Entity::discard);
            helper.assertTrue(done.get(), "no worker thread ran");
        });
        helper.runAfterDelay(60, () -> {
            helper.assertTrue(count(container(helper, compostHopper), Items.BONE_MEAL) == 1, "the hopper did not notice the composter a worker filled");
            helper.assertTrue(count(fullHopper, Items.DIRT) == 2, "the hopper did not notice the item a worker changed");
            helper.succeed();
        });
    }

    private static final String CHAIN = "0=0/0/0/0/0 6=3/1/0/0/0 14=2/1/1/0/0 21=2/1/0/1/0 22=1/1/1/1/0 28=1/1/1/0/1 29=1/1/0/1/1 30=0/1/1/1/1 "
        + "36=0/1/1/0/2 37=0/1/0/1/2 38=0/0/1/1/2 44=0/0/1/0/3 45=0/0/0/1/3 52=0/0/0/0/4 102=1/1/0/0/4 110=0/1/1/0/4 "
        + "117=0/1/0/1/4 118=0/0/1/1/4 124=0/0/1/0/5 125=0/0/0/1/5 132=0/0/0/0/6";
    private static final String ITEM_CHANGES = "0=60/1 31=60/4 42=62/0 61=64/3 76=3/0";
    private static final String CONTAINERS_CHANGE = "0=0/0/0 34=2/1/0 42=1/2/0 50=0/3/0 83=0/2/1 91=0/1/2 99=0/0/3";
    private static final String REDSTONE = "0=4/2/0 32=3/2/1 40=2/2/2 71=1/2/3 79=0/2/4 87=0/1/5 95=0/0/6";
    private static final String FULL_TARGET = "0=0,0,0,0 41=1,0,0,0 49=2,1,1,1 57=2,2,2,2";
    private static final String COMPARATOR = "0=27:0/27:0 1=26:0/27:0 3=26:14/27:14 9=25:14/27:14 11=25:13/27:14 17=24:13/27:14 25=23:13/27:14 "
        + "27=23:12/27:13 33=22:12/27:13 91=21:12/27:13 93=21:11/27:13 99=20:11/27:13 107=19:11/26:13 109=19:10/26:7 "
        + "115=18:10/25:7 123=17:10/24:7 125=17:9/24:7";
    private static final String MINECART = "0=6/-/0/0 31=5/0/1/0 32=4/1/1/0 33=3/2/1/0 34=2/3/1/0 35=1/4/1/0 36=0/5/1/0 39=0/4/1/1 47=0/3/1/2 55=0/2/1/3 "
        + "63=0/1/1/4 71=0/0/1/5 79=0/0/0/6";
    private static final String REPLACED = "0=2/0/0,2/0/0 31=2/-,2/- 51=1/1/0,1/1/0 59=0/2/0,0/2/0 99=0/2/1,0/2/1 107=0/2/2,0/2/2";
}
