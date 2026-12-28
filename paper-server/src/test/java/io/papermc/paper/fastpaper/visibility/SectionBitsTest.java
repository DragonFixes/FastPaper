package io.papermc.paper.fastpaper.visibility;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

@Normal
class SectionBitsTest {

    @Test
    void indexUsesLocalCoordinates() {
        assertEquals(0, SectionBits.index(0, 0, 0));
        assertEquals(3 << 8 | 2 << 4 | 1, SectionBits.index(1, 3, 2));
        assertEquals(4095, SectionBits.index(-1, -1, -1));
        assertEquals(SectionBits.index(5, 6, 7), SectionBits.index(5 - 160, 6 + 32, 7 - 16));
    }

    @Test
    void nullAndFull() {
        assertEquals(0, SectionBits.count(null));
        assertEquals(4096, SectionBits.count(SectionBits.FULL));
        assertEquals(false, SectionBits.get(null, 1, 2, 3));
        assertEquals(true, SectionBits.get(SectionBits.FULL, 1, 2, 3));
        assertEquals(true, SectionBits.isEmpty(null));
        assertEquals(true, SectionBits.isEmpty(new long[SectionBits.LONGS]));
        assertEquals(false, SectionBits.isEmpty(SectionBits.FULL));
        SectionBits.forEach(null, index -> {
            throw new AssertionError();
        });
        assertNull(SectionBits.or(null, null));
        assertNull(SectionBits.andNot(null, SectionBits.FULL));
        assertNull(SectionBits.andNot(SectionBits.FULL, SectionBits.FULL));
        assertSame(SectionBits.FULL, SectionBits.or(null, SectionBits.FULL));
        assertSame(SectionBits.FULL, SectionBits.andNot(SectionBits.FULL, null));
    }

    @Test
    void withCopies() {
        final long[] one = SectionBits.with(null, 4095, true);
        assertEquals(1, SectionBits.count(one));
        assertSame(one, SectionBits.with(one, 4095, true));
        final long[] two = SectionBits.with(one, 64, true);
        assertEquals(1, SectionBits.count(one));
        assertEquals(2, SectionBits.count(two));
        assertNull(SectionBits.with(one, 4095, false));
        assertNull(SectionBits.with(null, 7, false));
        assertEquals(4095, SectionBits.count(SectionBits.with(SectionBits.FULL, 0, false)));
        assertEquals(4096, SectionBits.count(SectionBits.FULL));
    }

    @Test
    void matchesBooleanArrays() {
        final Random random = new Random(41);
        for (int round = 0; round < 50; round++) {
            final boolean[] a = new boolean[4096];
            final boolean[] b = new boolean[4096];
            long[] maskA = null;
            long[] maskB = null;
            for (int i = 0; i < 300; i++) {
                final int index = random.nextInt(4096);
                final boolean value = random.nextInt(4) != 0;
                if (random.nextBoolean()) {
                    a[index] = value;
                    maskA = SectionBits.with(maskA, index, value);
                } else {
                    b[index] = value;
                    maskB = SectionBits.with(maskB, index, value);
                }
            }
            final long[] copyA = maskA.clone();
            final long[] copyB = maskB.clone();
            final long[] or = SectionBits.or(maskA, maskB);
            final long[] andNot = SectionBits.andNot(maskA, maskB);
            final List<Integer> expected = new ArrayList<>();
            for (int i = 0; i < 4096; i++) {
                assertEquals(a[i], SectionBits.get(maskA, i & 15, i >> 8, i >> 4 & 15));
                assertEquals(a[i] || b[i], SectionBits.get(or, i));
                assertEquals(a[i] && !b[i], SectionBits.get(andNot, i));
                if (a[i]) {
                    expected.add(i);
                }
            }
            final List<Integer> actual = new ArrayList<>();
            SectionBits.forEach(maskA, actual::add);
            assertEquals(expected, actual);
            assertEquals(expected.size(), SectionBits.count(maskA));
            assertEquals(true, Arrays.equals(copyA, maskA) && Arrays.equals(copyB, maskB));
        }
    }
}
