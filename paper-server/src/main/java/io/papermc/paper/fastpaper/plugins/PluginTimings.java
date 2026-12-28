package io.papermc.paper.fastpaper.plugins;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLongArray;
import org.slf4j.Logger;

/**
 * Collects how long each plugin spends in each part of loading and logs the slowest ones after startup.
 * Safe to call from any thread. Does nothing when {@code plugins.timings} is off.
 */
public final class PluginTimings {

    public enum Phase {
        /** Resolving {@code libraries:}, on whichever thread did it. */
        LIBRARIES,
        /** Class loader and constructor. */
        CREATE,
        /** {@code onLoad()}. */
        LOAD,
        /** {@code onEnable()} and its enable event, without time spent waiting for other plugins. */
        ENABLE
    }

    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final int SHOWN = 10;
    private static final Map<String, AtomicLongArray> TIMES = new ConcurrentHashMap<>();
    private static final AtomicLongArray WALL = new AtomicLongArray(Phase.values().length);

    private PluginTimings() {
    }

    /** Adds {@code nanos} to what {@code plugin} spent in {@code phase}. */
    public static void add(final String plugin, final Phase phase, final long nanos) {
        if (PluginLoading.TIMINGS) {
            TIMES.computeIfAbsent(plugin, key -> new AtomicLongArray(Phase.values().length)).addAndGet(phase.ordinal(), nanos);
        }
    }

    /** Adds {@code nanos} to the time startup itself was held up by {@code phase}. */
    public static void addWall(final Phase phase, final long nanos) {
        if (PluginLoading.TIMINGS) {
            WALL.addAndGet(phase.ordinal(), nanos);
        }
    }

    /** Logs the summary and forgets the collected times. */
    public static void report() {
        if (TIMES.isEmpty()) {
            return;
        }
        final List<Map.Entry<String, AtomicLongArray>> plugins = new ArrayList<>(TIMES.entrySet());
        plugins.sort((a, b) -> Long.compare(total(b.getValue()), total(a.getValue())));
        final StringBuilder text = new StringBuilder("Plugin startup times: ").append(plugins.size()).append(plugins.size() == 1 ? " plugin" : " plugins")
            .append(", startup waited ").append(phases(WALL));
        for (final Map.Entry<String, AtomicLongArray> plugin : plugins.subList(0, Math.min(SHOWN, plugins.size()))) {
            text.append("\n - ").append(plugin.getKey()).append(": ").append(millis(total(plugin.getValue())))
                .append(" (").append(phases(plugin.getValue())).append(')');
        }
        LOGGER.info(text.toString());
        TIMES.clear();
        Arrays.stream(Phase.values()).forEach(phase -> WALL.set(phase.ordinal(), 0L));
    }

    private static String phases(final AtomicLongArray times) {
        final List<String> parts = new ArrayList<>();
        for (final Phase phase : Phase.values()) {
            parts.add(phase.name().toLowerCase(Locale.ROOT) + " " + millis(times.get(phase.ordinal())));
        }
        return String.join(", ", parts);
    }

    private static long total(final AtomicLongArray times) {
        long total = 0L;
        for (int i = 0; i < times.length(); i++) {
            total += times.get(i);
        }
        return total;
    }

    private static String millis(final long nanos) {
        return nanos / 1_000_000L + "ms";
    }
}
