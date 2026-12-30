package io.papermc.paper.fastpaper.entity;

import net.minecraft.world.entity.Entity;

/**
 * FastPaper - patch 0261: skip the per-tick entity data writes that do not store anything new.
 * <p>
 * The switch itself is {@link Entity#FASTPAPER_SKIP_UNCHANGED_ENTITY_WRITES} (it is read on the entity classes that
 * write the data). This class only carries the test counters, which are off in production.
 */
public final class FastPaperEntityWrites {
    private FastPaperEntityWrites() {
    }

    /**
     * Turned on by {@code FastPaperEntityWriteTests}: it makes the write/skip counts visible so the GameTest can show that
     * the switch-on run skipped exactly the writes the switch-off run made against an unchanged value. A predictable
     * false branch in production.
     */
    public static boolean counting;

    /** {@code LivingEntity#aiStep}: frozen-tick decrements that called {@code setTicksFrozen} / were skipped. */
    public static long frozenWrites;
    public static long frozenSkips;

    /** {@code Entity#setSharedFlag}: calls that reached {@code entityData.set} / returned early. */
    public static long flagWrites;
    public static long flagSkips;
}