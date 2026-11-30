package gg.drak.fastpaper.loader;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** Session history kept in {@code cache/<project>/loader-state.properties}: starts, uptime, exits. */
final class LoaderState {

    private final Path file;
    private final Properties values = new Properties();

    private LoaderState(Path file) {
        this.file = file;
    }

    static LoaderState load(Path cacheDir) {
        LoaderState state = new LoaderState(cacheDir.resolve("loader-state.properties"));
        if (Files.isRegularFile(state.file)) {
            try (InputStream in = Files.newInputStream(state.file)) {
                state.values.load(in);
            } catch (IOException | IllegalArgumentException ignored) {
                // A damaged history only loses the statistics.
            }
        }
        return state;
    }

    long starts() {
        return number("starts");
    }

    long crashes() {
        return number("crashes");
    }

    long totalUptime() {
        return number("total-uptime-ms");
    }

    long lastUptime() {
        return number("last-uptime-ms");
    }

    long lastExitCode() {
        return number("last-exit-code");
    }

    boolean hasPreviousRun() {
        return values.containsKey("last-exit-code");
    }

    /** True when the previous session started but the loader never recorded its end (killed, power loss). */
    boolean previousRunUnfinished() {
        return "true".equals(values.getProperty("running"));
    }

    void markStarted() {
        values.setProperty("starts", String.valueOf(starts() + 1));
        values.setProperty("running", "true");
        values.setProperty("last-start", String.valueOf(System.currentTimeMillis()));
        save();
    }

    void markStopped(int exitCode, long uptimeMs) {
        values.setProperty("running", "false");
        values.setProperty("last-exit-code", String.valueOf(exitCode));
        values.setProperty("last-uptime-ms", String.valueOf(uptimeMs));
        values.setProperty("total-uptime-ms", String.valueOf(totalUptime() + uptimeMs));
        if (exitCode != 0) values.setProperty("crashes", String.valueOf(crashes() + 1));
        save();
    }

    private long number(String key) {
        try {
            return Long.parseLong(values.getProperty(key, "0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void save() {
        try (OutputStream out = Files.newOutputStream(file)) {
            values.store(out, Brand.NAME + " loader session history");
        } catch (IOException ignored) {
            // Statistics are optional.
        }
    }
}
