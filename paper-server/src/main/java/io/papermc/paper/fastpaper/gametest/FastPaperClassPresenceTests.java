package io.papermc.paper.fastpaper.gametest;

import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ConversionParams;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.feline.Cat;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.entity.animal.parrot.Parrot;
import net.minecraft.world.entity.animal.turtle.Turtle;
import net.minecraft.world.entity.animal.wolf.Wolf;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.entity.monster.skeleton.Skeleton;
import net.minecraft.world.entity.monster.skeleton.WitherSkeleton;
import net.minecraft.world.entity.monster.zombie.Drowned;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * FastPaper - class-presence counts (patch 0256): a class-filtered box search returns at once when the level holds no
 * entity of that class, so it must find exactly what the original search finds, in the same order, after every way an
 * entity can enter or leave the lookup.
 * <p>
 * The counters are checked against a full scan of the level's entity map after every step, which is what catches a
 * missed add: a wolf that is spawned but not counted makes the search answer "nothing" while the original search
 * still finds it.
 * <p>
 * The fixtures are built far from the test grid (as the other FastPaper tests do), at absolute 12000/12000, and every
 * chunk a box covers is loaded first so the searches are real; the boxes that cover nothing are the interesting ones
 * for the shortcut.
 */
final class FastPaperClassPresenceTests {
    private FastPaperClassPresenceTests() {
    }

    private static final Logger LOG = LoggerFactory.getLogger("FastPaperGameTests");

    /** Absolute fixture origin: an empty part of the flat test world. */
    private static final int X = 12000;
    private static final int Y = 100;
    private static final int Z = 12000;

    /** The classes the task names, plus the two the conversion step adds. */
    private static final List<Class<? extends Entity>> CLASSES = List.of(
        Wolf.class, Cat.class, AbstractSkeleton.class, Monster.class, IronGolem.class, Turtle.class, ItemEntity.class
    );
    private static final List<Class<? extends Entity>> CONVERSION_CLASSES = List.of(Zombie.class, Drowned.class);

