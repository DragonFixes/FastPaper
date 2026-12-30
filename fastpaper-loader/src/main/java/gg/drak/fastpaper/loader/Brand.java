package gg.drak.fastpaper.loader;

/**
 * Everything that names the server this loader runs: its API project, links, banner,
 * file names and tips. The NeoFastPaper loader is a copy of this loader that differs
 * mainly in this class, so product details belong here rather than in the logic.
 */
final class Brand {

    private Brand() {
    }

    /** Server name in user-facing text. */
    static final String NAME = "FastPaper";
    /** api.drak.gg project id of the server builds; also the cache folder name. */
    static final String PROJECT = "fastpaper";
    /** File name of the loader jar itself, used in advice printed to the owner. */
    static final String LOADER_JAR = "fastpaperloader.jar";
    /** The loader's settings file in the server folder. */
    static final String CONFIG_FILE = "fastpaper-loader.properties";
    /** Manifest attribute holding the Minecraft version the loader asks for by default. */
    static final String MC_VERSION_ATTRIBUTE = "FastPaper-Minecraft-Version";
    /** System property telling the server which loader version started it. */
    static final String LOADER_VERSION_PROPERTY = "fastpaper.loader.version";

    static final String GITHUB = "https://github.com/DragonFixes/FastPaper";
    static final String ISSUES = GITHUB + "/issues";
    static final String DISCORD = "https://drak.gg/discord/streamline";
    static final String CHANGES = GITHUB + "/blob/master/CHANGES.md";

    /** Shown after the name and Minecraft version in the banner. */
    static final String TAGLINE = "a performance fork of Paper, same gameplay";

    /** Oldest Java release the server runs on; the loader checks it before downloading. */
    static final int REQUIRED_JAVA = 25;
    /** Example Minecraft version in the comment of the {@code minecraft-version} setting. */
    static final String MC_VERSION_EXAMPLE = "26.3";

    /** Whether the server loads mods, which adds a Mods row to the report. */
    static final boolean LOADS_MODS = false;
    /** Default of the {@code simd} setting: the server uses the Vector API. */
    static final String SIMD_DEFAULT = "true";
    /** Example given in the comment of the {@code jvm-args} setting. */
    static final String JVM_ARGS_EXAMPLE = "-Dfastpaper.asyncEntities=false";

    static final String[] LOGO = {
        " _____         _   ____                       ",
        "|  ___|_ _ ___| |_|  _ \\ __ _ _ __   ___ _ __ ",
        "| |_ / _` / __| __| |_) / _` | '_ \\ / _ \\ '__|",
        "|  _| (_| \\__ \\ |_|  __/ (_| | |_) |  __/ |   ",
        "|_|  \\__,_|___/\\__|_|   \\__,_| .__/ \\___|_|   ",
        "                             |_|              ",
    };

    static final String[] TIPS = {
        "Every FastPaper speed-up has a -Dfastpaper.* switch to turn it off. See " + CHANGES,
        "FastPaper settings live in config/fastpaper-global.yml.",
        "Lagging? Run /spark profiler. The spark profiler ships inside FastPaper.",
        "Stay on one build: set build=<number> in " + CONFIG_FILE + ".",
        "Add JVM flags with jvm-args= in " + CONFIG_FILE + ", or before -jar.",
        "Questions or a bug? The Discord is the fastest way to get help: " + DISCORD,
        "FastPaper's patches are checked against vanilla with real GameTests; CHANGES.md marks the few that differ.",
        "Prefer low GC pauses over throughput? Try flags=zgc in " + CONFIG_FILE + ".",
        "Turn on restart-on-crash=true to bring the server back after a crash.",
        "Star FastPaper on GitHub to follow new builds: " + GITHUB,
    };
}
