package io.papermc.paper.fastpaper.plugins;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Switches of FastPaper's plugin loading. All of them come from {@code plugins.*} in
 * {@code config/fastpaper-global.yml}, which is read before this class is first used.
 */
public final class PluginLoading {

    /** Print how long each plugin took to load once the server has started. */
    public static final boolean TIMINGS = flag("fastpaper.plugins.timings");
    /** Read plugin files and resolve plugin libraries on several threads. */
    public static final boolean PARALLEL_PREPARE = flag("fastpaper.plugins.parallelPrepare");
    /** Keep the converted classes of Bukkit plugins on disk between starts. */
    public static final boolean CLASS_CACHE = flag("fastpaper.plugins.classCache");
    /** Enable every plugin on worker threads, in dependency order. */
    public static final boolean ASYNC_TRY_ALL = flag("fastpaper.plugins.async.tryAll");
    /** Worker threads for async enabling; 0 picks a number from the CPU count. */
    public static final int ASYNC_THREADS = Math.max(0, Integer.getInteger("fastpaper.plugins.async.threads", 0));
    /** Lower-case names of plugins that are always enabled on the main thread. */
    public static final Set<String> ASYNC_SYNC_PLUGINS = Arrays.stream(System.getProperty("fastpaper.plugins.async.syncPlugins", "").split(","))
        .map(name -> name.trim().toLowerCase(Locale.ROOT))
        .filter(name -> !name.isEmpty())
        .collect(Collectors.toUnmodifiableSet());

    private PluginLoading() {
    }

    private static boolean flag(final String property) {
        return Boolean.parseBoolean(System.getProperty(property, "true"));
    }
}
