package plt;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

/** Records when onEnable starts and ends, and sleeps for {@code delay} ms (config.yml) before the plugin's own work. */
public abstract class Base extends JavaPlugin {
    @Override
    public final void onEnable() {
        Kit.event(this.getName(), "start");
        try {
            Kit.sleep(this.getConfig().getLong("delay") + Kit.jitter());
            Kit.fact(this.getName(), "primary-thread", Bukkit.isPrimaryThread());
            this.run();
        } catch (final Exception e) {
            throw new IllegalStateException(e);
        } finally {
            Kit.event(this.getName(), "end");
        }
    }

    protected abstract void run() throws Exception;
}
