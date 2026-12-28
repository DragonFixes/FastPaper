package io.papermc.paper.fastpaper.plugins;

import io.papermc.paper.plugin.lifecycle.event.LifecycleEventRunner;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;
import org.bukkit.command.CommandMap;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.jspecify.annotations.Nullable;

/**
 * Enables plugins on several threads during startup ({@code plugins.async.try-all}). The server calls the static methods
 * from places that plugins use in {@code onEnable}; outside of this phase, and on threads that are not enabling a plugin,
 * they do nothing.
 */
public final class PluginEnabler {

    private record Phase(PluginEnableScheduler scheduler, Map<Plugin, Integer> positions, Map<String, PluginCommand> commands) {
    }

    private static volatile @Nullable Phase phase;

    private PluginEnabler() {
    }

    /**
     * Enables {@code enabling} and returns when all of them are done. Their permissions and {@code plugin.yml} commands must
     * be registered already.
     *
     * @param installed every installed plugin, in load order
     * @param enabling  the plugins to enable, in load order
     * @param enable    enables one plugin and handles its errors
     */
    public static void enableAll(final List<Plugin> installed, final List<Plugin> enabling, final CommandMap commandMap, final Consumer<Plugin> enable) {
        final Map<Plugin, Integer> installedPositions = new IdentityHashMap<>();
        for (int i = 0; i < installed.size(); i++) {
            installedPositions.put(installed.get(i), i);
        }
        final int[][] waitsFor = PluginEnableGraph.build(installed.stream().map(Plugin::getPluginMeta).toList(), enabling.stream().map(installedPositions::get).toList());

        final Map<Plugin, Integer> positions = new IdentityHashMap<>();
        final List<String> names = new ArrayList<>();
        final boolean[] onMain = new boolean[enabling.size()];
        for (int i = 0; i < enabling.size(); i++) {
            final String name = enabling.get(i).getName();
            positions.put(enabling.get(i), i);
            names.add(name);
            onMain[i] = PluginLoading.ASYNC_SYNC_PLUGINS.contains(name.toLowerCase(Locale.ROOT));
        }
        final int threads = PluginLoading.ASYNC_THREADS > 0 ? PluginLoading.ASYNC_THREADS : Math.clamp(Runtime.getRuntime().availableProcessors() - 1, 1, 8);
        final PluginEnableScheduler scheduler = new PluginEnableScheduler(names, waitsFor, onMain, threads, index -> enable.accept(enabling.get(index)));

        phase = new Phase(scheduler, positions, findCommands(enabling, commandMap));
        try {
            scheduler.run();
        } finally {
            phase = null;
        }

        // Handlers of equal priority run in the order they were registered, which is a race between threads. Handlers of
        // plugins that were enabled earlier stay in front.
        final ToIntFunction<Object> order = owner -> owner instanceof Plugin ? positions.getOrDefault(owner, -1) : -1;
        HandlerList.sortHandlers(order);
        LifecycleEventRunner.INSTANCE.sortHandlers(order);
    }

    /** Commands as {@code JavaPlugin#getCommand} looks them up, so that finding its own commands does not need the server lock. */
    private static Map<String, PluginCommand> findCommands(final List<Plugin> plugins, final CommandMap commandMap) {
        final Map<String, PluginCommand> commands = new HashMap<>();
        for (final Plugin plugin : plugins) {
            if (!(plugin.getPluginMeta() instanceof final PluginDescriptionFile description) || description.getCommands() == null) {
                continue;
            }
            for (final String command : description.getCommands().keySet()) {
                final String label = command.toLowerCase(Locale.ROOT);
                for (final String name : List.of(label, description.getName().toLowerCase(Locale.ROOT) + ":" + label)) {
                    if (commandMap.getCommand(name) instanceof final PluginCommand found) {
                        commands.put(name, found);
                    }
                }
            }
        }
        return commands;
    }

    /** Whether the calling thread is enabling a plugin next to others. */
    public static boolean isEnabling() {
        final Phase phase = PluginEnabler.phase;
        return phase != null && phase.scheduler.context() != null;
    }

    /** Must be called before using server state that has no main thread check and is not safe to use from several threads. */
    public static void takeServer() {
        final Phase phase = PluginEnabler.phase;
        if (phase != null) {
            final PluginEnableScheduler.Context context = phase.scheduler.context();
            if (context != null) {
                phase.scheduler.takeServer(context);
            }
        }
    }

    /**
     * Waits until {@code plugin} is enabled, if it comes before the calling plugin in load order. Covers plugins that use
     * another one without declaring it. The caller must not hold a monitor that enabling a plugin may need.
     */
    public static void awaitPlugin(final @Nullable Plugin plugin) {
        final Phase phase = PluginEnabler.phase;
        if (phase != null && plugin != null) {
            phase.scheduler.awaitPlugin(phase.positions.getOrDefault(plugin, -1));
        }
    }

    /** Waits until every plugin before the calling one in load order is enabled. Same rule as {@link #awaitPlugin}. */
    public static void awaitEarlierPlugins() {
        final Phase phase = PluginEnabler.phase;
        if (phase != null) {
            phase.scheduler.awaitEarlier();
        }
    }

    /**
     * Handles a plugin enabling {@code plugin} from its own {@code onEnable}. Returns false when that is not one of the
     * plugins {@link #enableAll} still has to enable, and the caller has to enable it if it is disabled.
     */
    public static boolean enableNow(final Plugin plugin) {
        final Phase phase = PluginEnabler.phase;
        final Integer position = phase == null ? null : phase.positions.get(plugin);
        return position != null && phase.scheduler.enableNow(position);
    }

    /** A {@code plugin.yml} command of a plugin being enabled, or null when it has to be looked up in the command map. */
    public static @Nullable PluginCommand findCommand(final String name) {
        final Phase phase = PluginEnabler.phase;
        return phase == null || phase.scheduler.context() == null ? null : phase.commands.get(name);
    }

    /** Time the calling thread has spent waiting for other plugins. */
    public static long waitedNanos() {
        final Phase phase = PluginEnabler.phase;
        return phase == null ? 0L : phase.scheduler.waitedNanos();
    }
}
