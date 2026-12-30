package io.papermc.paper.fastpaper.gametest;

import com.mojang.logging.LogUtils;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.level.block.Blocks;

/**
 * FastPaper - patch 0261 (skip per-tick entity data writes that do not change the value).
 * <p>
 * A zombie is driven through the four steps of an entity tick that write shared data every tick:
 * {@code LivingEntity#aiStep}'s frozen-tick decrement (in powder snow it rises, outside it falls by two until it is
 * zero and then keeps writing 0 over 0), {@code Entity#baseTick}'s on-fire shared flag (set, then re-set every tick;
 * cleared once the water puts the fire out) and direct shared-flag writes (sprinting, sneaking).
 * <p>
 * The same scenario runs twice, on two identical columns of the platform: once with the switch off, once with it on.
 * Every step's {@code getTicksFrozen()}, shared-flags byte, {@code isOnFire()}, {@code entityData.isDirty()} and the
 * packDirty() values are compared step for step. The write counters (when the switch exists) also prove the skip is
 * taken: the switch-off run writes on every step, the switch-on run writes plus skips exactly as many times.
 * <p>
 * Coordinates are relative to {@code fastpaper:platform} (stone floor at y=0).
 */
public final class FastPaperEntityWriteTests {
    private FastPaperEntityWriteTests() {
    }

    /** The switch-off run happens down this column, the switch-on run down {@link #ON_CENTER}. */
    private static final BlockPos OFF_CENTER = new BlockPos(3, 1, 4);
    private static final BlockPos ON_CENTER = new BlockPos(5, 1, 4);

    /** {@code Entity#DATA_SHARED_FLAGS_ID} - protected, so read reflectively. */
    private static Field sharedFlagsField;

    /** Where the counters live once patch 0261 is applied; null on the unchanged tree. */
    private static boolean writesClassMissing;
    private static Class<?> writesClass;

    private static Field flagsAccessor() {
        if (sharedFlagsField == null) {
            try {
                sharedFlagsField = Entity.class.getDeclaredField("DATA_SHARED_FLAGS_ID");
                sharedFlagsField.setAccessible(true);
            } catch (final ReflectiveOperationException e) {
                throw new IllegalStateException("DATA_SHARED_FLAGS_ID is gone", e);
            }
        }
        return sharedFlagsField;
    }

