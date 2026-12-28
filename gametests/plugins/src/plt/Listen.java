package plt;

import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;

/** Several plugins listen to one event at one priority; Report compares the order they are called in. */
public final class Listen extends Base implements Listener {
    @Override
    protected void run() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void onLoad(final ServerLoadEvent event) {
        Kit.event(this.getName(), "heard");
    }
}
