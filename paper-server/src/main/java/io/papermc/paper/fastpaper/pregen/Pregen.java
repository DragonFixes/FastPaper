package io.papermc.paper.fastpaper.pregen;

import ca.spottedleaf.moonrise.common.util.AdaptiveChunkWorkers;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/** The running pregeneration tasks, at most one per world, and the limits they share. */
@NullMarked
final class Pregen {
    private static final Logger LOGGER = LogUtils.getClassLogger();
    static final int MAX_MSPT = Integer.getInteger("fastpaper.pregen.maxMspt", 45);
    static final int DEFAULT_LIMIT = Math.max(0, Integer.getInteger("fastpaper.pregen.maxChunksPerSecond", 0));
    static final int MAX_IN_FLIGHT = Integer.getInteger("fastpaper.pregen.maxInFlight", 0);
    static final int LOG_INTERVAL_SECONDS = Math.max(0, Integer.getInteger("fastpaper.pregen.logIntervalSeconds", 10));
    private static final double MIN_FREE_DISK_GB = number("fastpaper.pregen.minFreeDiskGb", 2.0);
    private static final double MAX_SERVER_FOLDER_GB = number("fastpaper.pregen.maxServerFolderGb", 0.0);
    private static final int MIN_FREE_HEAP_PERCENT = Integer.getInteger("fastpaper.pregen.minFreeHeapPercent", 10);
    private static final boolean EXTRA_WORKERS = Boolean.parseBoolean(System.getProperty("fastpaper.pregen.extraWorkers", "true"));
    private static final boolean RESUME_ON_START = Boolean.parseBoolean(System.getProperty("fastpaper.pregen.resumeOnStart", "true"));
    private static final double GIGABYTE = 1024.0 * 1024.0 * 1024.0;
    private static final long FOLDER_CHECK_NANOS = 60_000_000_000L;

    private static final Map<String, PregenTask> TASKS = new ConcurrentSkipListMap<>();
    /** Worlds whose saved task was looked for; weak, so that unloaded worlds can be collected. */
    private static final Set<ServerLevel> CHECKED = Collections.newSetFromMap(new WeakHashMap<>());
    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static volatile double serverFolderGigabytes;

    private Pregen() {
    }

    private static double number(final String property, final double fallback) {
        try {
            return Double.parseDouble(System.getProperty(property, Double.toString(fallback)));
        } catch (final NumberFormatException e) {
            return fallback;
        }
    }

    static String shortName(final String world) {
        return world.startsWith("minecraft:") ? world.substring("minecraft:".length()) : world;
    }

    static boolean stopping() {
        final MinecraftServer server = MinecraftServer.getServer();
        return !server.isRunning() || server.hasStopped();
    }

    static Map<String, PregenTask> tasks() {
        return TASKS;
    }

    static int workingTasks() {
        int running = 0;
        for (final PregenTask task : TASKS.values()) {
            if (task.isWorking()) {
                ++running;
            }
        }
        return Math.max(1, running);
    }

    /** Lets the chunk system use every core while a task has work to do. */
    static void updateWorkers() {
        boolean working = false;
        for (final PregenTask task : TASKS.values()) {
            working |= task.isWorking();
        }
        AdaptiveChunkWorkers.requestAllCores(EXTRA_WORKERS && working);
    }

    static String keyOf(final ServerLevel level) {
        return level.dimension().identifier().toString();
    }

    /** Starts the background thread that continues the saved tasks of each world once it is loaded. Later calls do nothing. */
    static void start() {
        if (!STARTED.getAndSet(true)) {
            thread("FastPaper Pregen", Pregen::background).start();
        }
    }

    private static Thread thread(final String name, final Runnable run) {
        final Thread thread = new Thread(run, name);
        thread.setDaemon(true);
        return thread;
    }

