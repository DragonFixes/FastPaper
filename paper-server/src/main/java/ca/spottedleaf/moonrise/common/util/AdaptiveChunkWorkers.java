package ca.spottedleaf.moonrise.common.util;

import ca.spottedleaf.moonrise.common.PlatformHooks;
import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;

/**
 * FastPaper - adaptive chunk workers ({@code fastpaper.adaptiveChunkWorkers}, on by default).
 * <p>
 * The configured default worker count is a floor that is safe while the server is busy. This class adds workers above
 * that floor while chunk tasks are waiting and ticks are short, and takes all of them away as soon as ticks get long.
 * Java thread priorities have no effect on Linux without special JVM flags, and a container CPU quota stalls the main
 * thread together with the workers, so the tick time is the signal that covers both.
 * <p>
 * A running pregeneration task asks for all cores ({@link #requestAllCores}); the same tick time limits apply then.
 * <p>
 * Inactive when {@code chunk-system.worker-threads} or {@code -D<brand>.WorkerThreadCount} names a count.
 */
public final class AdaptiveChunkWorkers {

    private static final Logger LOGGER = LogUtils.getClassLogger();

    private static final long INTERVAL_MS = 1_000L;
    /** Share of the tick budget below which a worker may be added. */
    static final double GROW_BELOW = 0.40;
    /** Share of the tick budget from which every extra worker is removed. */
    static final double SHRINK_FROM = 0.60;
    /** Quiet checks in a row needed before each added worker. */
    static final int GROW_CHECKS = 3;
    /** Checks to wait after a removal, so that a server near the limit does not keep starting threads. */
    static final int COOLDOWN_CHECKS = 30;
    private static final int RECENT_TICKS = 20;

    private static AdaptiveChunkWorkers running;
    private static volatile boolean allCores;

    private final int base;
    private final int bootCores;
    private volatile boolean stopped;
    private int current;
    private int quietChecks;
    private int cooldown;

    AdaptiveChunkWorkers(final int base, final int bootCores) {
        this.base = base;
        this.bootCores = bootCores;
        this.current = base;
    }

    /** While on, workers may use every core and are added at each quiet check instead of every third. */
    public static void requestAllCores(final boolean on) {
        allCores = on;
    }

    /** Replaces the running controller; {@code enabled = false} only stops it. */
    static synchronized void restart(final boolean enabled, final int base, final int cores) {
        stop();
        if (!enabled || !Boolean.parseBoolean(System.getProperty("fastpaper.adaptiveChunkWorkers", "true"))) {
            return;
        }
        final int max = maxWorkers(cores, base);
        if (Math.max(max, cores) <= base) {
            return;
        }
        final AdaptiveChunkWorkers controller = new AdaptiveChunkWorkers(base, cores);
        running = controller;
        final Thread thread = new Thread(controller::run, PlatformHooks.get().getBrand() + " Chunk Worker Controller");
        thread.setDaemon(true);
        thread.start();
        if (max > base) {
            LOGGER.info("FastPaper adaptive chunk workers: " + base + " to " + max + ", depending on tick time");
        }
    }

    static synchronized void stop() {
        if (running != null) {
            running.stopped = true;
            running = null;
        }
    }

    /**
     * Most workers used on a host with this many cores: both cores of a 2 core host (the main thread is idle most of
     * the time while the controller allows it), all but one up to 8 cores, then half of the cores, at most 16.
     */
    static int maxWorkers(final int cores, final int base) {
        final int max;
        if (cores <= 1) {
            max = 1;
        } else if (cores <= 3) {
            max = 2;
        } else if (cores <= 8) {
            max = cores - 1;
        } else {
            max = Math.min(16, Math.max(7, cores / 2));
        }
        return Math.max(base, max);
    }

    /**
     * One check. {@code recent} and {@code average} are shares of the tick budget over the last second and the last
     * five seconds. Returns the worker count to use from now on.
     */
    int next(final double recent, final double average, final boolean tasksWaiting, final int max) {
        if (this.cooldown > 0) {
            --this.cooldown;
        }
        if (recent >= SHRINK_FROM) {
            this.quietChecks = 0;
            if (this.current > this.base) {
                this.cooldown = COOLDOWN_CHECKS;
                this.current = this.base;
            }
            return this.current;
        }
        if (this.current > max) {
            // the container was given fewer cores while running
            this.current = max;
            return this.current;
        }
        if (this.cooldown > 0 || !tasksWaiting || recent > GROW_BELOW || average > GROW_BELOW) {
            this.quietChecks = 0;
            return this.current;
        }
        if (this.current < max && ++this.quietChecks >= (allCores ? 1 : GROW_CHECKS)) {
            this.quietChecks = 0;
            ++this.current;
        }
        return this.current;
    }

    private void run() {
        while (!this.stopped) {
            try {
                Thread.sleep(INTERVAL_MS);
            } catch (final InterruptedException ex) {
                return;
            }
            try {
                this.check();
            } catch (final Throwable throwable) {
                LOGGER.error("Adaptive chunk workers stopped, using " + this.base + " workers", throwable);
                this.apply(this.base);
                return;
            }
        }
    }

    private void check() {
        final MinecraftServer server = MinecraftServer.getServer();
        double recent = 0.0;
        double average = 0.0;
        if (server != null && server.getTickCount() > 0) {
            // written by the main thread without synchronisation: a value that is one tick old is good enough
            final double budget = server.tickRateManager().nanosecondsPerTick();
            final long[] times = server.getTickTimesNanos();
            final int tick = server.getTickCount();
            final int count = Math.min(RECENT_TICKS, tick);
            long sum = 0L;
            for (int i = 0; i < count; ++i) {
                sum += times[(tick - i) % times.length];
            }
            recent = sum / (count * budget);
            average = server.getAverageTickTimeNanos() / budget;
        }

        final int before = this.current;
        // availableProcessors follows the container's quota while the server runs
        final int cores = Math.min(this.bootCores, Runtime.getRuntime().availableProcessors());
        final int max = allCores ? Math.max(this.base, cores) : maxWorkers(cores, this.base);
        final int workers = this.next(recent, average, MoonriseCommon.SERVER_GROUP.hasAnyTasks(), max);
        if (workers != before) {
            this.apply(workers);
        }
    }

    private void apply(final int workers) {
        synchronized (AdaptiveChunkWorkers.class) {
            if (this.stopped) {
                return;
            }
            // removed workers finish the task they are running first
            MoonriseCommon.WORKER_POOL.adjustThreadCount(workers);
            MoonriseCommon.chunkSystemWorkerThreads = workers;
        }
        LOGGER.debug("Chunk workers: {}", workers);
    }
}