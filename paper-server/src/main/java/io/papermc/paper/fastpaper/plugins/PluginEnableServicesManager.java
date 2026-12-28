package io.papermc.paper.fastpaper.plugins;

import java.util.List;
import java.util.Set;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.SimpleServicesManager;

/**
 * Services manager that behaves the same when plugins are enabled on several threads: a lookup sees the services of every
 * plugin that comes earlier in load order.
 */
public final class PluginEnableServicesManager extends SimpleServicesManager {

    @Override
    public <T> void register(final Class<T> service, final T provider, final Plugin plugin, final ServicePriority priority) {
        PluginEnabler.takeServer();
        super.register(service, provider, plugin, priority);
    }

    @Override
    public void unregisterAll(final Plugin plugin) {
        PluginEnabler.takeServer();
        super.unregisterAll(plugin);
    }

    @Override
    public void unregister(final Class<?> service, final Object provider) {
        PluginEnabler.takeServer();
        super.unregister(service, provider);
    }

    @Override
    public void unregister(final Object provider) {
        PluginEnabler.takeServer();
        super.unregister(provider);
    }

    @Override
    public <T> T load(final Class<T> service) {
        PluginEnabler.awaitEarlierPlugins();
        return super.load(service);
    }

    @Override
    public <T> RegisteredServiceProvider<T> getRegistration(final Class<T> service) {
        PluginEnabler.awaitEarlierPlugins();
        return super.getRegistration(service);
    }

    @Override
    public List<RegisteredServiceProvider<?>> getRegistrations(final Plugin plugin) {
        PluginEnabler.awaitPlugin(plugin);
        return super.getRegistrations(plugin);
    }

    @Override
    public <T> List<RegisteredServiceProvider<T>> getRegistrations(final Class<T> service) {
        PluginEnabler.awaitEarlierPlugins();
        return super.getRegistrations(service);
    }

    @Override
    public Set<Class<?>> getKnownServices() {
        PluginEnabler.awaitEarlierPlugins();
        return super.getKnownServices();
    }

    @Override
    public <T> boolean isProvidedFor(final Class<T> service) {
        PluginEnabler.awaitEarlierPlugins();
        return super.isProvidedFor(service);
    }
}
