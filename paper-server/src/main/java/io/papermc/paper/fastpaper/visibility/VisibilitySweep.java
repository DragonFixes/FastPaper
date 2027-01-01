package io.papermc.paper.fastpaper.visibility;

import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/**
 * Finds every cell that may be seen from anywhere in an eye box.
 *
 * <p>Reach starts at the eye cell and spreads between face-adjacent open cells. A step along an axis may only lead away
 * from the box, or in either direction while inside the box's range on that axis. The straight line from any eye
 * position to any point crosses the cells of such a path, so the reached cells plus their face neighbours contain
 * everything in line of sight. The result has more cells than that, never fewer.</p>
 *
 * <p>The window is swept one horizontal layer at a time: first the layers of the box, which feed each other and are
 * repeated until nothing changes, then outward to the top and to the bottom, where each layer depends only on the one
 * before it. Rows along x are packed 64 cells to a {@code long}.</p>
 *
 * <p>Most of a layer is usually out of reach. Each layer therefore notes which of its tiles, one word wide and one section
 * deep, have a reached cell, and only those and what borders them are read and written.</p>
 */
final class VisibilitySweep {

    private static final ThreadLocal<VisibilitySweep> SCRATCH = ThreadLocal.withInitial(VisibilitySweep::new);

    // Window: sections in x and z, and the block height. Layer 0 is the open layer below the build height, layers
    // 1..height are the world, and layer height + 1 is the open layer above it. Every further layer outside the build
    // height is open too and would be reached exactly like these two, so positions beyond them are clamped onto them.
    private @Nullable OpacitySource source;
    private int minSectionX;
    private int minSectionY;
    private int minSectionZ;
    private int sizeX;
    private int sizeZ;
    private int height;
    private int columns;

    // A layer has rows of `words` longs plus one guard word, with a guard row before and after. The guards stay zero in
    // reach layers, so neighbour reads at the window's edge need no bounds checks.
    private int words;
    private int stride;
    private int layerLength;
    /** One bit per word of a row. A row has far fewer than 64 words. */
    private long allWords;

    // Box range relative to the window. `ahead` has the bits at or past the box's lower x, from which reach may go to
    // higher x. `behind` has the bits up to the box's upper x, from which it may go to lower x.
    private int boxMinZ;
    private int boxMaxZ;
    private long[] ahead = {};
    private long[] behind = {};

    private long[] fresh = {};
    private long[] seed = {};
    private final Layer empty = new Layer();
    private final Layer open = new Layer();
    /** Reach of the last three layers of an outward sweep. */
    private final Layer[] ring = {new Layer(), new Layer(), new Layer()};
    private Layer[] reachLayers = {};
    private Layer[] openLayers = {};

    /** Opaque masks by section, as far as they were read. */
    private long[] @Nullable [] masks = {};
    /** Which words of a row of sections are in {@link #masks}, by {@code y * sizeZ + z}. */
    private long[] masksRead = {};

    // Visible cells of the section layer being written: one section mask after the other.
    private long[] slab = {};
    /** The tiles of the slab that hold any cell. All others are zero. */
    private long[] slabTiles = {};
    private int slabY;
    private long[] @Nullable [] result = {};
    /** An earlier result, whose masks are used again where they are equal. */
    private @Nullable VisibleSet previous;

    /** Bits of one horizontal layer. */
    private static final class Layer {
        long[] bits = {};
        /**
         * One bit per tile, by section z and word. In a reach layer it marks tiles that may have a reached cell; all others
         * are zero. In a layer of open cells it marks tiles that were read; all others hold leftovers.
         */
        long[] tiles = {};
        int layer;

        void reserve(final int length, final int rows) {
            if (this.bits.length < length) {
                this.bits = new long[length];
            }
            if (this.tiles.length < rows) {
                this.tiles = new long[rows];
            }
        }
    }

    private VisibilitySweep() {
    }

    /**
     * Sweeps the sections within {@code radiusChunks} of the eye's chunk, widened where the box sticks out of that
     * square. The section y bounds are the build height, inclusive. Scratch buffers are kept per thread.
     */
    static VisibleSet compute(final OpacitySource src, final EyeBox box, final int radiusChunks, final int minSectionY, final int maxSectionY) {
        return compute(src, box, radiusChunks, minSectionY, maxSectionY, null);
    }

