package io.papermc.paper.fastpaper.pregen;

import ca.spottedleaf.concurrentutil.util.Priority;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.common.util.MoonriseCommon;
import ca.spottedleaf.moonrise.patches.chunk_system.level.ChunkSystemServerLevel;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkTaskScheduler;
import ca.spottedleaf.moonrise.patches.chunk_system.ticket.ChunkSystemTicketType;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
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
 * chunk system's workers generate them, and the main thread only adds and removes tickets in batches.
 */
@NullMarked
final class PregenTask implements Runnable {
    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final boolean KEEP_FRONT_LOADED = Boolean.parseBoolean(System.getProperty("fastpaper.pregen.keepFrontLoaded", "true"));
    /** Loads chunks without ticking them. */
    private static final TicketType TICKET = ChunkSystemTicketType.create("fastpaper:pregen", Long::compare, 0L, TicketType.FLAG_LOADING);
    private static final Long TICKET_ID = 0L;
    private static final int FULL_LEVEL = ChunkLevel.byStatus(FullChunkStatus.FULL);
    private static final int BATCH = 64;
    private static final int MIN_BATCH = 16;
    /** Saved chunks are read from disk in slices of this size, so that requests are never held up for long. */
    private static final int SCAN_SLICE = 128;
    private static final int MAX_ATTEMPTS = 3;
    private static final long VERIFY_DELAY_NANOS = 10_000_000_000L;
    private static final long LAST_VERIFY_DELAY_NANOS = 3_000_000_000L;
    private static final long FINISH_WAIT_NANOS = 120_000_000_000L;

    final String world;
    final PregenArea area;
    final long total;
    private final ServerLevel level;
    private final Path file;
    private final Run run;
    private volatile int limit;
    private volatile boolean paused;
    /** No more work and no more writes to the progress file. */
    private volatile boolean closed;

    PregenTask(final ServerLevel level, final PregenState state) {
        this.level = level;
        this.world = Pregen.keyOf(level);
        this.file = PregenState.fileOf(level);
        this.area = state.area();
        this.total = this.area.totalChunks();
        this.limit = state.limit();
        this.paused = state.paused();
        this.run = new Run(level, state);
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

    /** Whether the task wants chunks right now. */
    boolean isWorking() {
        return !this.closed && !this.paused && this.run.hold == null && !this.run.finishing;
    }

    void setLimit(final int limit) {
        this.limit = limit;
        this.persist();
    }

    void cancel() {
        this.close();
        Pregen.ended(this); // the world is free for a new task right away
    }

    /** Ends the task and forgets its progress. After a cancel this does nothing: the file may be a new task's. */
    private synchronized void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;
        try {
            Files.deleteIfExists(this.file);
        } catch (final IOException e) {
            LOGGER.warn("[Pregen] {}: could not delete {}", this.name(), this.file, e);
        }
    }

    synchronized void persist() {
        if (this.closed) {
            return;
        }
        try {
            this.run.snapshot().write(this.file);
        } catch (final IOException e) {
            LOGGER.warn("[Pregen] {}: could not save progress; it continues from the last saved point after a restart", this.name(), e);
        }
    }

