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
 */
final class VisibilitySweep {

    private static final ThreadLocal<VisibilitySweep> SCRATCH = ThreadLocal.withInitial(VisibilitySweep::new);

    // Window: sections in x and z, and the block height. Layer 0 is the open layer below the build height, layers
    // 1..height are the world, and layer height + 1 is the open layer above it. Every further layer outside the build
    // height is open too and would be reached exactly like these two, so positions beyond them are clamped onto them.
    private OpacitySource source;
    private int minSectionX;
    private int minSectionY;
    private int minSectionZ;
    private int sizeX;
    private int sizeZ;
    private int height;

    // A layer is a long[layerLength]: rows of `words` longs plus one guard word, with a guard row before and after.
    // The guards stay zero in reach layers, so neighbour reads at the window's edge need no bounds checks.
    private int words;
    private int stride;
    private int layerLength;

    // Box range relative to the window. `ahead` has the bits at or past the box's lower x, from which reach may go to
    // higher x. `behind` has the bits up to the box's upper x, from which it may go to lower x.
    private int boxMinZ;
    private int boxMaxZ;
    private long[] ahead = {};
    private long[] behind = {};

    private long[] fresh = {};
    private long[] visible = {};
    private long[] empty = {};
    private long[] open = {};
    /** Reach of the last three layers of an outward sweep. */
    private final long[][] ring = new long[3][];
    private long[][] reachLayers = {};
    private long[][] openLayers = {};

    // Opaque masks of the section layer that was read last.
    private long[] @Nullable [] masks = {};
    private int masksY;
    private boolean masksOpen;

    // Visible cells of the section layer being written: one section mask after the other.
    private long[] slab = {};
    private int slabY;
    private long[] @Nullable [] result = {};

    private VisibilitySweep() {
    }

