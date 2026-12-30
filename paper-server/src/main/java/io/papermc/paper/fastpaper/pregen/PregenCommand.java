package io.papermc.paper.fastpaper.pregen;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * {@code /pregen start (<world>) (<center x> <center z>) <radius> (square|circle (<inner radius>))} and the commands
 * that control the running tasks. Nothing closer to the center than the inner radius is generated.
 */
@NullMarked
public final class PregenCommand {
    public static final String DESCRIPTION = "Generates the chunks of a world in advance";
    private static final String PERMISSION = "fastpaper.command.pregen";
    /** Vanilla's outermost block coordinate. */
    private static final int MAX_COORDINATE = 29_999_984;

    private PregenCommand() {
    }

    public static LiteralCommandNode<CommandSourceStack> create() {
        Pregen.start();
        return Commands.literal("pregen")
            .requires(source -> source.getSender().hasPermission(PERMISSION))
            .executes(PregenCommand::status)
            // "start 5 ..." can begin with a radius or a centre, so both are offered
            .then(Commands.literal("start")
                .then(radius(false))
                .then(center(false))
                .then(Commands.argument("world", ArgumentTypes.world()).then(radius(true)).then(center(true))))
            .then(forTasks("pause", task -> {
                task.setPaused(true);
                return "paused at " + task.describe();
            }))
            .then(forTasks("resume", task -> {
                task.setPaused(false);
                return "resumed";
            }))
            .then(Commands.literal("cancel")
                .executes(PregenCommand::cancelOnly)
                .then(world().executes(ctx -> apply(ctx, named(ctx), PregenCommand::cancel))))
            .then(Commands.literal("status")
                .executes(PregenCommand::status)
                .then(world().executes(ctx -> apply(ctx, named(ctx), PregenTask::describe))))
            .then(Commands.literal("speed")
                .then(speed(Commands.literal("unlimited"), ctx -> 0))
                .then(speed(Commands.argument("chunks per second", IntegerArgumentType.integer(1)),
                    ctx -> IntegerArgumentType.getInteger(ctx, "chunks per second"))))
            .build();
    }

    private static RequiredArgumentBuilder<CommandSourceStack, Integer> radius(final boolean world) {
        return shapes(Commands.argument("radius", IntegerArgumentType.integer(1, MAX_COORDINATE)), world, false);
    }

    private static RequiredArgumentBuilder<CommandSourceStack, Integer> center(final boolean world) {
        return Commands.argument("center x", IntegerArgumentType.integer(-MAX_COORDINATE, MAX_COORDINATE))
            .then(Commands.argument("center z", IntegerArgumentType.integer(-MAX_COORDINATE, MAX_COORDINATE))
                .then(shapes(Commands.argument("radius", IntegerArgumentType.integer(1, MAX_COORDINATE)), world, true)));
    }

    private static RequiredArgumentBuilder<CommandSourceStack, Integer> shapes(
        final RequiredArgumentBuilder<CommandSourceStack, Integer> radius, final boolean world, final boolean center
    ) {
        return radius
            .executes(ctx -> start(ctx, world, center, false, 0))
            .then(shape("square", world, center, false))
            .then(shape("circle", world, center, true));
    }

    private static LiteralCommandNode<CommandSourceStack> shape(final String name, final boolean world, final boolean center, final boolean circle) {
        return Commands.literal(name)
            .executes(ctx -> start(ctx, world, center, circle, 0))
            .then(Commands.argument("inner radius", IntegerArgumentType.integer(1, MAX_COORDINATE))
                .executes(ctx -> start(ctx, world, center, circle, IntegerArgumentType.getInteger(ctx, "inner radius"))))
            .build();
    }

