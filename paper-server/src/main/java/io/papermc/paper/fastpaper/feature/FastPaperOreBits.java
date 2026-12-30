package io.papermc.paper.fastpaper.feature;

import java.util.Arrays;

/**
 * FastPaper - the "block already tested" bits of one ore vein, reused per thread. The bit of a block is computed by the
 * caller; {@link #ensure} grows the words so that every index up to a given one is valid.
 */
public final class FastPaperOreBits {

    private static final ThreadLocal<FastPaperOreBits> LOCAL = ThreadLocal.withInitial(FastPaperOreBits::new);

    private long[] words = new long[256];
    /** Words that may hold set bits, cleared by the next {@link #acquire()}. */
    private int used;

    private FastPaperOreBits() {
    }

    /** This thread's bits, all clear. */
    public static FastPaperOreBits acquire() {
        final FastPaperOreBits bits = LOCAL.get();
        Arrays.fill(bits.words, 0, bits.used, 0L);
        bits.used = 0;
        return bits;
    }

    /** The words, valid for every bit index up to and including {@code maxIndex}. */
    public long[] ensure(final int maxIndex) {
        final int needed = (maxIndex >>> 6) + 1;
        if (needed > this.words.length) {
            this.words = Arrays.copyOf(this.words, Math.max(needed, this.words.length * 2));
        }
        if (needed > this.used) {
            this.used = needed;
        }
        return this.words;
    }
}
