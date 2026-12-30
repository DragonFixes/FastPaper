package io.papermc.paper.fastpaper.gametest;

import com.mojang.datafixers.util.Pair;
import io.papermc.paper.fastpaper.locate.AsyncLocate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;

/**
 * FastPaper - {@code /locate} with {@code async-locate.enabled}, run as a fake player.
 *
 * <p>The test world is flat with structures off, so biome searches find plains at the origin and structure
 * searches find nothing; both are compared with the same command run on the main thread. Replies are read from the
 * command source, not the client connection, so it is visible whether they arrive inside the command or later.
 * Both states of the switch run inside one test, because the switch is global and tests in a batch run side by side.
 */
final class AsyncLocateTests {
    private static final String BIOME = "locate biome minecraft:plains";
    private static final String MISSING_BIOME = "locate biome minecraft:desert";
    private static final String STRUCTURE = "locate structure minecraft:village_plains";

    private AsyncLocateTests() {
    }

    static void locateCommand(final GameTestHelper helper) {
        final FastPaperFakePlayer op = FastPaperFakePlayer.join(helper, "LocOp", new BlockPos(2, 1, 2), true);
        final boolean wasEnabled = AsyncLocate.enabled;
        final StringBuilder f = new StringBuilder();
        final Capture capture = new Capture();
        final List<String> sync = new ArrayList<>();
        helper.runAfterDelay(1, () -> {
            final CommandSourceStack source = op.player().createCommandSourceStack().withSource(capture.wrapping(op.player()));
            AsyncLocate.enabled = false;
            for (final String command : List.of(BIOME, MISSING_BIOME, STRUCTURE)) {
                run(source, command);
                final List<String> replies = capture.drain();
                if (replies.size() != 1) {
                    f.append("\n  sync ").append(command).append(": expected one reply, got ").append(replies);
                }
                sync.addAll(replies);
            }

            AsyncLocate.enabled = true;
            run(source, BIOME);
            run(source, MISSING_BIOME);
            run(source, STRUCTURE);
            final List<String> immediate = capture.drain();
            if (!immediate.isEmpty()) {
                f.append("\n  async replies arrived inside the command: ").append(immediate);
            }

            // execute store reads the result in the same tick, so it stays on the main thread.
            run(source, "scoreboard objectives add lc_test dummy");
            capture.drain();
            run(source, "execute store success score #lc lc_test run " + BIOME);
            final List<String> stored = capture.drain();
            if (sync.isEmpty() || !stored.equals(List.of(sync.getFirst()))) {
                f.append("\n  execute store replied ").append(stored).append(" inside the command, expected ")
                    .append(sync.isEmpty() ? "?" : sync.getFirst());
            }
        });
        helper.runAfterDelay(20, () -> {
            try {
                final List<String> later = capture.drain();
                if (!(later.size() == sync.size() && later.containsAll(sync))) {
                    f.append("\n  async replies ").append(later).append(", expected ").append(sync);
                }
            } finally {
                AsyncLocate.enabled = wasEnabled;
                FastPaperFakePlayer.leaveAll(helper);
            }
            if (!f.isEmpty()) {
                helper.fail(Component.literal("async locate mismatches:" + f));
            } else {
                helper.succeed();
            }
        });
    }

    /**
     * With the secure seed on, a locate thread finds the same Nether fortress as the main thread: both must use the
     * feature seed and the dimension of the searched level. Needs {@code -PgameTestSecureSeed=true}; without the
     * secure seed there is nothing to compare and the test passes.
     */
    static void secureSeedLocate(final GameTestHelper helper) {
        if (!org.dreeam.leaf.config.modules.misc.SecureSeed.enabled) {
            helper.succeed();
            return;
        }
        final ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
        final HolderSet<Structure> fortress = HolderSet.direct(
            nether.registryAccess().lookupOrThrow(Registries.STRUCTURE).getOrThrow(BuiltinStructures.FORTRESS));
        final CompletableFuture<Pair<BlockPos, Holder<Structure>>> search = AsyncLocate.structure(nether, fortress, BlockPos.ZERO, 20);
        final Pair<BlockPos, Holder<Structure>> expected = nether.getChunkSource().getGenerator()
            .findNearestMapStructure(nether, fortress, BlockPos.ZERO, 20, false);
        if (expected == null) {
            helper.fail(Component.literal("no fortress found on the main thread"));
            return;
        }
        helper.succeedWhen(() -> {
            helper.assertTrue(search.isDone(), Component.literal("async search still running"));
            final Pair<BlockPos, Holder<Structure>> found = search.join();
            helper.assertTrue(found != null && found.getFirst().equals(expected.getFirst()),
                Component.literal("locate thread found " + found + ", main thread " + expected));
        });
    }

    private static void run(final CommandSourceStack source, final String command) {
        source.getServer().getCommands().performPrefixedCommand(source, command);
    }

    /** Records the messages a command sends its source; the player stays the source's entity. */
    private static final class Capture {
        private final List<String> messages = new ArrayList<>();

        CommandSource wrapping(final ServerPlayer player) {
            return new CommandSource() {
                @Override
                public void sendSystemMessage(final Component message) {
                    synchronized (Capture.this.messages) {
                        Capture.this.messages.add(message.getString());
                    }
                }

                @Override
                public boolean acceptsSuccess() {
                    return true;
                }

                @Override
                public boolean acceptsFailure() {
                    return true;
                }

                @Override
                public boolean shouldInformAdmins() {
                    return false;
                }

                @Override
                public org.bukkit.command.CommandSender getBukkitSender(final CommandSourceStack wrapper) {
                    return player.getBukkitEntity();
                }
            };
        }

        List<String> drain() {
            synchronized (this.messages) {
                final List<String> out = List.copyOf(this.messages);
                this.messages.clear();
                return out;
            }
        }
    }
}
