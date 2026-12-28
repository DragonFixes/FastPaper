package plt;

import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.plugin.Plugin;

/** Looks up a plugin that its plugin.yml does not mention. */
public final class Lookup extends Base {
    @Override
    protected void run() {
        if (this.getConfig().getBoolean("recipe-first")) {
            // Main-thread API before the lookup: the plugin waited for needs the same API to finish.
            Bukkit.addRecipe(Recipes.make(new NamespacedKey(this, "first")));
        }
        final String target = this.getConfig().getString("target");
        final Plugin plugin = Bukkit.getPluginManager().getPlugin(target);
        Kit.fact(this.getName(), "target-enabled", plugin != null && plugin.isEnabled());
        Kit.event(this.getName(), "looked-up");
    }
}
