package io.papermc.paper.swift.feature;

/**
 * Swift - switches for the decoration (FEATURES) step. All exact, all on by default. They are volatile, not final, so
 * the parity tests can compare both paths in one server.
 */
public final class SwiftFeatures {

    /**
     * {@code swift.oreFastPlace} - {@code OreFeature} walks each sphere with a row-wise section lookup, remembers which
     * block states no target of the vein replaces, and tests the surface height chunk by chunk.
     */
    public static volatile boolean ORE_FAST_PLACE = Boolean.parseBoolean(System.getProperty("swift.oreFastPlace", "true"));

    /**
     * {@code swift.biomeFilterSkip} - the biome filter of a feature answers without a biome lookup when every biome
     * around the chunk has that feature.
     */
    public static volatile boolean BIOME_FILTER_SKIP = Boolean.parseBoolean(System.getProperty("swift.biomeFilterSkip", "true"));

    /**
     * {@code swift.featureIndexCache} - the feature indices of each biome and the structures of each step are looked up
     * once per generator instead of once per chunk.
     */
    public static volatile boolean FEATURE_INDEX_CACHE = Boolean.parseBoolean(System.getProperty("swift.featureIndexCache", "true"));

    /**
     * {@code swift.multifaceLoops} - sculk vein and glow lichen spreading loops over the directions instead of building
     * a stream per face.
     */
    public static volatile boolean MULTIFACE_LOOPS = Boolean.parseBoolean(System.getProperty("swift.multifaceLoops", "true"));

    private SwiftFeatures() {
    }
}