    String describe() {
        final Run current = this.run;
        final long done = current.done.get();
        // rounded down, so 100% only shows once everything is done
        final double percent = this.total == 0L ? 100.0 : Math.floor(done * 10000.0 / this.total) / 100.0;
        final StringBuilder text = new StringBuilder(String.format(Locale.ROOT, "%,d of %,d chunks (%.2f%%)", done, this.total, percent));
        if (current.finishing) {
            text.append(", saving the last chunks");
        } else if (this.paused) {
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

    @Override
    public void run() {
        PregenHooks.ACTIVE.add(this.level);
        try {
            if (this.run.loop()) {
                this.close();
            }
            // Otherwise the last saved progress stands. It is not written again here: the world may be unloaded, and its
            // folder deleted or replaced.
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (final Throwable t) {
            LOGGER.error("[Pregen] {}: stopped by an error; it continues from its last saved progress after a restart", this.name(), t);
        } finally {
            PregenHooks.ACTIVE.remove(this.level);
            this.run.end();
            Pregen.ended(this);
        }
    }

    /** A cell being worked on. */
    private static final class Cell {
        final long ordinal;
        final long[] keys;
        final boolean rowsAlongZ;
        /** Next key to look at. */
        int position;
        /** Requested chunks that are not full yet, plus one until every key was looked at. */
        final AtomicInteger remaining = new AtomicInteger(1);
        /** Chunks given up on; verification does not wait for them. */
        final LongSet failed = LongSets.synchronize(new LongOpenHashSet());
        /** Requested chunks not seen complete on disk yet. */
        LongArrayList unverified = new LongArrayList();
        LongArrayList stillUnverified = new LongArrayList();
        int verifyPosition;
        /** When to look at the unverified chunks. */
        volatile long checkFrom;

        Cell(final long ordinal, final PregenArea area) {
            this.ordinal = ordinal;
            this.keys = area.chunksOf(ordinal);
            this.rowsAlongZ = PregenArea.rowsAlongZ(ordinal);
        }
    }

    private record Request(Cell cell, long key, long row, int attempts) {
    }

    /** A full chunk whose ticket is kept for the rows after it. */
    private record Held(long key, long row) {
    }

    private final class Run {
        final ServerLevel level;
        final ChunkTaskScheduler scheduler;
        final long cellCount = PregenTask.this.area.cellCount();

        final AtomicLong done;
        final AtomicLong generated = new AtomicLong();
        final AtomicInteger failed = new AtomicInteger();
        final AtomicInteger inFlight = new AtomicInteger();
        final Queue<Request> retries = new ConcurrentLinkedQueue<>();
        final Queue<Held> held = new ConcurrentLinkedQueue<>();
        final AtomicInteger heldCount = new AtomicInteger();
        volatile @Nullable String hold;
        /** Every chunk is generated; only the last saves are waited for. */
        volatile boolean finishing;
        private volatile boolean ended;

        // guarded by this
        private final ArrayDeque<Long> redo;
        private final List<Cell> open = new ArrayList<>();
        private long next;
        private long verifiedDone;

        // used by the task's thread only
        private final ArrayDeque<Request> ready = new ArrayDeque<>();
        private @Nullable Cell scanning;
        private final Long2BooleanOpenHashMap missingRegions = new Long2BooleanOpenHashMap();
        private long row;
        private int rowCoordinate;
        private long submittedRow;
        private int maxLoaded = 64;
        private double window;
        private double throttle = 1.0;
        private double rate;
        private double allowance;
        private long sessionMillis;

        private volatile long activeMillis;
        private volatile double currentRate;
        private volatile double averageRate;
        private volatile double processedRate;

        Run(final ServerLevel level, final PregenState state) {
            this.level = level;
            this.scheduler = ((ChunkSystemServerLevel) level).moonrise$getChunkTaskScheduler();
            this.redo = new ArrayDeque<>(state.unverified());
            this.next = state.nextCell();
            this.verifiedDone = state.done();
            this.done = new AtomicLong(state.done());
            this.activeMillis = state.activeMillis();
        }

        synchronized PregenState snapshot() {
            final List<Long> unverified = new ArrayList<>(this.redo);
            for (final Cell cell : this.open) {
                unverified.add(cell.ordinal);
            }
            return new PregenState(PregenTask.this.area, PregenTask.this.limit, PregenTask.this.paused,
                this.next, unverified, this.verifiedDone, this.activeMillis);
        }

        String speedText() {
            final StringBuilder text = new StringBuilder(
                String.format(Locale.ROOT, ", %.1f chunks/s (average %.1f)", this.currentRate, this.averageRate));
            if (this.processedRate > 0.01) {
                text.append(", about ").append(duration((long) ((PregenTask.this.total - this.done.get()) / this.processedRate))).append(" left");
            }
            return text.toString();
        }

        private boolean alive() {
            return !PregenTask.this.closed && !Pregen.stopping() && !this.scheduler.hasShutdown()
                && MinecraftServer.getServer().getLevel(this.level.dimension()) == this.level;
        }

        /** Returns true once every chunk is generated and saved, false when the work has to stop early. */
        boolean loop() throws InterruptedException {
            long lastSecond = System.nanoTime();
            long lastDone = this.done.get();
            long lastGenerated = 0L;
            long lastLog = lastSecond;
            long logDone = lastDone;
            long logGenerated = 0L;
            long finishedAt = 0L;
            this.allowance = PregenTask.this.limit;
            this.updateHold();
            this.updateWindow();
            Pregen.updateWorkers();

            while (this.alive()) {
                final long now = System.nanoTime();
                final long elapsed = now - lastSecond;
                if (elapsed >= 1_000_000_000L) {
                    final double seconds = elapsed / 1.0e9;
                    final long doneNow = this.done.get();
                    final long generatedNow = this.generated.get();
                    final boolean working = PregenTask.this.isWorking();
                    if (working) {
                        this.activeMillis += elapsed / 1_000_000L;
                        this.sessionMillis += elapsed / 1_000_000L;
                        this.averageRate = generatedNow * 1000.0 / this.sessionMillis;
                        this.rate = this.rate * 0.7 + (generatedNow - lastGenerated) / seconds * 0.3;
                        final double processed = (doneNow - lastDone) / seconds;
                        this.processedRate = this.processedRate == 0.0 ? processed : this.processedRate * 0.97 + processed * 0.03;
                    }
                    lastSecond = now;
                    lastDone = doneNow;
                    lastGenerated = generatedNow;
                    PregenHooks.ACTIVE.add(this.level); // a cancelled task of the same world removes it when it ends
                    this.updateHold();
                    this.updateWindow();
                    Pregen.updateWorkers();

                    final long logNanos = Pregen.LOG_INTERVAL_SECONDS * 1_000_000_000L;
                    if (now - lastLog >= Math.max(logNanos, 5_000_000_000L)) {
                        this.currentRate = (generatedNow - logGenerated) / ((now - lastLog) / 1.0e9);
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
                final boolean idle = PregenTask.this.paused || this.hold != null;
                final boolean more = idle || this.request();
                this.releaseHeld(idle || !more);
                this.verifySome(now);

                if (!more && this.inFlight.get() == 0 && this.retries.isEmpty()) {
                    if (finishedAt == 0L) {
                        finishedAt = now;
                        this.finishing = true;
                        Pregen.updateWorkers();
                        LOGGER.info("[Pregen] {}: finished. {} chunks ready, {} generated since the task was last started, {} failed, {} of work.",
                            PregenTask.this.name(), this.done.get() - this.failed.get(), this.generated.get(), this.failed.get(),
                            duration(this.activeMillis / 1000L));
                        synchronized (this) {
                            for (final Cell cell : this.open) {
                                cell.checkFrom = now + LAST_VERIFY_DELAY_NANOS;
                            }
                        }
                    }
                    final boolean allSaved;
                    synchronized (this) {
                        allSaved = this.open.isEmpty();
                    }
                    // chunks a player keeps loaded are saved by the normal autosave
                    if (allSaved || now - finishedAt >= FINISH_WAIT_NANOS) {
                        return true;
                    }
                }
                if (this.scanning == null || idle || !this.ready.isEmpty()) {
                    // the window holds about a second of work, so topping it up this often keeps the workers busy
                    Thread.sleep(idle || this.finishing ? 100L : 20L);
                }
            }
            // a stopping server saves every loaded chunk
            return this.finishing && Pregen.stopping();
        }

        /**
         * Aims for one second of queued work, but never less than keeps every worker busy from the start: a chunk
         * needs unfinished neighbours up to 11 away, so the first ones take far longer than the later ones.
         */
        private void updateWindow() {
            final long heapMegabytes = Runtime.getRuntime().maxMemory() >> 20;
            this.maxLoaded = (int) Math.clamp(heapMegabytes / 8L / Pregen.workingTasks(), 32L, 4096L);
            final int max = Pregen.MAX_IN_FLIGHT > 0 ? Pregen.MAX_IN_FLIGHT : this.maxLoaded;
            if (Pregen.MAX_MSPT > 0) {
                final double mspt = MinecraftServer.getServer().getAverageTickTimeNanos() / 1.0e6;
                this.throttle = mspt > Pregen.MAX_MSPT ? Math.max(0.02, this.throttle * 0.7) : Math.min(1.0, this.throttle * 1.15);
            }
            final int least = 128 + 64 * Math.max(1, MoonriseCommon.chunkSystemWorkerThreads);
            this.window = Math.max(1.0, Math.min(max, Math.max(least, this.rate)) * this.throttle);

            final int limit = PregenTask.this.limit;
            this.allowance = limit > 0 ? Math.min(limit, Math.max(this.allowance, 0.0) + limit) : 0.0;
        }

        private void updateHold() {
            final String reason = Pregen.holdReason(this.hold != null);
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
                final boolean more = this.ready.size() >= BATCH || this.scan();
                if (this.ready.isEmpty()) {
                    return more;
                }
                final int limit = PregenTask.this.limit;
                int space = (int) this.window - this.inFlight.get();
                int smallest = Math.min(MIN_BATCH, (int) this.window);
                if (limit > 0) {
                    space = Math.min(space, (int) this.allowance);
                    smallest = Math.min(smallest, limit);
                }
                // each batch costs the main thread one ticket update, so single chunks are not worth sending
                if (space < Math.min(smallest, this.ready.size())) {
                    return true;
                }
                final Request[] batch = new Request[Math.min(Math.min(space, BATCH), this.ready.size())];
                for (int i = 0; i < batch.length; ++i) {
                    batch[i] = this.ready.poll();
                    this.submittedRow = Math.max(this.submittedRow, batch[i].row());
                }
                this.allowance -= batch.length;
                this.inFlight.addAndGet(batch.length);
                this.scheduler.scheduleChunkTask(() -> this.submit(batch), Priority.NORMAL);
            }
        }

        /** Queues the next unfinished chunks, looking at a limited number of saved ones. Returns false when none is left. */
        private boolean scan() {
            int reads = 0;
            while (this.ready.size() < BATCH && reads < SCAN_SLICE) {
                Cell cell = this.scanning;
                if (cell == null) {
                    cell = this.openCell();
                    if (cell == null) {
                        return !this.ready.isEmpty();
                    }
                    this.scanning = cell;
                    this.missingRegions.clear();
                    this.rowCoordinate = Integer.MIN_VALUE;
                }
                if (cell.position == cell.keys.length) {
                    this.scanning = null;
                    if (cell.unverified.isEmpty()) {
                        this.closeCell(cell);
                    }
                    cell.checkFrom = System.nanoTime() + VERIFY_DELAY_NANOS;
                    cell.remaining.decrementAndGet();
                    continue;
                }
                final long key = cell.keys[cell.position++];
                final int chunkX = CoordinateUtils.getChunkX(key);
                final int chunkZ = CoordinateUtils.getChunkZ(key);
                final int coordinate = cell.rowsAlongZ ? chunkZ : chunkX;
                if (coordinate != this.rowCoordinate) {
                    this.rowCoordinate = coordinate;
                    ++this.row;
                }
                final long region = CoordinateUtils.getChunkKey(chunkX >> PregenArea.REGION_SHIFT, chunkZ >> PregenArea.REGION_SHIFT);
                final boolean missing;
                if (this.missingRegions.containsKey(region)) {
                    missing = this.missingRegions.get(region);
                } else {
                    missing = ChunkScan.regionMissing(this.level, key);
                    this.missingRegions.put(region, missing);
                }
                if (!missing) {
                    ++reads;
                    if (ChunkScan.read(this.level, key) == ChunkScan.Saved.FULL) {
                        this.done.incrementAndGet();
                        continue;
                    }
                }
                cell.unverified.add(key);
                cell.remaining.incrementAndGet();
                this.ready.add(new Request(cell, key, this.row, 0));
            }
            return true;
        }

        private synchronized @Nullable Cell openCell() {
            while (true) {
                final Long again = this.redo.poll();
                if (again == null && this.next >= this.cellCount) {
                    return null;
                }
                final Cell cell = new Cell(again != null ? again : this.next++, PregenTask.this.area);
                if (cell.keys.length != 0) {
                    this.open.add(cell);
                    return cell;
                }
            }
        }

        private synchronized void closeCell(final Cell cell) {
            if (this.open.remove(cell)) {
                this.verifiedDone += cell.keys.length;
            }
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

        private void removeTicket(final long key) {
            this.scheduler.chunkHolderManager.removeTicketAtLevel(TICKET, key, FULL_LEVEL, TICKET_ID);
        }

        /** Main thread, once the chunk is full, or with {@code full} false when it could not get there. */
        private void completed(final Request request, final boolean full) {
            if (full) {
                if (KEEP_FRONT_LOADED) {
                    this.held.add(new Held(request.key(), request.row()));
                    this.heldCount.incrementAndGet();
                    if (this.ended) {
                        this.end();
                    }
                } else {
                    this.removeTicket(request.key());
                }
                this.generated.incrementAndGet();
                this.finish(request.cell());
            } else {
                this.removeTicket(request.key());
                this.retries.add(request);
            }
            this.inFlight.decrementAndGet();
        }

        /**
         * Lets go of full chunks once the row after them is requested. Until then their tickets keep the unfinished
         * chunks ahead in memory, which would otherwise be saved and read back for the next row.
         */
        private void releaseHeld(final boolean all) {
            final LongArrayList keys = new LongArrayList();
            Held first;
            while ((first = this.held.peek()) != null
                && (all || first.row() <= this.submittedRow - 2L || this.heldCount.get() > this.maxLoaded)) {
                this.held.poll();
                this.heldCount.decrementAndGet();
                keys.add(first.key());
            }
            if (!keys.isEmpty()) {
                this.scheduler.scheduleChunkTask(() -> keys.forEach(this::removeTicket), Priority.NORMAL);
            }
        }

        /** Gives back every ticket; chunks that finish later give theirs back themselves. */
        void end() {
            this.ended = true;
            if (!this.scheduler.hasShutdown()) {
                Held left;
                final LongArrayList keys = new LongArrayList();
                while ((left = this.held.poll()) != null) {
                    keys.add(left.key());
                }
                if (!keys.isEmpty()) {
                    this.scheduler.scheduleChunkTask(() -> keys.forEach(this::removeTicket), Priority.NORMAL);
                }
            }
        }

        private void finish(final Cell cell) {
            this.done.incrementAndGet();
            cell.checkFrom = System.nanoTime() + VERIFY_DELAY_NANOS;
            cell.remaining.decrementAndGet();
        }

        private void collectFailures() {
            Request request;
            while (this.alive() && (request = this.retries.poll()) != null) {
                if (request.attempts() + 1 < MAX_ATTEMPTS) {
                    this.ready.addFirst(new Request(request.cell(), request.key(), request.row(), request.attempts() + 1));
                    continue;
                }
                LOGGER.warn("[Pregen] {}: chunk {}, {} could not be generated after {} attempts, skipping it", PregenTask.this.name(),
                    CoordinateUtils.getChunkX(request.key()), CoordinateUtils.getChunkZ(request.key()), MAX_ATTEMPTS);
                this.failed.incrementAndGet();
                request.cell().failed.add(request.key());
                this.finish(request.cell());
            }
        }

        /** Checks some chunks of a finished cell on disk, and forgets the cell once all of its chunks are saved. */
        private void verifySome(final long now) {
            Cell due = null;
            synchronized (this) {
                for (final Cell cell : this.open) {
                    if (cell.remaining.get() == 0 && now - cell.checkFrom >= 0L) {
                        due = cell;
                        break;
                    }
                }
            }
            if (due == null) {
                return;
            }
            final int end = Math.min(due.unverified.size(), due.verifyPosition + SCAN_SLICE);
            for (; due.verifyPosition < end; ++due.verifyPosition) {
                final long key = due.unverified.getLong(due.verifyPosition);
                if (!due.failed.contains(key) && ChunkScan.read(this.level, key) == ChunkScan.Saved.INCOMPLETE) {
                    due.stillUnverified.add(key);
                }
            }
            if (end < due.unverified.size()) {
                return;
            }
            due.unverified = due.stillUnverified;
            due.stillUnverified = new LongArrayList();
            due.verifyPosition = 0;
            due.checkFrom = System.nanoTime() + (this.finishing ? LAST_VERIFY_DELAY_NANOS : VERIFY_DELAY_NANOS);
            if (due.unverified.isEmpty()) {
                this.closeCell(due);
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
