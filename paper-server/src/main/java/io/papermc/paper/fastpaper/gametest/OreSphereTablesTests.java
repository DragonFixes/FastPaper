package io.papermc.paper.fastpaper.gametest;

import io.papermc.paper.fastpaper.feature.FastPaperFeatures;
import io.papermc.paper.fastpaper.worldgen.FastPaperOreHeight;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.OreFeature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * FastPaper lab - {@code fastpaper.oreSphereTables} (squared y/z terms of the ore blob test once per row).
 * <p>
 * Every configured feature whose feature is the plain {@link OreFeature} (coal, iron, gold, copper, diamond, dirt,
 * gravel, granite, diorite, andesite, tuff, nether ores ...) is placed with several seeds into the same mixed box
 * (stone, deepslate, netherrack, end stone and about 6% air, so the target tests and the air-exposure random draws are
 * all exercised), once with the switch off and once on; every block of the box is compared. A different blob test, a
 * different block visit or a different random draw shows up as a different block.
 */
public final class OreSphereTablesTests {

    private OreSphereTablesTests() {
    }

    private static final Logger LOG = LoggerFactory.getLogger("FastPaperGameTests");

    private static final int AREA_X = 70000;
    private static final int AREA_Z = 70000;
    private static final int AREA_Y = 0;
    /** Half width of the box: the largest vein (size 64) reaches about 13 blocks from its origin. */
    private static final int HALF = 16;
    private static final int SEEDS = Integer.getInteger("fastpaper.oreTest.seeds", 4);
    /** The switches compared off vs on, one after the other: fields of FastPaperOreHeight or FastPaperFeatures. */
    private static final String[] FIELDS = System.getProperty("fastpaper.oreTest.field", "ORE_FAST_PLACE,SPHERE_TABLES").split(",");

    private static java.lang.reflect.Field field(final String name) {
        try {
            return FastPaperOreHeight.class.getDeclaredField(name);
        } catch (final NoSuchFieldException exception) {
            try {
                return FastPaperFeatures.class.getDeclaredField(name);
            } catch (final NoSuchFieldException missing) {
                throw new AssertionError("no ore switch " + name, missing);
            }
        }
    }

    private static boolean get(final String name) {
        try {
            return field(name).getBoolean(null);
        } catch (final IllegalAccessException exception) {
            throw new AssertionError(exception);
        }
    }

    private static void set(final String name, final boolean value) {
        try {
            field(name).setBoolean(null, value);
        } catch (final IllegalAccessException exception) {
            throw new AssertionError(exception);
        }
    }

    /** SPHERE_TABLES only acts on the slow path, so ORE_FAST_PLACE is off while it is compared. */
    static void parity(final GameTestHelper helper) {
        final boolean fast = FastPaperFeatures.ORE_FAST_PLACE;
        try {
            for (final String name : FIELDS) {
                if (!name.equals("ORE_FAST_PLACE")) {
                    FastPaperFeatures.ORE_FAST_PLACE = false;
                }
                parity(helper, name);
                FastPaperFeatures.ORE_FAST_PLACE = fast;
            }
        } finally {
            FastPaperFeatures.ORE_FAST_PLACE = fast;
        }
        helper.succeed();
    }

