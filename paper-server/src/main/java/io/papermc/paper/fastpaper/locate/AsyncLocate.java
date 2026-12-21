package io.papermc.paper.fastpaper.locate;

import com.mojang.datafixers.util.Pair;
import com.mojang.logging.LogUtils;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.commands.CommandResultCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * FastPaper - structure and biome searches for {@code /locate}, eyes of ender and dolphins run on locate threads
 * instead of the main thread, modelled on the Async Locator mod (bright_spark, MIT). A far search can take seconds;
 * on the main thread that freezes the server and can trip the watchdog.
 *
 * <p>On by default; {@code fastpaper.asyncLocate=false} ({@code async-locate.enabled: false} in
 * {@code config/fastpaper-global.yml}) turns it off. With it on, the answer arrives a few ticks later. Which callers use it:
 * <ul>
 *   <li>{@code /locate structure} and {@code /locate biome} typed by a player or the console. Command blocks,
 *       functions, {@code execute store} and {@code return run} still search on the main thread, since they read
 *       the command's result in the same tick. {@code /locate poi} always does: POI data is main-thread only.</li>
 *   <li>Eyes of ender: the eye is thrown when the stronghold is found, not on the click.</li>
 *   <li>Dolphins fed fish: the dolphin waits in place until the treasure is found.</li>
 * </ul>
 *
 * <p>{@link io.papermc.paper.event.world.StructuresLocateEvent} still fires on the calling thread before the search
 * starts. Results are handed back through the server's task queue, so every caller handles them on the main thread.
 */
public final class AsyncLocate {
    private static final Logger LOGGER = LogUtils.getLogger();

    public static volatile boolean enabled = flag("fastpaper.asyncLocate");
    public static volatile boolean command = flag("fastpaper.asyncLocate.command");
    public static volatile boolean eyeOfEnder = flag("fastpaper.asyncLocate.eyeOfEnder");
    public static volatile boolean dolphins = flag("fastpaper.asyncLocate.dolphins");

    private AsyncLocate() {
    }

    private static boolean flag(final String property) {
        return Boolean.parseBoolean(System.getProperty(property, "true"));
    }

    /**
     * Whether a {@code /locate} from this source searches off the main thread. Only sources whose result nobody
     * reads: a player or the console typing it, with no result callback ({@code execute store},
     * {@code return run}, command blocks) and output not suppressed (functions).
     */
    public static boolean forCommand(final CommandSourceStack source) {
        return enabled && command
            && source.callback() == CommandResultCallback.EMPTY
            && !source.isSilent()
            && (source.getEntity() instanceof ServerPlayer || source.source == source.getServer());
    }

    public static boolean forEyeOfEnder() {
        return enabled && eyeOfEnder;
    }

    public static boolean forDolphins() {
        return enabled && dolphins;
    }

    /**
     * Starts a search for the nearest of {@code structures}, like
     * {@link ChunkGenerator#findNearestMapStructure} without claiming the structure. Call on the thread that may
     * fire events: the locate event runs here, the search on a locate thread.
     */
    public static CompletableFuture<@Nullable Pair<BlockPos, Holder<Structure>>> structure(
        final ServerLevel level, final HolderSet<Structure> structures, final BlockPos origin, final int radius
    ) {
        final ChunkGenerator generator = level.getChunkSource().getGenerator();
        final ChunkGenerator.LocateRequest request = ChunkGenerator.prepareLocate(level, structures, origin, radius, false);
        if (request == null) {
            return CompletableFuture.completedFuture(null);
        }
        if (request.presetResult() != null) {
            return CompletableFuture.completedFuture(request.presetResult());
        }
        if (request.createReference()) {
            // A plugin asked for unexplored structures; claiming one raises reference counts the main thread owns.
            return CompletableFuture.completedFuture(generator.searchNearestMapStructure(
                level, request.structures(), request.origin(), request.radius(), true));
        }
        return submit(() -> {
            su.plo.matter.Globals.setupGlobals(level); // the secure seed and dimension are per thread
            return generator.searchNearestMapStructure(level, request.structures(), request.origin(), request.radius(), false);
        });
    }

