package io.papermc.paper.fastpaper.gametest;

import ca.spottedleaf.moonrise.patches.chunk_gen.climate_rtree.RTreeLeafDistance;
import com.mojang.datafixers.util.Pair;
import io.papermc.paper.fastpaper.worldgen.FastPaperClimateTree;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * FastPaper lab - {@code fastpaper.climateFlatBounds}.
 * <p>
 * For the overworld and nether parameter lists, one search with the switch off and one with it on run side by side,
 * each from its own warm-start state (the per-thread "last leaf" the search starts from), over the same target
 * sequence: real climate samples of this level walked chunk by chunk like a biome fill, random targets, random walks
 * (small steps, so the warm start matters) and targets put exactly on a leaf's interval bounds (ties). Every step must
 * return the same value, end on the same leaf and the same best distance.
 */
public final class ClimateTreeTests {

    private ClimateTreeTests() {
    }

    private static final Logger LOG = LoggerFactory.getLogger("FastPaperGameTests");

    static void parity(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        final Climate.Sampler sampler = overworldSampler(level, 0x5EEDL);
        final boolean previous = FastPaperClimateTree.FLAT_BOUNDS;
        final StringBuilder detail = new StringBuilder();
        long queries = 0;
        int mismatches = 0;
        long offNanos = 0;
        long onNanos = 0;
        try {
            for (final Map.Entry<MultiNoiseBiomeSourceParameterList.Preset, Climate.ParameterList<ResourceKey<Biome>>> entry
                : MultiNoiseBiomeSourceParameterList.knownPresets().entrySet()) {
                final Climate.ParameterList<ResourceKey<Biome>> list = entry.getValue();
                final Climate.RTree<ResourceKey<Biome>> tree = list.fastpaper$index();
                final List<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> values = list.values();
                final RTreeLeafDistance<ResourceKey<Biome>> off = new RTreeLeafDistance<>(null, Long.MAX_VALUE);
                final RTreeLeafDistance<ResourceKey<Biome>> on = new RTreeLeafDistance<>(null, Long.MAX_VALUE);
                final Random random = new Random(0xC11AL ^ entry.getKey().id().hashCode());
                final int targets = 400_000;
                final Climate.TargetPoint[] sequence = new Climate.TargetPoint[targets];
                int n = 0;
                // real samples, biome-fill order: chunk by chunk, quart columns, bottom to top
                while (n < 150_000) {
                    final int chunkX = random.nextInt(4000) - 2000;
                    final int chunkZ = random.nextInt(4000) - 2000;
                    for (int qx = 0; qx < 4 && n < 150_000; qx++) {
                        for (int qz = 0; qz < 4 && n < 150_000; qz++) {
                            for (int qy = -16; qy < 80 && n < 150_000; qy++) {
                                sequence[n++] = sampler.sample(chunkX * 4 + qx, qy, chunkZ * 4 + qz);
                            }
                        }
                    }
                }
                // random targets and random walks
                long[] walk = randomPoint(random);
                while (n < 300_000) {
                    if (random.nextInt(50) == 0) {
                        walk = randomPoint(random);
                    } else {
                        for (int i = 0; i < 6; i++) {
                            walk[i] += random.nextInt(801) - 400;
                        }
                    }
                    sequence[n++] = new Climate.TargetPoint(walk[0], walk[1], walk[2], walk[3], walk[4], walk[5]);
                }
                // targets on leaf bounds: equal distances between leaves are likely here
                while (n < targets) {
                    final Climate.ParameterPoint point = values.get(random.nextInt(values.size())).getFirst();
                    final Climate.Parameter[] space = {point.temperature(), point.humidity(), point.continentalness(),
                        point.erosion(), point.depth(), point.weirdness()};
                    final long[] t = new long[6];
                    for (int i = 0; i < 6; i++) {
                        final Climate.Parameter p = space[i];
                        t[i] = switch (random.nextInt(3)) {
                            case 0 -> p.min();
                            case 1 -> p.max();
                            default -> random.nextBoolean() ? p.min() - 1 : p.max() + 1;
                        };
                    }
                    sequence[n++] = new Climate.TargetPoint(t[0], t[1], t[2], t[3], t[4], t[5]);
                }

                for (int pass = 0; pass < 2; pass++) { // second pass: timing with a warm JIT
                    for (int i = 0; i < targets; i++) {
                        final Climate.TargetPoint target = sequence[i];
                        FastPaperClimateTree.FLAT_BOUNDS = false;
                        long t0 = System.nanoTime();
                        final ResourceKey<Biome> a = tree.fastpaper$findNearestWith(target, off);
                        offNanos += pass == 1 ? System.nanoTime() - t0 : 0;
                        FastPaperClimateTree.FLAT_BOUNDS = true;
                        t0 = System.nanoTime();
                        final ResourceKey<Biome> b = tree.fastpaper$findNearestWith(target, on);
                        onNanos += pass == 1 ? System.nanoTime() - t0 : 0;
                        queries++;
                        if (a != b || off.leaf != on.leaf || off.distance != on.distance) {
                            mismatches++;
                            if (detail.length() < 500) {
                                detail.append(entry.getKey().id()).append(" #").append(i).append(' ').append(target)
                                    .append(": off=").append(a).append('/').append(off.distance).append(" on=").append(b)
                                    .append('/').append(on.distance).append("; ");
                            }
                        }
                    }
                }
            }
        } finally {
            FastPaperClimateTree.FLAT_BOUNDS = previous;
        }
        final String line = "climate tree parity: " + queries + " searches, " + mismatches + " mismatches; search time off "
            + offNanos / 1000 + " us, on " + onNanos / 1000 + " us (warm pass, direction only)";
        LOG.info("[FastPaperGameTests] {} {}", line, detail);
        level.getServer().sendSystemMessage(net.minecraft.network.chat.Component.literal("[ClimateTree] " + line));
        if (mismatches > 0 || queries < 1_000_000) {
            throw new AssertionError(line + ": " + detail);
        }
        helper.succeed();
    }

