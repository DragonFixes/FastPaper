package io.papermc.paper.fastpaper.gametest;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import org.bukkit.plugin.Plugin;

/**
 * FastPaper - the entity tracker answers player visibility from the entity's {@code visibleByDefault} field instead of
 * building the entity's Bukkit wrapper (patch 0258, {@code -Dfastpaper.trackerVisibilityFast=false} turns it off).
 * <p>
 * A player with no inverted-visibility override gets exactly {@code entity.isVisibleByDefault()} from
 * {@code canSeeTracker}, so the two paths must track the same entities. The test puts two players and eight
 * entities in range and walks the states the Bukkit API can create: plain default visibility, an entity made
 * {@code visibleByDefault=false}, an entity hidden and shown again with {@code hideEntity}/{@code showEntity},
 * a hidden-by-default entity shown with {@code showEntity}, and another player hidden and shown. After every state
 * it collects the (player, entity) pairs the tracker has paired, with the switch off, then on, then off again, and
 * requires the three sets to be identical. The sets are read from {@code ChunkMap.TrackedEntity#seenBy}.
 * <p>
 * On unchanged code the test passes; a shortcut that answers {@code true} instead of the field makes it fail.
 */
final class FastPaperTrackerVisibilityTests {
    private FastPaperTrackerVisibilityTests() {
    }

    private static Plugin fakePlugin() {
        final InvocationHandler handler = (proxy, m, args) -> {
            switch (m.getName()) {
                case "isEnabled":
                    return Boolean.TRUE;
                case "getName":
                case "toString":
                    return "FastPaperTest";
                case "getLogger":
                    return java.util.logging.Logger.getLogger("FastPaperTest");
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                default:
                    return defaultFor(m.getReturnType());
            }
        };
        return (Plugin) Proxy.newProxyInstance(FastPaperTrackerVisibilityTests.class.getClassLoader(), new Class<?>[] {Plugin.class}, handler);
    }

    private static Object defaultFor(final Class<?> type) {
        if (!type.isPrimitive() || type == void.class) {
            return null;
        }
        if (type == boolean.class) {
            return Boolean.FALSE;
        }
        if (type == char.class) {
            return Character.valueOf('\0');
        }
        if (type == byte.class) {
            return Byte.valueOf((byte) 0);
        }
        if (type == short.class) {
            return Short.valueOf((short) 0);
        }
        if (type == int.class) {
            return Integer.valueOf(0);
        }
        if (type == long.class) {
            return Long.valueOf(0L);
        }
        if (type == float.class) {
            return Float.valueOf(0.0F);
        }
        return Double.valueOf(0.0D);
    }

    /**
     * Every (player, entity) pair the tracker currently has paired, as {@code "playerName:entityId"}.
     * {@code ChunkMap.TrackedEntity#seenBy} is the set the tracker pairs and unpairs in
     * {@code TrackedEntity#updatePlayer}, so it is exactly the decision this patch touches.
     */
    private static Set<String> trackedPairs(final ServerLevel level, final List<ServerPlayer> players, final List<Entity> entities) {
        final Set<String> out = new LinkedHashSet<>();
        for (final ServerPlayer player : players) {
            for (final Entity entity : entities) {
                final ChunkMap.TrackedEntity tracker = level.getChunkSource().chunkMap.entityMap.get(entity.getId());
                if (tracker != null && tracker.seenBy.contains(player.connection)) {
                    out.add(player.getScoreboardName() + ":" + entity.getId());
                }
            }
        }
        return out;
    }

    private static String difference(final Set<String> a, final String aName, final Set<String> b, final String bName) {
        final Set<String> onlyA = new TreeSet<>(a);
        onlyA.removeAll(b);
        final Set<String> onlyB = new TreeSet<>(b);
        onlyB.removeAll(a);
        return aName + " has " + onlyA + " and " + bName + " has " + onlyB + " (both: " + new TreeSet<>(a) + ")";
    }

