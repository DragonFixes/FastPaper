package gg.drak.fastpaper.loader;

import java.io.PrintStream;
import java.util.Locale;

/** Loader console output: an optional ANSI palette, labelled lines and a download progress bar. */
final class Console {

    static final String RESET = "\u001B[0m";
    static final String BOLD = "\u001B[1m";
    static final String DIM = "\u001B[2m";
    static final String ORANGE = "\u001B[38;5;215m";
    static final String GOLD = "\u001B[38;5;221m";
    static final String CYAN = "\u001B[38;5;117m";
    static final String GREEN = "\u001B[38;5;114m";
    static final String RED = "\u001B[38;5;203m";
    static final String GREY = "\u001B[38;5;245m";
    static final String BLURPLE = "\u001B[38;5;111m";

    private static final String PREFIX = "[" + Brand.NAME + "] ";
    private static final int LABEL_WIDTH = 11;

    private final PrintStream out;
    private final boolean colors;

    Console(PrintStream out, boolean colors) {
        this.out = out;
        this.colors = colors;
    }

    /**
     * {@code auto} turns colors on unless output is known to land somewhere that shows raw
     * escape codes: {@code NO_COLOR} set, or a plain Windows console host. Server panels
     * (Pterodactyl and others) pipe output with no console attached and render ANSI.
     */
    static boolean detectColors(String setting) {
        String value = setting == null ? "auto" : setting.trim().toLowerCase(Locale.ROOT);
        if (value.equals("true") || value.equals("on") || value.equals("yes")) return true;
        if (value.equals("false") || value.equals("off") || value.equals("no")) return false;
        if (System.getenv("NO_COLOR") != null) return false;
        if (System.getenv("FORCE_COLOR") != null) return true;
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
        if (!windows) return true;
        return System.getenv("WT_SESSION") != null
            || System.getenv("TERM") != null
            || System.getenv("ConEmuANSI") != null
            || "vscode".equals(System.getenv("TERM_PROGRAM"));
    }

    boolean colors() {
        return colors;
    }

    String paint(String color, String text) {
        return colors ? color + text + RESET : text;
    }

    void raw(String line) {
        out.println(line);
    }

    void blank() {
        out.println();
    }

    void info(String message) {
        out.println(paint(ORANGE, PREFIX) + message);
    }

    void success(String message) {
        out.println(paint(ORANGE, PREFIX) + paint(GREEN, message));
    }

    void warn(String message) {
        out.println(paint(ORANGE, PREFIX) + paint(GOLD, message));
    }

    void error(String message) {
        out.println(paint(ORANGE, PREFIX) + paint(RED, message));
    }

    /** A {@code label  value} row of the startup report. */
    void row(String label, String value) {
        out.println("  " + paint(GREY, pad(label, LABEL_WIDTH)) + " " + value);
    }

    void heading(String title) {
        out.println();
        out.println(paint(BOLD + ORANGE, "  " + title));
    }

    private static String pad(String text, int width) {
        StringBuilder builder = new StringBuilder(text);
        while (builder.length() < width) builder.append(' ');
        return builder.toString();
    }

    static String repeat(char c, int count) {
        StringBuilder builder = new StringBuilder(Math.max(0, count));
        for (int i = 0; i < count; i++) builder.append(c);
        return builder.toString();
    }

    /** Redraws a single progress line; call {@link #endProgress()} once done. */
    void progress(long done, long total, long bytesPerSecond) {
        int width = 28;
        String bar;
        String percent;
        if (total > 0) {
            int filled = (int) Math.min(width, done * width / total);
            bar = repeat('#', filled) + repeat('-', width - filled);
            percent = String.format(Locale.ROOT, "%3d%%", done * 100 / total);
        } else {
            bar = repeat('-', width);
            percent = " ...";
        }
        String size = Format.bytes(done) + (total > 0 ? " / " + Format.bytes(total) : "");
        out.print("\r  " + paint(ORANGE, "[" + bar + "]") + " " + percent + "  " + size
            + "  " + paint(GREY, Format.bytes(bytesPerSecond) + "/s") + "    ");
        out.flush();
    }

    void endProgress() {
        out.println();
    }
}