    /**
     * The same, sharing the masks that are equal to those of {@code previous}. Sweeps from places close to each other
     * agree on most sections. The result does not keep {@code previous} itself alive.
     */
    static VisibleSet compute(
        final OpacitySource src, final EyeBox box, final int radiusChunks, final int minSectionY, final int maxSectionY,
        final @Nullable VisibleSet previous
    ) {
        final VisibilitySweep sweep = SCRATCH.get();
        try {
            sweep.previous = previous;
            return sweep.run(src, box, radiusChunks, minSectionY, maxSectionY);
        } finally {
            sweep.source = null;
            sweep.previous = null;
            sweep.result = new long[0][];
            Arrays.fill(sweep.masks, null);
        }
    }

    private VisibleSet run(final OpacitySource src, final EyeBox box, final int radius, final int minSectionY, final int maxSectionY) {
        final int minX = Math.min(box.minX(), box.eyeX());
        final int maxX = Math.max(box.maxX(), box.eyeX());
        final int minZ = Math.min(box.minZ(), box.eyeZ());
        final int maxZ = Math.max(box.maxZ(), box.eyeZ());
        this.source = src;
        this.minSectionX = Math.min((box.eyeX() >> 4) - radius, minX >> 4);
        this.minSectionZ = Math.min((box.eyeZ() >> 4) - radius, minZ >> 4);
        this.minSectionY = minSectionY;
        this.sizeX = Math.max((box.eyeX() >> 4) + radius, maxX >> 4) - this.minSectionX + 1;
        this.sizeZ = Math.max((box.eyeZ() >> 4) + radius, maxZ >> 4) - this.minSectionZ + 1;
        this.columns = this.sizeX * this.sizeZ;
        final int sizeY = maxSectionY - minSectionY + 1;
        this.height = sizeY << 4;

        final int originX = this.minSectionX << 4;
        final int originZ = this.minSectionZ << 4;
        final int eyeLayer = this.layerOf(box.eyeY());
        final int minLayer = this.layerOf(Math.min(box.minY(), box.eyeY()));
        final int maxLayer = this.layerOf(Math.max(box.maxY(), box.eyeY()));
        this.boxMinZ = minZ - originZ;
        this.boxMaxZ = maxZ - originZ;
        this.prepare(minX - originX, maxX - originX, maxLayer - minLayer + 1, sizeY);
        this.result = new long[this.columns * sizeY][];

        this.sweepBox(box.eyeX() - originX, eyeLayer, box.eyeZ() - originZ, minLayer, maxLayer);
        final int boxLayers = maxLayer - minLayer + 1;
        for (int i = 1; i <= boxLayers; i++) {
            this.writeVisible(minLayer + i - 1, this.reachLayers[i - 1], this.reachLayers[i], this.reachLayers[i + 1]);
        }
        this.sweepOutward(maxLayer + 1, 1, this.reachLayers[boxLayers], this.reachLayers[boxLayers + 1]);
        this.sweepOutward(minLayer - 1, -1, this.reachLayers[1], this.reachLayers[0]);
        this.flushSlab();
        return new VisibleSet(this.minSectionX, minSectionY, this.minSectionZ, this.sizeX, sizeY, this.sizeZ, this.result);
    }

    private int layerOf(final int y) {
        return Math.clamp((long) y - (this.minSectionY << 4) + 1L, 0, this.height + 1);
    }

