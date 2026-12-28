package io.papermc.paper.fastpaper.visibility;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import org.jspecify.annotations.Nullable;

/**
 * What one player has been shown of one chunk. Written on the tick thread, read from any thread. The masks are immutable:
 * a change stores another array.
 */
final class ChunkReveal {

    private static final VarHandle MASKS = MethodHandles.arrayElementVarHandle(long[][].class);

    final int cx;
    final int cz;
    final int minSectionY;
    private final long[][] masks;

    ChunkReveal(final int cx, final int cz, final int minSectionY, final int sections) {
        this.cx = cx;
        this.cz = cz;
        this.minSectionY = minSectionY;
        this.masks = new long[sections][];
    }

    int sectionCount() {
        return this.masks.length;
    }

    /** The shown cells of a section: {@code null} when there are none, {@link SectionBits#FULL} when it is every cell. */
    long @Nullable [] revealed(final int sectionIndex) {
        return (long[]) MASKS.getAcquire(this.masks, sectionIndex);
    }

    /** Replaces the mask of a section. The array must not be written to afterwards. */
    void set(final int sectionIndex, final long @Nullable [] mask) {
        MASKS.setRelease(this.masks, sectionIndex, normalize(mask));
    }

    /** Takes block coordinates. Cells outside the build height hold nothing that could be hidden and count as revealed. */
    boolean isRevealed(final int x, final int y, final int z) {
        final int sectionIndex = (y >> 4) - this.minSectionY;
        if (sectionIndex < 0 || sectionIndex >= this.masks.length) {
            return true;
        }
        return SectionBits.get(this.revealed(sectionIndex), x, y, z);
    }

    /** False for indices outside the chunk. */
    boolean anyRevealed(final int sectionIndex) {
        return sectionIndex >= 0 && sectionIndex < this.masks.length && this.revealed(sectionIndex) != null;
    }

    /** Empty masks become {@code null} and complete ones {@link SectionBits#FULL}, so both can be tested by reference. */
    static long @Nullable [] normalize(final long @Nullable [] mask) {
        if (mask == null || mask == SectionBits.FULL) {
            return mask;
        }
        long and = -1L;
        long or = 0L;
        for (final long word : mask) {
            and &= word;
            or |= word;
        }
        return or == 0L ? null : and == -1L ? SectionBits.FULL : mask;
    }
}
