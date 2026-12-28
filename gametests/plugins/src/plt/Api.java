package plt;

import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.Scoreboard;

/** Each {@code uses} value is one kind of API that belongs to the main thread. */
public final class Api extends Base implements Listener {
    private int events;

    @Override
    protected void run() {
        final String uses = this.getConfig().getString("uses");
        final Object result = switch (uses) {
            case "recipe" -> {
                final NamespacedKey key = new NamespacedKey(this, "recipe");
                yield Bukkit.addRecipe(Recipes.make(key)) && Bukkit.getRecipe(key) != null;
            }
            case "scoreboard" -> {
                final Scoreboard board = Bukkit.getScoreboardManager().getNewScoreboard();
                board.registerNewObjective("plt", Criteria.DUMMY, net.kyori.adventure.text.Component.text("plt"));
                final Scoreboard main = Bukkit.getScoreboardManager().getMainScoreboard();
                if (main.getTeam("plt_team") == null) { // the main scoreboard is saved with the world
                    main.registerNewTeam("plt_team");
                }
                yield board.getObjective("plt") != null;
            }
            case "event" -> {
                Bukkit.getPluginManager().registerEvents(this, this);
                Bukkit.getPluginManager().callEvent(new SyncEvent());
                yield this.events;
            }
            case "chunk" -> {
                final World world = Bukkit.getWorlds().getFirst();
                final Block block = world.getChunkAt(20, 20).getBlock(3, 70, 3);
                block.setType(org.bukkit.Material.GOLD_BLOCK, false);
                yield block.getType() + " " + world.spawn(block.getLocation(), org.bukkit.entity.Marker.class).isValid();
            }
            case "command" -> {
                final Command command = new Command("pltdynamic") {
                    @Override
                    public boolean execute(final CommandSender sender, final String label, final String[] args) {
                        Kit.fact("ApiCommand", "ran", label);
                        return true;
                    }
                };
                yield Bukkit.getCommandMap().register("plt", command) && Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "pltdynamic");
            }
            case "world" -> {
                final World world = new WorldCreator("plt_world").type(WorldType.FLAT).generateStructures(false)
                    .generatorSettings("{\"layers\":[],\"biome\":\"minecraft:the_void\"}").createWorld();
                yield world != null && Bukkit.getWorld("plt_world") == world;
            }
            default -> throw new IllegalArgumentException(uses);
        };
        Kit.fact(this.getName(), "result", result);
    }

    @EventHandler
    public void onEvent(final SyncEvent event) {
        this.events++;
    }

    public static final class SyncEvent extends Event {
        private static final HandlerList HANDLERS = new HandlerList();

        @Override
        public HandlerList getHandlers() {
            return HANDLERS;
        }

        public static HandlerList getHandlerList() {
            return HANDLERS;
        }
    }
}