    private void prepare(final int minX, final int maxX, final int boxLayers, final int sizeY) {
        this.words = this.sizeX + 3 >> 2;
        this.allWords = -1L >>> -this.words;
        this.stride = this.words + 1;
        this.layerLength = ((this.sizeZ << 4) + 2) * this.stride;
        this.empty.reserve(this.layerLength, this.sizeZ);
        this.open.reserve(this.layerLength, this.sizeZ);
        for (final Layer layer : this.ring) {
            layer.reserve(this.layerLength, this.sizeZ);
        }
        if (this.fresh.length < this.words) {
            this.fresh = new long[this.words];
            this.seed = new long[this.words];
            this.ahead = new long[this.words];
            this.behind = new long[this.words];
        }
        for (int w = 0; w < this.words; w++) {
            this.ahead[w] = bitsFrom(minX - (w << 6));
            this.behind[w] = ~bitsFrom(maxX + 1 - (w << 6));
        }

        final int layers = boxLayers + 2;
        if (this.reachLayers.length < layers) {
            final int present = this.reachLayers.length;
            this.reachLayers = Arrays.copyOf(this.reachLayers, layers);
            this.openLayers = Arrays.copyOf(this.openLayers, layers);
            for (int i = present; i < layers; i++) {
                this.reachLayers[i] = new Layer();
                this.openLayers[i] = new Layer();
            }
        }
        for (int i = 0; i < layers; i++) {
            this.reachLayers[i].reserve(this.layerLength, this.sizeZ);
            this.openLayers[i].reserve(this.layerLength, this.sizeZ);
            this.clear(this.reachLayers[i]);
        }

        if (this.masks.length < this.columns * sizeY) {
            this.masks = new long[this.columns * sizeY][];
        }
        if (this.masksRead.length < this.sizeZ * sizeY) {
            this.masksRead = new long[this.sizeZ * sizeY];
        } else {
            Arrays.fill(this.masksRead, 0, this.sizeZ * sizeY, 0L);
        }
        if (this.slabTiles.length < this.sizeZ) {
            this.slabTiles = new long[this.sizeZ];
        } else {
            Arrays.fill(this.slabTiles, 0L);
        }
        if (this.slab.length < this.columns << 6) {
            this.slab = new long[this.columns << 6];
        } else {
            Arrays.fill(this.slab, 0, this.columns << 6, 0L);
        }
        this.slabY = -1;
    }

    private void clear(final Layer layer) {
        Arrays.fill(layer.bits, 0, this.layerLength, 0L);
        Arrays.fill(layer.tiles, 0, this.sizeZ, 0L);
    }

    /** Bits at or above the position, which may lie outside the word. */
    private static long bitsFrom(final int position) {
        return position <= 0 ? -1L : position >= 64 ? 0L : -1L << position;
    }

    /**
     * Fills reachLayers[1..n] with the layers of the box and reachLayers[0] and [n + 1] with the ones next to it.
     * A path that leaves the box never comes back into it, so starting from the eye cell alone also yields exactly the
     * box cells that are connected to it inside the box.
     */
    private void sweepBox(final int eyeX, final int eyeLayer, final int eyeZ, final int minLayer, final int maxLayer) {
        final int count = maxLayer - minLayer + 1;
        for (int i = 1; i <= count; i++) {
            this.startOpen(this.openLayers[i], minLayer + i - 1);
        }

        final int eyeIndex = eyeLayer - minLayer + 1;
        final int eyeWord = eyeX >> 6;
        Arrays.fill(this.seed, 0, this.words, 0L);
        this.seed[eyeWord] = 1L << eyeX;
        if (!this.spreadSeed(this.reachLayers[eyeIndex], this.openLayers[eyeIndex], eyeZ)) {
            // Without an open eye cell there is no telling which side of it the eye ends up on.
            for (int w = 0; w < this.words; w++) {
                this.seed[w] = this.ahead[w] & this.behind[w];
            }
            for (int i = 1; i <= count; i++) {
                for (int z = this.boxMinZ; z <= this.boxMaxZ; z++) {
                    this.spreadSeed(this.reachLayers[i], this.openLayers[i], z);
                }
            }
        }
        for (int i = 1; i <= count; i++) {
            this.spreadLayer(this.reachLayers[i], this.openLayers[i], this.empty);
        }

        // The layers of the box feed each other in both directions. A layer has news for the one above or below it when
        // it has grown since that one last took cells from it.
        final boolean[] newsForAbove = new boolean[count + 2];
        final boolean[] newsForBelow = new boolean[count + 2];
        Arrays.fill(newsForAbove, true);
        Arrays.fill(newsForBelow, true);
        boolean changed;
        do {
            changed = false;
            for (int i = 2; i <= count; i++) {
                if (newsForAbove[i - 1]) {
                    newsForAbove[i - 1] = false;
                    if (this.spreadLayer(this.reachLayers[i], this.openLayers[i], this.reachLayers[i - 1])) {
                        newsForAbove[i] = newsForBelow[i] = changed = true;
                    }
                }
            }
            for (int i = count - 1; i >= 1; i--) {
                if (newsForBelow[i + 1]) {
                    newsForBelow[i + 1] = false;
                    if (this.spreadLayer(this.reachLayers[i], this.openLayers[i], this.reachLayers[i + 1])) {
                        newsForAbove[i] = newsForBelow[i] = changed = true;
                    }
                }
            }
        } while (changed);

        if (minLayer > 0) {
            this.startOpen(this.openLayers[0], minLayer - 1);
            this.spreadLayer(this.reachLayers[0], this.openLayers[0], this.reachLayers[1]);
        }
        if (maxLayer <= this.height) {
            this.startOpen(this.openLayers[count + 1], maxLayer + 1);
            this.spreadLayer(this.reachLayers[count + 1], this.openLayers[count + 1], this.reachLayers[count]);
        }
    }

