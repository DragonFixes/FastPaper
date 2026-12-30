package io.papermc.paper.fastpaper.gametest;

import io.papermc.paper.fastpaper.worldgen.FastPaperOreHeight;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.feature.Feature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * FastPaper - patch 0260 (read the build height once per ore vein and once per {@code BulkSectionAccess}).
 * <p>
 * The same {@code ore_coal} configuration is placed with the same seed, at the same relative position, into identical
 * stone boxes: once with {@code fastpaper.oreHeightHoist} off (the original {@code level.isOutsideBuildHeight(y)} call on
 * every candidate block, and {@code level.getSectionIndex}/{@code getSectionsCount()} on every section lookup) and
 * once with it on (the same bounds, read once). Every block the vein could touch is compared afterwards, so a hoist
 * that answers a different height shows up as a different block placement.
 * <p>
 * <b>The height band is shrunken on purpose.</b> A block one past the top of a real overworld ({@code y = 320}) falls
 * outside every chunk section, so {@code BulkSectionAccess#getSection} would drop it whatever the bounds say and an
 * off-by-one hoist could not change a single block. The veins are therefore placed through a {@link WorldGenLevel}
 * view of the test level that reports a {@link #BAND_HEIGHT}-block band at the level's real {@code minY}: the top
 * section is then partial, and a block at {@code maxY + 1} still lands inside a real chunk section - which is exactly
 * the position an off-by-one hoist would wrongly accept. The view is handed to both runs, so the comparison is never
 * about the view itself, only about what the two code paths read from it.
 * <p>
 * Three vein centres, each with {@link #SEEDS} seeds (the vein body only reaches {@code maxY + 1} for some of them):
 * {@code minY + 1} (the body reaches below the bottom of the world), {@code minY + 17} (the body spans the section
 * border at {@code minY + 16}), and {@code maxY + 1} (a vein centred one block above the top - its body covers the
 * positions past the top).
 */
public final class OreHeightHoistTests {

    private OreHeightHoistTests() {
    }

    private static final Logger LOG = LoggerFactory.getLogger("FastPaperGameTests");

    /** Far from the test grid (100000 / -60 / 100000) and from spawn. */
    private static final int AREA_X = 90000;
    private static final int AREA_Z = 90000;
    /** x distance between the switch-off copy and the switch-on copy of one vein. */
    private static final int SPACING = 64;
    /** Half width of the stone box around a vein centre; the vein body spans about +-5. */
    private static final int HALF = 8;
    /** The build height the level view reports: {@code [minY, minY + 19]}. */
    private static final int BAND_HEIGHT = 20;
    private static final long[] SEEDS = {0x0256_0EEFL, 0x0256_0EEFL + 1, 0x0256_0EEFL + 2, 0x0256_0EEFL + 3};

    static void parity(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final ChunkGenerator generator = level.getChunkSource().getGenerator();
        final Feature feature = level.registryAccess().lookupOrThrow(Registries.FEATURE)
            .get(Identifier.withDefaultNamespace("ore_coal")).orElseThrow().value();

        final int minY = level.getMinY();
        final int maxY = minY + BAND_HEIGHT - 1;
        // minY + 1: the vein body (y0/y1 are drawn from centre - 2 .. centre) reaches below the bottom.
        // maxY + 1: a vein centred one block above the top - its body covers maxY + 1 and maxY + 2, the positions an
        // off-by-one hoist would wrongly accept (they sit inside the partial top section of this band).
        final int[] centres = {minY + 1, minY + 17, maxY + 1};
        final WorldGenLevel view = band(level, minY, BAND_HEIGHT);

        final Map<BlockPos, BlockState> saved = new HashMap<>();
        final boolean previous = FastPaperOreHeight.HEIGHT_HOIST;
        final StringBuilder detail = new StringBuilder();
        final StringBuilder trace = new StringBuilder();
        int mismatches = 0;
        int oreBlocks = 0;
        int blocksAboveMax = 0;
        try {
            for (int i = 0; i < centres.length; i++) {
                final int centreY = centres[i];
                for (int s = 0; s < SEEDS.length; s++) {
                    final long seed = SEEDS[s];
                    final int offX = AREA_X + (i * SEEDS.length + s) * 200;
                    final int onX = offX + SPACING;
                    fillStone(level, offX, centreY, saved);
                    fillStone(level, onX, centreY, saved);

                    FastPaperOreHeight.HEIGHT_HOIST = false;
                    final boolean offPlaced = feature.place(view, generator, random(seed),
                        new BlockPos(offX, centreY, AREA_Z));
                    FastPaperOreHeight.HEIGHT_HOIST = true;
                    final boolean onPlaced = feature.place(view, generator, random(seed),
                        new BlockPos(onX, centreY, AREA_Z));
                    FastPaperOreHeight.HEIGHT_HOIST = previous;

                    if (!offPlaced || !onPlaced) {
                        mismatches++;
                        detail.append("centre ").append(centreY).append(" seed ").append(s)
                            .append(": off placed=").append(offPlaced)
                            .append(" on placed=").append(onPlaced).append(';');
                    }

                    int oreOff = 0;
                    int oreOn = 0;
                    int highestOn = Integer.MIN_VALUE;
                    for (int dx = -HALF - 2; dx <= HALF + 2; dx++) {
                        for (int dz = -HALF - 2; dz <= HALF + 2; dz++) {
                            for (int y = centreY - 10; y <= centreY + 10; y++) {
                                if (y < minY) {
                                    continue;
                                }
                                final BlockState off = level.getBlockState(new BlockPos(offX + dx, y, AREA_Z + dz));
                                final BlockState on = level.getBlockState(new BlockPos(onX + dx, y, AREA_Z + dz));
                                if (off.is(Blocks.COAL_ORE)) {
                                    oreOff++;
                                }
                                if (on.is(Blocks.COAL_ORE)) {
                                    oreOn++;
                                    highestOn = Math.max(highestOn, y);
                                    if (y > maxY) {
                                        blocksAboveMax++;
                                    }
                                }
                                if (!off.equals(on)) {
                                    mismatches++;
                                    if (detail.length() < 400) {
                                        detail.append("centre ").append(centreY).append(" seed ").append(s)
                                            .append(" at rel ").append(dx).append(',').append(y - centreY).append(',')
                                            .append(dz).append(": off=").append(off).append(" on=").append(on)
                                            .append(';');
                                    }
                                }
                            }
                        }
                    }
                    if (oreOff == 0) {
                        mismatches++;
                        detail.append("centre ").append(centreY).append(" seed ").append(s)
                            .append(": the switch-off run placed no ore;");
                    }
                    oreBlocks += oreOff;
                    trace.append('c').append(centreY).append('s').append(s).append(":off=").append(oreOff)
                        .append("/on=").append(oreOn).append("/top=")
                        .append(highestOn == Integer.MIN_VALUE ? "-" : highestOn).append(' ');
                }
            }

            LOG.info("[FastPaperGameTests] ore_height_hoist_parity: band [{}, {}], centres {}, {} ore blocks, "
                    + "{} above maxY, {} mismatches ({}); per case off/on/top: {}",
                minY, maxY, Arrays.toString(centres), oreBlocks, blocksAboveMax, mismatches, detail, trace);
            if (mismatches > 0 || oreBlocks == 0 || blocksAboveMax > 0) {
                throw new AssertionError("ore_height_hoist_parity: " + detail);
            }
        } finally {
            FastPaperOreHeight.HEIGHT_HOIST = previous;
            for (final Map.Entry<BlockPos, BlockState> entry : saved.entrySet()) {
                level.setBlock(entry.getKey(), entry.getValue(), Block.UPDATE_CLIENTS);
            }
        }
        helper.succeed();
    }

    /** The seeds are picked for vanilla's generator; {@code RandomSource.create} follows Leaf's faster-random-generator option. */
    private static RandomSource random(final long seed) {
        return new LegacyRandomSource(seed);
    }

    private static void fillStone(final ServerLevel level, final int centreX, final int centreY, final Map<BlockPos, BlockState> saved) {
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = centreX - HALF; x <= centreX + HALF; x++) {
            for (int z = AREA_Z - HALF; z <= AREA_Z + HALF; z++) {
                for (int y = Math.max(centreY - 8, level.getMinY()); y <= centreY + 8; y++) {
                    pos.set(x, y, z);
                    final BlockPos immutable = pos.immutable();
                    if (!saved.containsKey(immutable)) {
                        saved.put(immutable, level.getBlockState(immutable));
                    }
                    level.setBlock(immutable, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
                }
            }
        }
    }

    /**
     * The test level as a {@link WorldGenLevel} that reports {@code [minY, minY + height - 1]}: the two height methods
     * are answered here, every default method of the interface ({@code getMaxY}, {@code getSectionsCount},
     * {@code isOutsideBuildHeight}, {@code getSectionIndex} ...) runs on those answers, and everything else goes to the
     * real level.
     */
    private static WorldGenLevel band(final ServerLevel level, final int minY, final int height) {
        return (WorldGenLevel) Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(),
            new Class<?>[] {WorldGenLevel.class}, (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                    return switch (method.getName()) {
                        case "equals" -> proxy == args[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        default -> "fastpaper:oreHeightHoistView[" + minY + ", " + (minY + height - 1) + "]";
                    };
                }
                if (method.getParameterCount() == 0) {
                    if (method.getName().equals("getMinY")) {
                        return minY;
                    }
                    if (method.getName().equals("getHeight")) {
                        return height;
                    }
                }
                if (method.isDefault()) {
                    return InvocationHandler.invokeDefault(proxy, method, args == null ? new Object[0] : args);
                }
                try {
                    return method.invoke(level, args);
                } catch (final InvocationTargetException e) {
                    throw e.getCause();
                }
            });
    }
}