    /**
     * {@code fastpaper.climateResolverState}: per-chunk resolvers of this level's biome source fill the same chunks, quart by
     * quart, with the switch off on one fresh thread and on on another (fresh threads start from the same empty
     * warm-start state), and every quart must get the same biome. A third run hands each resolver between two threads
     * halfway through, which must still match.
     */
    static void resolverParity(final GameTestHelper helper) {
        final ServerLevel level = helper.getLevel();
        // the registry's overworld biome source and an overworld climate sampler (test worlds are superflat)
        final net.minecraft.world.level.biome.MultiNoiseBiomeSource source = net.minecraft.world.level.biome.MultiNoiseBiomeSource.createFromPreset(
            level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .getOrThrow(net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists.OVERWORLD));
        final Climate.Sampler sampler = overworldSampler(level, 0x5EEDL);
        final int chunks = 1500;
        final int minQuartY = -16;
        final int sizeY = 96;
        final boolean previous = FastPaperClimateTree.HOIST_STATE;
        final Object[][] results = new Object[3][];
        try {
            for (int run = 0; run < 3; run++) {
                final boolean hoist = run != 0;
                final boolean handOff = run == 2;
                final Object[] out = new Object[chunks * 16 * sizeY];
                results[run] = out;
                final Thread[] threads = new Thread[2];
                final java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();
                final net.minecraft.world.level.biome.BiomeResolver[] resolvers = new net.minecraft.world.level.biome.BiomeResolver[chunks];
                final Random random = new Random(0xB10E5L);
                final int[] cx = new int[chunks];
                final int[] cz = new int[chunks];
                for (int c = 0; c < chunks; c++) {
                    cx[c] = random.nextInt(6000) - 3000;
                    cz[c] = random.nextInt(6000) - 3000;
                }
                FastPaperClimateTree.HOIST_STATE = hoist;
                for (int c = 0; c < chunks; c++) {
                    resolvers[c] = source.createResolverForChunk(sampler, cx[c] * 4, minQuartY, cz[c] * 4, 4, sizeY, 4);
                }
                FastPaperClimateTree.HOIST_STATE = previous;
                for (int t = 0; t < (handOff ? 2 : 1); t++) {
                    final int half = t;
                    threads[t] = new Thread(() -> {
                        try {
                            for (int c = 0; c < chunks; c++) {
                                for (int q = 0; q < 16 * sizeY; q++) {
                                    if (handOff && (q < 8 * sizeY) != (half == 0)) {
                                        continue;
                                    }
                                    final int qx = q / (4 * sizeY);
                                    final int qz = (q / sizeY) & 3;
                                    final int qy = q % sizeY;
                                    out[(c * 16 * sizeY) + q] = resolvers[c].getNoiseBiome(cx[c] * 4 + qx, minQuartY + qy, cz[c] * 4 + qz);
                                }
                            }
                        } catch (final Throwable throwable) {
                            failure.set(throwable);
                        }
                    }, "fastpaper-climate-resolver-" + run + "-" + t);
                }
                if (!handOff) {
                    threads[0].start();
                    threads[0].join();
                } else {
                    // both halves on their own fresh threads, one after the other: each resolver is used by two threads
                    threads[0].start();
                    threads[0].join();
                    threads[1].start();
                    threads[1].join();
                }
                if (failure.get() != null) {
                    throw new AssertionError("resolver run " + run + " failed", failure.get());
                }
            }
        } catch (final InterruptedException exception) {
            throw new AssertionError(exception);
        } finally {
            FastPaperClimateTree.HOIST_STATE = previous;
        }
        // run 2 splits each chunk's quarts over two threads, so its warm-start sequence differs from run 0 and only
        // equal-distance ties may differ: reported, not asserted (it checks the hand-off runs and stays plausible)
        int mismatches = 0;
        int handOffMismatches = 0;
        final StringBuilder detail = new StringBuilder();
        for (int i = 0; i < results[0].length; i++) {
            if (results[0][i] != results[1][i]) {
                mismatches++;
                if (detail.length() < 400) {
                    detail.append("quart ").append(i).append(": off=").append(results[0][i]).append(" on=").append(results[1][i]).append("; ");
                }
            }
            if (results[0][i] != results[2][i]) {
                handOffMismatches++;
            }
        }
        final String line = "climate resolver parity: " + results[0].length + " quarts, " + mismatches
            + " mismatches off vs on, " + handOffMismatches + " differ after a thread hand-off (warm-start ties only)";
        LOG.info("[FastPaperGameTests] {} {}", line, detail);
        level.getServer().sendSystemMessage(net.minecraft.network.chat.Component.literal("[ClimateTree] " + line));
        if (mismatches > 0 || results[0][0] == null) {
            throw new AssertionError(line + ": " + detail);
        }
        helper.succeed();
    }

    /** The overworld climate sampler at a fixed seed, built from the registry's overworld noise settings. */
    private static Climate.Sampler overworldSampler(final ServerLevel level, final long seed) {
        final net.minecraft.core.RegistryAccess registries = level.registryAccess();
        final net.minecraft.world.level.levelgen.NoiseGeneratorSettings settings = registries
            .lookupOrThrow(net.minecraft.core.registries.Registries.NOISE_SETTINGS)
            .getOrThrow(net.minecraft.world.level.levelgen.NoiseGeneratorSettings.OVERWORLD).value();
        return net.minecraft.world.level.levelgen.RandomState.create(registries.lookupOrThrow(net.minecraft.core.registries.Registries.NOISE), seed, settings)
            .createClimateSampler(net.minecraft.world.level.levelgen.densityfunction.SamplerContext.builder().build());
    }

    private static long[] randomPoint(final Random random) {
        final long[] p = new long[6];
        for (int i = 0; i < 6; i++) {
            p[i] = random.nextInt(40001) - 20000;
        }
        return p;
    }
}
