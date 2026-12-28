package io.papermc.paper.fastpaper.visibility;

import java.util.Arrays;
import java.util.function.IntConsumer;
import org.jspecify.annotations.Nullable;

/**
 * Operations on section masks: 4096 bits in a {@code long[64]}, bit index {@code (y << 8) | (z << 4) | x} with local
 * coordinates. {@code null} stands for a mask without any bit set.
 *
 * <p>Masks are immutable once published, so every operation leaves its arguments alone. A result may be one of the
 * arguments or {@link #FULL}, and is {@code null} when it is known to be empty. Never write to a returned mask.</p>
 */
final class SectionBits {

    static final int LONGS = 64;

    /** Every bit set. Shared, never written. */
    static final long[] FULL = new long[LONGS];

    static {
        Arrays.fill(FULL, -1L);
    }

    private SectionBits() {
    }

    /** Bit index of a cell; block coordinates are reduced to local ones. */
    static int index(final int x, final int y, final int z) {
        return (y & 15) << 8 | (z & 15) << 4 | (x & 15);
    }

    static boolean get(final long @Nullable [] mask, final int x, final int y, final int z) {
        return get(mask, index(x, y, z));
    }

    static boolean get(final long @Nullable [] mask, final int index) {
        return mask != null && (mask[index >> 6] >>> index & 1L) != 0L;
    }

    /** The mask with one bit changed; the same instance when the bit already has that value. */
    static long @Nullable [] with(final long @Nullable [] mask, final int index, final boolean value) {
        if (get(mask, index) == value) {
            return mask;
        }
        final long[] copy = mask == null ? new long[LONGS] : mask.clone();
        copy[index >> 6] ^= 1L << index;
        return !value && isEmpty(copy) ? null : copy;
    }

    static long @Nullable [] or(final long @Nullable [] a, final long @Nullable [] b) {
        if (a == null || a == b || b == FULL) {
            return b;
        }
        if (b == null || a == FULL) {
            return a;
        }
        final long[] result = new long[LONGS];
        for (int i = 0; i < LONGS; i++) {
            result[i] = a[i] | b[i];
        }
        return result;
    }

    /** Bits of {@code a} that are not in {@code b}. */
    static long @Nullable [] andNot(final long @Nullable [] a, final long @Nullable [] b) {
        if (a == null || b == null) {
            return a;
        }
        if (a == b || b == FULL) {
            return null;
        }
        final long[] result = new long[LONGS];
        long any = 0L;
        for (int i = 0; i < LONGS; i++) {
            any |= result[i] = a[i] & ~b[i];
        }
        return any == 0L ? null : result;
    }

    static boolean isEmpty(final long @Nullable [] mask) {
        if (mask != null) {
            for (final long word : mask) {
                if (word != 0L) {
                    return false;
                }
            }
        }
        return true;
    }

    static int count(final long @Nullable [] mask) {
        int count = 0;
        if (mask != null) {
            for (final long word : mask) {
                count += Long.bitCount(word);
            }
        }
        return count;
    }

    /** Calls the consumer with the index of every set bit, in ascending order. */
    static void forEach(final long @Nullable [] mask, final IntConsumer consumer) {
        if (mask == null) {
            return;
        }
        for (int i = 0; i < LONGS; i++) {
            for (long word = mask[i]; word != 0L; word &= word - 1L) {
                consumer.accept(i << 6 | Long.numberOfTrailingZeros(word));
            }
        }
    }
}
