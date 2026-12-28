package plt;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/** Expects every plugin before it in the load order to be enabled, apart from the one that fails on purpose. */
public final class LookupAll extends Base {
    @Override
    protected void run() {
        final List<String> disabled = new ArrayList<>();
        for (final Plugin plugin : Bukkit.getPluginManager().getPlugins()) {
            if (plugin == this) {
                break;
            }
            if (!plugin.isEnabled()) {
                disabled.add(plugin.getName());
            }
        }
        disabled.remove("Thrower");
        Kit.fact(this.getName(), "earlier-disabled", disabled);
    }
}
