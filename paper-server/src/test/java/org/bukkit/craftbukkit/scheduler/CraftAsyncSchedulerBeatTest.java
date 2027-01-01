package org.bukkit.craftbukkit.scheduler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;

/**
 * FastPaper - async scheduler heartbeat skip ({@code fastpaper.asyncHeartbeatSkip}, patch ps01).
 * <p>
 * Every scenario is driven twice: once with the switch off (which is the upstream code path) and once with it on.
 * The tick each task ran on is recorded by the task itself from {@code currentTick}, so "ran on the same tick" is a
 * plain string comparison of two lists. The expected list is also asserted on its own, so the test says what upstream
 * does, not just that the two modes agree with each other.
 * <p>
 * Driving: one heartbeat per tick, then a barrier submitted to the scheduler's management executor (its single thread
 * runs the submitted {@code runTasks}, so the barrier returns once every heartbeat so far has been processed), then a
 * wait until the number of recorded runs reaches what the expected list says should have run by this tick. That wait is
 * what makes the recorded tick values exact: a task the scheduler submitted for tick N runs on the worker pool while
 * the driver is still inside tick N.
 */
class CraftAsyncSchedulerBeatTest {

    /** Schedules tasks for a scenario, called once per tick before that tick's heartbeat. */
    private interface Scenario {
        void schedule(Drive drive, Plugin plugin, int tick);
    }

    /** One scheduler driven by the test, plus the runs it performed as {@code name@tick}. */
    static final class Drive {
        final CraftAsyncScheduler scheduler;
        final List<String> events = Collections.synchronizedList(new ArrayList<>());
        final boolean skip;
        private final ExecutorService management;
        private final Plugin plugin;

        Drive(final boolean skip) {
            CraftAsyncScheduler.HEARTBEAT_SKIP = skip;
            this.skip = skip;
            this.scheduler = new CraftAsyncScheduler();
            this.plugin = plugin();
            this.management = CraftAsyncSchedulerBeatTest.<ExecutorService>readField(this.scheduler, "management");
        }

        void record(final String name) {
            this.events.add(name + "@" + this.scheduler.currentTick);
        }

        void tick(final int expectedRuns) throws Exception {
            this.scheduler.mainThreadHeartbeat();
            this.management.submit(() -> {
            }).get(30, TimeUnit.SECONDS);
            final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500);
            while (this.events.size() < expectedRuns && System.nanoTime() < deadline) {
                Thread.sleep(0, 200_000);
            }
        }

        long skippedWakes() {
            return this.scheduler.skippedWakes.sum();
        }

