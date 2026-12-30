package io.papermc.paper.fastpaper.worldgen;

/**
 * FastPaper - switches for the aquifer neighbour search (patch 0254).
 */
public final class FastPaperAquifer {

    /**
     * {@code fastpaper.aquiferAnchorCache} - reuse the 12 decoded neighbour grid locations while the grid anchor stays the
     * same. Default on: every value it reuses was generated exactly as before, so the result is identical.
     */
    public static volatile boolean ANCHOR_CACHE = Boolean.parseBoolean(System.getProperty("fastpaper.aquiferAnchorCache", "true"));

    /**
     * {@code fastpaper.aquiferTop4} - pick the nearest four of the 12 neighbour locations with unique sort keys and four
     * branch-free min passes instead of the insertion with data-dependent branches (lab/masked-branches). Exact: the keys
     * encode vanilla's tie order (a later slot wins a tie).
     */
    public static volatile boolean TOP4_KEYS = Boolean.parseBoolean(System.getProperty("fastpaper.aquiferTop4", "false"));

    /**
     * {@code fastpaper.aquiferTop2Lazy} - pick the nearest two with the same unique sort keys in one branch-free pass and the
     * third and fourth only on the path that reads them (similarity12 > 0 past the first barrier) (lab). Exact: the
     * keys order the 12 locations as vanilla's insertion does, so the first k of that order are the same for any k.
     */
    public static volatile boolean TOP2_LAZY = Boolean.parseBoolean(System.getProperty("fastpaper.aquiferTop2Lazy", "true"));

    /**
     * {@code fastpaper.aquiferColumnRun} - a block well inside one aquifer cell answers for the blocks below it, down to
     * where another cell gets close. Exact: with the 12 locations fixed, the difference between two squared distances
     * is linear in y, so the last y at which the second nearest is still too far to matter follows from the first block.
     */
    public static volatile boolean COLUMN_RUN = Boolean.parseBoolean(System.getProperty("fastpaper.aquiferColumnRun", "true"));

    /**
     * {@code fastpaper.aquiferAnchorTable} - every grid anchor's 12 decoded locations are kept for the chunk, since each of
     * its 256 columns walks through the same anchors again. Same locations.
     */
    public static volatile boolean ANCHOR_TABLE = Boolean.parseBoolean(System.getProperty("fastpaper.aquiferAnchorTable", "true"));

    private FastPaperAquifer() {
    }
}