package io.papermc.paper.fastpaper.gametest;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.npc.villager.Villager;
import org.slf4j.LoggerFactory;

/**
 * FastPaper - exercises every mob type that has a brain, for {@code -Dfastpaper.verify=true} runs of the
 * flattened Brain loop (each brain tick then compares the flat loop with the nested walk), plus an
 * optional benchmark.
 */
final class FastPaperBrainLoopTests {
    private FastPaperBrainLoopTests() {
    }

    /** Types left out: bosses and mobs that would wreck the test area. */
    private static final Set<EntityType<?>> SKIP = Set.of(EntityTypes.ENDER_DRAGON, EntityTypes.WITHER, EntityTypes.WARDEN, EntityTypes.PLAYER);

    static void allBrainTypes(final GameTestHelper helper) {
        final FastPaperFakePlayer watcher = FastPaperFakePlayer.join(helper, "FastPaperWatch", new BlockPos(4, 1, 4), false);
        watcher.player().setGameMode(net.minecraft.world.level.GameType.SPECTATOR);
        final List<String> types = new ArrayList<>();
        int x = 0;
        for (final EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
            if (SKIP.contains(type)) {
                continue;
            }
            final Entity probe;
            try {
                probe = type.create(helper.getLevel(), EntitySpawnReason.COMMAND);
            } catch (final Throwable t) {
                continue;
            }
            if (!(probe instanceof Mob mob) || probe.isRemoved()) {
                continue;
            }
            if (!(mob.getBrain().isActive(net.minecraft.world.entity.schedule.Activity.CORE)
                || !mob.getBrain().getActiveActivities().isEmpty())) {
                continue; // goal-selector mobs have an empty brain
            }
            final BlockPos at = new BlockPos(1 + (x % 7), 1, 1 + (x / 7) % 7);
            x++;
            mob.snapTo(helper.absolutePos(at).getX() + 0.5, helper.absolutePos(at).getY(), helper.absolutePos(at).getZ() + 0.5, 0, 0);
            mob.setPersistenceRequired();
            if (mob instanceof net.minecraft.world.entity.monster.piglin.AbstractPiglin piglin) {
                piglin.setImmuneToZombification(true);
            }
            if (mob instanceof net.minecraft.world.entity.monster.hoglin.Hoglin hoglin) {
                hoglin.setImmuneToZombification(true);
            }
            helper.getLevel().addFreshEntity(mob);
            types.add(BuiltInRegistries.ENTITY_TYPE.getKey(type).getPath());
        }
        helper.runAfterDelay(300, () -> {
            LoggerFactory.getLogger("FastPaperGameTests").info("[FastPaperGameTests] brain types ticked 300 ticks: {} {}", types.size(), types);
            FastPaperFakePlayer.leaveAll(helper);
            helper.succeed();
        });
    }