    private static void parity(final GameTestHelper helper, final String name) {
        final ServerLevel level = helper.getLevel();
        final ChunkGenerator generator = level.getChunkSource().getGenerator();
        final List<Holder.Reference<Feature>> ores = new ArrayList<>();
        level.registryAccess().lookupOrThrow(Registries.FEATURE).listElements()
            .filter(holder -> holder.value().getClass() == OreFeature.class)
            .forEach(ores::add);

        final int side = 2 * HALF + 1;
        final BlockState[] off = new BlockState[side * side * side];
        final BlockState[] saved = new BlockState[side * side * side];
        snapshot(level, saved);
        final boolean previous = get(name);
        final StringBuilder detail = new StringBuilder();
        int mismatches = 0;
        long changedBlocks = 0;
        int veins = 0;
        long offNanos = 0;
        long onNanos = 0;
        try {
            for (final Holder.Reference<Feature> ore : ores) {
                for (int s = 0; s < SEEDS; s++) {
                    final long seed = 0x5_0BE5L * 31 + s * 0x9E3779B97F4A7C15L + ore.key().identifier().hashCode();
                    final BlockPos origin = new BlockPos(AREA_X, AREA_Y, AREA_Z);

                    fill(level);
                    set(name, false);
                    long t0 = System.nanoTime();
                    ore.value().place(level, generator, RandomSource.create(seed), origin);
                    offNanos += System.nanoTime() - t0;
                    snapshot(level, off);

                    fill(level);
                    set(name, true);
                    t0 = System.nanoTime();
                    ore.value().place(level, generator, RandomSource.create(seed), origin);
                    onNanos += System.nanoTime() - t0;
                    set(name, previous);

                    int i = 0;
                    for (int dy = -HALF; dy <= HALF; dy++) {
                        for (int dz = -HALF; dz <= HALF; dz++) {
                            for (int dx = -HALF; dx <= HALF; dx++, i++) {
                                final BlockPos pos = new BlockPos(AREA_X + dx, AREA_Y + dy, AREA_Z + dz);
                                final BlockState on = level.getBlockState(pos);
                                if (off[i] != on) {
                                    mismatches++;
                                    if (detail.length() < 500) {
                                        detail.append(ore.key().identifier()).append(" seed ").append(s).append(" at ")
                                            .append(dx).append(',').append(dy).append(',').append(dz).append(": off=")
                                            .append(off[i]).append(" on=").append(on).append("; ");
                                    }
                                }
                                if (off[i] != pattern(dx, dy, dz)) {
                                    changedBlocks++;
                                }
                            }
                        }
                    }
                    veins++;
                }
            }
        } finally {
            set(name, previous);
            restore(level, saved);
        }
        final String line = "ore parity (" + name + "): " + ores.size() + " ore features, " + veins + " veins, "
            + changedBlocks + " blocks placed by the veins, " + mismatches + " mismatches; place() time off "
            + offNanos / 1000 + " us, on " + onNanos / 1000 + " us (direction only)";
        LOG.info("[FastPaperGameTests] {} {}", line, detail);
        if (mismatches > 0 || ores.size() < 10 || changedBlocks < 1000) {
            throw new AssertionError(line + ": " + detail);
        }
        level.getServer().sendSystemMessage(net.minecraft.network.chat.Component.literal("[OreSphereTables] " + line));
    }

    /** The box contents: a fixed hash per position, so both runs start from the same blocks. */
    private static BlockState pattern(final int dx, final int dy, final int dz) {
        int h = dx * 0x27D4EB2D ^ dy * 0x165667B1 ^ dz * 0x61C88647;
        h ^= h >>> 15;
        h *= 0x2C1B3C6D;
        h ^= h >>> 12;
        final int bucket = Math.floorMod(h, 100);
        if (bucket < 6) {
            return Blocks.AIR.defaultBlockState();
        } else if (bucket < 45) {
            return Blocks.STONE.defaultBlockState();
        } else if (bucket < 75) {
            return Blocks.DEEPSLATE.defaultBlockState();
        } else if (bucket < 92) {
            return Blocks.NETHERRACK.defaultBlockState();
        } else {
            return Blocks.END_STONE.defaultBlockState();
        }
    }

    private static void fill(final ServerLevel level) {
        for (int dy = -HALF; dy <= HALF; dy++) {
            for (int dz = -HALF; dz <= HALF; dz++) {
                for (int dx = -HALF; dx <= HALF; dx++) {
                    level.setBlock(new BlockPos(AREA_X + dx, AREA_Y + dy, AREA_Z + dz), pattern(dx, dy, dz), Block.UPDATE_CLIENTS);
                }
            }
        }
    }

    private static void snapshot(final ServerLevel level, final BlockState[] into) {
        int i = 0;
        for (int dy = -HALF; dy <= HALF; dy++) {
            for (int dz = -HALF; dz <= HALF; dz++) {
                for (int dx = -HALF; dx <= HALF; dx++) {
                    into[i++] = level.getBlockState(new BlockPos(AREA_X + dx, AREA_Y + dy, AREA_Z + dz));
                }
            }
        }
    }

    private static void restore(final ServerLevel level, final BlockState[] from) {
        int i = 0;
        for (int dy = -HALF; dy <= HALF; dy++) {
            for (int dz = -HALF; dz <= HALF; dz++) {
                for (int dx = -HALF; dx <= HALF; dx++) {
                    level.setBlock(new BlockPos(AREA_X + dx, AREA_Y + dy, AREA_Z + dz), from[i++], Block.UPDATE_CLIENTS);
                }
            }
        }
    }
}
