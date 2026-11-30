package gg.drak.fastpaper.loader;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * FastPaper loader: prints a startup report, fetches the current FastPaper build from
 * api.drak.gg, and runs it in a child JVM with tuned arguments.
 *
 * <p>The server runs as a child process so the loader can choose its JVM flags. The
 * child shares the loader's console ({@link ProcessBuilder#inheritIO()}), so commands
 * typed into a terminal or server panel reach the server directly, and the loader
 * exits with the server's exit code so restart scripts behave as with a plain jar.
 */
public final class FastPaperLoader {

    static final String GITHUB = "https://github.com/DragonFixes/FastPaper";
    static final String ISSUES = GITHUB + "/issues";
    static final String DISCORD = "https://drak.gg/discord/streamline";
    static final String CHANGES = GITHUB + "/blob/master/CHANGES.md";
    /** Java release FastPaper for Minecraft 26.x is compiled for. */
    static final int REQUIRED_JAVA = 25;
    /** How long the server gets to save and stop after the loader is told to quit. */
    private static final long SHUTDOWN_GRACE_SECONDS = 90;
    private static final String DRY_RUN_ARG = "--loader-dry-run";

    private static final String[] LOGO = {
        " _____         _   ____                       ",
        "|  ___|_ _ ___| |_|  _ \\ __ _ _ __   ___ _ __ ",
        "| |_ / _` / __| __| |_) / _` | '_ \\ / _ \\ '__|",
        "|  _| (_| \\__ \\ |_|  __/ (_| | |_) |  __/ |   ",
        "|_|  \\__,_|___/\\__|_|   \\__,_| .__/ \\___|_|   ",
        "                             |_|              ",
    };

    private static final String[] TIPS = {
        "Every FastPaper speed-up has a -Dswift.* switch to turn it off. See " + CHANGES,
        "FastPaper settings live in config/fastpaper-global.yml.",
        "Lagging? Run /spark profiler. The spark profiler ships inside FastPaper.",
        "Stay on one build: set build=<number> in " + LoaderConfig.FILE_NAME + ".",
        "Add JVM flags with jvm-args= in " + LoaderConfig.FILE_NAME + ", or before -jar.",
        "Questions or a bug? The Discord is the fastest way to get help: " + DISCORD,
        "Gameplay stays vanilla: FastPaper's patches are checked with real GameTests.",
        "Prefer low GC pauses over throughput? Try flags=zgc in " + LoaderConfig.FILE_NAME + ".",
        "Turn on restart-on-crash=true to bring the server back after a crash.",
        "Star FastPaper on GitHub to follow new builds: " + GITHUB,
    };

    private final Console console;
    private final Path serverDir;
    private final String loaderVersion;
    private final String defaultMcVersion;

    private volatile Process child;
    private volatile boolean stopping;

    private FastPaperLoader(Console console, Path serverDir, String loaderVersion, String defaultMcVersion) {
        this.console = console;
        this.serverDir = serverDir;
        this.loaderVersion = loaderVersion;
        this.defaultMcVersion = defaultMcVersion;
    }

    public static void main(String[] args) {
        Path serverDir = Paths.get("").toAbsolutePath();
        Manifest manifest = readManifest();
        String loaderVersion = attribute(manifest, "Implementation-Version", "dev");
        String mcVersion = attribute(manifest, "FastPaper-Minecraft-Version", "latest");

        LoaderConfig config;
        try {
            config = LoaderConfig.load(serverDir, mcVersion);
        } catch (IOException e) {
            System.err.println("[FastPaper] Could not read " + LoaderConfig.FILE_NAME + ": " + e.getMessage());
            System.exit(1);
            return;
        }

        Console console = new Console(System.out, Console.detectColors(config.get("colors")));
        FastPaperLoader loader = new FastPaperLoader(console, serverDir, loaderVersion, mcVersion);
        int code;
        try {
            code = loader.run(config, args);
        } catch (Exception e) {
            console.error("The loader failed: " + e.getMessage());
            code = 1;
        }
        System.exit(code);
    }

