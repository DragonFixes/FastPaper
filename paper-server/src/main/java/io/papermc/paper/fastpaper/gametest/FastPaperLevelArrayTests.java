package io.papermc.paper.fastpaper.gametest;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * FastPaper - level array iteration ({@code fastpaper.levelArrayIteration}, patch 0248).
 * <p>
 * The three per-tick loops in {@code MinecraftServer} walk a {@code ServerLevel[]} snapshot of the {@code levels} map
 * instead of the map's unmodifiable-view iterator. The snapshot has to be exactly that map, in order, at all times: the
 * test compares it with {@code getAllLevels()} at start, after {@code addLevel} rebuilds it, and after a level is removed
 * and added back. It passes with the switch off too (the array is still maintained), so the whole-suite run with the
 * switches off covers the other half.
 */
public final class FastPaperLevelArrayTests {
    private FastPaperLevelArrayTests() {
    }

    /** {@code null} when the array is exactly the level map in order, otherwise what differs. */
    private static String compare(final MinecraftServer server) {
        final ServerLevel[] snapshot = server.fastPaperLevelArray();
        final List<ServerLevel> levels = new ArrayList<>();
        for (final ServerLevel level : server.getAllLevels()) {
            levels.add(level);
        }
        if (snapshot.length != levels.size()) {
            return "the array has " + snapshot.length + " levels, the map has " + levels.size();
        }
        for (int i = 0; i < snapshot.length; i++) {
            if (snapshot[i] != levels.get(i)) {
                return "position " + i + ": array " + snapshot[i] + " but map " + levels.get(i);
            }
        }
        return null;
    }

    private static void failIfDifferent(final GameTestHelper helper, final MinecraftServer server, final String when) {
        final String difference = compare(server);
        if (difference != null) {
            helper.fail(when + ": " + difference);
        }
    }

    static void snapshotFollowsTheLevelMap(final GameTestHelper helper) {
        final MinecraftServer server = helper.getLevel().getServer();

        failIfDifferent(helper, server, "at test start");

        // addLevel is the only path that rebuilds the array: putting a level that is already there keeps its position
        // in the LinkedHashMap, so the snapshot has to come out unchanged and complete.
        final ServerLevel current = helper.getLevel();
        server.addLevel(current);
        failIfDifferent(helper, server, "after addLevel of a level that is already loaded");

        // removeLevel + addLevel: pick the last level in map order (not the one this test runs in) so that re-adding it
        // at the end of the LinkedHashMap restores the original order.
        final List<ServerLevel> levels = new ArrayList<>();
        for (final ServerLevel level : server.getAllLevels()) {
            levels.add(level);
        }
        ServerLevel last = null;
        for (int i = levels.size() - 1; i >= 0; i--) {
            if (levels.get(i) != current) {
                last = levels.get(i);
                break;
            }
        }
        if (last != null) {
            final int before = levels.size();
            server.removeLevel(last);
            try {
                final String difference = compare(server);
                if (difference != null) {
                    helper.fail("after removeLevel: " + difference);
                    return;
                }
                if (server.fastPaperLevelArray().length != before - 1) {
                    helper.fail("after removeLevel the array has " + server.fastPaperLevelArray().length + " levels, expected "
                        + (before - 1));
                    return;
                }
            } finally {
                server.addLevel(last);
            }
            failIfDifferent(helper, server, "after the level was added back");
            if (server.fastPaperLevelArray().length != before) {
                helper.fail("after adding the level back the array has " + server.fastPaperLevelArray().length
                    + " levels, expected " + before);
                return;
            }
        }

        helper.succeed();
    }
}