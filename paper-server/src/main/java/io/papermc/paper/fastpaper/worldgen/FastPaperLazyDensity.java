package io.papermc.paper.fastpaper.worldgen;

import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.densityfunction.ScopedDensityBuffer;
import org.jspecify.annotations.Nullable;

/**
 * FastPaper - lazy section density for the noise fill (lab/masked-branches, iteration 4).
 * <p>
 * The block-level part of a final density (everything above its {@code interpolated} nodes) is evaluated with
 * interval arithmetic per 16x16x16 section: each interpolated node contributes the hull of the cell corners the
 * section touches (a trilinear interpolation stays inside that hull; a margin covers float rounding), and each
 * operator its exact interval image, widened by a relative margin. A section whose interval is strictly positive is
 * all default block; one whose interval is <= 0 above the aquifer sampling line is all global fluid
 * ({@link FastPaperFastNoise#FASTPAPER_UNIFORM_SECTIONS}). Their block densities are never computed. Every other section is
 * sampled exactly, on 16-aligned sub-volumes that reuse the corners computed for the intervals, so its densities are
 * the full computation's bit for bit.
 * <p>
 * Any node without interval support makes the section "unknown", which only means it is sampled exactly.
 */
public final class FastPaperLazyDensity {
    /** {@code fastpaper.lazyDensity} - default off; needs {@code fastpaper.uniformSections}. */
    public static volatile boolean ENABLED = Boolean.parseBoolean(System.getProperty("fastpaper.lazyDensity", "true"));
    /** {@code fastpaper.lazyDensity.verify} - also run the full density and check every value / every proven sign. */
    public static volatile boolean VERIFY = Boolean.parseBoolean(System.getProperty("fastpaper.lazyDensity.verify", "false"));
    public static final boolean TIMING = Boolean.getBoolean("fastpaper.lazyDensity.timing");
    /** {@code fastpaper.lazyDensity.symbolic} - try to prove a section from the interpolated inputs first (default on). */
    public static volatile boolean SYMBOLIC_PHASE = Boolean.parseBoolean(System.getProperty("fastpaper.lazyDensity.symbolic", "true"));

    private static final double REL = 1.0E-5;
    private static final double ABS = 1.0E-6;

    private FastPaperLazyDensity() {
    }

    /** Widens an interval outward by the float-rounding margin. */
    public static double @Nullable [] widen(final double lo, final double hi) {
        if (!(lo <= hi)) {
            return null; // NaN (or an inverted interval): no bound
        }
        return new double[]{lo - (Math.abs(lo) * REL + ABS), hi + (Math.abs(hi) * REL + ABS)};
    }

