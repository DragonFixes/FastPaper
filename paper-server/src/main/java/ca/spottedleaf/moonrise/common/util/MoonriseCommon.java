package ca.spottedleaf.moonrise.common.util;

import ca.spottedleaf.concurrentutil.executor.thread.BalancedPrioritisedThreadPool;
import ca.spottedleaf.concurrentutil.numa.OSNuma;
import ca.spottedleaf.moonrise.common.PlatformHooks;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public final class MoonriseCommon {

    private static final Logger LOGGER = LogUtils.getClassLogger();
    // Gale start - metrics - chunk system IO threads
    public static int chunkSystemIOThreads;
    public static int chunkSystemWorkerThreads;
    // Gale end - metrics - chunk system IO threads

    public static final long WORKER_QUEUE_HOLD_TIME = (long)(20.0e6); // 20ms
    public static final BalancedPrioritisedThreadPool WORKER_POOL = new BalancedPrioritisedThreadPool(
        WORKER_QUEUE_HOLD_TIME,
        new ThreadFactory() {
            private final AtomicInteger idGenerator = new AtomicInteger();

            @Override
            public Thread newThread(final Runnable run) {
                final Thread thread = new Thread(run, PlatformHooks.get().getBrand() + " Common Worker #" + this.idGenerator.getAndIncrement());

                thread.setDaemon(true);
                thread.setUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
                    @Override
                    public void uncaughtException(final Thread thread, final Throwable throwable) {
                        LOGGER.error("Uncaught exception in thread " + thread.getName(), throwable);
                    }
                });

                return thread;
            }
        }
    );
    public static final BalancedPrioritisedThreadPool.OrderedStreamGroup CLIENT_GROUP = MoonriseCommon.WORKER_POOL.createOrderedStreamGroup();
    public static final BalancedPrioritisedThreadPool.OrderedStreamGroup SERVER_GROUP = MoonriseCommon.WORKER_POOL.createOrderedStreamGroup();

    public static void adjustWorkerThreads(final int configWorkerThreads, final int configIoThreads) {
        int defaultWorkerThreads = OSNuma.getNativeInstance().getTotalCores()  / 2;
        if (defaultWorkerThreads <= 4) {
            defaultWorkerThreads = defaultWorkerThreads <= 3 ? 1 : 2;
        } else {
            defaultWorkerThreads = defaultWorkerThreads / 2;
        }
        defaultWorkerThreads = fastpaper$smallHostWorkers(OSNuma.getNativeInstance().getTotalCores(), defaultWorkerThreads); // FastPaper - small-host chunk workers
        defaultWorkerThreads = Integer.getInteger(PlatformHooks.get().getBrand() + ".WorkerThreadCount", Integer.valueOf(defaultWorkerThreads));

        int workerThreads = configWorkerThreads;

        if (workerThreads <= 0) {
            workerThreads = defaultWorkerThreads;
        }

        final int ioThreads = Math.max(1, configIoThreads);

        // Gale start - metrics - chunk system IO threads
        chunkSystemIOThreads = ioThreads;
        chunkSystemWorkerThreads = workerThreads;
        // Gale end - metrics - chunk system IO threads

        WORKER_POOL.adjustThreadCount(workerThreads);
        IO_POOL.adjustThreadCount(ioThreads);

        LOGGER.info(PlatformHooks.get().getBrand() + " is using " + workerThreads + " worker threads, " + ioThreads + " I/O threads");
        // FastPaper start - adaptive chunk workers: only when nobody named a worker count
        final boolean automatic = configWorkerThreads <= 0 && Integer.getInteger(PlatformHooks.get().getBrand() + ".WorkerThreadCount") == null;
        AdaptiveChunkWorkers.restart(automatic, workerThreads, OSNuma.getNativeInstance().getTotalCores());
        // FastPaper end - adaptive chunk workers
    }

    // FastPaper start - small-host chunk workers
    /** {@code fastpaper.smallHostChunkWorkers} (on by default): on a host with 4 to 8 cores the default above gives
     * one or two chunk workers (5 cores -> 1), which leaves world generation on one thread while the main thread
     * idles; measured on a 5-thread container, 1 worker = 94 chunks/s and 3 workers = 224 chunks/s. With the switch on,
     * such a host uses up to cores - 2 workers (at most 60% of the cores), but never more than the cores left after the
     * main thread and the fork's own enabled thread pools ({@link #fastpaper$reservedCores}). Never fewer than Paper's own
     * default. Hosts outside 4..8 cores, an explicit worker-threads config and -D<brand>.WorkerThreadCount are unchanged. */
    static int fastpaper$smallHostWorkers(final int cores, final int paperDefault) {
        if (!Boolean.parseBoolean(System.getProperty("fastpaper.smallHostChunkWorkers", "true")) || cores < 4 || cores > 8) {
            return paperDefault;
        }
        final int wanted = Math.min(cores - 2, (cores * 3 + 4) / 5);
        final int reserved = fastpaper$reservedCores(cores);
        final int workers = Math.max(paperDefault, Math.min(wanted, cores - reserved));
        LOGGER.info("FastPaper small-host chunk workers: " + cores + " cores, " + reserved + " reserved for the main thread and"
            + " enabled thread pools, " + workers + " chunk workers (Paper default " + paperDefault + ")");
        return workers;
    }

    /** Cores the main thread and the fork's enabled thread pools need, read from the system properties FastPaperConfig set
     * (the pool classes are not loaded here, so their static thread pools are not created early). Pools that run for
     * most of the tick count all their threads: parallel entity ticking (its pool also serves the tracker) and async
     * pathfinding. The parallel entity tracker on its own only runs in a short phase of the tick and counts one core. */
    static int fastpaper$reservedCores(final int cores) {
        int reserved = 1; // the main thread
        final int defaultPool = Math.min(8, Math.max(1, cores - 1));
        if (Boolean.getBoolean("fastpaper.asyncEntities")) {
            reserved += fastpaper$threads("fastpaper.asyncEntities.threads", defaultPool);
        } else if (Boolean.getBoolean("fastpaper.asyncTracker")) {
            reserved += 1;
        }
        if (Boolean.getBoolean("fastpaper.asyncPathfinding")) {
            reserved += fastpaper$threads("fastpaper.asyncPathfinding.threads", 2);
        }
        return reserved;
    }

    private static int fastpaper$threads(final String property, final int automatic) {
        final int configured = Integer.getInteger(property, 0);
        return configured > 0 ? configured : automatic;
    }
    // FastPaper end - small-host chunk workers
    public static final long IO_QUEUE_HOLD_TIME = (long)(25.0e6); // 25ms
    public static final BalancedPrioritisedThreadPool IO_POOL = new BalancedPrioritisedThreadPool(
        IO_QUEUE_HOLD_TIME,
        new ThreadFactory() {
                private final AtomicInteger idGenerator = new AtomicInteger();

                @Override
                public Thread newThread(final Runnable run) {
                    final Thread thread = new Thread(run, PlatformHooks.get().getBrand() + " I/O Worker #" + this.idGenerator.getAndIncrement());

                    thread.setDaemon(true);
                    thread.setUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
                        @Override
                        public void uncaughtException(final Thread thread, final Throwable throwable) {
                            LOGGER.error("Uncaught exception in thread " + thread.getName(), throwable);
                        }
                    });

                    return thread;
                }
            }
    );
    public static final BalancedPrioritisedThreadPool.OrderedStreamGroup CLIENT_IO_GROUP = IO_POOL.createOrderedStreamGroup();
    public static final BalancedPrioritisedThreadPool.OrderedStreamGroup SERVER_IO_GROUP = IO_POOL.createOrderedStreamGroup();

    public static void haltExecutors() {
        AdaptiveChunkWorkers.stop(); // FastPaper - adaptive chunk workers
        MoonriseCommon.WORKER_POOL.shutdown(false);
        LOGGER.info("Awaiting termination of worker pool for up to 60s...");
        if (!MoonriseCommon.WORKER_POOL.join(TimeUnit.SECONDS.toMillis(60L))) {
            LOGGER.error("Worker pool did not shut down in time!");
            MoonriseCommon.WORKER_POOL.halt(false);
        }

        MoonriseCommon.IO_POOL.shutdown(false);
        LOGGER.info("Awaiting termination of I/O pool for up to 60s...");
        if (!MoonriseCommon.IO_POOL.join(TimeUnit.SECONDS.toMillis(60L))) {
            LOGGER.error("I/O pool did not shut down in time!");
            MoonriseCommon.IO_POOL.halt(false);
        }
    }

    private MoonriseCommon() {}
}
