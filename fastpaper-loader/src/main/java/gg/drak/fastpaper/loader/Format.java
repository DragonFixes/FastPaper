package gg.drak.fastpaper.loader;

import java.util.Locale;

/** Human-readable sizes and durations. */
final class Format {

    private Format() {
    }

    static String bytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        String[] units = {"KiB", "MiB", "GiB", "TiB"};
        double value = bytes;
        int unit = -1;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return String.format(Locale.ROOT, value >= 100 ? "%.0f %s" : "%.1f %s", value, units[unit]);
    }

    static String duration(long millis) {
        long seconds = Math.max(0, millis / 1000);
        long days = seconds / 86_400;
        long hours = seconds % 86_400 / 3_600;
        long minutes = seconds % 3_600 / 60;
        if (days > 0) return days + "d " + hours + "h";
        if (hours > 0) return hours + "h " + minutes + "m";
        if (minutes > 0) return minutes + "m " + seconds % 60 + "s";
        return seconds + "s";
    }

    /** {@code 4G}, {@code 8192M}, {@code 512m} to bytes; -1 when the text is not a heap size. */
    static long parseHeap(String text) {
        if (text == null) return -1;
        String value = text.trim().toUpperCase(Locale.ROOT);
        if (value.isEmpty()) return -1;
        long multiplier = 1;
        char last = value.charAt(value.length() - 1);
        if (last == 'K') multiplier = 1024L;
        else if (last == 'M') multiplier = 1024L * 1024;
        else if (last == 'G') multiplier = 1024L * 1024 * 1024;
        else if (last == 'T') multiplier = 1024L * 1024 * 1024 * 1024;
        String digits = multiplier == 1 ? value : value.substring(0, value.length() - 1);
        try {
            long amount = Long.parseLong(digits);
            return amount > 0 ? amount * multiplier : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Bytes as a JVM heap argument value, in whole mebibytes: {@code 6144M}. */
    static String heapArg(long bytes) {
        return Math.max(1, bytes / (1024 * 1024)) + "M";
    }
}