    /** Optional: brain tick cost for 100 villagers, nested walk vs flat loop. */
    @SuppressWarnings("unchecked")
    static void bench(final GameTestHelper helper) {
        final List<Villager> villagers = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            final Villager v = helper.spawn(EntityTypes.VILLAGER, new BlockPos(1 + i % 7, 1, 1 + (i / 7) % 7));
            v.setNoAi(true);
            villagers.add(v);
        }
        final boolean was = Brain.FASTPAPER_FLAT_LOOP;
        final long[][] rounds = new long[2][6];
        try {
            for (int warm = 0; warm < 40; warm++) {
                Brain.FASTPAPER_FLAT_LOOP = (warm & 1) == 0;
                for (final Villager v : villagers) {
                    ((Brain<Villager>) v.getBrain()).tick(helper.getLevel(), v);
                }
            }
            for (int round = 0; round < 6; round++) {
                for (int variant = 0; variant < 2; variant++) {
                    Brain.FASTPAPER_FLAT_LOOP = variant == 1;
                    final long t0 = System.nanoTime();
                    for (int it = 0; it < 40; it++) {
                        for (final Villager v : villagers) {
                            ((Brain<Villager>) v.getBrain()).tick(helper.getLevel(), v);
                        }
                    }
                    rounds[variant][round] = (System.nanoTime() - t0) / (40L * villagers.size());
                }
            }
        } finally {
            Brain.FASTPAPER_FLAT_LOOP = was;
        }
        final long[] ns = new long[2];
        for (int v = 0; v < 2; v++) {
            java.util.Arrays.sort(rounds[v]);
            ns[v] = (rounds[v][2] + rounds[v][3]) / 2;
        }
        LoggerFactory.getLogger("FastPaperGameTests").info("[FastPaperGameTests] villager brain tick: nested {} ns, flat {} ns, {}x",
            ns[0], ns[1], String.format("%.2f", (double) ns[0] / Math.max(1, ns[1])));
        helper.succeed();
    }

    /** FastPaper brain switches 0059-0063 and 0069, in patch order. */
    private static final String[] BRAIN_SWITCHES = {"lookInteractTypeFirst", "behaviorRateCache", "flatMemoryCheck", "gateIndexLoop", "brainDirectDispatch", "lookInteractTypeIndex"};

    private static void setBrainSwitch(final int index, final boolean on) {
        switch (index) {
            case 0 -> net.minecraft.world.entity.ai.behavior.SetLookAndInteract.FASTPAPER_TYPE_FIRST = on;
            case 1 -> net.minecraft.world.entity.ai.behavior.Behavior.FASTPAPER_RATE_CACHE = on;
            case 2 -> net.minecraft.world.entity.ai.behavior.Behavior.FASTPAPER_FLAT_MEMORY_CHECK = on;
            case 3 -> net.minecraft.world.entity.ai.behavior.GateBehavior.FASTPAPER_GATE_INDEX_LOOP = on;
            case 4 -> io.papermc.paper.fastpaper.entity.FastPaperBehaviors.enabled = on;
            case 5 -> net.minecraft.world.entity.ai.memory.NearestVisibleLivingEntities.FASTPAPER_TYPE_INDEX = on;
            default -> throw new IllegalArgumentException();
        }
    }

    /** Variant 0: every brain switch off; 1: all on; 2 + i: all on except switch i. */
    private static void setBrainVariant(final int variant) {
        for (int i = 0; i < BRAIN_SWITCHES.length; i++) {
            setBrainSwitch(i, variant != 0 && variant != 2 + i);
        }
    }

    /**
     * Optional: brain tick cost for 150 crowded villagers with the FastPaper brain switches (0059-0063) all
     * off, all on, and all on but one (that switch's share of the gain).
     */
    @SuppressWarnings("unchecked")
    static void benchSwitches(final GameTestHelper helper) {
        final List<Villager> villagers = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            final Villager v = helper.spawn(EntityTypes.VILLAGER, new BlockPos(1 + i % 7, 1, 1 + (i / 7) % 7));
            v.setNoAi(true);
            villagers.add(v);
        }
        final boolean[] was = {
            net.minecraft.world.entity.ai.behavior.SetLookAndInteract.FASTPAPER_TYPE_FIRST,
            net.minecraft.world.entity.ai.behavior.Behavior.FASTPAPER_RATE_CACHE,
            net.minecraft.world.entity.ai.behavior.Behavior.FASTPAPER_FLAT_MEMORY_CHECK,
            net.minecraft.world.entity.ai.behavior.GateBehavior.FASTPAPER_GATE_INDEX_LOOP,
            io.papermc.paper.fastpaper.entity.FastPaperBehaviors.enabled,
            net.minecraft.world.entity.ai.memory.NearestVisibleLivingEntities.FASTPAPER_TYPE_INDEX
        };
        final int variants = 2 + BRAIN_SWITCHES.length;
        final long[][] rounds = new long[variants][7];
        try {
            for (int warm = 0; warm < 30 * variants; warm++) {
                setBrainVariant(warm % variants);
                for (final Villager v : villagers) {
                    ((Brain<Villager>) v.getBrain()).tick(helper.getLevel(), v);
                }
            }
            for (int round = 0; round < 7; round++) {
                for (int variant = 0; variant < variants; variant++) {
                    setBrainVariant(variant);
                    final long t0 = System.nanoTime();
                    for (int it = 0; it < 40; it++) {
                        for (final Villager v : villagers) {
                            ((Brain<Villager>) v.getBrain()).tick(helper.getLevel(), v);
                        }
                    }
                    rounds[variant][round] = (System.nanoTime() - t0) / (40L * villagers.size());
                }
            }
        } finally {
            for (int i = 0; i < was.length; i++) {
                setBrainSwitch(i, was[i]);
            }
        }
        final long[] ns = new long[variants];
        for (int v = 0; v < variants; v++) {
            java.util.Arrays.sort(rounds[v]);
            ns[v] = rounds[v][3];
        }
        final StringBuilder without = new StringBuilder();
        for (int i = 0; i < BRAIN_SWITCHES.length; i++) {
            without.append(String.format(", without %s %d ns", BRAIN_SWITCHES[i], ns[2 + i]));
        }
        LoggerFactory.getLogger("FastPaperGameTests").info("[FastPaperGameTests] villager brain tick, FastPaper brain switches: all off {} ns, all on {} ns ({}x){}",
            ns[0], ns[1], String.format("%.2f", (double) ns[0] / Math.max(1, ns[1])), without);
        helper.succeed();
    }
}
