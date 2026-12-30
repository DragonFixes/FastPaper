package io.papermc.paper.fastpaper.worldgen;

/**
 * FastPaper lab - the biome parameter search ({@code Climate.RTree}) reads each subtree's child bounds from one flat
 * {@code long[]} (min/max of the 7 parameters per child) instead of seven {@code Climate.Parameter} objects per child.
 * <p>
 * <b>Exact.</b> The children are visited in the same order, the distance of a child is the same long arithmetic
 * ({@code Parameter#distance} squared, summed over the 7 parameters in index order), and the skip rule
 * ({@code childDist >= best}) and the per-thread warm start are untouched, so the search returns the same leaf for every
 * target and warm-start state, ties included. {@code climate_tree_parity} runs both paths side by side.
 * <p>
 * Switch: {@code fastpaper.climateFlatBounds}, read per search.
 */
public final class FastPaperClimateTree {

    /** {@code fastpaper.climateFlatBounds} - search the biome tree over flat child bounds. Same biomes. */
    public static volatile boolean FLAT_BOUNDS = Boolean.parseBoolean(System.getProperty("fastpaper.climateFlatBounds", "true"));

    /**
     * {@code fastpaper.climateResolverState} - a per-chunk biome resolver looks up the per-thread warm-start state once per
     * thread instead of once per quart (ThreadLocal lookups were 1.8% of worker self time). Same object, same biomes.
     */
    public static volatile boolean HOIST_STATE = Boolean.parseBoolean(System.getProperty("fastpaper.climateResolverState", "true"));

    /**
     * {@code fastpaper.climateColumns} - the biome tree is searched once per quart column of a chunk, and depth, the only
     * climate value that changes with y, is applied to that search's few winners. Same biomes.
     */
    public static volatile boolean COLUMNS = Boolean.parseBoolean(System.getProperty("fastpaper.climateColumns", "true"));

    private FastPaperClimateTree() {
    }

    /**
     * The calling thread's {@code RTree} warm-start state, cached for one resolver. The cache is one immutable
     * (thread, state) pair read through a single reference, so a resolver that is ever used from another thread looks
     * that thread's state up again and never hands one thread's state to another.
     */
    public static final class ThreadState<T> {
        private final net.minecraft.world.level.biome.Climate.RTree<T> tree;
        private Owned<T> owned;

        public ThreadState(final net.minecraft.world.level.biome.Climate.RTree<T> tree) {
            this.tree = tree;
        }

        public ca.spottedleaf.moonrise.patches.chunk_gen.climate_rtree.RTreeLeafDistance<T> get() {
            final Thread current = Thread.currentThread();
            Owned<T> owned = this.owned;
            if (owned == null || owned.thread != current) {
                owned = new Owned<>(current, this.tree.fastpaper$threadState());
                this.owned = owned;
            }
            return owned.state;
        }

        private record Owned<T>(Thread thread, ca.spottedleaf.moonrise.patches.chunk_gen.climate_rtree.RTreeLeafDistance<T> state) {
        }
    }

    /** {@code Mth.square(new Climate.Parameter(min, max).distance(target))}. */
    public static long sq(final long target, final long min, final long max) {
        final long above = target - max;
        final long below = min - target;
        final long d = above > 0L ? above : Math.max(below, 0L);
        return d * d;
    }
}
