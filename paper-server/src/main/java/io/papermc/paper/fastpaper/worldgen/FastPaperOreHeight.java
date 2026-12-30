package io.papermc.paper.fastpaper.worldgen;

/**
 * FastPaper - switch for reading the build height once instead of per candidate block (patch 0260).
 */
public final class FastPaperOreHeight {

    /**
     * {@code fastpaper.oreHeightHoist} - {@code OreFeature#doPlace} reads {@code getMinY()}/{@code getMaxY()} once per
     * vein instead of calling {@code level.isOutsideBuildHeight(y)} for every candidate block, and
     * {@code BulkSectionAccess} reads the section count and the lowest section once instead of per section lookup.
     * Default on: both numbers come from the same level height accessor the old calls asked every time, so the
     * bounds - and every block placed - are identical.
     */
    public static volatile boolean HEIGHT_HOIST = Boolean.parseBoolean(System.getProperty("fastpaper.oreHeightHoist", "true"));

    /**
     * {@code fastpaper.oreSphereTables} - per vein sphere, the squared y and z terms of the blob test are computed once per
     * row instead of once per candidate block. Same expressions, same doubles, same sum order: same blocks and the
     * same random draws.
     */
    public static volatile boolean SPHERE_TABLES = Boolean.parseBoolean(System.getProperty("fastpaper.oreSphereTables", "true"));


    private FastPaperOreHeight() {
    }
}