        /** Stops the management thread and the worker pool so a test run does not leave non-daemon threads behind. */
        void shutdown() {
            this.management.shutdownNow();
            final ExecutorService workers = readField(this.scheduler, "executor");
            workers.shutdownNow();
        }
    }

    private static Plugin plugin() {
        final Plugin plugin = mock(Plugin.class);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getName()).thenReturn("FastPaperBeatTest");
        when(plugin.getLogger()).thenReturn(Logger.getLogger("FastPaperBeatTest"));
        final PluginDescriptionFile description = mock(PluginDescriptionFile.class);
        when(description.getFullName()).thenReturn("FastPaperBeatTest v1.0");
        when(plugin.getDescription()).thenReturn(description);
        return plugin;
    }

    @SuppressWarnings("unchecked")
    private static <T> T readField(final Object instance, final String name) {
        try {
            final Field field = CraftAsyncScheduler.class.getDeclaredField(name);
            field.setAccessible(true);
            return (T) field.get(instance);
        } catch (final ReflectiveOperationException e) {
            throw new AssertionError("CraftAsyncScheduler." + name + " is gone or has another type", e);
        }
    }

    /** Number of expected runs that must have happened by the end of {@code tick}. */
    private static int dueBy(final List<String> expected, final int tick) {
        int count = 0;
        for (final String event : expected) {
            if (Integer.parseInt(event.substring(event.indexOf('@') + 1)) <= tick) {
                count++;
            }
        }
        return count == 0 ? 0 : count;
    }

    private static Drive run(final boolean skip, final int ticks, final List<String> expected, final Scenario scenario) throws Exception {
        final Drive drive = new Drive(skip);
        for (int tick = 0; tick < ticks; tick++) {
            scenario.schedule(drive, drive.plugin, tick);
            drive.tick(dueBy(expected, tick));
        }
        drive.shutdown();
        return drive;
    }

    /** The recorded runs as (task, tick) pairs in a fixed order: tasks due on the same tick run on the pool at once. */
    private static List<String> sorted(final List<String> events) {
        final List<String> copy = new ArrayList<>(events);
        Collections.sort(copy);
        return copy;
    }

    /** Runs the scenario with the switch off and on and asserts both match the expected list. */
    private static Drive both(final int ticks, final List<String> expected, final Scenario scenario) throws Exception {
        final Drive off = run(false, ticks, expected, scenario);
        assertEquals(0L, off.skippedWakes(), "heartbeats were dropped with the switch off");
        assertEquals(sorted(expected), sorted(off.events), "switch off / upstream ticks");
        final Drive on = run(true, ticks, expected, scenario);
        assertEquals(sorted(expected), sorted(on.events), "switch on / upstream ticks");
        assertEquals(sorted(off.events), sorted(on.events), "switch off vs switch on");
        return on;
    }

    /** Delayed one-shot tasks (delays 0, 1, 5 and 40, all scheduled before the first heartbeat). */
    @Test
    void delayedTasksRunOnTheSameTick() throws Exception {
        // the scheduler starts at currentTick -1, so nextRun is -1 + delay and a task runs on the first tick >= nextRun
        final List<String> expected = List.of("zero@0", "one@0", "five@4", "forty@39");
        both(41, expected, (drive, plugin, tick) -> {
            if (tick != 0) {
                return;
            }
            drive.scheduler.runTaskLaterAsynchronously(plugin, () -> drive.record("zero"), 0L);
            drive.scheduler.runTaskLaterAsynchronously(plugin, () -> drive.record("one"), 1L);
            drive.scheduler.runTaskLaterAsynchronously(plugin, () -> drive.record("five"), 5L);
            drive.scheduler.runTaskLaterAsynchronously(plugin, () -> drive.record("forty"), 40L);
        });
    }

    /** A repeating async task (period 3) that cancels itself after five runs. */
    @Test
    void repeatingTaskCancelledAfterFiveRuns() throws Exception {
        final List<String> expected = List.of("rep@0", "rep@3", "rep@6", "rep@9", "rep@12");
        both(20, expected, (drive, plugin, tick) -> {
            if (tick != 0) {
                return;
            }
            final AtomicInteger runs = new AtomicInteger();
            final BukkitTask[] self = new BukkitTask[1];
            self[0] = drive.scheduler.runTaskTimerAsynchronously(plugin, () -> {
                drive.record("rep");
                if (runs.incrementAndGet() == 5) {
                    drive.scheduler.cancelTask(self[0].getTaskId());
                }
            }, 0L, 3L);
        });
    }

    /** A task scheduled from inside a running async task. */
    @Test
    void taskScheduledFromInsideAnAsyncTask() throws Exception {
        // delay 1 (not 0): a delay-0 add races the management thread, which upstream may or may not see in the same
        // runTasks - that race exists with the switch off too and is not what this test is about.
        final List<String> expected = List.of("outer@2", "inner@3");
        both(6, expected, (drive, plugin, tick) -> {
            if (tick != 0) {
                return;
            }
            drive.scheduler.runTaskLaterAsynchronously(plugin, () -> {
                // The driver starts the next tick once "outer" is recorded, so the inner task must be scheduled by then.
                drive.scheduler.runTaskLaterAsynchronously(plugin, () -> drive.record("inner"), 1L);
                drive.record("outer");
            }, 3L);
        });
    }

    /** A task cancelled before it is due never runs, and does not leave the heartbeats spinning on a stale due tick. */
    @Test
    void taskCancelledBeforeDue() throws Exception {
        final AtomicInteger id = new AtomicInteger();
        final Drive drive = both(10, List.of(), (d, plugin, tick) -> {
            if (tick == 0) {
                id.set(d.scheduler.runTaskLaterAsynchronously(plugin, () -> d.record("cancelled"), 5L).getTaskId());
            } else if (tick == 1) {
                d.scheduler.cancelTask(id.get());
            }
        });
        assertTrue(drive.skippedWakes() > 0L, "the idle heartbeats after the cancellation were not skipped");
    }

    /** Heartbeats with nothing pending submit nothing; a task added later still wakes the management thread. */
    @Test
    void idleHeartbeatsAreSkipped() throws Exception {
        final List<String> expected = List.of("late@32");
        final Drive off = run(false, 33, expected, (drive, plugin, tick) -> {
            if (tick == 30) {
                drive.scheduler.runTaskLaterAsynchronously(plugin, () -> drive.record("late"), 3L);
            }
        });
        assertEquals(expected, off.events);
        assertEquals(0L, off.skippedWakes(), "heartbeats were dropped with the switch off");

        final Drive on = run(true, 33, expected, (drive, plugin, tick) -> {
            if (tick == 30) {
                drive.scheduler.runTaskLaterAsynchronously(plugin, () -> drive.record("late"), 3L);
            }
        });
        assertEquals(expected, on.events);
        assertTrue(on.skippedWakes() >= 29L, "expected the 29 idle heartbeats after the first one to be dropped, got "
            + on.skippedWakes());
    }
    /**
     * Verify-mode bookkeeping when the management thread lags behind the heartbeats: a runTasks submitted before a
     * dropped heartbeat must not check that drop (it runs everything due up to the tick it reads when it finally runs,
     * as the dropped submission would have); the next run submitted after the drop must check it.
     */
    @Test
    void laggingRunDoesNotCheckALaterSkip() throws Exception {
        CraftAsyncScheduler.HEARTBEAT_SKIP = true;
        final CraftAsyncScheduler scheduler = new CraftAsyncScheduler();
        final ExecutorService management = readField(scheduler, "management");
        try {
            synchronized (scheduler) {
                // the first heartbeat submits (the scheduler starts as "changed"); its runTasks blocks on our lock
                scheduler.mainThreadHeartbeat();
                // nothing changed and nothing is due: these heartbeats are dropped while run #1 still waits
                for (int i = 0; i < 4; i++) {
                    scheduler.mainThreadHeartbeat();
                }
                assertEquals(4L, scheduler.skippedWakes.sum(), "the later heartbeats were not dropped");
                assertTrue(!scheduler.fastpaper$checksSkip(1L), "run #1 was submitted before the drops and must not check them");
                assertTrue(scheduler.fastpaper$checksSkip(2L), "the next run submitted after the drops must check them");
            }
            management.submit(() -> {
            }).get(30, TimeUnit.SECONDS);
            assertTrue(CraftAsyncScheduler.fastpaper$lateAfterSkip(1786L, 1782L), "a task due before the dropped tick is late");
            assertTrue(!CraftAsyncScheduler.fastpaper$lateAfterSkip(1786L, 1787L), "a task due after the dropped tick is not late");
        } finally {
            management.shutdownNow();
            final ExecutorService workers = readField(scheduler, "executor");
            workers.shutdownNow();
        }
    }
}
