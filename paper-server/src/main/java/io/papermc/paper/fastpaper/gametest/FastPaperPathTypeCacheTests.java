package io.papermc.paper.fastpaper.gametest;

import io.papermc.paper.fastpaper.entity.FastPaperPathfinding;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathTypeCache;
import org.jspecify.annotations.Nullable;

/**
 * FastPaper - the shared path-type cache under threads (async pathfinding 0051, parallel entity ticking 0045): a block
 * change that happens while another thread computes that position must not be lost.
 * <p>
 * The two calls involved are {@code PathTypeCache#getOrCompute(BlockGetter, BlockPos)} on a search thread (it reads
 * the block state, then writes the entry) and {@code invalidate(pos)} on the main thread, from
 * {@code ServerLevel#sendBlockUpdated} when the block changes. If the search read the block just before the change
 * and wrote its entry just after the invalidation, the old type would be a hit forever, for every later search,
 * synchronous ones included. These tests pin that interleaving exactly (the reader is held between reading the state
 * and writing the entry) and require the cache to answer from the current block afterwards. Found by an adversarial
 * review (pstack interrogate, seat 3) against the first version of 0051's cache, which lost the change.
 */
final class FastPaperPathTypeCacheTests {
    private FastPaperPathTypeCacheTests() {
    }

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("FastPaperGameTests");

    /** One position whose block state this object controls, with a latch to hold a reader inside the read. */
    private static final class ProbeGetter implements BlockGetter {
        private final AtomicReference<BlockState> state;
        private final AtomicBoolean armed = new AtomicBoolean();
        private final CountDownLatch read = new CountDownLatch(1);
        private final CountDownLatch go = new CountDownLatch(1);

        ProbeGetter(final BlockState initial) {
            this.state = new AtomicReference<>(initial);
        }

        @Override
        public @Nullable BlockEntity getBlockEntity(final BlockPos pos) {
            return null;
        }

        @Override
        public BlockState getBlockState(final BlockPos pos) {
            return this.state.get();
        }

