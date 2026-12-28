package plt;

import java.util.Arrays;
import java.util.stream.Collectors;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.Plugin;

/** Writes the final state a few ticks after startup, then stops the server. */
public final class Report extends Base implements Listener {
    @Override
    protected void run() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onLoad(final ServerLoadEvent event) {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            final Plugin[] plugins = Bukkit.getPluginManager().getPlugins();
            Kit.fact("Report", "load-order", Arrays.stream(plugins).map(Plugin::getName).collect(Collectors.joining(",")));
            Kit.fact("Report", "disabled", Arrays.stream(plugins).filter(plugin -> !plugin.isEnabled()).map(Plugin::getName).collect(Collectors.joining(",")));
            // Every Bulk plugin declares this command; the first one in the load order gets the short name.
            final PluginCommand shared = Bukkit.getPluginCommand("bulkshared");
            Kit.fact("Report", "bulkshared-owner", shared == null ? "none" : shared.getPlugin().getName());
            Kit.event("Report", "done");
            Bukkit.shutdown();
        }, 10L);
    }
}
