package net.minecraft.commands;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The command tree sent to a player is built on another thread, while plugins may be registering commands. */
@Normal
class UsableCommandsTest {

    private static final Object SOURCE = new Object();

    private static LiteralArgumentBuilder<Object> literal(final String name) {
        return LiteralArgumentBuilder.literal(name);
    }

    private static RootCommandNode<Object> copy(final RootCommandNode<Object> live) {
        final RootCommandNode<Object> copy = new RootCommandNode<>();
        live.getChildren().forEach(copy::addChild);
        return copy;
    }

    private static RootCommandNode<Object> build(final RootCommandNode<Object> live) {
        return Commands.buildUsableCommands(copy(live), live, SOURCE);
    }

    /** Like /execute: "run" redirects to the root, "as" back to the command. */
    private static LiteralCommandNode<Object> registerExecute(final CommandDispatcher<Object> dispatcher) {
        final LiteralCommandNode<Object> execute = dispatcher.register(literal("execute"));
        dispatcher.register(literal("execute")
            .then(literal("run").redirect(dispatcher.getRoot()))
            .then(literal("as").redirect(execute))
            .then(literal("secret").requires(source -> false)));
        return execute;
    }

    private static Set<CommandNode<Object>> reachable(final CommandNode<Object> node, final Set<CommandNode<Object>> found) {
        if (node != null && found.add(node)) {
            node.getChildren().forEach(child -> reachable(child, found));
            reachable(node.getRedirect(), found);
        }
        return found;
    }

    private static Set<CommandNode<Object>> reachable(final CommandNode<Object> node) {
        return reachable(node, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    @Test
    void redirectsPointIntoTheNewTree() {
        final CommandDispatcher<Object> dispatcher = new CommandDispatcher<>();
        final LiteralCommandNode<Object> execute = registerExecute(dispatcher);
        dispatcher.register(literal("alias").redirect(execute));

        final RootCommandNode<Object> root = build(dispatcher.getRoot());
        final CommandNode<Object> built = root.getChild("execute");
        assertSame(root, built.getChild("run").getRedirect());
        assertSame(built, built.getChild("as").getRedirect());
        assertSame(built, root.getChild("alias").getRedirect());
        assertNull(built.getChild("secret"));
    }

    @Test
    void redirectToClientNodeIsKept() {
        final CommandDispatcher<Object> dispatcher = new CommandDispatcher<>();
        final LiteralCommandNode<Object> server = dispatcher.register(literal("command").then(literal("server")));
        server.clientNode = literal("command").then(literal("client")).build();
        dispatcher.register(literal("alias").redirect(server));

        final RootCommandNode<Object> root = build(dispatcher.getRoot());
        assertNotNull(root.getChild("command").getChild("client"));
        assertSame(root.getChild("command"), root.getChild("alias").getRedirect());
    }

    @Test
    void deadRedirectIsFlattenedWithoutDispatcherNodes() {
        final CommandDispatcher<Object> dispatcher = new CommandDispatcher<>();
        final LiteralCommandNode<Object> execute = registerExecute(dispatcher);
        dispatcher.register(literal("minecraft-execute").redirect(execute));
        dispatcher.getRoot().removeCommand("execute");
        dispatcher.register(literal("execute").then(RequiredArgumentBuilder.argument("args", StringArgumentType.greedyString())));

        final RootCommandNode<Object> root = build(dispatcher.getRoot());
        final CommandNode<Object> flattened = root.getChild("minecraft-execute");
        assertNull(flattened.getRedirect());
        assertEquals(2, flattened.getChildren().size());
        assertSame(root, flattened.getChild("run").getRedirect());
        assertSame(flattened, flattened.getChild("as").getRedirect());

        final Set<CommandNode<Object>> shared = reachable(root);
        final Set<CommandNode<Object>> live = reachable(dispatcher.getRoot());
        live.addAll(reachable(execute));
        shared.retainAll(live);
        assertTrue(shared.isEmpty(), "nodes shared with the dispatcher: " + shared);
    }

    @Test
    void buildsWhileCommandsAreRegistered() throws InterruptedException {
        final CommandDispatcher<Object> dispatcher = new CommandDispatcher<>();
        registerExecute(dispatcher);
        final RootCommandNode<Object> live = dispatcher.getRoot();
        for (int i = 0; i < 200; i++) {
            dispatcher.register(literal("command" + i));
        }
        final RootCommandNode<Object> copy = copy(live);

        final AtomicBoolean stop = new AtomicBoolean();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread builder = new Thread(() -> {
            try {
                while (!stop.get()) {
                    Commands.buildUsableCommands(copy, live, SOURCE);
                }
            } catch (final Throwable ex) {
                failure.set(ex);
            }
        }, "command builder");
        builder.start();
        try {
            final long end = System.nanoTime() + 2_000_000_000L;
            for (int i = 0; System.nanoTime() < end && failure.get() == null; i++) {
                // New commands, and new subcommands of commands the builder is reading.
                dispatcher.register(literal("new" + i % 500));
                dispatcher.register(literal("command" + i % 200).then(literal("sub" + i % 50)));
                live.removeCommand("new" + (i + 250) % 500);
                if (i % 100 == 0) {
                    live.getChild("command" + i % 200).clearAll();
                }
            }
        } finally {
            stop.set(true);
            builder.join();
        }
        assertNull(failure.get(), () -> "building failed: " + failure.get());
    }
}
