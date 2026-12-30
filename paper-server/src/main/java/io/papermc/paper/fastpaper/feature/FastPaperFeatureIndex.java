package io.papermc.paper.fastpaper.feature;

import it.unimi.dsi.fastutil.ints.IntArrays;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.jspecify.annotations.Nullable;

/**
 * FastPaper - what the decoration step derives from registries only, kept per chunk generator: the sorted feature indices
 * of each biome and step, and the structures of each step. Both registries are frozen before the first chunk generates,
 * and the generator's own feature order is memoized the same way.
 */
public final class FastPaperFeatureIndex {

    private record StructureSteps(Registry<Structure> registry, Map<Integer, List<Structure>> byStep) {
    }

    private static final int[] NONE = new int[0];

    private final Map<Holder<Biome>, int[][]> indices = new ConcurrentHashMap<>();
    private volatile @Nullable StructureSteps structures;

    /** The structures by {@code step().ordinal()}, in registry order. */
    public Map<Integer, List<Structure>> structuresByStep(final Registry<Structure> registry) {
        StructureSteps cached = this.structures;
        if (cached == null || cached.registry != registry) {
            cached = new StructureSteps(registry, registry.stream().collect(Collectors.groupingBy(structure -> structure.step().ordinal())));
            this.structures = cached;
        }
        return cached.byStep;
    }

    /**
     * The distinct indices, ascending, of the features the given biomes have in one step. The result may be shared: do
     * not write to it.
     */
    public int[] featuresOfStep(
        final Set<Holder<Biome>> biomes, final int step, final List<FeatureSorter.StepFeatureData> featureList,
        final Function<Holder<Biome>, BiomeGenerationSettings> settings
    ) {
        int[] single = NONE;
        long[] union = null;
        for (final Holder<Biome> biome : biomes) {
            int[][] steps = this.indices.get(biome);
            if (steps == null) {
                steps = compute(settings.apply(biome).features(), featureList);
                this.indices.put(biome, steps);
            }
            if (step >= steps.length || steps[step].length == 0) {
                continue;
            }
            final int[] own = steps[step];
            if (single.length == 0) {
                single = own;
                continue;
            }
            if (own == single || Arrays.equals(own, single)) {
                continue;
            }
            if (union == null) {
                union = new long[(featureList.get(step).features().size() + 63) >>> 6];
                add(union, single);
            }
            add(union, own);
        }
        return union == null ? single : toArray(union);
    }

    private static int[][] compute(final List<HolderSet<PlacedFeature>> features, final List<FeatureSorter.StepFeatureData> featureList) {
        final int[][] steps = new int[Math.min(features.size(), featureList.size())][];
        for (int step = 0; step < steps.length; step++) {
            final HolderSet<PlacedFeature> set = features.get(step);
            final ToIntFunction<PlacedFeature> mapping = featureList.get(step).indexMapping();
            final int[] own = new int[set.size()];
            for (int i = 0; i < own.length; i++) {
                own[i] = mapping.applyAsInt(set.get(i).value());
                if (own[i] < 0) {
                    throw new IllegalStateException("Feature " + set.get(i) + " is not in the feature order of step " + step);
                }
            }
            IntArrays.quickSort(own);
            int distinct = 0;
            for (int i = 0; i < own.length; i++) {
                if (i == 0 || own[i] != own[i - 1]) {
                    own[distinct++] = own[i];
                }
            }
            steps[step] = distinct == own.length ? own : Arrays.copyOf(own, distinct);
        }
        return steps;
    }

    private static void add(final long[] bits, final int[] indices) {
        for (final int index : indices) {
            bits[index >>> 6] |= 1L << index;
        }
    }

    private static int[] toArray(final long[] bits) {
        int size = 0;
        for (final long word : bits) {
            size += Long.bitCount(word);
        }
        final int[] out = new int[size];
        int at = 0;
        for (int i = 0; i < bits.length; i++) {
            for (long word = bits[i]; word != 0L; word &= word - 1L) {
                out[at++] = (i << 6) + Long.numberOfTrailingZeros(word);
            }
        }
        return out;
    }
}
