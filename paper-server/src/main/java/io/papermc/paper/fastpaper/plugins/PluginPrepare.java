package io.papermc.paper.fastpaper.plugins;

import com.destroystokyo.paper.util.SneakyThrow;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * Runs the parts of plugin loading that involve no plugin code on several threads.
 */
@NullMarked
public final class PluginPrepare {

    private static final int MAX_THREADS = 4;

    private PluginPrepare() {
    }

    /** A task that may fail with any exception. */
    @FunctionalInterface
    public interface Task<A, R> {
        R run(A input) throws Exception;
    }

    /** What a {@link Task} returned or threw. */
    public record Outcome<R>(@Nullable R value, @Nullable Throwable failure) {

        /** Returns the result, or throws what the task threw. */
        @SuppressWarnings({"DataFlowIssue", "NullAway"})
        public R get() throws Exception {
            if (this.failure != null) {
                SneakyThrow.sneaky(this.failure);
            }
            return this.value;
        }
    }

    /**
     * Runs {@code task} for every input and waits for all of them.
     *
     * @return the outcomes, in the order of {@code inputs}
     */
    public static <A, R> List<Outcome<R>> inOrder(final List<A> inputs, final Task<A, R> task) {
        final int size = inputs.size();
        final int threads = Math.min(size, threads());
        final List<Outcome<R>> outcomes = new ArrayList<>(size);
        if (threads < 2) {
            for (final A input : inputs) {
                outcomes.add(run(input, task));
            }
            return outcomes;
        }

        final Outcome<R>[] results = newArray(size);
        final CountDownLatch done = new CountDownLatch(size);
        final ExecutorService pool = pool("Plugin file reader", threads);
        try {
            for (int i = 0; i < size; i++) {
                final int index = i;
                pool.execute(() -> {
                    try {
                        results[index] = run(inputs.get(index), task);
                    } finally {
                        done.countDown();
                    }
                });
            }
        } finally {
            pool.shutdown();
        }

        // An interrupt must not cut startup short, so it is kept for whoever checks it next.
        boolean interrupted = false;
        while (true) {
            try {
                done.await();
                break;
            } catch (final InterruptedException ex) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        return List.of(results);
    }

    private static <A, R> Outcome<R> run(final A input, final Task<A, R> task) {
        try {
            return new Outcome<>(task.run(input), null);
        } catch (final Throwable ex) {
            return new Outcome<>(null, ex);
        }
    }

    @SuppressWarnings("unchecked")
    private static <R> Outcome<R>[] newArray(final int size) {
        return (Outcome<R>[]) new Outcome<?>[size];
    }

    static int threads() {
        return Math.min(MAX_THREADS, Runtime.getRuntime().availableProcessors());
    }

    /** Creates a pool of daemon threads. The caller shuts it down once everything is submitted, which lets queued tasks finish. */
    static ExecutorService pool(final String name, final int threads) {
        final AtomicInteger id = new AtomicInteger();
        return Executors.newFixedThreadPool(threads, runnable -> {
            final Thread thread = new Thread(runnable, name + " #" + id.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }
}
