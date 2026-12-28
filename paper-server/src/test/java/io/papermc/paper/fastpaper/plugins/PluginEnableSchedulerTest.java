package io.papermc.paper.fastpaper.plugins;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.plugin.TestPluginMeta;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Normal
@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class PluginEnableSchedulerTest {

    private static final int[] NONE = {};

    private final AtomicReference<PluginEnableScheduler> scheduler = new AtomicReference<>();
    private final List<Integer> finished = Collections.synchronizedList(new ArrayList<>());

    private void run(final int threads, final int[][] waitsFor, final boolean[] onMain, final IntConsumer task) {
        final List<String> names = new ArrayList<>();
        for (int i = 0; i < waitsFor.length; i++) {
            names.add("plugin" + i);
        }
        this.scheduler.set(new PluginEnableScheduler(names, waitsFor, onMain, threads, index -> {
            task.accept(index);
            this.finished.add(index);
        }));
        this.scheduler.get().run();
        assertEquals(waitsFor.length, this.finished.size());
    }

    private static void await(final CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (final InterruptedException ex) {
            throw new AssertionError(ex);
        }
    }

    private static void sleep(final long millis) {
        try {
            Thread.sleep(millis);
        } catch (final InterruptedException ex) {
            throw new AssertionError(ex);
        }
    }

    @Test
    public void independentPluginsRunTogether() {
        final CyclicBarrier together = new CyclicBarrier(3);
        this.run(3, new int[][]{NONE, NONE, NONE}, new boolean[3], index -> {
            try {
                together.await(10, TimeUnit.SECONDS);
            } catch (final Exception ex) {
                throw new AssertionError(ex);
            }
        });
        assertFalse(together.isBroken());
    }

    @Test
    public void dependenciesFinishFirst() {
        this.run(8, new int[][]{NONE, {0}, {1}, {0, 2}}, new boolean[4], index -> sleep(20L * (4 - index)));
        assertEquals(List.of(0, 1, 2, 3), this.finished);
    }

    @Test
    public void onePluginUsesTheServerAtATime() {
        final AtomicInteger using = new AtomicInteger();
        final AtomicInteger most = new AtomicInteger();
        this.run(8, new int[][]{NONE, NONE, NONE, NONE, NONE, NONE}, new boolean[]{false, true, false, false, true, false}, index -> {
            if (!(Thread.currentThread() instanceof PluginEnableThread)) {
                this.scheduler.get().takeServer(this.scheduler.get().context());
            } else {
                assertTrue(TickThread.isTickThread());
            }
            most.accumulateAndGet(using.incrementAndGet(), Math::max);
            sleep(20);
            using.decrementAndGet();
        });
        assertEquals(1, most.get());
    }

    @Test
    public void undeclaredDependencyIsWaitedForWithoutTheServerLock() {
        final CountDownLatch waiting = new CountDownLatch(1);
        this.run(2, new int[][]{NONE, NONE}, new boolean[2], index -> {
            if (index == 0) {
                await(waiting);
                TickThread.isTickThread();
            } else {
                TickThread.isTickThread();
                waiting.countDown();
                this.scheduler.get().awaitPlugin(0);
                assertTrue(this.finished.contains(0));
            }
        });
        assertEquals(List.of(0, 1), this.finished);
    }

    @Test
    public void waitingPluginGivesUpItsThread() {
        // There is one worker slot, and both workers wait for a plugin that runs on the main thread or on another worker.
        this.run(1, new int[][]{NONE, NONE, NONE}, new boolean[]{true, false, false}, index -> {
            if (index == 1) {
                this.scheduler.get().awaitEarlier();
            } else if (index == 2) {
                this.scheduler.get().awaitEarlier();
            }
        });
        assertEquals(List.of(0, 1, 2), this.finished);
    }

    @Test
    public void mainThreadPluginRunsWhileAnotherWaitsOnMain() {
        final Thread main = Thread.currentThread();
        // Plugin 1 becomes ready only while plugin 2 already occupies the main thread.
        final CountDownLatch started = new CountDownLatch(1);
        this.run(2, new int[][]{NONE, {0}, NONE}, new boolean[]{false, true, true}, index -> {
            if (index == 0) {
                await(started);
            } else {
                assertSame(main, Thread.currentThread());
                if (index == 2) {
                    started.countDown();
                    this.scheduler.get().awaitPlugin(1);
                }
            }
        });
        assertEquals(List.of(0, 1, 2), this.finished);
    }

    @Test
    public void laterPluginsAreNotWaitedFor() {
        this.run(2, new int[][]{NONE, {0}}, new boolean[2], index -> {
            if (index == 0) {
                this.scheduler.get().awaitPlugin(1);
                this.scheduler.get().awaitPlugin(0);
            }
        });
        assertEquals(List.of(0, 1), this.finished);
    }

    @Test
    public void pluginCanEnableALaterOne() {
        final AtomicInteger runs = new AtomicInteger();
        this.run(2, new int[][]{NONE, {0}}, new boolean[2], index -> {
            if (index == 0) {
                assertTrue(this.scheduler.get().enableNow(1));
                assertFalse(this.scheduler.get().enableNow(1));
            } else {
                runs.incrementAndGet();
            }
        });
        assertEquals(1, runs.get());
        assertEquals(List.of(1, 0), this.finished);
    }

    @Test
    public void failureReleasesDependentsAndTheServer() {
        final List<Integer> ran = Collections.synchronizedList(new ArrayList<>());
        final PluginEnableScheduler failing = new PluginEnableScheduler(List.of("a", "b"), new int[][]{NONE, {0}}, new boolean[2], 2, index -> {
            TickThread.isTickThread();
            ran.add(index);
            if (index == 0) {
                throw new IllegalStateException("expected by the test");
            }
        });
        failing.run();
        assertEquals(List.of(0, 1), ran);
    }

    @Test
    public void monitorDeadlockIsBroken() {
        final Object monitor = new Object();
        final CountDownLatch held = new CountDownLatch(1);
        final CountDownLatch owned = new CountDownLatch(1);
        this.run(2, new int[][]{NONE, NONE}, new boolean[2], index -> {
            if (index == 0) {
                await(held);
                TickThread.isTickThread();
                owned.countDown();
                synchronized (monitor) {
                    sleep(1);
                }
            } else {
                synchronized (monitor) {
                    held.countDown();
                    await(owned);
                    TickThread.isTickThread();
                }
            }
        });
    }

    @Test
    public void graphFollowsEveryKindOfDependency() {
        final TestPluginMeta early = new TestPluginMeta("Early");
        final TestPluginMeta library = new TestPluginMeta("Library");
        final TestPluginMeta startup = new TestPluginMeta("Startup");
        startup.setSoftDependencies(List.of("library"));
        final TestPluginMeta user = new TestPluginMeta("User");
        user.setHardDependencies(List.of("Startup", "Missing"));
        final TestPluginMeta alone = new TestPluginMeta("Alone");
        early.setLoadBefore(List.of("Alone"));
        library.setSoftDependencies(List.of("User"));

        final int[][] waitsFor = PluginEnableGraph.build(List.of(early, library, startup, user, alone), List.of(0, 1, 3, 4));
        assertArrayEquals(new int[][]{NONE, NONE, {1}, {0}}, waitsFor);
    }
}
