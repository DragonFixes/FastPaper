package io.papermc.paper.fastpaper.feature;

/**
 * FastPaper - switches for the decoration (FEATURES) step. All exact, all on by default. They are volatile, not final, so
 * the parity tests can compare both paths in one server.
 */
public final class FastPaperFeatures {

    /**
     * {@code fastpaper.oreFastPlace} - {@code OreFeature} walks each sphere with a row-wise section lookup, remembers which
     * block states no target of the vein replaces, and tests the surface height chunk by chunk.
     */
    public static volatile boolean ORE_FAST_PLACE = Boolean.parseBoolean(System.getProperty("fastpaper.oreFastPlace", "true"));

    /**
     * {@code fastpaper.biomeFilterSkip} - the biome filter of a feature answers without a biome lookup when every biome
     * around the chunk has that feature.
     */
    public static volatile boolean BIOME_FILTER_SKIP = Boolean.parseBoolean(System.getProperty("fastpaper.biomeFilterSkip", "true"));

    /**
     * {@code fastpaper.featureIndexCache} - the feature indices of each biome and the structures of each step are looked up
     * once per generator instead of once per chunk.
     */
    public static volatile boolean FEATURE_INDEX_CACHE = Boolean.parseBoolean(System.getProperty("fastpaper.featureIndexCache", "true"));

    /**
     * {@code fastpaper.multifaceLoops} - sculk vein and glow lichen spreading loops over the directions instead of building
     * a stream per face.
     */
    public static volatile boolean MULTIFACE_LOOPS = Boolean.parseBoolean(System.getProperty("fastpaper.multifaceLoops", "true"));

    /**
     * {@code fastpaper.lazyRegionAttributes} - a generation region builds its environment attribute layers when something
     * asks for them, instead of once per region.
     */
    public static volatile boolean LAZY_REGION_ATTRIBUTES = Boolean.parseBoolean(System.getProperty("fastpaper.lazyRegionAttributes", "true"));

    /**
     * {@code fastpaper.fastHeightmapPriming} - heightmaps of a generating chunk are primed from the section storage, a row
     * of blocks at a time, see {@link FastPaperHeightmapPriming}.
     */
    public static volatile boolean FAST_HEIGHTMAP_PRIMING = Boolean.parseBoolean(System.getProperty("fastpaper.fastHeightmapPriming", "true"));

    /**
     * {@code fastpaper.uniformBlockCounts} - the block counts of a loaded section take storage words that hold one block
     * state in one step.
     */
    public static volatile boolean UNIFORM_BLOCK_COUNTS = Boolean.parseBoolean(System.getProperty("fastpaper.uniformBlockCounts", "true"));

    private FastPaperFeatures() {
    }
}
