package io.papermc.paper.fastpaper.plugins;

import com.mojang.logging.LogUtils;
import io.papermc.paper.plugin.provider.PluginProvider;
import io.papermc.paper.plugin.provider.type.spigot.SpigotPluginProvider;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.LibraryLoader;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * The {@code libraries:} of one Bukkit plugin, being resolved in the background.
 */
@NullMarked
public final class PluginPrepareLibraries {

    private static final Logger LOGGER = LogUtils.getClassLogger();
    // Resolving mostly waits for disk and network, so this does not depend on the CPU count.
    private static final int THREADS = 4;

    private final String plugin;
    private final FutureTask<LibraryLoader.ResolvedLibraries> task;
    private volatile long resolveNanos = -1L;

    private PluginPrepareLibraries(final LibraryLoader loader, final PluginDescriptionFile description) {
        this.plugin = description.getName();
        this.task = new FutureTask<>(() -> {
            final long start = System.nanoTime();
            final LibraryLoader.ResolvedLibraries libraries = loader.resolveLibraries(description);
            this.resolveNanos = System.nanoTime() - start;
            return libraries;
        });
    }

    /**
     * Starts resolving the libraries of every Bukkit plugin in {@code providers} and returns at once. Plugins missing a
     * hard dependency are left out, since they will not load and must not cause downloads.
     */
    public static void startAll(final Iterable<? extends PluginProvider<?>> providers) {
        if (!PluginLoading.PARALLEL_PREPARE) {
            return;
        }
        final Set<String> names = new HashSet<>();
        final List<SpigotPluginProvider> withLibraries = new ArrayList<>();
        for (final PluginProvider<?> provider : providers) {
            names.add(provider.getMeta().getName());
            names.addAll(provider.getMeta().getProvidedPlugins());
            if (provider instanceof final SpigotPluginProvider spigot && !spigot.getMeta().getLibraries().isEmpty()) {
                withLibraries.add(spigot);
            }
        }
        withLibraries.removeIf(provider -> !names.containsAll(provider.getMeta().getPluginDependencies()));
        if (withLibraries.isEmpty()) {
            return;
        }

        final ExecutorService pool = PluginPrepare.pool("Plugin library resolver", Math.min(THREADS, withLibraries.size()));
        try {
            for (final SpigotPluginProvider provider : withLibraries) {
                provider.prepareLibraries(pool);
            }
        } finally {
            pool.shutdown();
        }
    }

    /** Starts resolving the libraries of one plugin on {@code executor}. */
    public static PluginPrepareLibraries start(final LibraryLoader loader, final PluginDescriptionFile description, final Executor executor) {
        final PluginPrepareLibraries libraries = new PluginPrepareLibraries(loader, description);
        executor.execute(libraries.task);
        return libraries;
    }

    /**
     * Waits for the libraries.
     *
     * @return the libraries, or {@code null} when they could not be resolved and the caller has to resolve them itself,
     *     which also reports the error if it happens again
     */
    public LibraryLoader.@Nullable ResolvedLibraries await() {
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    return this.task.get();
                } catch (final InterruptedException ex) {
                    interrupted = true;
                } catch (final ExecutionException ex) {
                    LOGGER.debug("Could not resolve the libraries of {} in the background, trying again", this.plugin, ex.getCause());
                    return null;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** How long resolving took, or -1 if it has not succeeded. */
    public long resolveNanos() {
        return this.resolveNanos;
    }
}
