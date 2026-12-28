package plt;

import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.ServicePriority;

/** Adds a lot to every shared registry at the same time as its siblings, then counts what is left of it. */
public final class Bulk extends Base implements Listener {
    private static final int COUNT = 200;
    private final AtomicInteger ran = new AtomicInteger();

    @Override
    protected void run() {
        final String id = this.getName().toLowerCase(java.util.Locale.ROOT);
        Bukkit.getPluginManager().registerEvents(this, this);
        for (int i = 0; i < COUNT; i++) {
            Bukkit.getPluginManager().addPermission(new Permission(id + ".p" + i, PermissionDefault.TRUE));
            Bukkit.getCommandMap().register(id, new Command(id + "c" + i) {
                @Override
                public boolean execute(final CommandSender sender, final String label, final String[] args) {
                    return true;
                }
            });
            final int value = i;
            Bukkit.getServicesManager().register(Callable.class, () -> value, this, ServicePriority.Normal);
            Bukkit.getScheduler().runTask(this, this.ran::incrementAndGet);
        }
        for (int i = 0; i < COUNT / 4; i++) {
            Bukkit.addRecipe(Recipes.make(new NamespacedKey(this, "r" + i)));
        }
    }

    @EventHandler
    public void onLoad(final ServerLoadEvent event) {
        final String id = this.getName().toLowerCase(java.util.Locale.ROOT);
        int permissions = 0;
        int commands = 0;
        int recipes = 0;
        for (int i = 0; i < COUNT; i++) {
            permissions += Bukkit.getPluginManager().getPermission(id + ".p" + i) != null ? 1 : 0;
            commands += Bukkit.getCommandMap().getCommand(id + "c" + i) != null && Bukkit.getCommandMap().getCommand(id + ":" + id + "c" + i) != null ? 1 : 0;
            recipes += Bukkit.getRecipe(new NamespacedKey(this, "r" + i)) != null ? 1 : 0;
        }
        final long services = Bukkit.getServicesManager().getRegistrations(this).size();
        Kit.fact(this.getName(), "counts", permissions + " permissions, " + commands + " commands, " + recipes + " recipes, " + services + " services");
        Bukkit.getScheduler().runTaskLater(this, () -> Kit.fact(this.getName(), "tasks", this.ran.get()), 2L);
    }
}