    /** {@code first + alpha * (second - first)} over boxes: multilinear, so the extremes are at the 8 vertices. */
    public static double @Nullable [] lerp(final double[] alpha, final double[] first, final double[] second) {
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < 8; i++) {
            final double a = alpha[i & 1];
            final double f = first[(i >> 1) & 1];
            final double v = f + a * (second[(i >> 2) & 1] - f);
            lo = Math.min(lo, v);
            hi = Math.max(hi, v);
        }
        return widen(lo, hi);
    }

    public static double @Nullable [] mul(final double[] l, final double[] r) {
        final double a = l[0] * r[0];
        final double b = l[0] * r[1];
        final double c = l[1] * r[0];
        final double d = l[1] * r[1];
        return widen(Math.min(Math.min(a, b), Math.min(c, d)), Math.max(Math.max(a, b), Math.max(c, d)));
    }

    /** The squeeze function on doubles (monotone increasing on [-1, 1], constant outside after the clamp). */
    public static double squeeze(final double x) {
        final double c = Mth.clamp(x, -1.0, 1.0);
        return c / 2.0 - c * c * c / 24.0;
    }

    /** One fill's state: the box being bounded and the corner grids of the interpolated nodes (computed by cell row). */
    public static final class Env implements AutoCloseable {
        public final DensityVolume volume;
        final Map<Object, Corners> corners = new IdentityHashMap<>();
        final Map<Object, double[]> slices = new IdentityHashMap<>();
        /** Bound the interpolated nodes symbolically (from their inputs) instead of from computed corners. */
        boolean symbolic;
        /** Inside an interpolated node's input: the box is its corner lattice with this xz step (0 = block level). */
        int latticeXz;
        /** Block rows every corner grid is computed over in one go once one of its rows is needed. */
        int hintMinY = Integer.MAX_VALUE;
        int hintMaxY = Integer.MIN_VALUE;
        public int minX;
        public int minY;
        public int minZ;
        public int maxX;
        public int maxY;
        public int maxZ;

        public Env(final DensityVolume volume) {
            this.volume = volume;
        }

        /** Bound interpolated nodes from their inputs (no corners computed); for callers outside the noise fill. */
        public void setSymbolic(final boolean symbolic) {
            this.symbolic = symbolic;
        }

        void hint(final int y0, final int y1) {
            this.hintMinY = y0;
            this.hintMaxY = y1;
        }

        public void section(final int x0, final int y0, final int z0, final int x1, final int y1, final int z1) {
            this.minX = x0;
            this.minY = y0;
            this.minZ = z0;
            this.maxX = x1;
            this.maxY = y1;
            this.maxZ = z1;
        }

        /**
         * The interval of an interpolated node over the current box: the hull of the cell corners the box touches,
         * bounded either from the node's input (symbolic) or from the computed corners (their rows computed on demand).
         */
        public double @Nullable [] interpolated(final Object node, final SamplerContext context, final DensitySampler input,
                                                final int cellXz, final int cellY) {
            if (this.latticeXz != 0) {
                return null; // nested interpolation: not supported
            }
            final DensityVolume cells = cellVolume(this.volume, cellXz, cellY);
            final int cx0 = Math.max(0, Math.floorDiv(this.minX, cellXz) - Math.floorDiv(cells.minBlockX(), cellXz));
            final int cy0 = Math.max(0, Math.floorDiv(this.minY, cellY) - Math.floorDiv(cells.minBlockY(), cellY));
            final int cz0 = Math.max(0, Math.floorDiv(this.minZ, cellXz) - Math.floorDiv(cells.minBlockZ(), cellXz));
            final int cx1 = Math.min(cells.sizeX() - 1, Math.floorDiv(this.maxX, cellXz) - Math.floorDiv(cells.minBlockX(), cellXz) + 1);
            final int cy1 = Math.min(cells.sizeY() - 1, Math.floorDiv(this.maxY, cellY) - Math.floorDiv(cells.minBlockY(), cellY) + 1);
            final int cz1 = Math.min(cells.sizeZ() - 1, Math.floorDiv(this.maxZ, cellXz) - Math.floorDiv(cells.minBlockZ(), cellXz) + 1);
            double lo = Double.POSITIVE_INFINITY;
            double hi = Double.NEGATIVE_INFINITY;
            if (this.symbolic) {
                final int x0 = this.minX, y0 = this.minY, z0 = this.minZ, x1 = this.maxX, y1 = this.maxY, z1 = this.maxZ;
                this.section(cells.blockX(cx0), cells.blockY(cy0), cells.blockZ(cz0), cells.blockX(cx1), cells.blockY(cy1), cells.blockZ(cz1));
                this.latticeXz = cellXz;
                final double[] bound;
                try {
                    bound = input.fastpaper$interval(context, this);
                } finally {
                    this.latticeXz = 0;
                    this.section(x0, y0, z0, x1, y1, z1);
                }
                if (bound == null) {
                    return null;
                }
                lo = bound[0];
                hi = bound[1];
            } else {
                final Corners entry = this.corners(node, context, input, cells);
                entry.ensureRows(context, this, cy0, cy1);
                for (int z = cz0; z <= cz1; z++) {
                    for (int x = cx0; x <= cx1; x++) {
                        for (int y = cy0; y <= cy1; y++) {
                            final float v = entry.buffer.get(cells.indexUnchecked(x, y, z));
                            if (!(v == v)) {
                                return null; // NaN: no bound
                            }
                            if (v < lo) lo = v;
                            if (v > hi) hi = v;
                        }
                    }
                }
            }
            // trilinear interpolation stays in the hull; the incremental y fill adds a few roundings
            final double span = Math.max(Math.abs(lo), Math.abs(hi));
            final double margin = span * 1.0E-4 + 1.0E-5;
            return new double[]{lo - margin, hi + margin};
        }

        Corners corners(final Object node, final SamplerContext context, final DensitySampler input, final DensityVolume cells) {
            Corners entry = this.corners.get(node);
            if (entry == null) {
                entry = new Corners(node, input, cells, context.acquireBuffer(cells));
                this.corners.put(node, entry);
            }
            return entry;
        }

        /** A y-slice inside an interpolated input: its exact values at the lattice columns (2D, once per fill). */
        public double @Nullable [] slice(final DensitySampler slice, final SamplerContext context, final int y) {
            if (this.latticeXz == 0) {
                return null;
            }
            double[] bound = this.slices.get(slice);
            if (bound == null) {
                final int step = this.latticeXz;
                final DensityVolume columns = new DensityVolume((this.maxX - this.minX) / step + 1, 1, (this.maxZ - this.minZ) / step + 1,
                    this.minX, y, this.minZ, step, 1, step);
                double lo = Double.POSITIVE_INFINITY;
                double hi = Double.NEGATIVE_INFINITY;
                try (ScopedDensityBuffer buffer = context.acquireBuffer(columns)) {
                    slice.sampleVolume(context, buffer, columns);
                    for (int i = 0; i < columns.size(); i++) {
                        final float v = buffer.get(i);
                        if (!(v == v)) {
                            lo = Double.NaN;
                            break;
                        }
                        lo = Math.min(lo, v);
                        hi = Math.max(hi, v);
                    }
                }
                bound = lo == lo ? new double[]{lo, hi} : new double[0];
                this.slices.put(slice, bound);
            }
            return bound.length == 0 ? null : bound;
        }

        @Override
        public void close() {
            for (final Corners entry : this.corners.values()) {
                entry.buffer.close();
            }
            this.corners.clear();
            this.slices.clear();
        }
    }

    /** One interpolated node's corner grid for the fill volume, computed row range by row range. */
    static final class Corners {
        final Object node;
        final DensitySampler input;
        final DensityVolume cells;
        final ScopedDensityBuffer buffer;
        final boolean[] rows;
        boolean hinted;

        Corners(final Object node, final DensitySampler input, final DensityVolume cells, final ScopedDensityBuffer buffer) {
            this.node = node;
            this.input = input;
            this.cells = cells;
            this.buffer = buffer;
            this.rows = new boolean[cells.sizeY()];
        }

        /** Computes the missing cell rows in [y0, y1] (corner values are pointwise, so any split gives the same bits). */
        void ensureRows(final SamplerContext context, final Env env, final int y0, final int y1) {
            if (env.hintMinY <= env.hintMaxY && !this.hinted) {
                this.hinted = true;
                final int h0 = Math.floorDiv(env.hintMinY - this.cells.minBlockY(), this.cells.stepBlockY());
                final int h1 = Math.floorDiv(env.hintMaxY - this.cells.minBlockY(), this.cells.stepBlockY()) + 1;
                this.ensureRows(context, env, h0, h1);
            }
            int y = Math.max(0, y0);
            final int end = Math.min(this.rows.length - 1, y1);
            while (y <= end) {
                if (this.rows[y]) {
                    y++;
                    continue;
                }
                int run = y;
                while (run + 1 <= end && !this.rows[run + 1]) {
                    run++;
                }
                this.computeRun(context, y, run);
                for (int r = y; r <= run; r++) {
                    this.rows[r] = true;
                }
                CORNER_ROWS.add(run - y + 1);
                y = run + 1;
            }
        }
        /**
         * Computes cell rows [y0, y1] of every corner column. With {@code fastpaper.cornerShare}, a whole edge of columns a
         * neighbour chunk already computed (same node, same rows) is copied instead, and this chunk's own edges are
         * published for its neighbours. Corner values are pointwise and chunk-independent without a blender, so a
         * copied value is the value this chunk would compute.
         */
        private void computeRun(final SamplerContext context, final int y0, final int y1) {
            final DensityVolume cells = this.cells;
            final int sx = cells.sizeX();
            final int sz = cells.sizeZ();
            final boolean share = CornerShare.ENABLED && sx >= 3 && sz >= 3
                && context.getField(net.minecraft.world.level.levelgen.blending.Blender.CONTEXT_KEY) == null;
            CornerShare.Edge west = null, east = null, north = null, south = null;
            if (share) {
                west = CornerShare.edge(this, 0, 0, 0, 1, sz, y0, y1);
                east = CornerShare.edge(this, sx - 1, 0, 0, 1, sz, y0, y1);
            }
            final int x0 = west != null ? 1 : 0;
            final int x1 = east != null ? sx - 2 : sx - 1;
            if (share) {
                north = CornerShare.edge(this, x0, 0, 1, 0, x1 - x0 + 1, y0, y1);
                south = CornerShare.edge(this, x0, sz - 1, 1, 0, x1 - x0 + 1, y0, y1);
            }
            final int z0 = north != null ? 1 : 0;
            final int z1 = south != null ? sz - 2 : sz - 1;
            this.sample(context, x0, x1, z0, z1, y0, y1);
            if (!share) {
                return;
            }
            // each reused edge: the cached overlap copied, the rows outside it computed as a strip
            for (final CornerShare.Edge edge : new CornerShare.Edge[]{west, east, north, south}) {
                if (edge == null) {
                    continue;
                }
                edge.copyInto(this, y0, y1);
                final int ax = edge.cx, az = edge.cz, bx = edge.cx + edge.dx * (edge.n - 1), bz = edge.cz + edge.dz * (edge.n - 1);
                if (edge.c0 > y0) {
                    this.sample(context, Math.min(ax, bx), Math.max(ax, bx), Math.min(az, bz), Math.max(az, bz), y0, edge.c0 - 1);
                }
                if (edge.c1 < y1) {
                    this.sample(context, Math.min(ax, bx), Math.max(ax, bx), Math.min(az, bz), Math.max(az, bz), edge.c1 + 1, y1);
                }
                CornerShare.SAVED.add((long) edge.n * (edge.c1 - edge.c0 + 1));
            }
            CornerShare.publishBorder(this, y0, y1);
        }

        private void sample(final SamplerContext context, final int x0, final int x1, final int z0, final int z1, final int y0, final int y1) {
            final DensityVolume cells = this.cells;
            final DensityVolume sub = new DensityVolume(x1 - x0 + 1, y1 - y0 + 1, z1 - z0 + 1,
                cells.blockX(x0), cells.blockY(y0), cells.blockZ(z0),
                cells.stepBlockX(), cells.stepBlockY(), cells.stepBlockZ());
            try (ScopedDensityBuffer subBuffer = context.acquireBuffer(sub)) {
                this.input.sampleVolume(context, subBuffer, sub);
                FastPaperDensityVolumes.scatter(cells, sub, subBuffer, this.buffer);
            }
        }
    }

    /** Corner columns shared between neighbouring chunks (lab; exact). */
    public static final class CornerShare {
        /** {@code fastpaper.cornerShare} - default off. */
        public static volatile boolean ENABLED = Boolean.parseBoolean(System.getProperty("fastpaper.cornerShare", "true"));
        static final java.util.concurrent.atomic.LongAdder SAVED = new java.util.concurrent.atomic.LongAdder();
        static final java.util.concurrent.atomic.LongAdder[] MISS = {new java.util.concurrent.atomic.LongAdder(), new java.util.concurrent.atomic.LongAdder(), new java.util.concurrent.atomic.LongAdder(), new java.util.concurrent.atomic.LongAdder()};
        private static final int BITS = 16;
        private static final java.util.concurrent.atomic.AtomicReferenceArray<Column> TABLE = new java.util.concurrent.atomic.AtomicReferenceArray<>(1 << BITS);

        /** Empties the shared corner table (benchmarks: each arm starts cold, as a fresh area does). */
        public static void clear() {
            for (int i = 0; i < TABLE.length(); i++) {
                TABLE.set(i, null);
            }
        }

        /** One computed column: rows [r0, r1] of a node's corner column at block (x, z), for one cell y layout. */
        record Column(Object node, int x, int z, int minY, int stepY, int r0, int r1, float[] values) {
            boolean covers(final Object node, final int x, final int z, final int minY, final int stepY, final int y0, final int y1) {
                return this.node == node && this.x == x && this.z == z && this.minY == minY && this.stepY == stepY
                    && this.r0 <= y0 && this.r1 >= y1;
            }
        }

        private static int slot(final Object node, final int x, final int z) {
            long h = ((long) x << 32) ^ (z & 0xFFFFFFFFL) ^ ((long) System.identityHashCode(node) * 0x9E3779B97F4A7C15L);
            h ^= h >>> 33;
            h *= 0xFF51AFD7ED558CCDL;
            h ^= h >>> 33;
            h *= 0xC4CEB9FE1A85EC53L;
            h ^= h >>> 33;
            return (int) h & ((1 << BITS) - 1);
        }

        /** An edge of corner columns (n cells from (cx, cz) stepping (dx, dz)) whose cached rows overlap as [c0, c1]. */
        static final class Edge {
            final int cx, cz, dx, dz, n, c0, c1;
            final Column[] columns;

            Edge(final int cx, final int cz, final int dx, final int dz, final int n, final int c0, final int c1, final Column[] columns) {
                this.cx = cx;
                this.cz = cz;
                this.dx = dx;
                this.dz = dz;
                this.n = n;
                this.c0 = c0;
                this.c1 = c1;
                this.columns = columns;
            }

            void copyInto(final Corners corners, final int y0, final int y1) {
                for (int i = 0; i < this.n; i++) {
                    final int base = corners.cells.indexUnchecked(this.cx + this.dx * i, 0, this.cz + this.dz * i);
                    System.arraycopy(this.columns[i].values, this.c0, corners.buffer.values, base + this.c0, this.c1 - this.c0 + 1);
                }
            }
        }

        /** The edge's cached columns, or null unless every column is cached and they share at least half of [y0, y1]. */
        static @Nullable Edge edge(final Corners corners, final int cx, final int cz, final int dx, final int dz, final int n,
                                   final int y0, final int y1) {
            final DensityVolume cells = corners.cells;
            final Column[] columns = new Column[n];
            int c0 = y0;
            int c1 = y1;
            for (int i = 0; i < n; i++) {
                final int x = cells.blockX(cx + dx * i);
                final int z = cells.blockZ(cz + dz * i);
                final Column column = TABLE.get(slot(corners.node, x, z));
                if (column == null) {
                    MISS[0].increment();
                    return null;
                }
                if (!column.covers(corners.node, x, z, cells.minBlockY(), cells.stepBlockY(), column.r0, column.r1)
                    || column.values.length != cells.sizeY()) {
                    MISS[1].increment();
                    return null;
                }
                c0 = Math.max(c0, column.r0);
                c1 = Math.min(c1, column.r1);
                columns[i] = column;
            }
            if ((c1 - c0 + 1) * 2 < (y1 - y0 + 1)) {
                MISS[2].increment();
                return null;
            }
            MISS[3].increment();
            return new Edge(cx, cz, dx, dz, n, c0, c1, columns);
        }

        /** Publishes the 4 edges' columns for rows [y0, y1] (keeps a cached column that already covers them). */
        static void publishBorder(final Corners corners, final int y0, final int y1) {
            final DensityVolume cells = corners.cells;
            final int sx = cells.sizeX();
            final int sz = cells.sizeZ();
            for (int cz = 0; cz < sz; cz++) {
                for (int cx = 0; cx < sx; cx++) {
                    if (cx != 0 && cx != sx - 1 && cz != 0 && cz != sz - 1) {
                        continue;
                    }
                    final int x = cells.blockX(cx);
                    final int z = cells.blockZ(cz);
                    final int slot = slot(corners.node, x, z);
                    final Column old = TABLE.get(slot);
                    if (old != null && old.covers(corners.node, x, z, cells.minBlockY(), cells.stepBlockY(), y0, y1)) {
                        continue;
                    }
                    final float[] values = new float[cells.sizeY()];
                    int r0 = y0;
                    int r1 = y1;
                    if (old != null && old.covers(corners.node, x, z, cells.minBlockY(), cells.stepBlockY(), old.r0, old.r1)
                        && old.values.length == values.length && old.r0 <= y1 + 1 && old.r1 >= y0 - 1) {
                        // same column, touching rows: keep the union so later neighbours find more of it
                        System.arraycopy(old.values, old.r0, values, old.r0, old.r1 - old.r0 + 1);
                        r0 = Math.min(r0, old.r0);
                        r1 = Math.max(r1, old.r1);
                    }
                    System.arraycopy(corners.buffer.values, cells.indexUnchecked(cx, 0, cz) + y0, values, y0, y1 - y0 + 1);
                    TABLE.set(slot, new Column(corners.node, x, z, cells.minBlockY(), cells.stepBlockY(), r0, r1, values));
                }
            }
        }
    }

    /** The corner volume {@code InterpolatedFunction} builds for a block-step volume (same formula). */
    public static DensityVolume cellVolume(final DensityVolume volume, final int cellXz, final int cellY) {
        final int minCellX = Math.floorDiv(volume.minBlockX(), cellXz);
        final int minCellY = Math.floorDiv(volume.minBlockY(), cellY);
        final int minCellZ = Math.floorDiv(volume.minBlockZ(), cellXz);
        final int cellCountX = Math.floorDiv(volume.maxBlockX(), cellXz) - minCellX + 1;
        final int cellCountY = Math.floorDiv(volume.maxBlockY(), cellY) - minCellY + 1;
        final int cellCountZ = Math.floorDiv(volume.maxBlockZ(), cellXz) - minCellZ + 1;
        return new DensityVolume(
            Math.floorMod(volume.maxBlockX(), cellXz) == 0 ? cellCountX : cellCountX + 1,
            Math.floorMod(volume.maxBlockY(), cellY) == 0 ? cellCountY : cellCountY + 1,
            Math.floorMod(volume.maxBlockZ(), cellXz) == 0 ? cellCountZ : cellCountZ + 1,
            minCellX * cellXz, minCellY * cellY, minCellZ * cellXz, cellXz, cellY, cellXz);
    }

    /**
     * Used by {@code InterpolatedFunction} during a lazy fill: copies the corners of {@code cells} out of the corner grid
     * computed for the intervals. Returns false when there is none (then it samples as usual).
     */
    public static boolean gatherCorners(final SamplerContext context, final Object node, final DensityVolume cells, final DensityBuffer out) {
        final Env env = context.fastpaper$lazyEnv;
        if (env == null) {
            return false;
        }
        final Corners entry = env.corners.get(node);
        if (entry == null || entry.cells.stepBlockY() != cells.stepBlockY() || entry.cells.stepBlockX() != cells.stepBlockX()) {
            return false;
        }
        final int row0 = Math.floorDiv(cells.minBlockY() - entry.cells.minBlockY(), entry.cells.stepBlockY());
        entry.ensureRows(context, env, row0, row0 + cells.sizeY() - 1);
        return FastPaperDensityVolumes.gather(entry.cells, entry.buffer, cells, out);
    }

    public static final java.util.concurrent.atomic.LongAdder CORNER_ROWS = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder SYMBOLIC = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder PROVEN_SOLID = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder PROVEN_SKY = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder SAMPLED = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder VERIFY_FAILS = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder INTERVAL_NANOS = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder SAMPLE_NANOS = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder SYMBOLIC_NANOS = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder FILLS = new java.util.concurrent.atomic.LongAdder();

    /** Symbolic proofs and computed corner rows per fill since the last call (then resets them). */
    public static String nodeReport() {
        final long fills = Math.max(1, FILLS.sumThenReset());
        return String.format(java.util.Locale.ROOT, "      lazy: %.2f sections proven symbolically, %.1f corner rows computed, %.1f corner points shared per fill%n",
            SYMBOLIC.sumThenReset() / (double) fills, CORNER_ROWS.sumThenReset() / (double) fills, CornerShare.SAVED.sumThenReset() / (double) fills)
            + String.format(java.util.Locale.ROOT, "      edges: none %d other %d short %d hit %d%n", CornerShare.MISS[0].sumThenReset(), CornerShare.MISS[1].sumThenReset(), CornerShare.MISS[2].sumThenReset(), CornerShare.MISS[3].sumThenReset())
            + String.format(java.util.Locale.ROOT, "      timed: symbolic pass %d us of interval %d us, sample %d us per fill%n",
                SYMBOLIC_NANOS.sumThenReset() / 1000 / Math.max(1, TIMED_FILLS.sum()), INTERVAL_NANOS.sum() / 1000 / Math.max(1, TIMED_FILLS.sum()), SAMPLE_NANOS.sum() / 1000 / Math.max(1, TIMED_FILLS.sum()));
    }
    public static final java.util.concurrent.atomic.LongAdder TIMED_FILLS = new java.util.concurrent.atomic.LongAdder();

    /**
     * Fills {@code out} (the full fill volume) with the final density, except in sections proven uniform, which get
     * +1 (solid) or -1 (sky) so {@link FastPaperFastNoise}'s classification marks them. {@code solidOk} / {@code skyFromY}
     * say which proofs the caller can use (sky only for sections whose min y is above {@code skyFromY}).
     */
    /** Returns per section 1 (proven solid), 2 (proven sky) or 0. */
    public static byte[] fill(final DensitySampler.Bound bound, final DensityVolume volume, final int minY, final int sectionCount,
                            final boolean solidOk, final boolean skyOk, final int skyAboveY, final ScopedDensityBuffer out) {
        final SamplerContext context = bound.context();
        final DensitySampler root = bound.sampler();
        final byte[] proven = new byte[sectionCount]; // 1 solid, 2 sky
        FILLS.increment();
        final boolean timed = TIMING && !FastPaperFillStats.stats;
        long t0 = timed ? System.nanoTime() : 0L;
        try (Env env = new Env(volume)) {
            // pass 1: from the interpolated nodes' inputs (no corners computed); pass 2: from their computed corners,
            // which are computed once per node over the rows of every section pass 1 left open (one call, not per section)
            for (int pass = SYMBOLIC_PHASE ? 0 : 1; pass < 2; pass++) {
                if (pass == 1) {
                    if (timed) {
                        SYMBOLIC_NANOS.add(System.nanoTime() - t0); // FastPaper - timing: the symbolic pass alone
                    }
                    int lo = Integer.MAX_VALUE;
                    int hi = Integer.MIN_VALUE;
                    for (int y = 0; y < volume.sizeY(); y++) {
                        final int blockY = volume.blockY(y);
                        final int s = (blockY - minY) >> 4;
                        if (s < 0 || s >= sectionCount || proven[s] == 0) {
                            lo = Math.min(lo, blockY);
                            hi = Math.max(hi, blockY);
                        }
                    }
                    if (lo > hi) {
                        break;
                    }
                    env.hint(lo, hi);
                }
                env.symbolic = pass == 0;
                for (int s = 0; s < sectionCount; s++) {
                    final int sectionMinY = minY + (s << 4);
                    if (proven[s] != 0 || sectionMinY < volume.minBlockY() || sectionMinY + 15 > volume.maxBlockY()) {
                        continue;
                    }
                    final boolean skyCandidate = skyOk && sectionMinY > skyAboveY;
                    if (!solidOk && !skyCandidate) {
                        continue;
                    }
                    env.section(volume.minBlockX(), sectionMinY, volume.minBlockZ(), volume.maxBlockX(), sectionMinY + 15, volume.maxBlockZ());
                    final double[] interval = root.fastpaper$interval(context, env);
                    if (interval == null) {
                        continue;
                    }
                    if (solidOk && interval[0] > 0.0) {
                        proven[s] = 1;
                    } else if (skyCandidate && interval[1] <= 0.0) {
                        proven[s] = 2;
                    }
                    if (proven[s] != 0 && pass == 0) {
                        SYMBOLIC.increment();
                    }
                }
            }
            env.symbolic = false;
            if (timed) {
                final long t1 = System.nanoTime();
                INTERVAL_NANOS.add(t1 - t0);
                t0 = t1;
            }
            context.fastpaper$lazyEnv = env;
            try {
                // exact sampling of every run of unproven sections (16-aligned, so InterpolatedFunction's y
                // accumulation starts where the full volume's does), plus the rows outside whole sections
                int y = 0;
                final int sizeY = volume.sizeY();
                while (y < sizeY) {
                    final int blockY = volume.blockY(y);
                    final int s = (blockY - minY) >> 4;
                    if (s >= 0 && s < sectionCount && proven[s] != 0) {
                        // the sentinel is only read by classify's rescan and VERIFY; with classifyFromProofs neither runs
                        if (!FastPaperFastNoise.FASTPAPER_CLASSIFY_FROM_PROOFS || VERIFY) {
                            final float value = proven[s] == 1 ? 1.0F : -1.0F;
                            for (int column = 0; column < volume.sizeX() * volume.sizeZ(); column++) {
                                java.util.Arrays.fill(out.values, column * sizeY + y, column * sizeY + y + 16, value);
                            }
                        }
                        if (proven[s] == 1) PROVEN_SOLID.increment(); else PROVEN_SKY.increment();
                        y += 16;
                        continue;
                    }
                    int end = y + 1;
                    while (end < sizeY) {
                        final int s2 = (volume.blockY(end) - minY) >> 4;
                        if (s2 >= 0 && s2 < sectionCount && proven[s2] != 0) {
                            break;
                        }
                        end++;
                    }
                    final DensityVolume sub = new DensityVolume(volume.sizeX(), end - y, volume.sizeZ(),
                        volume.minBlockX(), blockY, volume.minBlockZ(), 1, 1, 1);
                    try (ScopedDensityBuffer subBuffer = context.acquireBuffer(sub)) {
                        root.sampleVolume(context, subBuffer, sub);
                        FastPaperDensityVolumes.scatter(volume, sub, subBuffer, out);
                    }
                    SAMPLED.add(end - y);
                    y = end;
                }
            } finally {
                context.fastpaper$lazyEnv = null;
            }
            if (timed) {
                SAMPLE_NANOS.add(System.nanoTime() - t0);
                TIMED_FILLS.increment();
            }
        }
        if (VERIFY) {
            try (ScopedDensityBuffer full = context.acquireBuffer(volume)) {
                root.sampleVolume(context, full, volume);
                final int sizeY = volume.sizeY();
                for (int i = 0; i < volume.size(); i++) {
                    final int s = (volume.blockY(i % sizeY) - minY) >> 4;
                    final byte p = s >= 0 && s < sectionCount ? proven[s] : 0;
                    final float f = full.values[i];
                    final boolean ok = p == 0 ? Float.floatToRawIntBits(f) == Float.floatToRawIntBits(out.values[i])
                        : p == 1 ? f > 0.0F : !(f > 0.0F);
                    if (!ok) {
                        if (VERIFY_FAILS.sum() < 10) {
                            org.slf4j.LoggerFactory.getLogger(FastPaperLazyDensity.class).error(
                                "[FastPaper] lazy density mismatch at index {} (section {}, proven {}): lazy {} full {}", i, s, p, out.values[i], f);
                        }
                        VERIFY_FAILS.increment();
                    }
                }
            }
        }
        return proven;
    }
}
