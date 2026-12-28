package org.bukkit.craftbukkit.command;

import java.util.Map;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.SimpleCommandMap;

public class CraftCommandMap extends SimpleCommandMap {

    public CraftCommandMap(Server server) {
        super(server, io.papermc.paper.command.brigadier.bukkit.BukkitBrigForwardingMap.INSTANCE);
    }

    public Map<String, Command> getKnownCommands() {
        io.papermc.paper.fastpaper.plugins.PluginEnabler.takeServer(); // FastPaper - async plugin enabling
        return this.knownCommands;
    }

    // FastPaper start - async plugin enabling
    // The server lock is taken before the monitor of this map, never while holding it.
    @Override
    public boolean register(String label, String fallbackPrefix, Command command) {
        io.papermc.paper.fastpaper.plugins.PluginEnabler.takeServer();
        return super.register(label, fallbackPrefix, command);
    }

    @Override
    public void clearCommands() {
        io.papermc.paper.fastpaper.plugins.PluginEnabler.takeServer();
        super.clearCommands();
    }

    @Override
    public Command getCommand(String name) {
        io.papermc.paper.fastpaper.plugins.PluginEnabler.takeServer();
        return super.getCommand(name);
    }

    @Override
    public java.util.Collection<Command> getCommands() {
        io.papermc.paper.fastpaper.plugins.PluginEnabler.takeServer();
        return super.getCommands();
    }
    // FastPaper end - async plugin enabling
}
