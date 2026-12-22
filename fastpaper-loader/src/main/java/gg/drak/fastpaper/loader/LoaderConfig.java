package gg.drak.fastpaper.loader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The loader's settings file ({@link Brand#CONFIG_FILE}): {@code key=value} lines and {@code #} comments.
 *
 * <p>It is read by hand rather than with {@link java.util.Properties}, which treats
 * backslashes as escapes and would mangle Windows paths such as
 * {@code java=C:\Program Files\Java\bin\java.exe}. Keys missing from an existing file
 * are appended with their comments, so new settings show up after a loader update.
 */
final class LoaderConfig {

    static final String FILE_NAME = Brand.CONFIG_FILE;

    /** One setting: its key, default value and the comment written above it. */
    private static final class Entry {
        final String key;
        final String defaultValue;
        final String[] comment;

        Entry(String key, String defaultValue, String... comment) {
            this.key = key;
            this.defaultValue = defaultValue;
            this.comment = comment;
        }
    }

    private static List<Entry> entries(String defaultMcVersion) {
        List<Entry> entries = new ArrayList<>();
        entries.add(new Entry("minecraft-version", defaultMcVersion,
            "Minecraft version to run, such as " + Brand.MC_VERSION_EXAMPLE + ", or \"latest\" for the newest published build."));
        entries.add(new Entry("channel", "stable", "stable, beta (also gets stable builds) or experimental (gets every build)."));
        entries.add(new Entry("build", "latest", "\"latest\", or a build number to stay on that build."));
        entries.add(new Entry("auto-update", "true",
            "Check api.drak.gg for a newer build on every start. When false, the cached jar runs as is."));
        entries.add(new Entry("api-url", "https://api.drak.gg", "Where builds are published."));
        entries.add(new Entry("memory", "auto",
            "Server heap. \"auto\" passes on -Xmx/-Xms given to the loader, else uses 50% of RAM",
            "(85% in a container or panel such as Docker or Pterodactyl).",
            "Or a size such as 4G or 8192M."));
        entries.add(new Entry("flags", "aikar",
            "JVM flag preset: aikar (G1 tuned for Minecraft), zgc (low-pause ZGC), or none."));
        entries.add(new Entry("simd", Brand.SIMD_DEFAULT,
            "Enable the Vector API (--add-modules=jdk.incubator.vector) for SIMD speed-ups."));
        entries.add(new Entry("jvm-args", "",
            "Extra JVM arguments, space separated, e.g. " + Brand.JVM_ARGS_EXAMPLE,
            "Arguments given to the loader before -jar (-D, -XX, -javaagent) are passed on as well."));
        entries.add(new Entry("server-args", "",
            "Extra server arguments, e.g. nogui --port 25566. Loader arguments after the jar are added too."));
        entries.add(new Entry("java", "", "Java executable for the server. Empty uses the Java running the loader."));
        entries.add(new Entry("restart-on-crash", "false", "Start the server again when it exits with an error."));
        entries.add(new Entry("restart-delay-seconds", "10", "Wait this long before a crash restart."));
        entries.add(new Entry("colors", "auto", "Colored loader output: auto, true or false."));
        entries.add(new Entry("tips", "true", "Show a tip in the startup report."));
        entries.add(new Entry("local-jar", "",
            "Run this server jar instead of downloading one (for testing your own builds)."));
        return entries;
    }

    private final Map<String, String> values;
    private final Path file;
    private final boolean created;

    private LoaderConfig(Path file, Map<String, String> values, boolean created) {
        this.file = file;
        this.values = values;
        this.created = created;
    }

    static LoaderConfig load(Path directory, String defaultMcVersion) throws IOException {
        Path file = directory.resolve(FILE_NAME);
        List<Entry> entries = entries(defaultMcVersion);
        Map<String, String> values = new LinkedHashMap<>();
        for (Entry entry : entries) values.put(entry.key, entry.defaultValue);

        if (!Files.exists(file)) {
            Files.write(file, render(entries, true).getBytes(StandardCharsets.UTF_8));
            return new LoaderConfig(file, values, true);
        }

        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        Map<String, String> read = parse(lines);
        values.putAll(read);

        List<Entry> missing = new ArrayList<>();
        for (Entry entry : entries) if (!read.containsKey(entry.key)) missing.add(entry);
        if (!missing.isEmpty()) {
            StringBuilder append = new StringBuilder();
            if (!lines.isEmpty() && !lines.get(lines.size() - 1).trim().isEmpty()) append.append(System.lineSeparator());
            append.append(render(missing, false));
            Files.write(file, append.toString().getBytes(StandardCharsets.UTF_8),
                java.nio.file.StandardOpenOption.APPEND);
        }
        return new LoaderConfig(file, values, false);
    }

    static Map<String, String> parse(List<String> lines) {
        Map<String, String> values = new LinkedHashMap<>();
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) continue;
            int eq = trimmed.indexOf('=');
            if (eq <= 0) continue;
            values.put(trimmed.substring(0, eq).trim().toLowerCase(Locale.ROOT), trimmed.substring(eq + 1).trim());
        }
        return values;
    }

    private static String render(List<Entry> entries, boolean header) {
        String nl = System.lineSeparator();
        StringBuilder builder = new StringBuilder();
        if (header) {
            builder.append("# " + Brand.NAME + " loader settings. Delete this file to get the defaults back.").append(nl);
            builder.append("# Docs and source: " + Brand.GITHUB).append(nl).append(nl);
        }
        for (Entry entry : entries) {
            for (String comment : entry.comment) builder.append("# ").append(comment).append(nl);
            builder.append(entry.key).append('=').append(entry.defaultValue).append(nl).append(nl);
        }
        return builder.toString();
    }

    Path file() {
        return file;
    }

    boolean created() {
        return created;
    }

    String get(String key) {
        String value = values.get(key);
        return value == null ? "" : value;
    }

    boolean flag(String key) {
        String value = get(key).toLowerCase(Locale.ROOT);
        return value.equals("true") || value.equals("yes") || value.equals("on");
    }

    int integer(String key, int fallback) {
        try {
            return Integer.parseInt(get(key));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** Splits a setting on whitespace, keeping {@code "quoted parts"} together. */
    List<String> words(String key) {
        return splitArgs(get(key));
    }

    static List<String> splitArgs(String text) {
        List<String> words = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        boolean any = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"') {
                quoted = !quoted;
                any = true;
            } else if (Character.isWhitespace(c) && !quoted) {
                if (any) words.add(current.toString());
                current.setLength(0);
                any = false;
            } else {
                current.append(c);
                any = true;
            }
        }
        if (any) words.add(current.toString());
        return words;
    }
}