    static void parity(final GameTestHelper helper) {
        final StringBuilder fail = new StringBuilder();
        final Plugin plugin = fakePlugin();
        final FastPaperFakePlayer[] players = new FastPaperFakePlayer[2];
        final List<Entity> entities = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        final List<Runnable> steps = new ArrayList<>();

        // per step: tick 0 applies the state, 1-5 settle with the switch off, 6-9 run with it on, 10-13 off again
        final int[] step = {0};
        final int[] tick = {0};
        final Set<String>[] off = new Set[1];
        final boolean[] started = {false};

        helper.runAfterDelay(1, () -> {
            players[0] = FastPaperFakePlayer.join(helper, "TrkVisA", new BlockPos(4, 1, 4), false);
            players[1] = FastPaperFakePlayer.join(helper, "TrkVisB", new BlockPos(6, 1, 5), false);
            for (int i = 0; i < 6; i++) {
                final Mob cow = helper.spawn(EntityTypes.COW, new BlockPos(2 + (i % 3) * 3, 1, 7 + (i / 3) * 2));
                cow.setNoAi(true);
                cow.setPersistenceRequired();
                entities.add(cow);
            }
            entities.add(players[1].player()); // player B, as an entity player A can hide
            entities.add(players[0].player());
        });

        final org.bukkit.entity.Entity[] bukkit = new org.bukkit.entity.Entity[8];
        steps.add(() -> { }); // 0: every entity visible by default
        steps.add(() -> { // 1: one entity is not visible by default
            bukkit[1] = entities.get(1).getBukkitEntity();
            bukkit[1].setVisibleByDefault(false);
        });
        steps.add(() -> { // 2: player A hides a visible-by-default entity
            bukkit[2] = entities.get(2).getBukkitEntity();
            players[0].player().getBukkitEntity().hideEntity(plugin, bukkit[2]);
        });
        steps.add(() -> { // 3: and shows it again
            players[0].player().getBukkitEntity().showEntity(plugin, bukkit[2]);
        });
        steps.add(() -> { // 4: player A shows the entity that is not visible by default
            players[0].player().getBukkitEntity().showEntity(plugin, bukkit[1]);
        });
        steps.add(() -> { // 5: player A hides player B
            players[0].player().getBukkitEntity().hidePlayer(players[1].player().getBukkitEntity());
        });
        steps.add(() -> { // 6: and shows player B again
            players[0].player().getBukkitEntity().showPlayer(players[1].player().getBukkitEntity());
        });
        labels.addAll(List.of("default", "not visible by default", "hideEntity", "showEntity", "show hidden-by-default",
            "hidePlayer", "showPlayer"));

        helper.runAfterDelay(12, () -> started[0] = true);

        helper.onEachTick(() -> {
            if (!started[0] || step[0] >= steps.size() || players[0] == null) {
                return;
            }
            final ServerLevel level = helper.getLevel();
            final List<ServerPlayer> online = List.of(players[0].player(), players[1].player());
            if (tick[0] == 0) {
                steps.get(step[0]).run();
            }
            tick[0]++;
            if (tick[0] == 5) {
                // the state after five ticks with the switch off: this is what the other two readings must match
                ChunkMap.TrackedEntity.FASTPAPER_TRACKER_VISIBILITY_FAST = false;
                off[0] = trackedPairs(level, online, entities);
                if (step[0] == 0) {
                    final Set<String> expected = new TreeSet<>();
                    for (final Entity entity : entities) {
                        // a player never tracks itself: TrackedEntity#updatePlayer returns early for that pair
                        for (final FastPaperFakePlayer player : players) {
                            if (entity != player.player()) {
                                expected.add(player.player().getScoreboardName() + ":" + entity.getId());
                            }
                        }
                    }
                    if (!expected.equals(new TreeSet<>(off[0]))) {
                        fail.append("\n  default state: the tracker does not have every pair (")
                            .append(expected.size()).append(" expected, ").append(off[0].size()).append(" paired): ")
                            .append(difference(expected, "expected", new TreeSet<>(off[0]), "tracked"));
                    }
                }
                ChunkMap.TrackedEntity.FASTPAPER_TRACKER_VISIBILITY_FAST = true;
            } else if (tick[0] == 9) {
                final Set<String> on = trackedPairs(level, online, entities);
                if (!off[0].equals(on)) {
                    fail.append("\n  step ").append(step[0]).append(" (").append(labels.get(step[0])).append("): switch off ")
                        .append(difference(off[0], "off", on, "on"));
                }
                ChunkMap.TrackedEntity.FASTPAPER_TRACKER_VISIBILITY_FAST = false;
            } else if (tick[0] == 13) {
                final Set<String> back = trackedPairs(level, online, entities);
                if (!off[0].equals(back)) {
                    fail.append("\n  step ").append(step[0]).append(" (").append(labels.get(step[0])).append("): switch back off ")
                        .append(difference(off[0], "off", back, "off again"));
                }
                step[0]++;
                tick[0] = 0;
                if (step[0] >= steps.size()) {
                    ChunkMap.TrackedEntity.FASTPAPER_TRACKER_VISIBILITY_FAST = true; // leave the switch at its default
                }
            }
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(step[0] >= steps.size(), Component.literal("the parity steps did not finish"));
            helper.assertTrue(fail.isEmpty(), Component.literal(fail.toString()));
            FastPaperFakePlayer.leaveAll(helper);
        });
    }
}