package io.papermc.paper.fastpaper.plugins;

import com.mojang.logging.LogUtils;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Runs one task per plugin on several threads. Plugins are numbered in the order they would be enabled one by one.
 * <p>
 * A plugin starts when all plugins it waits for are finished. There is one server lock: a plugin takes it the first time
 * it needs the main thread and keeps it until it is finished, so at most one plugin uses the server at a time.
 * <p>
 * Plugins only ever wait for plugins with a lower number, and give up the server lock while they do, so waiting for each
 * other cannot deadlock. A plugin can still hold a Java monitor that the plugin it waits for needs; that is detected and
 * the wait is abandoned with a warning.
 */
final class PluginEnableScheduler {

    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final long CHECK_NANOS = TimeUnit.SECONDS.toNanos(1L);
    private static final long REPORT_NANOS = TimeUnit.SECONDS.toNanos(30L);
    private static final long GIVE_UP_NANOS = TimeUnit.MINUTES.toNanos(2L);

    private enum Status {
        WAITING, RUNNING, DONE
    }

    /** What a thread that enables plugins is doing. Only used by that thread. */
    static final class Context {
        private final Thread thread;
        /** Lowest plugin number this thread is running; it may only wait for lower ones. */
        private int limit = Integer.MAX_VALUE;
        private boolean holdsServer;
        /** Whether this thread uses the server without the lock, because waiting for it would never end. */
        private boolean gaveUp;
        private long waited;

        Context(final Thread thread) {
            this.thread = thread;
        }
    }

    private final List<String> names;
    private final int[][] waitsFor;
    private final boolean[] onMain;
    private final int threads;
    private final IntConsumer task;

    /** Guards every mutable field below. Never held while a plugin runs. */
    private final ReentrantLock state = new ReentrantLock();
    private final Condition changed = this.state.newCondition();
    private final Status[] status;
    private final @Nullable Thread[] runners;
    private final List<Thread> started = new ArrayList<>();
    private @Nullable Thread serverOwner;
    private int active;
    private int done;

    private final Context mainContext;

    /**
     * @param names    plugin names, in serial order
     * @param waitsFor for each plugin, the lower-numbered plugins that must be finished before it starts
     * @param onMain   for each plugin, whether it runs on the thread that calls {@link #run()}
     * @param threads  how many plugins run at once, not counting those waiting for another plugin
     * @param task     enables the plugin with the given number
     */
    PluginEnableScheduler(final List<String> names, final int[][] waitsFor, final boolean[] onMain, final int threads, final IntConsumer task) {
        this.names = names;
        this.waitsFor = waitsFor;
        this.onMain = onMain;
        this.threads = Math.max(1, threads);
        this.task = task;
        this.status = new Status[names.size()];
        Arrays.fill(this.status, Status.WAITING);
        this.runners = new Thread[names.size()];
        this.mainContext = new Context(Thread.currentThread());
    }