    private int run(LoaderConfig config, String[] rawArgs) throws IOException, InterruptedException {
        boolean dryRun = false;
        List<String> serverArgs = new ArrayList<>(config.words("server-args"));
        for (String arg : rawArgs) {
            if (arg.equals(DRY_RUN_ARG)) dryRun = true;
            else serverArgs.add(arg);
        }

        printBanner();
        printSystem();
        if (config.created()) {
            console.blank();
            console.info("Created " + LoaderConfig.FILE_NAME + " with default settings.");
        }

        // The Java check comes first: a download is pointless when the server cannot start.
        String javaPath = config.get("java").isEmpty() ? currentJava() : config.get("java");
        int javaMajor = config.get("java").isEmpty() ? Stats.javaMajor() : probeJavaMajor(javaPath);
        if (javaMajor > 0 && javaMajor < REQUIRED_JAVA) {
            console.blank();
            console.error("FastPaper needs Java " + REQUIRED_JAVA + " or newer, but " + javaPath
                + " is Java " + javaMajor + ".");
            console.error("Install Java " + REQUIRED_JAVA + " (e.g. https://adoptium.net) or point java= in "
                + LoaderConfig.FILE_NAME + " at one.");
            return 1;
        }

        Updater updater = new Updater(console, config.get("api-url"), loaderVersion, serverDir);
        LoaderState state = LoaderState.load(ensureDir(updater.cacheDir()));

        Path jar;
        String softwareLine;
        BuildInfo build = null;
        String localJar = config.get("local-jar");
        console.heading("Server");
        if (!localJar.isEmpty()) {
            jar = serverDir.resolve(localJar).normalize();
            if (!jar.toFile().isFile()) {
                console.error("local-jar points at " + jar + ", which does not exist.");
                return 1;
            }
            softwareLine = console.paint(Console.BOLD, jar.getFileName().toString()) + console.paint(Console.GREY,
                "  local jar, not updated");
        } else {
            console.row("Updates", console.paint(Console.GREY, "checking " + config.get("api-url") + " ..."));
            Updater.Result result;
            try {
                result = updater.resolve(config.get("minecraft-version"), config.get("channel"), config.get("build"),
                    config.flag("auto-update"));
            } catch (Updater.ApiRefusal e) {
                console.error(e.getMessage());
                console.error("Check minecraft-version, channel and build in " + LoaderConfig.FILE_NAME
                    + ", or set local-jar= to run a jar you have.");
                return 1;
            } catch (IOException e) {
                console.error(e.getMessage());
                console.error("Check your connection, or set local-jar= to run a jar you have.");
                return 1;
            }
            jar = result.jar;
            build = result.build;
            softwareLine = describeBuild(result);
        }

        console.row("Software", softwareLine);
        if (build != null) {
            if (build.changes != null && !build.changes.isEmpty()) {
                console.row("Changes", firstLine(build.changes));
            }
            String published = ago(build.createdAt);
            if (published != null) console.row("Published", published);
        }
        console.row("Folder", serverDir.toString());
        printServerFolder(state);

        List<String> forwarded = ManagementFactory.getRuntimeMXBean().getInputArguments();
        JvmPlan plan = JvmPlan.build(config.get("memory"), config.get("flags"), config.flag("simd"),
            config.words("jvm-args"), forwarded, Stats.totalMemory(), Stats.hostEnvironment() != null);
        List<String> jvmArgs = new ArrayList<>(plan.args);
        jvmArgs.add("-Dfastpaper.loader.version=" + loaderVersion);

        List<String> command = new ArrayList<>();
        command.add(javaPath);
        command.addAll(jvmArgs);
        command.add("-jar");
        command.add(jar.toString());
        command.addAll(serverArgs);

        console.heading("Launch");
        console.row("Heap", plan.heapSummary);
        console.row("Flags", plan.flagsSummary);
        console.row("Java", javaPath.equals(currentJava()) ? "the Java running this loader" : javaPath);
        if (!serverArgs.isEmpty()) console.row("Arguments", String.join(" ", serverArgs));
        warnAboutLoaderHeap(forwarded);
        if (config.flag("tips")) {
            console.blank();
            console.raw("  " + console.paint(Console.GOLD, "Tip") + "  " + TIPS[new Random().nextInt(TIPS.length)]);
        }
        console.blank();

        if (dryRun) {
            console.info("Dry run, not starting the server. Command:");
            console.raw("  " + String.join(" ", command));
            return 0;
        }

        Runtime.getRuntime().addShutdownHook(new Thread(this::stopChild, "FastPaper loader shutdown"));
        int restartDelay = Math.max(0, config.integer("restart-delay-seconds", 10));
        while (true) {
            console.success("Starting FastPaper" + (build != null ? " " + build.label() : "") + "...");
            console.blank();
            state.markStarted();
            long started = System.currentTimeMillis();
            int exit = launch(command);
            long uptime = System.currentTimeMillis() - started;
            state.markStopped(exit, uptime);

            console.blank();
            if (exit == 0) {
                console.info("FastPaper stopped after " + Format.duration(uptime) + ".");
                return 0;
            }
            console.error("FastPaper exited with code " + exit + " after " + Format.duration(uptime) + ".");
            if (stopping || !config.flag("restart-on-crash")) return exit;
            console.warn("Restarting in " + restartDelay + "s (restart-on-crash=true). Press Ctrl+C to cancel.");
            Thread.sleep(restartDelay * 1000L);
            if (stopping) return exit;
        }
    }