    private static int start(final CommandContext<CommandSourceStack> ctx, final boolean hasWorld, final boolean hasCenter, final boolean circle,
                             final int inner) {
        final World world = hasWorld ? ctx.getArgument("world", World.class) : ctx.getSource().getLocation().getWorld();
        final int radius = IntegerArgumentType.getInteger(ctx, "radius");
        final int centerX;
        final int centerZ;
        if (hasCenter) {
            centerX = IntegerArgumentType.getInteger(ctx, "center x");
            centerZ = IntegerArgumentType.getInteger(ctx, "center z");
        } else {
            final Location center = world.getWorldBorder().getCenter();
            centerX = center.getBlockX();
            centerZ = center.getBlockZ();
        }
        if (Math.abs((long) centerX) + radius > MAX_COORDINATE || Math.abs((long) centerZ) + radius > MAX_COORDINATE) {
            return error(ctx, "That area reaches past the edge of the world.");
        }
        if (inner >= radius) {
            return error(ctx, "The inner radius must be smaller than the radius.");
        }
        final ServerLevel level = ((CraftWorld) world).getHandle();
        Pregen.loadSaved(level);
        final PregenArea area = new PregenArea(centerX, centerZ, radius, circle, inner);
        final PregenTask task = new PregenTask(level, new PregenState(area, Pregen.DEFAULT_LIMIT, false, 0L, List.of(), 0L, 0L));
        if (!Pregen.add(task)) {
            return error(ctx, "There is already a task for " + task.name() + ". Use /pregen cancel " + task.name() + " first.");
        }
        task.persist();
        reply(ctx, task, String.format(Locale.ROOT, "started, %,d chunks in a %s of radius %,d around %d, %d%s",
            task.total, circle ? "circle" : "square", radius, centerX, centerZ,
            inner == 0 ? "" : String.format(Locale.ROOT, ", leaving out the inner %,d blocks", inner)));
        return 1;
    }

    private interface Action {
        String run(PregenTask task);
    }

    private static LiteralCommandNode<CommandSourceStack> forTasks(final String name, final Action action) {
        return Commands.literal(name)
            .executes(ctx -> apply(ctx, Pregen.tasks().values(), action))
            .then(world().executes(ctx -> apply(ctx, named(ctx), action)))
            .build();
    }

    private interface Speed {
        int get(CommandContext<CommandSourceStack> ctx);
    }

    private static <T extends ArgumentBuilder<CommandSourceStack, T>> T speed(final T node, final Speed speed) {
        final com.mojang.brigadier.Command<CommandSourceStack> all = ctx -> apply(ctx, Pregen.tasks().values(), limit(speed.get(ctx)));
        return node.executes(all).then(world().executes(ctx -> apply(ctx, named(ctx), limit(speed.get(ctx)))));
    }

    private static Action limit(final int limit) {
        return task -> {
            task.setLimit(limit);
            return limit == 0 ? "speed is unlimited" : "speed is limited to " + limit + " chunks/s";
        };
    }

    /** The world of an existing task. */
    private static RequiredArgumentBuilder<CommandSourceStack, NamespacedKey> world() {
        return Commands.argument("world", ArgumentTypes.namespacedKey()).suggests((ctx, builder) -> {
            for (final PregenTask task : Pregen.tasks().values()) {
                if (task.name().startsWith(builder.getRemainingLowerCase()) || task.world.startsWith(builder.getRemainingLowerCase())) {
                    builder.suggest(task.name());
                }
            }
            return builder.buildFuture();
        });
    }

    private static Collection<PregenTask> named(final CommandContext<CommandSourceStack> ctx) {
        final @Nullable PregenTask task = Pregen.tasks().get(ctx.getArgument("world", NamespacedKey.class).toString());
        return task == null ? List.of() : List.of(task);
    }

    private static int status(final CommandContext<CommandSourceStack> ctx) {
        return apply(ctx, Pregen.tasks().values(), PregenTask::describe);
    }

    private static String cancel(final PregenTask task) {
        final String progress = task.describe();
        task.cancel();
        return "cancelled at " + progress + ". Generated chunks are kept.";
    }

    private static int cancelOnly(final CommandContext<CommandSourceStack> ctx) {
        final Collection<PregenTask> tasks = List.copyOf(Pregen.tasks().values());
        if (tasks.size() > 1) {
            return error(ctx, "Several tasks are running. Use /pregen cancel <world>.");
        }
        return apply(ctx, tasks, PregenCommand::cancel);
    }

    private static int apply(final CommandContext<CommandSourceStack> ctx, final Collection<PregenTask> tasks, final Action action) {
        int count = 0;
        for (final PregenTask task : tasks) {
            reply(ctx, task, action.run(task));
            ++count;
        }
        return count == 0 ? error(ctx, "No matching pregeneration task. Start one with /pregen start.") : count;
    }

    private static void reply(final CommandContext<CommandSourceStack> ctx, final PregenTask task, final String text) {
        ctx.getSource().getSender().sendMessage(Component.text(task.name() + ": ", NamedTextColor.GREEN)
            .append(Component.text(text, NamedTextColor.WHITE)));
    }

    private static int error(final CommandContext<CommandSourceStack> ctx, final String text) {
        ctx.getSource().getSender().sendMessage(Component.text(text, NamedTextColor.RED));
        return 0;
    }
}