    /** Runs every plugin and returns when all are finished. Must be called on the thread that created this scheduler. */
    void run() {
        boolean interrupted = false;
        final long start = System.nanoTime();
        long nextReport = start + REPORT_NANOS;
        this.state.lock();
        try {
            this.startReady();
            while (this.done < this.names.size()) {
                final int next = this.nextReady(true, Integer.MAX_VALUE);
                if (next >= 0) {
                    this.runOnMain(next);
                    continue;
                }
                try {
                    this.changed.awaitNanos(CHECK_NANOS);
                } catch (final InterruptedException ex) {
                    interrupted = true;
                }
                final long now = System.nanoTime();
                if (now - nextReport >= 0L) {
                    nextReport = now + REPORT_NANOS;
                    LOGGER.warn("Still enabling plugins after {}s: {}", TimeUnit.NANOSECONDS.toSeconds(now - start), String.join(", ", this.running()));
                }
            }
        } finally {
            this.state.unlock();
        }
        for (final Thread thread : this.started) {
            while (thread.isAlive()) {
                try {
                    thread.join();
                } catch (final InterruptedException ex) {
                    interrupted = true;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    Thread mainThread() {
        return this.mainContext.thread;
    }

    /** The calling thread's context, or null when it is not enabling a plugin. */
    @Nullable Context context() {
        final Thread thread = Thread.currentThread();
        if (thread instanceof final PluginEnableThread enableThread) {
            return enableThread.belongsTo(this) ? enableThread.context : null;
        }
        return thread == this.mainContext.thread && this.mainContext.limit != Integer.MAX_VALUE ? this.mainContext : null;
    }

    /** Time the calling thread has spent waiting for other plugins or for the server lock. */
    long waitedNanos() {
        final Context context = this.context();
        return context == null ? 0L : context.waited;
    }

    /** Takes the server lock for {@code context}, which must belong to the calling thread. */
    void takeServer(final Context context) {
        if (context.holdsServer || context.gaveUp) {
            return;
        }
        this.state.lock();
        try {
            if (this.serverOwner != null) {
                final long start = System.nanoTime();
                final boolean free = this.await(() -> this.serverOwner == null, () -> this.serverOwner == null ? List.of() : List.of(this.serverOwner));
                context.waited += System.nanoTime() - start;
                if (!free) {
                    context.gaveUp = true;
                    LOGGER.warn("Thread {} uses the server while {} still does, because waiting for it does not end. Add one of these plugins to plugins.async.sync-plugins.",
                        context.thread.getName(), this.serverOwner.getName());
                    return;
                }
            }
            this.serverOwner = context.thread;
            context.holdsServer = true;
        } finally {
            this.state.unlock();
        }
    }

    /** Waits until {@code index} is finished, if the calling thread may wait for it. */
    void awaitPlugin(final int index) {
        final Context context = this.context();
        if (context != null && index >= 0 && index < context.limit) {
            this.awaitRange(context, index, index + 1);
        }
    }

    /** Waits until every plugin before the calling thread's own is finished. */
    void awaitEarlier() {
        final Context context = this.context();
        if (context != null) {
            this.awaitRange(context, 0, context.limit);
        }
    }

    /**
     * Makes sure {@code index} is enabled when a plugin asks for it: waits for an earlier plugin, runs a later one that has
     * not started right here, and leaves a later one that is already running alone. Returns false when this scheduler was
     * already finished with the plugin; if it is disabled again since, enabling it is up to the caller.
     */
    boolean enableNow(final int index) {
        final Context context = this.context();
        if (context == null) {
            return false;
        }
        this.awaitPlugin(index);
        this.state.lock();
        try {
            if (this.status[index] != Status.WAITING) {
                return this.status[index] != Status.DONE;
            }
            this.status[index] = Status.RUNNING;
            this.runners[index] = context.thread;
        } finally {
            this.state.unlock();
        }
        this.runTask(context, index);
        this.finish(index);
        return true;
    }

    private void awaitRange(final Context context, final int from, final int to) {
        this.state.lock();
        try {
            if (this.isDone(from, to)) {
                return;
            }
            final boolean heldServer = context.holdsServer;
            final boolean worker = context != this.mainContext;
            final long start = System.nanoTime();
            final long waitedBefore = context.waited;
            this.releaseServer(context);
            if (worker) {
                // The plugin waited for may not have started yet, so this thread's slot goes to another plugin.
                this.active--;
                this.startReady();
            }
            while (!this.isDone(from, to)) {
                final int next = worker ? -1 : this.nextReady(true, to);
                if (next >= 0) {
                    // Only this thread can run plugins of the main thread, and it is not at the loop in run() now.
                    this.runOnMain(next);
                } else if (!this.await(() -> this.isDone(from, to) || !worker && this.nextReady(true, to) >= 0, this::runningThreads)) {
                    LOGGER.warn("Thread {} stopped waiting for plugins that are not enabled yet, because the wait does not end: {}. Add its plugin to plugins.async.sync-plugins.",
                        context.thread.getName(), String.join(", ", this.unfinished(from, to)));
                    break;
                }
            }
            if (worker) {
                this.active++;
            }
            context.waited = waitedBefore + System.nanoTime() - start;
            if (heldServer) {
                this.takeServer(context);
            }
        } finally {
            this.state.unlock();
        }
    }

    /**
     * Waits for {@code condition}. Returns false when it is given up on, because one of {@code waitedFor} is blocked by the
     * calling thread or because it takes too long. Called with the state lock held.
     */
    private boolean await(final BooleanSupplier condition, final Supplier<List<Thread>> waitedFor) {
        boolean interrupted = false;
        final long start = System.nanoTime();
        long nextCheck = start + CHECK_NANOS;
        try {
            while (!condition.getAsBoolean()) {
                try {
                    this.changed.awaitNanos(CHECK_NANOS);
                } catch (final InterruptedException ex) {
                    interrupted = true;
                }
                final long now = System.nanoTime();
                if (now - nextCheck >= 0L && !condition.getAsBoolean()) {
                    nextCheck = now + CHECK_NANOS;
                    final boolean giveUp = now - start >= GIVE_UP_NANOS || this.isAnyBlockedByCaller(waitedFor.get());
                    if (giveUp && !condition.getAsBoolean()) {
                        return false;
                    }
                }
            }
            return true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Runs a plugin on the main thread. Called with the state lock held once, which is given up meanwhile. */
    private void runOnMain(final int index) {
        this.status[index] = Status.RUNNING;
        this.runners[index] = this.mainContext.thread;
        this.state.unlock();
        try {
            this.takeServer(this.mainContext);
            this.runTask(this.mainContext, index);
        } finally {
            this.state.lock();
            this.releaseServer(this.mainContext);
            this.finish(index);
        }
    }

    private void runWorker(final int index) {
        final Context context = ((PluginEnableThread) Thread.currentThread()).context;
        this.runTask(context, index);
        this.state.lock();
        try {
            this.releaseServer(context);
            this.active--;
            this.finish(index);
        } finally {
            this.state.unlock();
        }
    }

    private void runTask(final Context context, final int index) {
        final int limit = context.limit;
        final long start = System.nanoTime();
        final long waited = context.waited;
        context.limit = Math.min(limit, index);
        try {
            this.task.accept(index);
        } catch (final Throwable ex) {
            LOGGER.error("Could not enable {}", this.names.get(index), ex);
        } finally {
            context.limit = limit;
            // For a plugin that enabled this one from its own onEnable, all of this was time spent on another plugin.
            context.waited = waited + System.nanoTime() - start;
        }
    }

    private void finish(final int index) {
        this.state.lock();
        try {
            this.status[index] = Status.DONE;
            this.runners[index] = null;
            this.done++;
            this.startReady();
            this.changed.signalAll();
        } finally {
            this.state.unlock();
        }
    }

    private void releaseServer(final Context context) {
        context.gaveUp = false;
        if (context.holdsServer) {
            context.holdsServer = false;
            this.serverOwner = null;
            this.changed.signalAll();
        }
    }

    private void startReady() {
        while (this.active < this.threads) {
            final int next = this.nextReady(false, Integer.MAX_VALUE);
            if (next < 0) {
                return;
            }
            final PluginEnableThread thread = new PluginEnableThread(this, () -> this.runWorker(next), "Plugin Enabler - " + this.names.get(next));
            thread.setContextClassLoader(this.mainContext.thread.getContextClassLoader());
            this.status[next] = Status.RUNNING;
            this.runners[next] = thread;
            this.active++;
            this.started.add(thread);
            thread.start();
        }
    }

    private int nextReady(final boolean main, final int before) {
        for (int i = 0; i < this.status.length && i < before; i++) {
            if (this.status[i] == Status.WAITING && this.onMain[i] == main && this.canStart(i)) {
                return i;
            }
        }
        return -1;
    }

    private boolean canStart(final int index) {
        for (final int other : this.waitsFor[index]) {
            if (this.status[other] != Status.DONE) {
                return false;
            }
        }
        return true;
    }

    private boolean isDone(final int from, final int to) {
        for (int i = from; i < to; i++) {
            if (this.status[i] != Status.DONE) {
                return false;
            }
        }
        return true;
    }

    private List<String> unfinished(final int from, final int to) {
        final List<String> unfinished = new ArrayList<>();
        for (int i = from; i < to; i++) {
            if (this.status[i] != Status.DONE) {
                unfinished.add(this.names.get(i));
            }
        }
        return unfinished;
    }

    private List<String> running() {
        final List<String> running = new ArrayList<>();
        for (int i = 0; i < this.status.length; i++) {
            if (this.status[i] == Status.RUNNING) {
                running.add(this.names.get(i));
            }
        }
        return running;
    }

    private List<Thread> runningThreads() {
        final List<Thread> running = new ArrayList<>();
        for (final Thread runner : this.runners) {
            if (runner != null && runner != Thread.currentThread()) {
                running.add(runner);
            }
        }
        return running;
    }

    /**
     * Gives up the state lock during the check: a thread that is only about to take that lock would otherwise look
     * blocked by the caller.
     */
    private boolean isAnyBlockedByCaller(final List<Thread> threads) {
        final int holds = this.state.getHoldCount();
        for (int i = 0; i < holds; i++) {
            this.state.unlock();
        }
        try {
            for (final Thread thread : threads) {
                if (isBlockedBy(thread, Thread.currentThread())) {
                    return true;
                }
            }
            return false;
        } finally {
            for (int i = 0; i < holds; i++) {
                this.state.lock();
            }
        }
    }

    /** Whether {@code thread} waits, directly or through others, for a monitor or lock that {@code holder} has. */
    private static boolean isBlockedBy(final Thread thread, final Thread holder) {
        long id = thread.threadId();
        for (int depth = 0; depth < 16; depth++) {
            final ThreadInfo info = ManagementFactory.getThreadMXBean().getThreadInfo(id);
            if (info == null || info.getLockOwnerId() == -1L) {
                return false;
            }
            id = info.getLockOwnerId();
            if (id == holder.threadId()) {
                return true;
            }
        }
        return false;
    }
}
