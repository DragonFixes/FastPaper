package io.papermc.paper.fastpaper.pregen;

import ca.spottedleaf.concurrentutil.util.Priority;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.common.util.MoonriseCommon;
import ca.spottedleaf.moonrise.patches.chunk_system.level.ChunkSystemServerLevel;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkTaskScheduler;
import ca.spottedleaf.moonrise.patches.chunk_system.ticket.ChunkSystemTicketType;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * One world's pregeneration. The task's own thread decides which chunks are needed and when to ask for them; the
 * chunk system's workers generate them, and the main thread only adds tickets in batches.
 */
@NullMarked
final class PregenTask implements Runnable {
    private static final Logger LOGGER = LogUtils.getClassLogger();
    /** Loads chunks without ticking them. */
    private static final TicketType TICKET = ChunkSystemTicketType.create("fastpaper:pregen", Long::compare, 0L, TicketType.FLAG_LOADING);
    private static final Long TICKET_ID = 0L;
    private static final int FULL_LEVEL = ChunkLevel.byStatus(FullChunkStatus.FULL);
    private static final int BATCH = 64;
    private static final int MAX_ATTEMPTS = 3;
    /** Chunks unload about 5 s after their ticket goes, and are written right after. */
    private static final long VERIFY_DELAY_NANOS = 10_000_000_000L;
    private static final long FINISH_WAIT_NANOS = 120_000_000_000L;

    final String world;
    final PregenArea area;
    final long total;
    private volatile int limit;
    private volatile boolean paused;
    private volatile boolean cancelled;
    private volatile @Nullable Run run;

    private volatile PregenState saved;

    PregenTask(final PregenState state) {
        this.world = state.world();
        this.area = state.area();
        this.total = this.area.totalChunks();
        this.limit = state.limit();
        this.paused = state.paused();
        this.saved = state;
    }

    String name() {
        return Pregen.shortName(this.world);
    }

    void setPaused(final boolean paused) {
        this.paused = paused;
        this.persist();
    }

    boolean isPaused() {
        return this.paused;
    }

    void setLimit(final int limit) {
        this.limit = limit;
        this.persist();
    }

    void cancel() {
        this.cancelled = true;
        this.deleteFile();
        Pregen.ended(this); // the world is free for a new task right away
    }

    private synchronized void deleteFile() {
        try {
            Files.deleteIfExists(PregenState.fileOf(this.world));
        } catch (final IOException e) {
            LOGGER.warn("[Pregen] {}: could not delete the progress file", this.name(), e);
        }
    }

    synchronized void persist() {
        if (this.cancelled) {
            return;
        }
        final Run current = this.run;
        final PregenState before = this.saved;
        this.saved = current != null ? current.snapshot() : new PregenState(this.world, this.area, this.limit, this.paused,
            before.nextRegion(), before.unverified(), before.done(), before.activeMillis());
        try {
            this.saved.write();
        } catch (final IOException e) {
            LOGGER.warn("[Pregen] {}: could not save progress; it continues from the last saved point after a restart", this.name(), e);
        }
    }

    String describe() {
        final Run current = this.run;
        final long done = current != null ? current.done.get() : this.saved.done();
        final StringBuilder text = new StringBuilder(progress(done));
        if (current == null) {
            return text.append(this.paused ? ", paused" : ", waiting for the world to load").toString();
        }
        if (this.paused) {
            text.append(", paused");
        } else if (current.hold != null) {
            text.append(", waiting: ").append(current.hold);
        } else {
            text.append(current.speedText());
        }
        if (this.limit > 0) {
            text.append(", limit ").append(this.limit).append(" chunks/s");
        }
        if (current.failed.get() > 0) {
            text.append(", ").append(current.failed.get()).append(" failed");
        }
        return text.toString();
    }