    private int launch(List<String> command) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command).directory(serverDir.toFile()).inheritIO();
        child = builder.start();
        try {
            return child.waitFor();
        } finally {
            child = null;
        }
    }

    /**
     * Runs when the loader is asked to quit (Ctrl+C, SIGTERM from a panel or Docker).
     * In a terminal the server receives the same Ctrl+C itself; a panel or container
     * signals only the loader, so on Unix the server is sent SIGTERM, which makes it
     * save and stop. On Windows {@link Process#destroy()} kills outright, so the loader
     * only waits there. Either way the server gets {@link #SHUTDOWN_GRACE_SECONDS} before
     * it is killed.
     */
    private void stopChild() {
        stopping = true;
        Process process = child;
        if (process == null || !process.isAlive()) return;
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
        try {
            if (!windows) process.destroy();
            if (!process.waitFor(SHUTDOWN_GRACE_SECONDS, TimeUnit.SECONDS)) {
                System.out.println("[FastPaper] The server did not stop within " + SHUTDOWN_GRACE_SECONDS
                    + "s; killing it.");
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }

    /**
     * A start line copied from a plain server jar ({@code -Xms10G -Xmx10G -XX:+AlwaysPreTouch})
     * applies to the loader's own JVM before the loader runs, so the loader holds that heap
     * for as long as the server runs, next to the server's own. It cannot be released from
     * here, so the owner is told how to start the loader instead.
     */
    private void warnAboutLoaderHeap(List<String> forwarded) {
        long committed = Runtime.getRuntime().totalMemory();
        boolean preTouch = forwarded.contains("-XX:+AlwaysPreTouch");
        if (committed <= 1536 * JvmPlan.MIB && !(preTouch && committed > 512 * JvmPlan.MIB)) return;
        console.blank();
        console.warn("The loader itself is holding " + Format.bytes(committed) + " of heap"
            + (preTouch ? " (pre-touched by -XX:+AlwaysPreTouch)" : "") + ", on top of the server's.");
        console.warn("Start it with only -Xmx (e.g. java -Xmx8G -jar fastpaperloader.jar), and move -Xms and");
        console.warn("other flags to memory= / jvm-args= in " + LoaderConfig.FILE_NAME + ".");
    }

    // --- report ---------------------------------------------------------------

    private void printBanner() {
        console.blank();
        for (String line : LOGO) console.raw("  " + console.paint(Console.BOLD + Console.ORANGE, line));
        console.blank();
        console.raw("  " + console.paint(Console.BOLD, "FastPaper Loader " + loaderVersion)
            + console.paint(Console.GREY, " | Minecraft " + defaultMcVersion
            + " | a performance fork of Paper, same gameplay"));
        console.blank();
        console.row("GitHub", console.paint(Console.CYAN, GITHUB));
        console.row("Discord", console.paint(Console.BLURPLE, DISCORD));
        console.row("Issues", console.paint(Console.CYAN, ISSUES));
    }

    private void printSystem() {
        console.heading("System");
        console.row("OS", Stats.osName());
        String cpu = Stats.cpuName();
        console.row("CPU", (cpu != null ? cpu + " " : "") + console.paint(Console.GREY, "(" + Stats.cores() + " threads)"));
        long total = Stats.totalMemory();
        long free = Stats.freeMemory();
        if (total > 0) {
            console.row("Memory", (free >= 0 ? Format.bytes(free) + " free of " : "") + Format.bytes(total));
        }
        console.row("Java", Stats.javaDescription());
        String host = Stats.hostEnvironment();
        if (host != null) console.row("Host", host);
        long disk = Stats.freeDisk(serverDir);
        if (disk >= 0) console.row("Disk", Format.bytes(disk) + " free");
    }

    private void printServerFolder(LoaderState state) {
        int plugins = Stats.countJars(serverDir.resolve("plugins"));
        console.row("Plugins", plugins == 0 ? "none yet" : plugins + (plugins == 1 ? " jar" : " jars"));

        List<Stats.World> worlds = Stats.worlds(serverDir);
        if (!worlds.isEmpty()) {
            StringBuilder line = new StringBuilder();
            for (Stats.World world : worlds) {
                if (line.length() > 0) line.append(console.paint(Console.GREY, ", "));
                line.append(world.name).append(' ')
                    .append(console.paint(Console.GREY, world.size >= 0 ? Format.bytes(world.size) : "large"));
            }
            console.row("Worlds", line.toString());
        } else {
            console.row("Worlds", "none yet, the first start generates them");
        }

        Map<String, String> properties = Stats.serverProperties(serverDir);
        if (!properties.isEmpty()) {
            String port = orDefault(properties.get("server-port"), "25565");
            String players = orDefault(properties.get("max-players"), "20");
            String online = "true".equalsIgnoreCase(properties.get("online-mode")) ? "online-mode on" : "online-mode off";
            console.row("Address", "port " + port + console.paint(Console.GREY, " | ") + players + " max players"
                + console.paint(Console.GREY, " | ") + online);
        }
        if (!Stats.eulaAccepted(serverDir)) {
            console.row("EULA", console.paint(Console.GOLD, "not accepted yet: set eula=true in eula.txt after the first start"));
        }

        if (state.starts() > 0) {
            StringBuilder line = new StringBuilder(ordinal(state.starts() + 1) + " start");
            if (state.previousRunUnfinished()) {
                line.append(console.paint(Console.GREY, " | ")).append(console.paint(Console.GOLD,
                    "last session ended without a clean stop"));
            } else if (state.hasPreviousRun()) {
                line.append(console.paint(Console.GREY, " | ")).append("last ran ")
                    .append(Format.duration(state.lastUptime()))
                    .append(state.lastExitCode() == 0 ? ", stopped cleanly"
                        : console.paint(Console.RED, ", exited with code " + state.lastExitCode()));
            }
            line.append(console.paint(Console.GREY, " | ")).append(Format.duration(state.totalUptime()))
                .append(" total uptime");
            console.row("Sessions", line.toString());
        } else {
            console.row("Sessions", "first start with the loader");
        }
    }

    private String describeBuild(Updater.Result result) {
        BuildInfo build = result.build;
        StringBuilder line = new StringBuilder(console.paint(Console.BOLD, "FastPaper " + build.label()));
        String commit = build.shortCommit();
        if (commit != null) line.append(console.paint(Console.GREY, " (" + commit + ")"));
        line.append("  ");
        if (result.offline) {
            line.append(console.paint(Console.GOLD, "cached, update check failed: " + result.note));
        } else if (result.note != null) {
            line.append(console.paint(Console.GREY, "cached, " + result.note));
        } else if (result.downloaded && result.previous != null && result.previous.build != build.build) {
            line.append(console.paint(Console.GREEN, "updated from #" + result.previous.build));
        } else if (result.downloaded) {
            line.append(console.paint(Console.GREEN, "downloaded"));
        } else {
            line.append(console.paint(Console.GREEN, "up to date"));
        }
        return line.toString();
    }

    // --- helpers --------------------------------------------------------------

    private static Path ensureDir(Path dir) throws IOException {
        java.nio.file.Files.createDirectories(dir);
        return dir;
    }

    static String currentJava() {
        String home = System.getProperty("java.home");
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
        return home + File.separator + "bin" + File.separator + (windows ? "java.exe" : "java");
    }

    /** Major version of another Java executable from its {@code -version} output; 0 when unknown. */
    private static int probeJavaMajor(String java) {
        try {
            Process process = new ProcessBuilder(java, "-version").redirectErrorStream(true).start();
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) output.append(line).append('\n');
            }
            if (!process.waitFor(15, TimeUnit.SECONDS)) process.destroyForcibly();
            Matcher matcher = Pattern.compile("version \"(1\\.)?(\\d+)").matcher(output);
            return matcher.find() ? Integer.parseInt(matcher.group(2)) : 0;
        } catch (IOException | InterruptedException | NumberFormatException e) {
            return 0;
        }
    }

    private static Manifest readManifest() {
        try {
            java.net.URL location = FastPaperLoader.class.getProtectionDomain().getCodeSource().getLocation();
            try (java.util.jar.JarFile jar = new java.util.jar.JarFile(new File(location.toURI()))) {
                return jar.getManifest();
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static String attribute(Manifest manifest, String name, String fallback) {
        if (manifest == null) return fallback;
        Attributes attributes = manifest.getMainAttributes();
        String value = attributes.getValue(name);
        return value == null || value.isEmpty() ? fallback : value;
    }

    static String ago(String isoTimestamp) {
        if (isoTimestamp == null) return null;
        try {
            long millis = Duration.between(Instant.parse(isoTimestamp), Instant.now()).toMillis();
            if (millis < 60_000) return "just now";
            return Format.duration(millis) + " ago";
        } catch (RuntimeException e) {
            return null;
        }
    }

    static String ordinal(long n) {
        long mod100 = n % 100;
        String suffix = mod100 >= 11 && mod100 <= 13 ? "th"
            : n % 10 == 1 ? "st" : n % 10 == 2 ? "nd" : n % 10 == 3 ? "rd" : "th";
        return n + suffix;
    }

    private static String firstLine(String text) {
        int newline = text.indexOf('\n');
        String line = newline >= 0 ? text.substring(0, newline) : text;
        return line.length() > 100 ? line.substring(0, 97) + "..." : line;
    }

    private static String orDefault(String value, String fallback) {
        return value == null || value.isEmpty() ? fallback : value;
    }
}
