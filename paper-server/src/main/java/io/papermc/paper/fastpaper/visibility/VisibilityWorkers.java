package io.papermc.paper.fastpaper.visibility;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.dreeam.leaf.config.modules.misc.VisibilityAntiXray;

/** The threads that run {@link SweepJob}s. They start with the first job and end when idle. */
final class VisibilityWorkers {

    private static final ThreadPoolExecutor EXECUTOR = create();

    private VisibilityWorkers() {
    }

    /**
     * Linux ignores thread priorities by default, so workers compete with the tick and network threads as equals. They get
     * at most a third of the processors, or a burst of jobs would slow everyone down.
     */
    private static int threadCount() {
        return Math.clamp(Runtime.getRuntime().availableProcessors() / 3, 1, VisibilityAntiXray.threads);
    }

    private static ThreadPoolExecutor create() {
        final int threads = threadCount();
        final AtomicInteger count = new AtomicInteger();
        final ThreadPoolExecutor executor = new ThreadPoolExecutor(
            threads, threads, 60L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
            task -> {
                final Thread thread = new Thread(task, "FastPaper Visibility Worker #" + count.incrementAndGet());
                thread.setDaemon(true);
                thread.setPriority(Thread.NORM_PRIORITY - 1);
                return thread;
            }
        );
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    static void execute(final SweepJob job) {
        EXECUTOR.execute(job);
    }
}