    /**
     * Sweeps the sections within {@code radiusChunks} of the eye's chunk, widened where the box sticks out of that
     * square. The section y bounds are the build height, inclusive. Scratch buffers are kept per thread.
     */
    static VisibleSet compute(final OpacitySource src, final EyeBox box, final int radiusChunks, final int minSectionY, final int maxSectionY) {
        final VisibilitySweep sweep = SCRATCH.get();
        try {
            return sweep.run(src, box, radiusChunks, minSectionY, maxSectionY);
        } finally {
            sweep.source = null;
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
        final int sizeY = maxSectionY - minSectionY + 1;
        this.height = sizeY << 4;

        final int originX = this.minSectionX << 4;
        final int originZ = this.minSectionZ << 4;
        final int eyeLayer = this.layerOf(box.eyeY());
        final int minLayer = this.layerOf(Math.min(box.minY(), box.eyeY()));
        final int maxLayer = this.layerOf(Math.max(box.maxY(), box.eyeY()));
        this.boxMinZ = minZ - originZ;
        this.boxMaxZ = maxZ - originZ;
        this.prepare(minX - originX, maxX - originX, maxLayer - minLayer + 1);
        this.result = new long[this.sizeX * this.sizeZ * sizeY][];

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

    private void prepare(final int minX, final int maxX, final int boxLayers) {
        this.words = this.sizeX + 3 >> 2;
        this.stride = this.words + 1;
        this.layerLength = ((this.sizeZ << 4) + 2) * this.stride;
        if (this.empty.length < this.layerLength) {
            this.empty = new long[this.layerLength];
            this.visible = new long[this.layerLength];
            this.open = new long[this.layerLength];
            for (int i = 0; i < this.ring.length; i++) {
                this.ring[i] = new long[this.layerLength];
            }
        }
        if (this.fresh.length < this.words) {
            this.fresh = new long[this.words];
            this.ahead = new long[this.words];
            this.behind = new long[this.words];
        }
        for (int w = 0; w < this.words; w++) {
            this.ahead[w] = bitsFrom(minX - (w << 6));
            this.behind[w] = ~bitsFrom(maxX + 1 - (w << 6));
        }

        final int layers = boxLayers + 2;
        if (this.reachLayers.length < layers) {
            this.reachLayers = Arrays.copyOf(this.reachLayers, layers);
            this.openLayers = Arrays.copyOf(this.openLayers, layers);
        }
        for (int i = 0; i < layers; i++) {
            if (this.reachLayers[i] == null || this.reachLayers[i].length < this.layerLength) {
                this.reachLayers[i] = new long[this.layerLength];
                this.openLayers[i] = new long[this.layerLength];
            } else {
                Arrays.fill(this.reachLayers[i], 0, this.layerLength, 0L);
            }
        }

        final int columns = this.sizeX * this.sizeZ;
        if (this.masks.length < columns) {
            this.masks = new long[columns][];
            this.slab = new long[columns << 6];
        } else {
            Arrays.fill(this.slab, 0, columns << 6, 0L);
        }
        this.masksY = -1;
        this.slabY = -1;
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
            this.readOpen(minLayer + i - 1, this.openLayers[i]);
        }

        final int eyeIndex = eyeLayer - minLayer + 1;
        final int eyeWord = (eyeZ + 1) * this.stride + (eyeX >> 6);
        if ((this.openLayers[eyeIndex][eyeWord] >>> eyeX & 1L) != 0L) {
            this.reachLayers[eyeIndex][eyeWord] = 1L << eyeX;
        } else {
            // Without an open eye cell there is no telling which side of it the eye ends up on.
            for (int i = 1; i <= count; i++) {
                for (int z = this.boxMinZ; z <= this.boxMaxZ; z++) {
                    final int row = (z + 1) * this.stride;
                    for (int w = 0; w < this.words; w++) {
                        this.reachLayers[i][row + w] = this.openLayers[i][row + w] & this.ahead[w] & this.behind[w];
                    }
                }
            }
        }
        for (int i = 1; i <= count; i++) {
            this.spreadSeeds(this.reachLayers[i], this.openLayers[i]);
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
            this.readOpen(minLayer - 1, this.openLayers[0]);
            this.spreadLayer(this.reachLayers[0], this.openLayers[0], this.reachLayers[1]);
        }
        if (maxLayer <= this.height) {
            this.readOpen(maxLayer + 1, this.openLayers[count + 1]);
            this.spreadLayer(this.reachLayers[count + 1], this.openLayers[count + 1], this.reachLayers[count]);
        }
    }

    /** Sweeps from a layer next to the box to the window's edge and writes the visible cells of every layer. */
    private void sweepOutward(final int startLayer, final int step, final long[] boxLayer, final long[] startReach) {
        long[] inner = boxLayer;
        long[] current = startReach;
        int buffer = 0;
        for (int layer = startLayer; layer >= 0 && layer <= this.height + 1; layer += step) {
            final int outerLayer = layer + step;
            if (outerLayer >= 1 && outerLayer <= this.height && (outerLayer - 1 & 15) == (step > 0 ? 0 : 15)
                && this.readMasks(outerLayer - 1 >> 4) && this.isWholeWindow(current)) {
                // A whole layer leads to all of the next one when that is open, so an open section layer is all visible.
                this.writeVisible(layer, inner, current, current);
                this.flushSlab();
                final int columns = this.sizeX * this.sizeZ;
                Arrays.fill(this.result, this.masksY * columns, (this.masksY + 1) * columns, SectionBits.FULL);
                inner = current;
                layer += 15 * step;
                continue;
            }
            long[] outer = this.empty;
            boolean reached = false;
            if (outerLayer >= 0 && outerLayer <= this.height + 1) {
                this.readOpen(outerLayer, this.open);
                outer = this.ring[buffer];
                buffer = (buffer + 1) % this.ring.length;
                Arrays.fill(outer, 0, this.layerLength, 0L);
                reached = this.spreadLayer(outer, this.open, current);
            }
            this.writeVisible(layer, inner, current, outer);
            if (!reached) {
                // Layers further out can only be reached through this one, but it still borders the current layer.
                this.writeVisible(outerLayer, current, this.empty, this.empty);
                return;
            }
            inner = current;
            current = outer;
        }
    }

    /** Whether the layer has every cell of the window. */
    private boolean isWholeWindow(final long[] reach) {
        final long lastWord = -1L >>> (-this.sizeX & 3) * 16;
        for (int row = this.stride, end = (this.sizeZ << 4) * this.stride; row <= end; row += this.stride) {
            for (int w = 0; w < this.words; w++) {
                if (reach[row + w] != (w == this.words - 1 ? lastWord : -1L)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Applies the in-layer spreading to cells that are already marked as reached. */
    private void spreadSeeds(final long[] reach, final long[] open) {
        for (int z = this.boxMinZ; z <= this.boxMaxZ; z++) {
            final int row = (z + 1) * this.stride;
            long any = 0L;
            for (int w = 0; w < this.words; w++) {
                any |= this.fresh[w] = reach[row + w];
            }
            if (any != 0L) {
                this.fillRow(reach, open, row);
            }
        }
        this.spreadLayer(reach, open, this.empty);
    }

    /**
     * Adds everything to the layer that can be reached from the neighbouring layer {@code inner} and from the layer's
     * own cells. Returns whether any cell was added.
     */
    private boolean spreadLayer(final long[] reach, final long[] open, final long[] inner) {
        final int first = (this.boxMinZ + 1) * this.stride;
        final int last = (this.boxMaxZ + 1) * this.stride;
        boolean added = false;
        // Inside the box's z range rows feed each other in both directions.
        for (int row = first; row <= last; row += this.stride) {
            added |= this.spreadRow(reach, open, row, inner, row);
        }
        boolean changed;
        do {
            changed = false;
            for (int row = first + this.stride; row <= last; row += this.stride) {
                changed |= this.spreadRow(reach, open, row, reach, row - this.stride);
            }
            for (int row = last - this.stride; row >= first; row -= this.stride) {
                changed |= this.spreadRow(reach, open, row, reach, row + this.stride);
            }
            added |= changed;
        } while (changed);
        // Outside it a row depends on the row closer to the box only.
        final int end = (this.sizeZ << 4) * this.stride;
        for (int row = last + this.stride; row <= end; row += this.stride) {
            added |= this.spreadRow(reach, open, row, inner, row, reach, row - this.stride);
        }
        for (int row = first - this.stride; row >= this.stride; row -= this.stride) {
            added |= this.spreadRow(reach, open, row, inner, row, reach, row + this.stride);
        }
        return added;
    }

    private boolean spreadRow(final long[] reach, final long[] open, final int row, final long[] from, final int fromRow) {
        return this.spreadRow(reach, open, row, from, fromRow, from, fromRow);
    }

    private boolean spreadRow(
        final long[] reach, final long[] open, final int row,
        final long[] fromA, final int rowA, final long[] fromB, final int rowB
    ) {
        final long[] fresh = this.fresh;
        long any = 0L;
        long left = 0L;
        for (int w = 0, words = this.words; w < words; w++) {
            final long candidates = open[row + w] & ~reach[row + w];
            final long added = (fromA[rowA + w] | fromB[rowB + w]) & candidates;
            fresh[w] = added;
            any |= added;
            left |= candidates ^ added;
        }
        if (any == 0L) {
            return false;
        }
        if (left == 0L) {
            // Every open cell of the row is reached, so there is nothing to spread to.
            System.arraycopy(open, row, reach, row, this.words);
        } else {
            this.fillRow(reach, open, row);
        }
        return true;
    }

    /** Adds the open cells in {@code fresh} to the row, along with the cells they reach along x. */
    private void fillRow(final long[] reach, final long[] open, final int row) {
        final long[] fresh = this.fresh;
        final int words = this.words;
        long carry = 0L;
        for (int w = 0; w < words; w++) {
            final long passable = open[row + w];
            final long start = fresh[w] & this.ahead[w] | carry & passable;
            long filled = start;
            if (start != 0L && start != passable) {
                // Adding a start bit to its run of open cells flips the run from there up and leaves the rest as is.
                filled |= (start + passable ^ passable) & passable;
            }
            reach[row + w] |= filled | fresh[w];
            carry = filled >>> 63;
        }
        carry = 0L;
        for (int w = words - 1; w >= 0; w--) {
            final long passable = open[row + w];
            final long start = fresh[w] & this.behind[w] | carry & passable;
            long filled = start;
            if (start != 0L && start != passable) {
                filled = fillDown(start, passable);
            }
            reach[row + w] |= filled;
            carry = filled << 63;
        }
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

    /** Fetches the opaque masks of a section layer. Returns whether all of its sections are open. */
    private boolean readMasks(final int sectionY) {
        if (sectionY != this.masksY) {
            this.masksY = sectionY;
            this.masksOpen = true;
            for (int z = 0, i = 0; z < this.sizeZ; z++) {
                for (int x = 0; x < this.sizeX; x++) {
                    final long[] mask = this.source.opaque(this.minSectionX + x, this.minSectionY + sectionY, this.minSectionZ + z);
                    this.masks[i++] = mask;
                    this.masksOpen &= mask == null;
                }
            }
        }
        return this.masksOpen;
    }

    /** Writes the open cells of a layer. Cells past the window's edge in the last word of a row are not open. */
    private void readOpen(final int layer, final long[] open) {
        final boolean outside = layer < 1 || layer > this.height;
        final int y = layer - 1;
        if (!outside) {
            this.readMasks(y >> 4);
        }
        final int stride = this.stride;
        for (int z = 0; z < this.sizeZ; z++) {
            for (int w = 0; w < this.words; w++) {
                final int column = z * this.sizeX + (w << 2);
                final int present = Math.min(4, this.sizeX - (w << 2));
                final long[] m0 = outside ? null : this.masks[column];
                final long[] m1 = present < 2 ? SectionBits.FULL : outside ? null : this.masks[column + 1];
                final long[] m2 = present < 3 ? SectionBits.FULL : outside ? null : this.masks[column + 2];
                final long[] m3 = present < 4 ? SectionBits.FULL : outside ? null : this.masks[column + 3];
                int at = ((z << 4) + 1) * stride + w;
                for (int quad = (y & 15) << 2, end = quad + 4; quad < end; quad++, at += stride << 2) {
                    final long a = m0 == null ? -1L : ~m0[quad];
                    final long b = m1 == null ? -1L : ~m1[quad];
                    final long c = m2 == null ? -1L : ~m2[quad];
                    final long d = m3 == null ? -1L : ~m3[quad];
                    transpose(a, b, c, d, open, at, stride);
                }
            }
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
    private void writeVisible(final int layer, final long[] before, final long[] reach, final long[] after) {
        if (layer < 1 || layer > this.height) {
            return;
        }
        final int y = layer - 1;
        if (y >> 4 != this.slabY) {
            this.flushSlab();
            this.slabY = y >> 4;
        }
        final long[] visible = this.visible;
        final int stride = this.stride;
        // Separate loops, since the JIT compiler vectorises these and not a single one with all the offsets.
        final int end = this.layerLength - stride;
        for (int i = stride; i < end; i++) {
            visible[i] = reach[i] | before[i] | after[i] | reach[i] << 1 | reach[i] >>> 1;
        }
        for (int i = stride; i < end; i++) {
            visible[i] |= reach[i + 1] << 63;
        }
        for (int i = stride; i < end; i++) {
            visible[i] |= reach[i - 1] >>> 63;
        }
        for (int i = stride; i < end; i++) {
            visible[i] |= reach[i - stride];
        }
        for (int i = stride; i < end; i++) {
            visible[i] |= reach[i + stride];
        }
        for (int z = 0; z < this.sizeZ; z++) {
            for (int w = 0; w < this.words; w++) {
                final int mask = (z * this.sizeX + (w << 2)) << 6;
                final int present = Math.min(4, this.sizeX - (w << 2));
                int at = ((z << 4) + 1) * stride + w;
                for (int quad = (y & 15) << 2, last = quad + 4; quad < last; quad++, at += stride << 2) {
                    final long a = visible[at];
                    final long b = visible[at + stride];
                    final long c = visible[at + 2 * stride];
                    final long d = visible[at + 3 * stride];
                    if ((a | b | c | d) == 0L) {
                        continue;
                    }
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
        final int columns = this.sizeX * this.sizeZ;
        final int base = this.slabY * columns;
        for (int column = 0; column < columns; column++) {
            final int from = column << 6;
            final long[] otherPart = this.result[base + column];
            long any = 0L;
            long all = -1L;
            for (int i = 0; i < SectionBits.LONGS; i++) {
                final long word = this.slab[from + i] | (otherPart == null ? 0L : otherPart[i]);
                this.slab[from + i] = word;
                any |= word;
                all &= word;
            }
            if (any != 0L) {
                this.result[base + column] = all == -1L ? SectionBits.FULL : Arrays.copyOfRange(this.slab, from, from + SectionBits.LONGS);
            }
        }
        Arrays.fill(this.slab, 0, columns << 6, 0L);
        this.slabY = -1;
    }
}