    private static byte sharedFlags(final Entity entity) {
        try {
            @SuppressWarnings("unchecked")
            final EntityDataAccessor<Byte> accessor = (EntityDataAccessor<Byte>) flagsAccessor().get(null);
            return entity.getEntityData().get(accessor);
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Class<?> writesClass() {
        if (!writesClassMissing && writesClass == null) {
            try {
                writesClass = Class.forName("io.papermc.paper.fastpaper.entity.FastPaperEntityWrites");
            } catch (final ClassNotFoundException e) {
                writesClassMissing = true;
            }
        }
        return writesClass;
    }

    /** Sets the switch; returns its previous value, or null when the field does not exist yet. */
    private static Boolean setSwitch(final boolean value) {
        try {
            final Field field = Entity.class.getDeclaredField("FASTPAPER_SKIP_UNCHANGED_ENTITY_WRITES");
            field.setAccessible(true);
            final Boolean previous = (Boolean) field.get(null);
            field.setBoolean(null, value);
            return previous;
        } catch (final NoSuchFieldException e) {
            return null;
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static long counter(final String name) {
        final Class<?> cls = writesClass();
        if (cls == null) {
            return -1L;
        }
        try {
            final Field field = cls.getDeclaredField(name);
            field.setAccessible(true);
            return field.getLong(null);
        } catch (final ReflectiveOperationException e) {
            return -1L;
        }
    }

    private static void setCounting(final boolean value) {
        final Class<?> cls = writesClass();
        if (cls == null) {
            return;
        }
        try {
            final Field field = cls.getDeclaredField("counting");
            field.setAccessible(true);
            field.setBoolean(null, value);
        } catch (final ReflectiveOperationException ignored) {
        }
    }

    /** Identical block field for both columns: a three-block-deep powder-snow column inside a stone cup. */
    private static void buildColumn(final GameTestHelper helper, final BlockPos center) {
        helper.setBlock(center.below(), Blocks.STONE);
        helper.setBlock(center, Blocks.POWDER_SNOW);
        helper.setBlock(center.above(), Blocks.POWDER_SNOW);
        helper.setBlock(center.above(2), Blocks.POWDER_SNOW);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = 0; dy <= 2; dy++) {
                    if (dx != 0 || dz != 0) {
                        helper.setBlock(center.offset(dx, dy, dz), Blocks.STONE);
                    }
                }
            }
        }
    }

    private static void clearColumn(final GameTestHelper helper, final BlockPos center) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = 1; dy <= 3; dy++) {
                    helper.setBlock(center.offset(dx, dy, dz), Blocks.AIR);
                }
            }
        }
    }

    private static void record(final List<String> trace, final String step, final Entity entity) {
        final SynchedEntityData data = entity.getEntityData();
        final boolean dirty = data.isDirty();
        final List<SynchedEntityData.DataValue<?>> packed = data.packDirty();
        final StringBuilder b = new StringBuilder(80);
        b.append(step)
            .append(" frozen=").append(entity.getTicksFrozen())
            .append(" flags=").append(sharedFlags(entity))
            .append(" onFire=").append(entity.isOnFire()).append('/').append(entity.getRemainingFireTicks())
            .append(" inSnow=").append(entity.isInPowderSnow)
            .append(" dirty=").append(dirty)
            .append(" packed=");
        if (packed == null) {
            b.append("none");
        } else {
            for (final SynchedEntityData.DataValue<?> value : packed) {
                b.append(value.id()).append('=').append(value.value()).append(';');
            }
        }
        trace.add(b.toString());
    }

    /** One server tick of the entity, in the order {@code LivingEntity#tick} runs it: baseTick, then aiStep. */
    private static void tick(final Zombie zombie) {
        zombie.baseTick();
        zombie.aiStep();
    }

    /** One run down one column. Leaves the column clean for the next arm. */
    private static List<String> runArm(final GameTestHelper helper, final BlockPos center) {
        buildColumn(helper, center);
        final List<String> trace = new ArrayList<>();
        final Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, center);
        zombie.setNoAi(true);
        record(trace, "spawn", zombie);

        // 1) in powder snow: the frozen ticks rise by one per aiStep
        for (int i = 0; i < 4; i++) {
            tick(zombie);
            record(trace, "snow" + i, zombie);
        }

        // 2) out of the snow: the aiStep branch decrements by two per tick and then writes 0 over 0
        helper.setBlock(center, Blocks.AIR);
        helper.setBlock(center.above(), Blocks.AIR);
        helper.setBlock(center.above(2), Blocks.AIR);
        for (int i = 0; i < 6; i++) {
            tick(zombie);
            record(trace, "thaw" + i, zombie);
        }

        // 3) on fire: baseTick sets the shared flag once and re-sets it every tick until it is put out
        zombie.igniteForSeconds(4.0F);
        for (int i = 0; i < 4; i++) {
            zombie.baseTick();
            record(trace, "burn" + i, zombie);
        }

        // 4) water puts the fire out (the inside-block walk) and baseTick clears the shared flag once
        helper.setBlock(center, Blocks.WATER);
        helper.setBlock(center.above(), Blocks.WATER);
        zombie.applyEffectsFromBlocks(zombie.position(), zombie.position());
        record(trace, "wet", zombie);
        for (int i = 0; i < 4; i++) {
            zombie.baseTick();
            record(trace, "doused" + i, zombie);
        }
        helper.setBlock(center, Blocks.AIR);
        helper.setBlock(center.above(), Blocks.AIR);

        // 5) the shared flag written directly, set and cleared, each repeated while it cannot change
        for (int i = 0; i < 3; i++) {
            zombie.setSprinting(true);
            record(trace, "sprint_on" + i, zombie);
        }
        for (int i = 0; i < 3; i++) {
            zombie.setSprinting(false);
            record(trace, "sprint_off" + i, zombie);
        }
        for (int i = 0; i < 3; i++) {
            zombie.setShiftKeyDown(true);
            record(trace, "sneak_on" + i, zombie);
        }
        for (int i = 0; i < 4; i++) {
            zombie.setShiftKeyDown(false);
            record(trace, "sneak_off" + i, zombie);
        }

        zombie.discard();
        clearColumn(helper, center);
        return trace;
    }

    /**
     * Two identical scenarios, one with the switch off and one with it on: every step must match, and the write
     * counters must show the switch-on run skipped exactly the writes that would not have changed the value.
     */
    public static void entityWriteSkipParity(final GameTestHelper helper) {
        final Boolean previous = setSwitch(false);
        final boolean switchExists = previous != null;
        final List<String> failures = new ArrayList<>();
        setCounting(true);
        try {
            final long offFrozenWrites0 = counter("frozenWrites");
            final long offFrozenSkips0 = counter("frozenSkips");
            final long offFlagWrites0 = counter("flagWrites");
            final long offFlagSkips0 = counter("flagSkips");
            final List<String> off = runArm(helper, OFF_CENTER);
            final long offFrozenWrites = counter("frozenWrites") - offFrozenWrites0;
            final long offFrozenSkips = counter("frozenSkips") - offFrozenSkips0;
            final long offFlagWrites = counter("flagWrites") - offFlagWrites0;
            final long offFlagSkips = counter("flagSkips") - offFlagSkips0;

            setSwitch(true);
            final long onFrozenWrites0 = counter("frozenWrites");
            final long onFrozenSkips0 = counter("frozenSkips");
            final long onFlagWrites0 = counter("flagWrites");
            final long onFlagSkips0 = counter("flagSkips");
            final List<String> on = runArm(helper, ON_CENTER);
            final long onFrozenWrites = counter("frozenWrites") - onFrozenWrites0;
            final long onFrozenSkips = counter("frozenSkips") - onFrozenSkips0;
            final long onFlagWrites = counter("flagWrites") - onFlagWrites0;
            final long onFlagSkips = counter("flagSkips") - onFlagSkips0;

            if (off.size() != on.size()) {
                failures.add("the two arms recorded " + off.size() + " and " + on.size() + " steps");
            } else {
                for (int i = 0; i < off.size(); i++) {
                    if (!off.get(i).equals(on.get(i))) {
                        failures.add("step " + i + " differs:\n  off=" + off.get(i) + "\n  on =" + on.get(i));
                    }
                }
            }

            // the scenario is live: the frozen ticks rose in the snow and reached zero again after thawing
            final int frozenAtSpawn = frozenOf(off.get(0));
            final int frozenInSnow = frozenOf(off.get(4));
            final int frozenLastThaw = frozenOf(off.get(10));
            if (frozenAtSpawn != 0 || frozenInSnow == 0) {
                failures.add("the powder snow did not freeze the zombie: spawn=" + frozenAtSpawn + " snow=" + frozenInSnow);
            }
            if (frozenLastThaw != 0) {
                failures.add("the zombie did not thaw to zero: " + frozenLastThaw);
            }
            // the fire flag was set and cleared, and the direct flag writes landed
            if (sharedFlagsOf(off.get(11)) == sharedFlagsOf(off.get(0))) {
                failures.add("igniting did not change the shared flags: " + off.get(11));
            }
            if (sharedFlagsOf(off.get(19)) == sharedFlagsOf(off.get(11))) {
                failures.add("the water did not clear the fire: " + off.get(19));
            }
            if (sharedFlagsOf(off.get(28)) == sharedFlagsOf(off.get(0))) {
                failures.add("sneaking did not change the shared flags: " + off.get(28));
            }

            if (switchExists) {
                // the frozen-tick decrement is Leaf's own unchanged-value check here, so only the shared flags are counted
                if (offFlagSkips != 0) {
                    failures.add("the switch off skipped something: flagSkips=" + offFlagSkips);
                }
                if (offFlagWrites == 0) {
                    failures.add("the counters did not see the switch-off writes: flagWrites=" + offFlagWrites);
                }
                if (onFlagWrites + onFlagSkips != offFlagWrites) {
                    failures.add("shared-flag writes: off wrote " + offFlagWrites + ", on wrote " + onFlagWrites
                        + " + skipped " + onFlagSkips);
                }
                if (onFlagSkips < 1) {
                    failures.add("the switch on never skipped a shared-flag write: " + onFlagSkips);
                }
            } else {
                LogUtils.getLogger().info("[FastPaperEntityWrite] patch 0261 is not applied: only the switch-off arm ran");
            }
        } finally {
            setCounting(false);
            if (switchExists) {
                setSwitch(previous);
            }
            clearColumn(helper, OFF_CENTER);
            clearColumn(helper, ON_CENTER);
        }
        helper.assertTrue(failures.isEmpty(), String.join("\n", failures));
        helper.succeed();
    }

    private static int frozenOf(final String line) {
        final int at = line.indexOf("frozen=");
        int end = at + 7;
        while (end < line.length() && Character.isDigit(line.charAt(end))) {
            end++;
        }
        return Integer.parseInt(line.substring(at + 7, end));
    }

    private static int sharedFlagsOf(final String line) {
        final int at = line.indexOf("flags=");
        int end = at + 6;
        while (end < line.length() && (Character.isDigit(line.charAt(end)) || line.charAt(end) == '-')) {
            end++;
        }
        return Integer.parseInt(line.substring(at + 6, end));
    }
}