    /**
     * Sweeps from a layer next to the box to the window's edge and writes the visible cells of every layer.
     *
     * <p>In open layers reach stops growing after the first one: it already has every cell that a step within the layer
     * leads to. All 16 layers of an open section layer are therefore the same. What they reach in the layer after them has
     * no cell beside theirs, so it adds nothing to what is visible in the last of them.</p>
     */
    private void sweepOutward(final int startLayer, final int step, final Layer boxLayer, final Layer startReach) {
        Layer inner = boxLayer;
        Layer current = startReach;
        int buffer = 0;
        // Whether `layer` is the last one of an open section layer, which is written as a whole.
        boolean written = false;
        for (int layer = startLayer; layer >= 0 && layer <= this.height + 1; layer += step) {
            final int outerLayer = layer + step;
            if (outerLayer >= 1 && outerLayer <= this.height && (outerLayer - 1 & 15) == (step > 0 ? 0 : 15)
                && this.isOpenSectionLayer(outerLayer - 1 >> 4)) {
                final int sectionY = outerLayer - 1 >> 4;
                if (written) {
                    System.arraycopy(this.result, (sectionY - step) * this.columns, this.result, sectionY * this.columns, this.columns);
                } else {
                    final Layer same = this.ring[buffer];
                    buffer = (buffer + 1) % this.ring.length;
                    this.startOpen(this.open, outerLayer);
                    this.clear(same);
                    final boolean reached = this.spreadLayer(same, this.open, current);
                    this.writeVisible(layer, inner, current, same);
                    if (!reached) {
                        return;
                    }
                    this.writeVisible(outerLayer, this.empty, same, this.empty);
                    this.repeatSlabLayer(outerLayer - 1);
                    this.flushSlab();
                    current = same;
                    written = true;
                }
                inner = current;
                layer += 15 * step;
                continue;
            }
            Layer outer = this.empty;
            boolean reached = false;
            if (outerLayer >= 0 && outerLayer <= this.height + 1) {
                this.startOpen(this.open, outerLayer);
                outer = this.ring[buffer];
                buffer = (buffer + 1) % this.ring.length;
                this.clear(outer);
                reached = this.spreadLayer(outer, this.open, current);
            }
            if (!written) {
                this.writeVisible(layer, inner, current, outer);
            }
            written = false;
            if (!reached) {
                // Layers further out can only be reached through this one, but it still borders the current layer.
                this.writeVisible(outerLayer, current, this.empty, this.empty);
                return;
            }
            inner = current;
            current = outer;
        }
    }

    /** Adds the open cells of {@link #seed} to a row, along with the cells they reach along x. */
    private boolean spreadSeed(final Layer reach, final Layer open, final int z) {
        return this.spreadRow(reach, open, z, this.allWords, this.seed, 0, this.seed, 0);
    }

    /**
     * Adds everything to the layer that can be reached from the neighbouring layer {@code inner} and from the layer's
     * own cells. Returns whether any cell was added.
     */
    private boolean spreadLayer(final Layer reach, final Layer open, final Layer inner) {
        final int stride = this.stride;
        final long[] own = reach.bits;
        final long[] tiles = reach.tiles;
        boolean added = false;
        // Inside the box's z range rows feed each other in both directions.
        for (int z = this.boxMinZ; z <= this.boxMaxZ; z++) {
            final int row = (z + 1) * stride;
            added |= this.spreadRow(reach, open, z, inner.tiles[z >> 4], inner.bits, row, inner.bits, row);
        }
        boolean changed;
        do {
            changed = false;
            for (int z = this.boxMinZ + 1; z <= this.boxMaxZ; z++) {
                changed |= this.spreadRow(reach, open, z, tiles[z - 1 >> 4], own, z * stride, own, z * stride);
            }
            for (int z = this.boxMaxZ - 1; z >= this.boxMinZ; z--) {
                changed |= this.spreadRow(reach, open, z, tiles[z + 1 >> 4], own, (z + 2) * stride, own, (z + 2) * stride);
            }
            added |= changed;
        } while (changed);
        // Outside it a row depends on the row closer to the box only.
        for (int z = this.boxMaxZ + 1, end = this.sizeZ << 4; z < end; z++) {
            final long sources = inner.tiles[z >> 4] | tiles[z - 1 >> 4];
            added |= this.spreadRow(reach, open, z, sources, inner.bits, (z + 1) * stride, own, z * stride);
        }
        for (int z = this.boxMinZ - 1; z >= 0; z--) {
            final long sources = inner.tiles[z >> 4] | tiles[z + 1 >> 4];
            added |= this.spreadRow(reach, open, z, sources, inner.bits, (z + 1) * stride, own, (z + 2) * stride);
        }
        return added;
    }

