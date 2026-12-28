package plt;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Appends tab-separated lines to the result file that plugin-loading-check.mjs reads. */
public final class Kit {
    private static final Path FILE = Path.of(System.getProperty("plt.results", "results.tsv"));

    private Kit() {
    }

    /** A point in time: nanoTime, plugin, event, thread. */
    public static void event(final String plugin, final String event) {
        final long now = System.nanoTime();
        write("event\t" + now + "\t" + plugin + "\t" + event + "\t" + Thread.currentThread().getName());
    }

    /** A result that has to be the same in every mode. */
    public static void fact(final String plugin, final String key, final Object value) {
        write("fact\t" + plugin + "\t" + key + "\t" + value);
    }

    /** A random extra delay, up to {@code -Dplt.jitter} ms, that varies the order plugins finish in. */
    public static long jitter() {
        final int max = Integer.getInteger("plt.jitter", 0);
        return max > 0 ? java.util.concurrent.ThreadLocalRandom.current().nextInt(max) : 0L;
    }

    public static void sleep(final long millis) {
        try {
            Thread.sleep(millis);
        } catch (final InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    static void write(final String line) {
        // Every plugin has its own copy of this class, so the lock is an object of the JDK.
        synchronized (Runtime.getRuntime()) {
            try {
                Files.writeString(FILE, line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
