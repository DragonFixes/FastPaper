/*
 * Copyright (c) 2018 Daniel Ennis (Aikar) MIT License
 *
 *  Permission is hereby granted, free of charge, to any person obtaining
 *  a copy of this software and associated documentation files (the
 *  "Software"), to deal in the Software without restriction, including
 *  without limitation the rights to use, copy, modify, merge, publish,
 *  distribute, sublicense, and/or sell copies of the Software, and to
 *  permit persons to whom the Software is furnished to do so, subject to
 *  the following conditions:
 *
 *  The above copyright notice and this permission notice shall be
 *  included in all copies or substantial portions of the Software.
 *
 *  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
 *  EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
 *  MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 *  NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE
 *  LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION
 *  OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION
 *  WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */

package org.bukkit.craftbukkit.scheduler;

import com.destroystokyo.paper.ServerSchedulerReportingWrapper;
import com.google.common.util.concurrent.ThreadFactoryBuilder;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class CraftAsyncScheduler extends CraftScheduler {

    // FastPaper start - async heartbeat skip: only wake the management thread when a task can be due
    /**
     * {@code -Dfastpaper.asyncHeartbeatSkip} (changes.md ps01). With the switch on a heartbeat that cannot have any work -
     * no task was added or cancelled since the last wake, and the earliest task in {@code pending} is due later than
     * this tick - does not submit {@code runTasks}, so the management thread stays parked instead of being unparked
     * on every tick.
     */
    public static volatile boolean HEARTBEAT_SKIP = Boolean.parseBoolean(System.getProperty("fastpaper.asyncHeartbeatSkip", "true"));
    /** Heartbeats that submitted nothing because no async task could be due. Only a counter; see changes.md ps01. */
    public final java.util.concurrent.atomic.LongAdder skippedWakes = new java.util.concurrent.atomic.LongAdder();
    /**
     * {@code nextRun} of the earliest task in {@link #pending}, or {@link Long#MAX_VALUE} when it is empty. Written by
     * the management thread at the end of {@link #runTasks(int)} - under the same lock that guards {@code pending} - and
     * read by the main thread to decide whether a wake-up could run anything. A stale (older) value can only make the
     * main thread wake up more often, never less: it is always written from the pending list itself, and every change
     * that list can receive from another thread sets {@link #changed}.
     */
    private volatile long earliestDue = Long.MAX_VALUE;
    /**
     * Set by every path that adds a task to this scheduler or cancels a pending one. The heartbeat that sees it submits
     * and clears it. It is set *after* the task is published (see {@link #addTask(CraftTask)}): if a heartbeat has just
     * cleared the flag while a task is being published, the publish sets it again and the next heartbeat submits, so no
     * submission is ever lost. Setting it before publishing would let a heartbeat clear it and hand a still-unpublished
     * task to a {@code runTasks} that has already walked the publish queue - that task would then sit in {@code pending}
     * with nothing scheduled to look at it.
     */
    private volatile boolean changed = true;
    // FastPaper end - async heartbeat skip
    private final java.util.concurrent.ExecutorService executor = org.dreeam.leaf.async.ExecutorFactory.buildBukkitAsyncSchedulerExecutor(); // Leaf - Virtual thread support for bukkit async scheduler
    private final Executor management = Executors.newSingleThreadExecutor(new ThreadFactoryBuilder()
            .setNameFormat("Craft Async Scheduler Management Thread").build());
    private final List<CraftTask> temp = new ArrayList<>();

    CraftAsyncScheduler() {
        super(true);
    }

    @Override
    public void cancelTask(int taskId) {
        this.management.execute(() -> this.removeTask(taskId));
    }

    private synchronized void removeTask(int taskId) {
        // FastPaper start - async heartbeat skip: a cancellation makes the published earliest-due tick stale
        this.changed = true;
        // FastPaper end - async heartbeat skip
        parsePending();
        this.pending.removeIf((task) -> {
            if (task.getTaskId() == taskId) {
                task.cancel0();
                return true;
            }
            return false;
        });
    }

    @Override
    public void mainThreadHeartbeat() {
        this.currentTick++;
        // FastPaper start - async heartbeat skip
        if (HEARTBEAT_SKIP) {
            // No add/cancel since the last submission, and the earliest pending task is due after this tick: the
            // submission we are about to make would parse nothing new and run nothing, so it is dropped.
            final long due = this.earliestDue;
            if (!this.changed && this.currentTick < due) {
                this.verifySkippedSubmission = this.submissions; // runs submitted up to now are older than this skip
                if (io.papermc.paper.fastpaper.FastPaperVerify.ENABLED) {
                    this.verifyPublications = this.publications.get();
                    this.verifySkippedTick = this.currentTick;
                    io.papermc.paper.fastpaper.FastPaperVerify.checked();
                }
                this.skippedWakes.increment();
                return;
            }
            this.changed = false;
        }
        // FastPaper end - async heartbeat skip
        // FastPaper start - async heartbeat skip: number each submission so verify mode knows which runs follow a skip
        final long submission = ++this.submissions;
        this.management.execute(() -> {
            this.fastpaper$runSubmission = submission;
            this.runTasks(currentTick);
        });
        // FastPaper end - async heartbeat skip
    }

    // FastPaper start - async heartbeat skip: verify mode remembers the last dropped heartbeat
    /** Last tick whose heartbeat submitted nothing, or {@link Long#MIN_VALUE}; only written with {@code fastpaper.verify}. */
    private volatile long verifySkippedTick = Long.MIN_VALUE;
    /** {@link #publications} when that heartbeat was dropped; only written with {@code fastpaper.verify}. */
    private volatile long verifyPublications = -1L;
    /** Count of tasks published into this scheduler; only incremented with {@code fastpaper.verify}. */
    private final java.util.concurrent.atomic.AtomicLong publications = new java.util.concurrent.atomic.AtomicLong();
    /** runTasks submissions made by heartbeats so far (main thread only). */
    private long submissions;
    /** {@link #submissions} when the last heartbeat was dropped (written on every drop; read by verify mode). */
    private volatile long verifySkippedSubmission;
    /** The submission number of the runTasks the management thread is running now (management thread only). */
    private long fastpaper$runSubmission;

    /**
     * Verify mode: a dropped heartbeat is legal only if nothing in {@code pending} was due at it. Checked here,
     * under the lock, before this {@code runTasks} runs anything, so a delayed task shows up as a mismatch.
     * <p>
     * Only checked when no task was published since the dropped heartbeat (the publication counter is the one taken at
     * that heartbeat). A task added in between is allowed to have a {@code nextRun} behind the dropped tick - that is
     * the one window in which the original code is racy too - and it must not be reported.
     */
    private void verifySkippedTicks() {
        final long skipped = this.verifySkippedTick;
        if (skipped == Long.MIN_VALUE) {
            return;
        }
        if (this.fastpaper$runSubmission <= this.verifySkippedSubmission) {
            // This run was submitted before the dropped heartbeat and has only now reached the management thread. It
            // reads the current tick when it runs, so it runs everything due up to now itself - exactly what the
            // submission the dropped heartbeat would have queued behind it would have done. The next run checks.
            return;
        }
        this.verifySkippedTick = Long.MIN_VALUE;
        if (this.publications.get() != this.verifyPublications) {
            return; // the queue is not the one the dropped heartbeat decided on
        }
        final CraftTask next = this.pending.peek();
        if (fastpaper$lateAfterSkip(skipped, next == null ? Long.MAX_VALUE : next.getNextRun())) {
            io.papermc.paper.fastpaper.FastPaperVerify.mismatch("fastpaper.asyncHeartbeatSkip",
                "no heartbeat for tick " + skipped + " but task " + next.getTaskId() + " was due at " + next.getNextRun());
        }
    }

    /**
     * Verify rule, checked by the first runTasks submitted after a dropped heartbeat: the drop was wrong if a task in
     * {@code pending} was due at or before the dropped tick (the original would have run it then).
     */
    static boolean fastpaper$lateAfterSkip(final long skippedTick, final long earliestPendingNextRun) {
        return earliestPendingNextRun <= skippedTick;
    }

    /** Test hook: whether a run with this submission number may make the check for the last dropped heartbeat. */
    boolean fastpaper$checksSkip(final long runSubmission) {
        return runSubmission > this.verifySkippedSubmission;
    }
    // FastPaper end - async heartbeat skip

    private synchronized void runTasks(int currentTick) {
        parsePending();
        // FastPaper start - async heartbeat skip
        if (io.papermc.paper.fastpaper.FastPaperVerify.ENABLED) {
            this.verifySkippedTicks();
        }
        // FastPaper end - async heartbeat skip
        while (!this.pending.isEmpty() && this.pending.peek().getNextRun() <= currentTick) {
            CraftTask task = this.pending.remove();
            if (executeTask(task)) {
                final long period = task.getPeriod();
                if (period > 0) {
                    task.setNextRun(currentTick + period);
                    temp.add(task);
                }
            }
            parsePending();
        }
        this.pending.addAll(temp);
        temp.clear();
        // FastPaper start - async heartbeat skip: publish the earliest tick that can have work
        // (written under this method's lock, i.e. the same lock that guards pending; a head task that is not parsed yet
        // is not a problem - its publication set `changed`, so the next heartbeat submits and parses it)
        this.earliestDue = this.pending.isEmpty() ? Long.MAX_VALUE : this.pending.peek().getNextRun();
        // FastPaper end - async heartbeat skip
    }

    private boolean executeTask(CraftTask task) {
        if (isValid(task)) {
            this.runners.put(task.getTaskId(), task);
            this.executor.execute(new ServerSchedulerReportingWrapper(task));
            return true;
        }
        return false;
    }

    @Override
    public synchronized void cancelTasks(Plugin plugin) {
        // FastPaper start - async heartbeat skip: a cancellation makes the published earliest-due tick stale
        this.changed = true;
        // FastPaper end - async heartbeat skip
        parsePending();
        for (Iterator<CraftTask> iterator = this.pending.iterator(); iterator.hasNext(); ) {
            CraftTask task = iterator.next();
            if (task.getTaskId() != -1 && (plugin == null || task.getOwner().equals(plugin))) {
                task.cancel0();
                iterator.remove();
            }
        }
    }

    // FastPaper start - async heartbeat skip
    /**
     * Every task this scheduler receives - from {@code CraftScheduler#handle} for an async task, and from anything else
     * that publishes into the head-to-tail queue - passes through here, so this is the one place that has to tell the
     * next heartbeat that there is something new. The flag is set *after* {@code super.addTask} has published the task
     * (see {@link #changed}): a heartbeat that has already walked the queue re-publishes the flag, a heartbeat that has
     * not walked it yet sees the task.
     */
    @Override
    protected void addTask(final CraftTask task) {
        super.addTask(task);
        this.changed = true;
        if (io.papermc.paper.fastpaper.FastPaperVerify.ENABLED) {
            this.publications.incrementAndGet();
        }
    }
    // FastPaper end - async heartbeat skip

    /**
     * Task is not cancelled
     */
    static boolean isValid(CraftTask runningTask) {
        return runningTask.getPeriod() >= CraftTask.NO_REPEATING;
    }
}