    /**
     * Adds the open cells next to the cells of two other rows, along with the cells they reach along x. Only the words in
     * {@code sources} can have cells in those rows. Returns whether any cell was added.
     */
    private boolean spreadRow(
        final Layer reach, final Layer open, final int z, final long sources,
        final long[] fromA, final int rowA, final long[] fromB, final int rowB
    ) {
        if (sources == 0L) {
            return false;
        }
        final int sectionZ = z >> 4;
        final int row = (z + 1) * this.stride;
        final long[] fresh = this.fresh;
        long freshWords = 0L;
        for (long left = sources; left != 0L; left &= left - 1L) {
            final int w = Long.numberOfTrailingZeros(left);
            final long from = fromA[rowA + w] | fromB[rowB + w];
            if (from != 0L) {
                final long added = from & ~reach.bits[row + w] & this.passable(open, sectionZ, row, w);
                if (added != 0L) {
                    fresh[w] = added;
                    freshWords |= 1L << w;
                }
            }
        }
        if (freshWords == 0L) {
            return false;
        }

        long touched = freshWords;
        long carry = 0L;
        for (int w = Long.numberOfTrailingZeros(freshWords); w < this.words; w++) {
            final long added = (freshWords >>> w & 1L) == 0L ? 0L : fresh[w];
            if ((added | carry) == 0L) {
                if (freshWords >>> w == 0L) {
                    break;
                }
                continue;
            }
            final long passable = this.passable(open, sectionZ, row, w);
            final long start = added & this.ahead[w] | carry & passable;
            long filled = start;
            if (start != 0L && start != passable) {
                // Adding a start bit to its run of open cells flips the run from there up and leaves the rest as is.
                filled |= (start + passable ^ passable) & passable;
            }
            reach.bits[row + w] |= filled | added;
            touched |= 1L << w;
            carry = filled >>> 63;
        }
        carry = 0L;
        for (int w = 63 - Long.numberOfLeadingZeros(freshWords); w >= 0; w--) {
            final long added = (freshWords >>> w & 1L) == 0L ? 0L : fresh[w];
            if ((added | carry) == 0L) {
                continue;
            }
            final long passable = this.passable(open, sectionZ, row, w);
            final long start = added & this.behind[w] | carry & passable;
            long filled = start;
            if (start != 0L && start != passable) {
                filled = fillDown(start, passable);
            }
            reach.bits[row + w] |= filled;
            touched |= 1L << w;
            carry = filled << 63;
        }
        reach.tiles[sectionZ] |= touched;
        return true;
    }

    /** Kogge-Stone fill towards lower bits through the passable ones. */
    private static long fillDown(final long start, final long passable) {
        long filled = start;
        long path = passable;
        filled |= path & filled >>> 1;
        path &= path >>> 1;
        filled |= path & filled >>> 2;
        path &= path >>> 2;
        filled |= path & filled >>> 4;
        path &= path >>> 4;
        filled |= path & filled >>> 8;
        path &= path >>> 8;
        filled |= path & filled >>> 16;
        path &= path >>> 16;
        return filled | path & filled >>> 32;
    }

    /** Reads the opaque masks that a tile of the section layer covers, unless that was done before. */
    private void readMasks(final int sectionY, final int z, final int w) {
        final int index = sectionY * this.sizeZ + z;
        if ((this.masksRead[index] >>> w & 1L) != 0L) {
            return;
        }
        this.masksRead[index] |= 1L << w;
        final OpacitySource source = this.source;
        for (int x = w << 2, end = Math.min(x + 4, this.sizeX); x < end; x++) {
            this.masks[index * this.sizeX + x] = source.opaque(this.minSectionX + x, this.minSectionY + sectionY, this.minSectionZ + z);
        }
    }