    static void parity(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final EntityLookup lookup = level.moonrise$getEntityLookup();
        // with the switch off in the environment the test only compares the two arms (they are the same search then),
        // and the "the shortcut really answered" check is skipped: there is no shortcut to find
        final boolean enabled = EntityLookup.FASTPAPER_ENTITY_CLASS_PRESENCE;

        // load every chunk the boxes touch, so a search that should find a fixture really walks its chunk
        loadArea(level);
        final AABB[] boxes = boxes();
        final StringBuilder failures = new StringBuilder();
        final List<Entity> spawned = new ArrayList<>();

        try {
            // the level is shared with every earlier test in this run, and one of those may have added entities from a
            // worker thread (which retires the counts for good); start from a clean slate
            EntityLookup.fastpaper$testResetClassPresence(lookup);
            // watch the classes up front: the counter check must not depend on the shortcut being taken in this run
            for (final Class<? extends Entity> clazz : CLASSES) {
                EntityLookup.fastpaper$testWatchClass(lookup, clazz);
            }

            // ---------------- no such entities
            check(level, lookup, "no entities", CLASSES, boxes, failures);

            // ---------------- one mob of a watched class
            final Wolf wolf = spawn(level, EntityTypes.WOLF, 2, 2);
            spawned.add(wolf);
            check(level, lookup, "one wolf", CLASSES, boxes, failures);
            if (!query(level, Wolf.class, boxes[0], false).contains(wolf)) {
                failures.append("\n  the fixture wolf is not visible to the original search: the boxes do not cover it");
            }

            // ---------------- the shortcut really answers, for a class the level holds none of
            final boolean canShortcut = EntityLookup.fastpaper$testCountsExact(lookup) && EntityLookup.fastpaper$testOwnerIsCurrent(lookup);
            Class<? extends Entity> absent = null;
            for (final Class<? extends Entity> clazz : CLASSES) {
                if (EntityLookup.fastpaper$testClassCount(lookup, clazz) == 0) {
                    absent = clazz;
                    break;
                }
            }
            if (!enabled || io.papermc.paper.fastpaper.async.FastPaperAsync.enabled) { // fastpaper.asyncEntities turns the shortcut off outright (patch 0256)
                LOG.info("[FastPaperGameTests] class presence: the switch (or, with fastpaper.asyncEntities, the shortcut) is off in this run, only the parity arms were compared");
            } else if (canShortcut) {
                final long hitsBefore = EntityLookup.FASTPAPER_CLASS_ABSENT_HITS.get();
                query(level, absent == null ? Wolf.class : absent, boxes[3], true);
                final long hitsAfter = EntityLookup.FASTPAPER_CLASS_ABSENT_HITS.get();
                if (absent == null) {
                    failures.append("\n  the level holds an entity of every watched class, so the empty case was not tested");
                } else if (hitsAfter == hitsBefore) {
                    failures.append("\n  the shortcut never answered the empty class ").append(absent.getName())
                        .append(" over a ").append(boxes[3].getSize()).append("-block box");
                }
            } else {
                failures.append("\n  the counts are not owned by this thread (this thread ")
                    .append(Thread.currentThread().getName()).append(", owner ")
                    .append(EntityLookup.fastpaper$testOwnerName(lookup)).append("), the shortcut was not exercised");
            }

            // ---------------- a subclass (Skeleton for AbstractSkeleton) and a second one
            final Skeleton skeleton = spawn(level, EntityTypes.SKELETON, 4, 2);
            final WitherSkeleton wither = spawn(level, EntityTypes.WITHER_SKELETON, 6, 2);
            spawned.add(skeleton);
            spawned.add(wither);
            check(level, lookup, "skeleton subclasses", CLASSES, boxes, failures);

            // ---------------- more classes, including the item and a non-Monster mob
            final Cat cat = spawn(level, EntityTypes.CAT, 2, 4);
            final IronGolem golem = spawn(level, EntityTypes.IRON_GOLEM, 4, 4);
            final Turtle turtle = spawn(level, EntityTypes.TURTLE, 6, 4);
            final ItemEntity item = new ItemEntity(level, X + 8.5, Y + 0.5, Z + 4.5, new ItemStack(Items.WHEAT));
            item.setUnlimitedLifetime();
            level.addFreshEntity(item);
            spawned.add(cat);
            spawned.add(golem);
            spawned.add(turtle);
            spawned.add(item);
            check(level, lookup, "cat, golem, turtle, item", CLASSES, boxes, failures);

            // ---------------- discard one of a class that still has another entity
            skeleton.discard();
            check(level, lookup, "skeleton discarded", CLASSES, boxes, failures);

            // ---------------- a zombie converted into a drowned: one removed, one added, both Monsters
            for (final Class<? extends Entity> clazz : CONVERSION_CLASSES) {
                EntityLookup.fastpaper$testWatchClass(lookup, clazz);
            }
            final Zombie zombie = spawn(level, EntityTypes.ZOMBIE, 8, 6);
            check(level, lookup, "zombie", CLASSES, boxes, failures);
            final Drowned drowned = zombie.convertTo(EntityTypes.DROWNED, ConversionParams.single(zombie, true, true), converted -> { });
            if (drowned == null) {
                failures.append("\n  the zombie did not convert into a drowned");
            } else {
                spawned.add(drowned);
            }
            check(level, lookup, "drowned converted", CLASSES, boxes, failures);
            final List<Class<? extends Entity>> conversionClasses = new ArrayList<>(CLASSES);
            conversionClasses.addAll(CONVERSION_CLASSES);
            check(level, lookup, "drowned converted (zombie/drowned)", conversionClasses, boxes, failures);

            // ---------------- killed
            wolf.kill(level);
            check(level, lookup, "wolf killed", conversionClasses, boxes, failures);

            // ---------------- an entity added before its class was ever queried
            final Parrot parrot = spawn(level, EntityTypes.PARROT, 10, 2);
            spawned.add(parrot);
            final List<Class<? extends Entity>> withParrot = new ArrayList<>(conversionClasses);
            withParrot.add(Parrot.class);
            check(level, lookup, "parrot added before it was watched", withParrot, boxes, failures);

            // ---------------- everything gone again
            for (final Entity entity : spawned) {
                if (!entity.isRemoved()) {
                    entity.discard();
                }
            }
            check(level, lookup, "fixtures removed", withParrot, boxes, failures);

            LOG.info("[FastPaperGameTests] class presence: {} queries took the shortcut", EntityLookup.FASTPAPER_CLASS_ABSENT_HITS.get());
        } finally {
            for (final Entity entity : spawned) {
                if (!entity.isRemoved()) {
                    entity.discard();
                }
            }
        }

        if (failures.isEmpty()) {
            helper.succeed();
        } else {
            helper.fail(Component.literal("class presence parity:" + failures));
        }
    }

    private static void loadArea(final ServerLevel level) {
        for (int cx = X - 48; cx <= X + 48; cx += 16) {
            for (int cz = Z - 48; cz <= Z + 48; cz += 16) {
                level.getChunk(cx >> 4, cz >> 4);
            }
        }
    }

