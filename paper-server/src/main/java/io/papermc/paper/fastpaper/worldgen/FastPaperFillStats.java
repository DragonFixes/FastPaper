package io.papermc.paper.fastpaper.worldgen;

import java.util.concurrent.atomic.LongAdder;

/**
 * FastPaper - noise-fill diagnostics for the benchmark GameTests: how the fill's time splits between density sampling and
 * the per-block aquifer/write loop, and how many sections were proven solid or sky. Off unless
 * {@code -Dfastpaper.fillStats=true} or a test turns {@link #stats} on.
 */
public final class FastPaperFillStats {
    public static volatile boolean stats = Boolean.parseBoolean(System.getProperty("fastpaper.fillStats", "false"));

    public static final LongAdder densityNanos = new LongAdder();
    public static final LongAdder loopNanos = new LongAdder();
    public static final LongAdder fills = new LongAdder();
    public static final LongAdder solidSections = new LongAdder();
    public static final LongAdder skySections = new LongAdder();

    private FastPaperFillStats() {
    }

    public static void resetStats() {
        densityNanos.reset();
        loopNanos.reset();
        fills.reset();
        solidSections.reset();
        skySections.reset();
        FastPaperLazyDensity.PROVEN_SOLID.reset();
        FastPaperLazyDensity.PROVEN_SKY.reset();
        FastPaperLazyDensity.SAMPLED.reset();
    }

    public static String statsLine() {
        final long n = Math.max(1, fills.sum());
        return String.format(java.util.Locale.ROOT,
            "lazy solid %d sky %d sampled rows %d verifyFails %d interval %d us sample %d us per timed fill; sections per fill: solid %.1f, sky %.1f; density %.0f us + aquifer/write loop %.0f us per fill",
            FastPaperLazyDensity.PROVEN_SOLID.sum(), FastPaperLazyDensity.PROVEN_SKY.sum(), FastPaperLazyDensity.SAMPLED.sum(), FastPaperLazyDensity.VERIFY_FAILS.sum(),
            FastPaperLazyDensity.INTERVAL_NANOS.sum() / 1000 / Math.max(1, FastPaperLazyDensity.TIMED_FILLS.sum()),
            FastPaperLazyDensity.SAMPLE_NANOS.sum() / 1000 / Math.max(1, FastPaperLazyDensity.TIMED_FILLS.sum()),
            solidSections.sum() / (double) n, skySections.sum() / (double) n, densityNanos.sum() / 1000.0 / n, loopNanos.sum() / 1000.0 / n);
    }
}