    /** {@link #structure(ServerLevel, HolderSet, BlockPos, int)} for a structure tag; completes with the position. */
    public static CompletableFuture<@Nullable BlockPos> structure(
        final ServerLevel level, final TagKey<Structure> tag, final BlockPos origin, final int radius
    ) {
        final Optional<HolderSet.Named<Structure>> structures = level.registryAccess().lookupOrThrow(Registries.STRUCTURE).get(tag);
        if (structures.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        return structure(level, structures.get(), origin, radius).thenApply(found -> found == null ? null : found.getFirst());
    }

    /**
     * Starts {@link ServerLevel#findClosestBiome3d} on a locate thread. The search only samples the biome noise,
     * which worldgen threads already do concurrently.
     */
    public static CompletableFuture<@Nullable Pair<BlockPos, Holder<Biome>>> biome(
        final ServerLevel level, final Predicate<Holder<Biome>> biomes, final BlockPos origin, final int radius,
        final int sampleResolutionHorizontal, final int sampleResolutionVertical
    ) {
        return submit(() -> level.findClosestBiome3d(biomes, origin, radius, sampleResolutionHorizontal, sampleResolutionVertical));
    }

    /**
     * Runs {@code handler} on the main thread once {@code search} is done, through the server's task queue (never
     * inline, even when the search is already complete). The handler gets the result or the failure, unwrapped. It
     * is skipped when {@code level} has been unloaded in the meantime.
     */
    public static <T> void onMain(final ServerLevel level, final CompletableFuture<T> search, final BiConsumer<@Nullable T, @Nullable Throwable> handler) {
        final MinecraftServer server = level.getServer();
        search.whenComplete((result, error) -> server.schedule(new TickTask(server.getTickCount(), () -> {
            if (server.getLevel(level.dimension()) != level) {
                return;
            }
            final Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
            if (cause != null && !(cause instanceof RejectedExecutionException)) {
                LOGGER.error("Async locate search in {} failed", level.dimension().identifier(), cause);
            }
            handler.accept(cause == null ? result : null, cause);
        })));
    }

    /** True when {@code error} means the locate queue was full, not that the search broke. */
    public static boolean isQueueFull(final @Nullable Throwable error) {
        return error instanceof RejectedExecutionException;
    }

    private static <T> CompletableFuture<T> submit(final Supplier<T> search) {
        final CompletableFuture<T> future = new CompletableFuture<>();
        try {
            Pool.EXECUTOR.execute(() -> {
                try {
                    future.complete(search.get());
                } catch (final Throwable t) {
                    future.completeExceptionally(t);
                }
            });
        } catch (final RejectedExecutionException e) {
            future.completeExceptionally(e);
        }
        return future;
    }

    /** Created on the first search, so a server with the switch off starts no threads. */
    private static final class Pool {
        private static final int THREADS = Math.max(1, Integer.getInteger("fastpaper.asyncLocate.threads", 2));
        private static final int MAX_QUEUED = Math.max(1, Integer.getInteger("fastpaper.asyncLocate.maxQueued", 64));
        private static final AtomicInteger COUNT = new AtomicInteger();
        // Searches past the queue are refused rather than piled up: each one can load or generate many chunks.
        static final ThreadPoolExecutor EXECUTOR = new ThreadPoolExecutor(
            THREADS, THREADS, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(MAX_QUEUED),
            runnable -> {
                final Thread thread = new Thread(runnable, "FastPaper Locate Thread #" + COUNT.getAndIncrement());
                thread.setDaemon(true);
                thread.setUncaughtExceptionHandler((t, e) -> LOGGER.error("Uncaught exception in {}", t.getName(), e));
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy()
        );

        static {
            EXECUTOR.allowCoreThreadTimeOut(true);
        }
    }
}