    private String progress(final long done) {
        // rounded down, so 100% only shows once everything is done
        final double percent = this.total == 0L ? 100.0 : Math.floor(done * 10000.0 / this.total) / 100.0;
        return String.format(Locale.ROOT, "%,d of %,d chunks (%.2f%%)", done, this.total, percent);
    }

    static @Nullable ServerLevel findLevel(final String world) {
        for (final ServerLevel level : MinecraftServer.getServer().getAllLevels()) {
            if (level.dimension().identifier().toString().equals(world)) {
                return level;
            }
        }
        return null;
    }

    @Override
    public void run() {
        try {
            while (!this.cancelled && !Pregen.stopping()) {
                final ServerLevel level = findLevel(this.world);
                if (level == null || scheduler(level).hasShutdown()) {
                    Thread.sleep(1000L);
                    continue;
                }
                final Run current = new Run(level, this.saved);
                this.run = current;
                try {
                    if (current.loop()) {
                        synchronized (this) {
                            if (!this.cancelled) { // after a cancel, the file may be a new task's
                                this.cancelled = true; // no later write may bring the file back
                                this.deleteFile();
                            }
                        }
                        return;
                    }
                    this.persist();
                } finally {
                    this.run = null;
                }
                if (!this.cancelled && !Pregen.stopping()) {
                    LOGGER.info("[Pregen] {}: the world was unloaded; continuing when it is loaded again", this.name());
                }
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (final Throwable t) {
            LOGGER.error("[Pregen] {}: stopped by an error; progress is kept and it continues after a restart", this.name(), t);
        } finally {
            Pregen.ended(this);
        }
    }

    private static ChunkTaskScheduler scheduler(final ServerLevel level) {
        return ((ChunkSystemServerLevel) level).moonrise$getChunkTaskScheduler();
    }

    /** A region being worked on. */
    private static final class Region {
        final long ordinal;
        final int chunks;
        final AtomicInteger remaining;
        /** Chunks given up on; verification does not wait for them. */
        final LongSet failed = LongSets.synchronize(new LongOpenHashSet());
        long[] unverified;
        /** When the region's chunks were last seen complete or checked. */
        volatile long checkFrom;

        Region(final long ordinal, final long[] chunks) {
            this.ordinal = ordinal;
            this.chunks = chunks.length;
            this.remaining = new AtomicInteger(chunks.length);
            this.unverified = chunks;
        }
    }

    private record Request(Region region, long key, int attempts) {
    }

    /** The work on one loaded instance of the world. */
    private final class Run {
        final ServerLevel level;
        final ChunkTaskScheduler scheduler;
        final long regionCount = PregenTask.this.area.regionCount();

        final AtomicLong done;
        final AtomicLong generated = new AtomicLong();
        final AtomicInteger failed = new AtomicInteger();
        final AtomicInteger inFlight = new AtomicInteger();
        final Queue<Request> retries = new ConcurrentLinkedQueue<>();
        volatile @Nullable String hold;

        // guarded by this
        private final ArrayDeque<Long> redo;
        private final List<Region> open = new ArrayList<>();
        private long next;
        private long verifiedDone;

        private final ArrayDeque<Request> ready = new ArrayDeque<>();
        private volatile long activeMillis;
        private long sessionMillis;

        private double window;
        private double throttle = 1.0;
        private double rate;
        private volatile double currentRate;
        private volatile double processedRate;
        private double allowance;

        Run(final ServerLevel level, final PregenState state) {
            this.level = level;
            this.scheduler = scheduler(level);
            this.redo = new ArrayDeque<>(state.unverified());
            this.next = state.nextRegion();
            this.verifiedDone = state.done();
            this.done = new AtomicLong(state.done());
            this.activeMillis = state.activeMillis();
            this.window = minWindow();
        }

        synchronized PregenState snapshot() {
            final List<Long> unverified = new ArrayList<>(this.redo);
            for (final Region region : this.open) {
                unverified.add(region.ordinal);
            }
            return new PregenState(PregenTask.this.world, PregenTask.this.area, PregenTask.this.limit, PregenTask.this.paused,
                this.next, unverified, this.verifiedDone, this.activeMillis);
        }

        String speedText() {
            final double average = this.sessionMillis <= 0L ? 0.0 : this.generated.get() * 1000.0 / this.sessionMillis;
            final StringBuilder text = new StringBuilder(String.format(Locale.ROOT, ", %.1f chunks/s (average %.1f)", this.currentRate, average));
            if (this.processedRate > 0.01) {
                text.append(", about ").append(duration((long) ((PregenTask.this.total - this.done.get()) / this.processedRate))).append(" left");
            }
            return text.toString();
        }

        private boolean alive() {
            return !PregenTask.this.cancelled && !Pregen.stopping() && !this.scheduler.hasShutdown()
                && findLevel(PregenTask.this.world) == this.level;
        }

        /** Returns true once every chunk is generated, false when the work has to stop early. */
        boolean loop() throws InterruptedException {
            long lastSecond = System.nanoTime();
            long lastDone = this.done.get();
            long lastGenerated = 0L;
            long lastLog = lastSecond;
            long logDone = lastDone;
            long logGenerated = 0L;
            long finishedAt = 0L;

            while (this.alive()) {
                final long now = System.nanoTime();
                final long elapsed = now - lastSecond;
                if (elapsed >= 1_000_000_000L) {
                    final double seconds = elapsed / 1.0e9;
                    final long doneNow = this.done.get();
                    final long generatedNow = this.generated.get();
                    final boolean working = !PregenTask.this.paused && this.hold == null;
                    if (working) {
                        this.activeMillis += elapsed / 1_000_000L;
                        this.sessionMillis += elapsed / 1_000_000L;
                        this.rate = this.rate * 0.7 + (generatedNow - lastGenerated) / seconds * 0.3;
                        final double processed = (doneNow - lastDone) / seconds;
                        this.processedRate = this.processedRate == 0.0 ? processed : this.processedRate * 0.97 + processed * 0.03;
                    }
                    lastSecond = now;
                    lastDone = doneNow;
                    lastGenerated = generatedNow;
                    this.updateHold();
                    this.updateWindow();

                    final long logNanos = Pregen.LOG_INTERVAL_SECONDS * 1_000_000_000L;
                    if (now - lastLog >= Math.max(logNanos, 5_000_000_000L)) {
                        final double logSeconds = (now - lastLog) / 1.0e9;
                        this.currentRate = (generatedNow - logGenerated) / logSeconds;
                        if (logNanos > 0L && working && doneNow != logDone) {
                            LOGGER.info("[Pregen] {}: {}", PregenTask.this.name(), PregenTask.this.describe());
                        }
                        lastLog = now;
                        logDone = doneNow;
                        logGenerated = generatedNow;
                        PregenTask.this.persist();
                    }
                }

                this.collectFailures();
                this.verifyOne(now);

                final boolean exhausted;
                if (!PregenTask.this.paused && this.hold == null) {
                    exhausted = !this.request();
                } else {
                    exhausted = false;
                }

                if (exhausted && this.inFlight.get() == 0 && this.retries.isEmpty() && this.ready.isEmpty()) {
                    if (finishedAt == 0L) {
                        finishedAt = now;
                    }
                    final boolean allSaved;
                    synchronized (this) {
                        allSaved = this.open.isEmpty();
                    }
                    // chunks a player keeps loaded are saved by the normal autosave
                    if (allSaved || now - finishedAt >= FINISH_WAIT_NANOS) {
                        LOGGER.info("[Pregen] {}: finished. {} chunks ready, {} generated in this run, {} failed, {} of work.",
                            PregenTask.this.name(), this.done.get() - this.failed.get(), this.generated.get(), this.failed.get(),
                            duration(this.activeMillis / 1000L));
                        return true;
                    }
                }
                Thread.sleep(exhausted || PregenTask.this.paused || this.hold != null ? 100L : 5L);
            }
            return false;
        }

        private int minWindow() {
            return 32 + 8 * Math.max(1, MoonriseCommon.chunkSystemWorkerThreads);
        }

        /**
         * Aims for one second of queued work. While workers are idle, chunks finish faster than that and the window
         * grows; once they are busy the speed stops rising and so does the window.
         */
        private void updateWindow() {
            final int max;
            if (Pregen.MAX_IN_FLIGHT > 0) {
                max = Pregen.MAX_IN_FLIGHT;
            } else {
                final long heapMegabytes = Runtime.getRuntime().maxMemory() >> 20;
                max = (int) Math.clamp(heapMegabytes / 8L / Pregen.runningTasks(), 32L, 4096L);
            }
            if (Pregen.MAX_MSPT > 0) {
                final double mspt = MinecraftServer.getServer().getAverageTickTimeNanos() / 1.0e6;
                this.throttle = mspt > Pregen.MAX_MSPT ? Math.max(0.02, this.throttle * 0.7) : Math.min(1.0, this.throttle * 1.15);
            }
            this.window = Math.max(1.0, Math.min(max, Math.max(this.minWindow(), this.rate)) * this.throttle);

            final int limit = PregenTask.this.limit;
            this.allowance = limit > 0 ? Math.min(limit, Math.max(this.allowance, 0.0) + limit) : 0.0;
        }

        private void updateHold() {
            final String reason = Pregen.holdReason(this.level, this.hold != null);
            final String before = this.hold;
            this.hold = reason;
            if (PregenTask.this.paused) {
                return;
            }
            if (reason != null && before == null) {
                LOGGER.warn("[Pregen] {}: paused, {}. It continues by itself once that is resolved.", PregenTask.this.name(), reason);
            } else if (reason == null && before != null) {
                LOGGER.info("[Pregen] {}: continuing.", PregenTask.this.name());
            }
        }

        /** Asks for chunks until the window is full. Returns false when no chunk is left to ask for. */
        private boolean request() {
            while (true) {
                int space = (int) this.window - this.inFlight.get();
                if (PregenTask.this.limit > 0) {
                    space = Math.min(space, (int) this.allowance);
                }
                // wait for a fair batch rather than sending single chunks to the main thread
                final int smallest = Math.min(8, (int) this.window);
                if (space <= 0 || space < (PregenTask.this.limit > 0 ? Math.min(smallest, PregenTask.this.limit) : smallest)) {
                    return true;
                }
                if (this.ready.isEmpty() && !this.openRegion()) {
                    return false;
                }
                if (this.ready.isEmpty()) {
                    if (!this.alive()) {
                        return true;
                    }
                    continue; // the region was already complete
                }
                final Request[] batch = new Request[Math.min(Math.min(space, BATCH), this.ready.size())];
                for (int i = 0; i < batch.length; ++i) {
                    batch[i] = this.ready.poll();
                }
                this.allowance -= batch.length;
                this.inFlight.addAndGet(batch.length);
                this.scheduler.scheduleChunkTask(() -> this.submit(batch), Priority.NORMAL);
            }
        }

        /** Opens the next region and queues its unfinished chunks. Returns false when none is left. */
        private boolean openRegion() {
            final long ordinal;
            final Region region;
            synchronized (this) {
                final Long again = this.redo.peek();
                if (again == null && this.next >= this.regionCount) {
                    return false;
                }
                ordinal = again != null ? again : this.next;
                region = new Region(ordinal, PregenTask.this.area.chunksOf(ordinal));
                if (again != null) {
                    this.redo.poll();
                } else {
                    ++this.next;
                }
                if (region.chunks == 0) {
                    return true;
                }
                this.open.add(region);
            }
            final long[] keys = region.unverified;
            final boolean missing = ChunkScan.regionMissing(this.level, keys[0]);
            int complete = 0;
            for (final long key : keys) {
                if (!missing && ChunkScan.read(this.level, key) == ChunkScan.Saved.FULL) {
                    ++complete;
                } else {
                    this.ready.add(new Request(region, key, 0));
                }
            }
            if (complete > 0) {
                this.done.addAndGet(complete);
                if (region.remaining.addAndGet(-complete) == 0) {
                    synchronized (this) {
                        this.open.remove(region);
                        this.verifiedDone += region.chunks;
                    }
                }
            }
            return true;
        }

        /** Main thread. */
        private void submit(final Request[] batch) {
            final ChunkHolderManager holders = this.scheduler.chunkHolderManager;
            if (!this.alive()) {
                this.inFlight.addAndGet(-batch.length);
                return;
            }
            for (final Request request : batch) {
                holders.addTicketAtLevel(TICKET, request.key(), FULL_LEVEL, TICKET_ID);
            }
            holders.processTicketUpdates(); // once for the whole batch
            for (final Request request : batch) {
                this.scheduler.scheduleTickingState(
                    CoordinateUtils.getChunkX(request.key()), CoordinateUtils.getChunkZ(request.key()),
                    FullChunkStatus.FULL, false, Priority.NORMAL, chunk -> this.completed(request, chunk != null)
                );
            }
        }

        /** Main thread, once the chunk is full, or with {@code full} false when it could not get there. */
        private void completed(final Request request, final boolean full) {
            this.scheduler.chunkHolderManager.removeTicketAtLevel(TICKET, request.key(), FULL_LEVEL, TICKET_ID);
            if (full) {
                this.generated.incrementAndGet();
                this.finish(request.region());
            } else {
                this.retries.add(request);
            }
            this.inFlight.decrementAndGet();
        }

        private void finish(final Region region) {
            this.done.incrementAndGet();
            region.checkFrom = System.nanoTime() + VERIFY_DELAY_NANOS;
            region.remaining.decrementAndGet();
        }

        private void collectFailures() {
            Request request;
            while (this.alive() && (request = this.retries.poll()) != null) {
                if (request.attempts() + 1 < MAX_ATTEMPTS) {
                    this.ready.addFirst(new Request(request.region(), request.key(), request.attempts() + 1));
                    continue;
                }
                LOGGER.warn("[Pregen] {}: chunk {}, {} could not be generated after {} attempts, skipping it", PregenTask.this.name(),
                    CoordinateUtils.getChunkX(request.key()), CoordinateUtils.getChunkZ(request.key()), MAX_ATTEMPTS);
                this.failed.incrementAndGet();
                request.region().failed.add(request.key());
                this.finish(request.region());
            }
        }

        /** Checks one finished region on disk, and forgets it once all of its chunks are saved. */
        private void verifyOne(final long now) {
            Region due = null;
            synchronized (this) {
                for (final Region region : this.open) {
                    if (region.remaining.get() == 0 && now - region.checkFrom >= 0L) {
                        due = region;
                        break;
                    }
                }
            }
            if (due == null) {
                return;
            }
            final long[] left = new long[due.unverified.length];
            int count = 0;
            for (final long key : due.unverified) {
                if (!due.failed.contains(key) && ChunkScan.read(this.level, key) == ChunkScan.Saved.INCOMPLETE) {
                    left[count++] = key;
                }
            }
            due.unverified = Arrays.copyOf(left, count);
            due.checkFrom = System.nanoTime() + VERIFY_DELAY_NANOS;
            if (count == 0) {
                synchronized (this) {
                    this.open.remove(due);
                    this.verifiedDone += due.chunks;
                }
            }
        }
    }

    static String duration(final long seconds) {
        if (seconds >= 86400L) {
            return seconds / 86400L + "d " + seconds % 86400L / 3600L + "h";
        }
        if (seconds >= 3600L) {
            return seconds / 3600L + "h " + seconds % 3600L / 60L + "m";
        }
        return seconds >= 60L ? seconds / 60L + "m " + seconds % 60L + "s" : seconds + "s";
    }
}
