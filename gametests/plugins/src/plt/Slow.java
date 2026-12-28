package plt;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

/** Only sleeps. Does not touch the server, so nothing but its own dependencies may hold it up. */
public final class Slow extends JavaPlugin {
    @Override
    public void onEnable() {
        Kit.event(this.getName(), "start");
        Kit.sleep(this.getConfig().getLong("delay"));
        final String depend = this.getConfig().getString("expect-enabled");
        if (depend != null) {
            Kit.fact(this.getName(), "sees-" + depend, Bukkit.getPluginManager().isPluginEnabled(depend));
        }
        Kit.event(this.getName(), "end");
    }
}