    private static void background() {
        try {
            MinecraftServer server;
            while ((server = MinecraftServer.getServer()) == null || !server.isReady() || server.getTickCount() <= 0) {
                Thread.sleep(500L);
            }
            long nextFolderCheck = System.nanoTime();
            while (!stopping()) {
                for (final ServerLevel level : server.getAllLevels()) {
                    loadSaved(level);
                }
                if (MAX_SERVER_FOLDER_GB > 0.0 && !TASKS.isEmpty() && System.nanoTime() - nextFolderCheck >= 0L) {
                    serverFolderGigabytes = folderSize(Path.of("")) / GIGABYTE;
                    nextFolderCheck = System.nanoTime() + FOLDER_CHECK_NANOS;
                }
                Thread.sleep(1000L);
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Continues the task saved in a world's folder, if there is one. Each loaded world is looked at once. */
    static void loadSaved(final ServerLevel level) {
        synchronized (CHECKED) {
            if (!CHECKED.add(level)) {
                return;
            }
            final Path file = PregenState.fileOf(level);
            if (!Files.isRegularFile(file)) {
                return;
            }
            try {
                final PregenTask task = new PregenTask(level, PregenState.read(file));
                if (!RESUME_ON_START && !task.isPaused()) {
                    task.setPaused(true);
                }
                if (add(task)) {
                    LOGGER.info("[Pregen] {}: found an unfinished task, {}", task.name(), task.describe());
                } else {
                    CHECKED.remove(level); // the task of the world's previous instance is still ending
                }
            } catch (final IOException e) {
                LOGGER.warn("[Pregen] Could not read {}: {}", file, e.getMessage());
            }
        }
    }

    /** Runs the task, unless its world already has one. */
    static boolean add(final PregenTask task) {
        if (TASKS.putIfAbsent(task.world, task) != null) {
            return false;
        }
        final Thread thread = thread("FastPaper Pregen - " + task.name(), task);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        thread.start();
        return true;
    }

    static void ended(final PregenTask task) {
        TASKS.remove(task.world, task);
        updateWorkers();
    }

    /** Why no more chunks may be generated right now, or null. Once on hold, a little extra room is needed to go on. */
    static @Nullable String holdReason(final boolean onHold) {
        if (MIN_FREE_DISK_GB > 0.0) {
            try {
                final double free = Files.getFileStore(Path.of("")).getUsableSpace() / GIGABYTE;
                if (free < MIN_FREE_DISK_GB * (onHold ? 1.1 : 1.0)) {
                    return String.format(Locale.ROOT, "only %.1f GB of disk space is free (pregen.min-free-disk-gb is %s)", free, plain(MIN_FREE_DISK_GB));
                }
            } catch (final IOException e) {
                // the free space is unknown; the other limits still apply
            }
        }
        final double folder = serverFolderGigabytes;
        if (MAX_SERVER_FOLDER_GB > 0.0 && folder > MAX_SERVER_FOLDER_GB) {
            return String.format(Locale.ROOT, "the server folder is %.1f GB (pregen.max-server-folder-gb is %s)", folder, plain(MAX_SERVER_FOLDER_GB));
        }
        if (MIN_FREE_HEAP_PERCENT > 0) {
            final double free = freeHeapPercent();
            if (free < MIN_FREE_HEAP_PERCENT + (onHold ? 5 : 0)) {
                return String.format(Locale.ROOT, "only %.0f%% of the heap is free (pregen.min-free-heap-percent is %d)", free, MIN_FREE_HEAP_PERCENT);
            }
        }
        return null;
    }

    private static String plain(final double value) {
        return value == Math.rint(value) ? Long.toString((long) value) : Double.toString(value);
    }

    /** Free share of the heap as of the last garbage collection, so garbage does not count as used. */
    private static double freeHeapPercent() {
        long used = 0L;
        final List<MemoryPoolMXBean> pools = ManagementFactory.getMemoryPoolMXBeans();
        for (final MemoryPoolMXBean pool : pools) {
            if (pool.getType() == MemoryType.HEAP) {
                final MemoryUsage usage = pool.getCollectionUsage();
                if (usage != null) {
                    used += usage.getUsed();
                }
            }
        }
        return 100.0 - used * 100.0 / Runtime.getRuntime().maxMemory();
    }

    private static long folderSize(final Path root) {
        final long[] size = new long[1];
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(final Path file, final BasicFileAttributes attributes) {
                    size[0] += attributes.size();
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(final Path file, final IOException e) {
                    return FileVisitResult.CONTINUE; // deleted while walking, or not readable
                }

                @Override
                public FileVisitResult postVisitDirectory(final Path directory, final @Nullable IOException e) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (final IOException e) {
            LOGGER.warn("[Pregen] Could not measure the server folder", e);
        }
        return size[0];
    }
}