    /** Boxes: the fixture area, its centre, an empty area far away, one huge box, and four random ones. */
    private static AABB[] boxes() {
        final AABB[] boxes = new AABB[8];
        boxes[0] = new AABB(X - 40, Y - 40, Z - 40, X + 40, Y + 40, Z + 40);
        boxes[1] = new AABB(X + 0.5, Y, Z + 0.5, X + 1.5, Y + 1, Z + 1.5);
        boxes[2] = new AABB(4000, Y - 40, 4000, 4030, Y + 40, 4030);
        boxes[3] = new AABB(X - 400, -64, Z - 400, X + 400, 320, Z + 400);
        final Random random = new Random(0xC1A55L);
        for (int i = 4; i < boxes.length; i++) {
            final double x = X + (random.nextDouble() - 0.5) * 128.0;
            final double z = Z + (random.nextDouble() - 0.5) * 128.0;
            final double y = Y + (random.nextDouble() - 0.5) * 60.0;
            final double sx = 0.5 + random.nextDouble() * 20.0;
            final double sy = 0.5 + random.nextDouble() * 20.0;
            final double sz = 0.5 + random.nextDouble() * 20.0;
            boxes[i] = new AABB(x, y, z, x + sx, y + sy, z + sz);
        }
        return boxes;
    }

    /**
     * For every class and box: the searches with the switch off and on must be the same list in the same order
     * (and so must the limited overload), and a watched class must count exactly what a full scan of the level's
     * entity map counts.
     */
    private static void check(final ServerLevel level, final EntityLookup lookup, final String step,
                              final List<Class<? extends Entity>> classes, final AABB[] boxes, final StringBuilder failures) {
        for (final Class<? extends Entity> clazz : classes) {
            for (int b = 0; b < boxes.length; b++) {
                final AABB box = boxes[b];
                final String difference = diff(query(level, clazz, box, false), query(level, clazz, box, true));
                if (difference != null && failures.length() < 6000) {
                    failures.append("\n  ").append(step).append(": ").append(clazz.getSimpleName())
                        .append(" in box ").append(b).append(" differs: ").append(difference);
                }
            }
            final String limited = diff(queryLimited(lookup, clazz, boxes[0], false), queryLimited(lookup, clazz, boxes[0], true));
            if (limited != null && failures.length() < 6000) {
                failures.append("\n  ").append(step).append(": limited ").append(clazz.getSimpleName()).append(" differs: ").append(limited);
            }

            final int counted = EntityLookup.fastpaper$testClassCount(lookup, clazz);
            final int scanned = fullScan(lookup, clazz);
            if (counted >= 0 && counted != scanned && failures.length() < 6000) {
                failures.append("\n  ").append(step).append(": ").append(clazz.getSimpleName())
                    .append(" is counted ").append(counted).append(" but the level holds ").append(scanned);
            }
        }
    }

    private static int fullScan(final EntityLookup lookup, final Class<?> clazz) {
        int count = 0;
        for (final Entity entity : lookup.getAllMapped()) {
            if (clazz.isInstance(entity)) {
                ++count;
            }
        }
        return count;
    }

    @SuppressWarnings("unchecked")
    private static List<Entity> query(final ServerLevel level, final Class<? extends Entity> clazz, final AABB box, final boolean switchOn) {
        final boolean previous = EntityLookup.FASTPAPER_ENTITY_CLASS_PRESENCE;
        EntityLookup.FASTPAPER_ENTITY_CLASS_PRESENCE = switchOn;
        try {
            return (List<Entity>) level.getEntitiesOfClass((Class<Entity>) clazz, box, entity -> true);
        } finally {
            EntityLookup.FASTPAPER_ENTITY_CLASS_PRESENCE = previous;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Entity> queryLimited(final EntityLookup lookup, final Class<? extends Entity> clazz, final AABB box, final boolean switchOn) {
        final boolean previous = EntityLookup.FASTPAPER_ENTITY_CLASS_PRESENCE;
        EntityLookup.FASTPAPER_ENTITY_CLASS_PRESENCE = switchOn;
        try {
            final List<Entity> into = new ArrayList<>();
            lookup.getEntities((Class<Entity>) clazz, null, box, into, entity -> true, 8);
            return into;
        } finally {
            EntityLookup.FASTPAPER_ENTITY_CLASS_PRESENCE = previous;
        }
    }

    private static String diff(final List<Entity> off, final List<Entity> on) {
        if (off.size() != on.size()) {
            return "the switch-off search found " + off.size() + " and the switch-on search " + on.size();
        }
        for (int i = 0; i < off.size(); i++) {
            if (off.get(i) != on.get(i)) {
                return "index " + i + " is " + off.get(i).getType().toShortString() + "#" + off.get(i).getId()
                    + " off and " + on.get(i).getType().toShortString() + "#" + on.get(i).getId() + " on";
            }
        }
        return null;
    }

    private static <E extends Entity> E spawn(final ServerLevel level, final EntityType<E> type, final double dx, final double dz) {
        final E entity = type.spawn(level, BlockPos.containing(X + dx, Y, Z + dz), EntitySpawnReason.COMMAND);
        if (entity == null) {
            throw new IllegalStateException("could not spawn " + type);
        }
        if (entity instanceof Mob mob) {
            mob.setNoAi(true);
            mob.setPersistenceRequired();
        }
        return entity;
    }
}