    /** Whether all sections of a section layer are open. */
    private boolean isOpenSectionLayer(final int sectionY) {
        for (int z = 0; z < this.sizeZ; z++) {
            for (int w = 0; w < this.words; w++) {
                this.readMasks(sectionY, z, w);
                for (int x = w << 2, end = Math.min(x + 4, this.sizeX); x < end; x++) {
                    if (this.masks[(sectionY * this.sizeZ + z) * this.sizeX + x] != null) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** Makes the buffer stand for the open cells of a layer. Its tiles are filled in when they are first needed. */
    private void startOpen(final Layer open, final int layer) {
        open.layer = layer;
        Arrays.fill(open.tiles, 0, this.sizeZ, 0L);
    }

    /** One word of the open cells of a layer. */
    private long passable(final Layer open, final int sectionZ, final int row, final int w) {
        if ((open.tiles[sectionZ] >>> w & 1L) == 0L) {
            this.readOpen(open, sectionZ, w);
        }
        return open.bits[row + w];
    }

    /** Writes the open cells of a tile. Cells past the window's edge in the last word of a row are not open. */
    private void readOpen(final Layer open, final int z, final int w) {
        open.tiles[z] |= 1L << w;
        final int y = open.layer - 1;
        final boolean outside = y < 0 || y >= this.height;
        final int column = ((y >> 4) * this.sizeZ + z) * this.sizeX + (w << 2);
        if (!outside) {
            this.readMasks(y >> 4, z, w);
        }
        final int present = this.sizeX - (w << 2);
        final long[] m0 = outside ? null : this.masks[column];
        final long[] m1 = present < 2 ? SectionBits.FULL : outside ? null : this.masks[column + 1];
        final long[] m2 = present < 3 ? SectionBits.FULL : outside ? null : this.masks[column + 2];
        final long[] m3 = present < 4 ? SectionBits.FULL : outside ? null : this.masks[column + 3];
        int at = ((z << 4) + 1) * this.stride + w;
        for (int quad = (y & 15) << 2, end = quad + 4; quad < end; quad++, at += this.stride << 2) {
            final long a = m0 == null ? -1L : ~m0[quad];
            final long b = m1 == null ? -1L : ~m1[quad];
            final long c = m2 == null ? -1L : ~m2[quad];
            final long d = m3 == null ? -1L : ~m3[quad];
            transpose(a, b, c, d, open.bits, at, this.stride);
        }
    }

    /**
     * Reads four longs as a 4x4 matrix of 16-bit values and writes its columns {@code step} apart. This turns four
     * neighbouring sections' words, each holding four rows of 16 cells, into four rows of 64 cells, and back.
     */
    private static void transpose(final long a, final long b, final long c, final long d, final long[] out, final int at, final int step) {
        if ((a & b & c & d) == -1L || (a | b | c | d) == 0L) {
            out[at] = a;
            out[at + step] = a;
            out[at + 2 * step] = a;
            out[at + 3 * step] = a;
            return;
        }
        final long even = 0x0000FFFF0000FFFFL;
        final long ab0 = a & even | (b & even) << 16;
        final long ab1 = a >>> 16 & even | b & ~even;
        final long cd0 = c & even | (d & even) << 16;
        final long cd1 = c >>> 16 & even | d & ~even;
        final long low = 0xFFFFFFFFL;
        out[at] = ab0 & low | cd0 << 32;
        out[at + step] = ab1 & low | cd1 << 32;
        out[at + 2 * step] = ab0 >>> 32 | cd0 & ~low;
        out[at + 3 * step] = ab1 >>> 32 | cd1 & ~low;
    }

    /** Writes the reached cells of a layer and all face neighbours of reached cells in it. */
    private void writeVisible(final int layer, final Layer before, final Layer reach, final Layer after) {
        if (layer < 1 || layer > this.height) {
            return;
        }
        final int y = layer - 1;
        if (y >> 4 != this.slabY) {
            this.flushSlab();
            this.slabY = y >> 4;
        }
        for (int z = 0; z < this.sizeZ; z++) {
            final long own = reach.tiles[z];
            long tiles = own | own << 1 | own >>> 1 | before.tiles[z] | after.tiles[z];
            if (z > 0) {
                tiles |= reach.tiles[z - 1];
            }
            if (z < this.sizeZ - 1) {
                tiles |= reach.tiles[z + 1];
            }
            for (tiles &= this.allWords; tiles != 0L; tiles &= tiles - 1L) {
                this.writeTile(y, z, Long.numberOfTrailingZeros(tiles), before.bits, reach.bits, after.bits);
            }
        }
    }

    private void writeTile(final int y, final int z, final int w, final long[] before, final long[] reach, final long[] after) {
        final int stride = this.stride;
        final int mask = (z * this.sizeX + (w << 2)) << 6;
        final int present = Math.min(4, this.sizeX - (w << 2));
        int at = ((z << 4) + 1) * stride + w;
        for (int quad = (y & 15) << 2, last = quad + 4; quad < last; quad++, at += stride << 2) {
            final long a = visible(before, reach, after, at, stride);
            final long b = visible(before, reach, after, at + stride, stride);
            final long c = visible(before, reach, after, at + 2 * stride, stride);
            final long d = visible(before, reach, after, at + 3 * stride, stride);
            if ((a | b | c | d) == 0L) {
                continue;
            }
            this.slabTiles[z] |= 1L << w;
            if (present == 4) {
                transpose(a, b, c, d, this.slab, mask + quad, SectionBits.LONGS);
            } else {
                for (int x = 0; x < present; x++) {
                    final int shift = x << 4;
                    this.slab[mask + (x << 6) + quad] = a >>> shift & 0xFFFFL | (b >>> shift & 0xFFFFL) << 16
                        | (c >>> shift & 0xFFFFL) << 32 | (d >>> shift & 0xFFFFL) << 48;
                }
            }
        }
    }

    private static long visible(final long[] before, final long[] reach, final long[] after, final int at, final int stride) {
        final long own = reach[at];
        return own | own << 1 | own >>> 1 | reach[at + 1] << 63 | reach[at - 1] >>> 63
            | reach[at - stride] | reach[at + stride] | before[at] | after[at];
    }

    /** Copies one layer of the slab to the other 15, which hold nothing yet. */
    private void repeatSlabLayer(final int y) {
        final int quad = (y & 15) << 2;
        for (int z = 0; z < this.sizeZ; z++) {
            for (long tiles = this.slabTiles[z]; tiles != 0L; tiles &= tiles - 1L) {
                final int w = Long.numberOfTrailingZeros(tiles);
                for (int x = w << 2, end = Math.min(x + 4, this.sizeX); x < end; x++) {
                    final int from = (z * this.sizeX + x) << 6;
                    for (int to = 0; to < SectionBits.LONGS; to += 4) {
                        if (to != quad) {
                            System.arraycopy(this.slab, from + quad, this.slab, from + to, 4);
                        }
                    }
                }
            }
        }
    }

    /**
     * Moves the finished section layer into the result and clears it. The section layer that holds the bottom of the box
     * is written in two parts, one per direction, which are merged here.
     */
    private void flushSlab() {
        if (this.slabY < 0) {
            return;
        }
        for (int z = 0; z < this.sizeZ; z++) {
            for (long tiles = this.slabTiles[z]; tiles != 0L; tiles &= tiles - 1L) {
                final int w = Long.numberOfTrailingZeros(tiles);
                for (int x = w << 2, end = Math.min(x + 4, this.sizeX); x < end; x++) {
                    this.flushSection(x, z);
                }
            }
            this.slabTiles[z] = 0L;
        }
        this.slabY = -1;
    }

    private void flushSection(final int x, final int z) {
        final int column = z * this.sizeX + x;
        final int from = column << 6;
        final int to = from + SectionBits.LONGS;
        final int index = this.slabY * this.columns + column;
        final long[] otherPart = this.result[index];
        long any = 0L;
        long all = -1L;
        for (int i = 0; i < SectionBits.LONGS; i++) {
            final long word = this.slab[from + i] | (otherPart == null ? 0L : otherPart[i]);
            this.slab[from + i] = word;
            any |= word;
            all &= word;
        }
        if (any == 0L) {
            return;
        }
        if (all == -1L) {
            this.result[index] = SectionBits.FULL;
        } else {
            final long[] known = this.previous == null ? null
                : this.previous.section(this.minSectionX + x, this.minSectionY + this.slabY, this.minSectionZ + z);
            this.result[index] = known != null && Arrays.equals(this.slab, from, to, known, 0, SectionBits.LONGS)
                ? known : Arrays.copyOfRange(this.slab, from, to);
        }
        Arrays.fill(this.slab, from, to, 0L);
    }
}
