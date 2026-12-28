package plt;

import java.util.function.IntSupplier;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;

/** Registers a service, or looks one up without declaring the plugin that provides it. */
public final class Service extends Base {
    @Override
    protected void run() {
        if (this.getConfig().getBoolean("provide")) {
            Bukkit.getServicesManager().register(IntSupplier.class, () -> 42, this, ServicePriority.Normal);
        } else {
            final IntSupplier service = Bukkit.getServicesManager().load(IntSupplier.class);
            Kit.fact(this.getName(), "service", service == null ? "missing" : service.getAsInt());
        }
    }
}
