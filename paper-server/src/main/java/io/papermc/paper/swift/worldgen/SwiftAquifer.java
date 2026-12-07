package io.papermc.paper.swift.worldgen;

/**
 * Swift - switches for the aquifer neighbour search (patch 0254).
 */
public final class SwiftAquifer {

    /**
     * {@code swift.aquiferAnchorCache} - reuse the 12 decoded neighbour grid locations while the grid anchor stays the
     * same. Default on: every value it reuses was generated exactly as before, so the result is identical.
     */
    public static volatile boolean ANCHOR_CACHE = Boolean.parseBoolean(System.getProperty("swift.aquiferAnchorCache", "true"));

    /**
     * {@code swift.aquiferTop4} - pick the nearest four of the 12 neighbour locations with unique sort keys and four
     * branch-free min passes instead of the insertion with data-dependent branches (lab/masked-branches). Exact: the keys
     * encode vanilla's tie order (a later slot wins a tie).
     */
    public static volatile boolean TOP4_KEYS = Boolean.parseBoolean(System.getProperty("swift.aquiferTop4", "false"));

    /**
     * {@code swift.aquiferTop2Lazy} - pick the nearest two with the same unique sort keys in one branch-free pass and the
     * third and fourth only on the path that reads them (similarity12 > 0 past the first barrier) (lab). Exact: the
     * keys order the 12 locations as vanilla's insertion does, so the first k of that order are the same for any k.
     */
    public static volatile boolean TOP2_LAZY = Boolean.parseBoolean(System.getProperty("swift.aquiferTop2Lazy", "true"));

    private SwiftAquifer() {
    }
}