        @Override
        public @Nullable BlockState getBlockStateIfLoaded(final BlockPos pos) {
            final BlockState seen = this.state.get(); // the block the search reads
            if (this.armed.compareAndSet(true, false)) {
                this.read.countDown(); // "I have read the old state, I am about to turn it into a cache entry"
                try {
                    this.go.await(10, TimeUnit.SECONDS); // the block change + invalidate happen now
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return seen;
        }

        @Override
        public @Nullable FluidState getFluidIfLoaded(final BlockPos pos) {
            return this.getBlockState(pos).getFluidState();
        }

        @Override
        public FluidState getFluidState(final BlockPos pos) {
            return this.getBlockState(pos).getFluidState();
        }

        @Override
        public int getHeight() {
            return 384;
        }

        @Override
        public int getMinY() {
            return -64;
        }
    }

    static void blockChangeDuringSearch(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        // a loaded chunk with an air block at a known position
        final BlockPos pos = helper.absolutePos(new BlockPos(6, 2, 6));
        helper.setBlock(new BlockPos(6, 2, 6), Blocks.AIR);
        final PathTypeCache cache = level.getPathTypeCache();
        final StringBuilder f = new StringBuilder();

        // control: single threaded (what vanilla does), the same three steps in the same order are not a lost update
        final ProbeGetter control = new ProbeGetter(Blocks.STONE.defaultBlockState());
        cache.invalidate(pos);
        final PathType stone = cache.getOrCompute(control, pos);
        control.state.set(Blocks.AIR.defaultBlockState()); // the block changes...
        cache.invalidate(pos); // ...and ServerLevel#sendBlockUpdated drops the entry
        final PathType afterSingleThreaded = cache.getOrCompute(control, pos);
        if (stone != PathType.BLOCKED || afterSingleThreaded != PathType.OPEN) {
            f.append("\n  control (single thread): stone ").append(stone).append(", after the change ").append(afterSingleThreaded)
                .append(" - the harness does not model the cache");
        }

        // the pooled search: it reads the stone, the main thread changes the block and invalidates, then it writes
        final ProbeGetter getter = new ProbeGetter(Blocks.STONE.defaultBlockState());
        final AtomicReference<PathType> pooled = new AtomicReference<>();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        boolean interleaved = false;
        try {
            cache.invalidate(pos);
            getter.armed.set(true);
            final Thread search = new Thread(() -> {
                try {
                    pooled.set(cache.getOrCompute(getter, pos));
                } catch (final Throwable t) {
                    failure.set(t);
                }
            }, "FastPaperTest pooled search");
            search.start();
            interleaved = getter.read.await(10, TimeUnit.SECONDS);
            getter.state.set(Blocks.AIR.defaultBlockState()); // the block is removed while the search runs
            cache.invalidate(pos); // sendBlockUpdated
            getter.go.countDown();
            search.join(10_000L);
            if (search.isAlive()) {
                f.append("\n  the pooled search did not finish");
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            f.append("\n  interrupted");
        }
        if (!interleaved) {
            f.append("\n  the harness could not hold the search inside its block read");
        }
        if (failure.get() != null) {
            f.append("\n  the pooled search threw ").append(failure.get());
        }

        // from now on the level's cache answers this position from the entry the search wrote
        final PathType levelCacheAfter = cache.getOrCompute(level, pos);
        final PathType fresh = new PathTypeCache().getOrCompute(level, pos); // what a search that reads the world now gets
        LOG.info("[FastPaperGameTests] path type cache: pooled search read {} and wrote {}, single-threaded control ended {}, level cache now says {} for the air block at {}, a fresh cache says {}",
            PathType.BLOCKED, pooled.get(), afterSingleThreaded, levelCacheAfter, pos.toShortString(), fresh);
        if (fresh != PathType.OPEN) {
            f.append("\n  the block at ").append(pos.toShortString()).append(" is not air after all: ").append(fresh);
        }
        if (levelCacheAfter != fresh) {
            f.append("\n  after a block change during a pooled search the shared cache answers ").append(levelCacheAfter)
                .append(" for ").append(pos.toShortString()).append(" while the block is air (a single-threaded search: ").append(fresh)
                .append("); every later search, synchronous ones included, reuses that entry");
        }
        helper.setBlock(new BlockPos(6, 2, 6), Blocks.AIR);
        cache.invalidate(pos); // leave nothing poisoned behind for the next test
        if (!f.isEmpty()) {
            helper.fail(Component.literal("path type cache lost a block change:" + f));
        } else {
            helper.succeed();
        }
    }

    /**
     * What a pooled search does while the block at {@code pos} changes: it reads {@code read}, is held there, the
     * main thread replaces the block with {@code now} and invalidates the entry, then the search writes what it
     * read. Returns null when the interleaving ran, else what went wrong.
     */
    private static @Nullable String poison(final PathTypeCache cache, final BlockPos pos, final BlockState read, final BlockState now) {
        final ProbeGetter getter = new ProbeGetter(read);
        final AtomicReference<PathType> written = new AtomicReference<>();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        try {
            cache.invalidate(pos);
            getter.armed.set(true);
            final Thread search = new Thread(() -> {
                try {
                    written.set(cache.getOrCompute(getter, pos));
                } catch (final Throwable t) {
                    failure.set(t);
                }
            }, "FastPaperTest pooled search");
            search.start();
            if (!getter.read.await(10, TimeUnit.SECONDS)) {
                return "the search never read the block";
            }
            getter.state.set(now);
            cache.invalidate(pos);
            getter.go.countDown();
            search.join(10_000L);
            if (search.isAlive()) {
                return "the search did not finish";
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        }
        if (failure.get() != null) {
            return "the search threw " + failure.get();
        }
        return written.get() == null ? "the search wrote nothing" : null;
    }

    private static String describe(final @Nullable Path path) {
        if (path == null) {
            return "none";
        }
        final StringBuilder b = new StringBuilder(path.getNodeCount() + " nodes" + (path.canReach() ? ", reaches" : ", does not reach"));
        if (path.getNodeCount() > 0) {
            final Node end = path.getEndNode();
            b.append(", ends ").append(end == null ? "?" : end.x + "," + end.y + "," + end.z);
        }
        return b.toString();
    }

    /** Same search result: the same nodes in the same order, not just the same node count. */
    private static boolean same(final @Nullable Path a, final @Nullable Path b) {
        if (a == null || b == null) {
            return a == b;
        }
        if (a.getNodeCount() != b.getNodeCount() || a.canReach() != b.canReach() || !a.getTarget().equals(b.getTarget())) {
            return false;
        }
        for (int i = 0; i < a.getNodeCount(); i++) {
            final Node x = a.getNode(i);
            final Node y = b.getNode(i);
            if (x.x != y.x || x.y != y.y || x.z != y.z || x.type != y.type || x.costMalus != y.costMalus) {
                return false;
            }
        }
        return true;
    }

    /** The first node index where the two paths differ, with both nodes. */
    private static String difference(final Path a, final Path b) {
        if (a.getNodeCount() != b.getNodeCount()) {
            return a.getNodeCount() + " nodes vs " + b.getNodeCount();
        }
        for (int i = 0; i < a.getNodeCount(); i++) {
            final Node x = a.getNode(i);
            final Node y = b.getNode(i);
            if (x.x != y.x || x.y != y.y || x.z != y.z || x.type != y.type || x.costMalus != y.costMalus) {
                return "node " + i + ": " + x.x + "," + x.y + "," + x.z + " " + x.type + " vs " + y.x + "," + y.y + "," + y.z + " " + y.type;
            }
        }
        return "same";
    }

    /**
     * The same lost update seen as gameplay: the block under one of the nodes of a path the search just returned is
     * still air, but the cache says it is solid - and the next search of the same target has to walk around it.
     */
    static void airGapBecomesAWall(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final PathTypeCache cache = level.getPathTypeCache();
        final StringBuilder f = new StringBuilder();
        final BlockPos target = helper.absolutePos(new BlockPos(16, 1, 10));
        final Mob zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(4, 1, 10));
        zombie.setNoAi(true);
        zombie.setPersistenceRequired();
        zombie.setOnGround(true);
        final boolean was = FastPaperPathfinding.enabled;
        FastPaperPathfinding.enabled = false; // the plain synchronous search, which reads the same cache
        try {
            zombie.getNavigation().stop();
            final Path before = zombie.getNavigation().createPath(target, 0);
            if (before == null || !before.canReach() || before.getNodeCount() < 3) {
                f.append("\n  the zombie cannot walk to the target in the arena: ").append(describe(before));
            } else {
                // every node the search itself put on the path (except start and end): air, and on the way
                final java.util.List<BlockPos> gates = new java.util.ArrayList<>();
                for (int i = 2; i < before.getNodeCount() - 1; i++) {
                    gates.add(before.getNode(i).asBlockPos());
                }
                for (final BlockPos gate : gates) {
                    cache.invalidate(gate);
                    zombie.getNavigation().createPath(target, 0); // fill the cache from the world
                }
                final Path healedFirst = zombie.getNavigation().createPath(target, 0);
                LOG.info("[FastPaperGameTests] the path has {} nodes, all air: {} ... {}", before.getNodeCount(),
                    gates.isEmpty() ? "-" : gates.get(0).toShortString(), gates.isEmpty() ? "-" : gates.get(gates.size() - 1).toShortString());
                for (final BlockPos gate : gates) {
                    if (!level.getBlockState(gate).isAir()) {
                        f.append("\n  the node the path goes through is not air: ").append(gate.toShortString());
                    }
                }
                if (!same(before, healedFirst)) {
                    f.append("\n  two searches of the same target in the same world differ before any lost update: ")
                        .append(describe(before)).append(" / ").append(describe(healedFirst));
                }
                int poisonedOk = 0;
                for (final BlockPos gate : gates) {
                    if (poison(cache, gate, Blocks.STONE.defaultBlockState(), Blocks.AIR.defaultBlockState()) == null) {
                        poisonedOk++;
                    }
                }
                zombie.getNavigation().stop();
                final Path after = zombie.getNavigation().createPath(target, 0);
                int stillBlocked = 0;
                for (final BlockPos gate : gates) {
                    if (cache.getOrCompute(level, gate) == PathType.BLOCKED) {
                        stillBlocked++;
                    }
                }
                for (final BlockPos gate : gates) {
                    cache.invalidate(gate);
                }
                zombie.getNavigation().stop();
                final Path healed = zombie.getNavigation().createPath(target, 0);
                LOG.info("[FastPaperGameTests] same zombie, same target, same world: {} before the lost block change ({} of {} path nodes poisoned, {} still blocked after the search), {} after it ({}), {} after dropping the entries",
                    describe(before), poisonedOk, gates.size(), stillBlocked, describe(after), after == null ? "-" : difference(before, after), describe(healed));
                if (!same(before, healed)) {
                    f.append("\n  the test's own cleanup changes the answer: before ").append(describe(before))
                        .append(", after dropping the entry ").append(describe(healed));
                }
                if (stillBlocked > 0 && !same(before, after)) {
                    f.append("\n  the same search in the same world gives ").append(describe(before)).append(" before the block change during a search and ")
                        .append(describe(after)).append(" after it (").append(difference(before, after)).append("), although ")
                        .append(stillBlocked).append(" of ").append(gates.size()).append(" nodes of the first path are still cached as solid while their blocks are air (")
                        .append(gates.isEmpty() ? "" : gates.get(0).toShortString() + " is ").append(level.getBlockState(gates.isEmpty() ? BlockPos.ZERO : gates.get(0)))
                        .append(")");
                }
                // control: a real block at one of those nodes must change the path (the harness sees the search)
                if (!gates.isEmpty()) {
                    final BlockPos control = gates.get(gates.size() / 2);
                    level.setBlockAndUpdate(control, Blocks.STONE.defaultBlockState());
                    zombie.getNavigation().stop();
                    final Path withStone = zombie.getNavigation().createPath(target, 0);
                    level.setBlockAndUpdate(control, Blocks.AIR.defaultBlockState());
                    cache.invalidate(control);
                    LOG.info("[FastPaperGameTests] control: a real stone block at {} gives {}", control.toShortString(), describe(withStone));
                    if (same(before, withStone)) {
                        f.append("\n  control failed: a real stone block at ").append(control.toShortString())
                            .append(" does not change the path, so this test cannot see the search at all");
                    }
                }
            }
        } finally {
            FastPaperPathfinding.enabled = was;
            zombie.discard();
        }
        if (!f.isEmpty()) {
            helper.fail(Component.literal("a zombie's path depends on a stale cache entry:" + f));
        } else {
            helper.succeed();
        }
    }
}
