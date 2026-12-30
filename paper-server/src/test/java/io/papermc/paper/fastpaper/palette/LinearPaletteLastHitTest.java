package io.papermc.paper.fastpaper.palette;

import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import net.minecraft.core.IdMap;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.chunk.LinearPalette;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PaletteResize;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FastPaper - patch 0255: {@code LinearPalette#idFor} answers the last returned index first.
 * <p>
 * The palette is built over plain {@link Object}s, which {@code LinearPalette} compares by identity ({@code ==}), so the
 * same instance handed in twice is a genuine duplicate entry and a fresh instance is always a value the palette has not
 * seen. Every test compares a real palette with a reference written here: the first-match scan followed by the append
 * (or the resize call), exactly the pre-0255 code. That makes the reference the ground truth for a wrong index, a wrong
 * append and a missing or doubled resize call, over lists that contain duplicates, over a palette that fills up and
 * resizes during the run, and after {@code read()} and {@code copy()}.
 */
public class LinearPaletteLastHitTest {

    /** Calls per value sequence: large enough that every configuration fills up, resizes and repeats many times. */
    private static final int RANDOM_CALLS = 200_000;

    /** Returned by {@link RecordingResize}: an index a real container would never store. */
    private static final int RESIZE_SENTINEL = -2;

    /** Runs {@code body} with {@code fastpaper.paletteLastHit} off and then on; the test compares both states. */
    private static void bothSwitchStates(final Runnable body) {
        final boolean previous = LinearPalette.FASTPAPER_PALETTE_LAST_HIT;
        try {
            LinearPalette.FASTPAPER_PALETTE_LAST_HIT = false;
            body.run();
            LinearPalette.FASTPAPER_PALETTE_LAST_HIT = true;
            body.run();
        } finally {
            LinearPalette.FASTPAPER_PALETTE_LAST_HIT = previous;
        }
    }

    /** A resize handler that records its calls and always answers {@link #RESIZE_SENTINEL}. */
    private static final class RecordingResize implements PaletteResize<Object> {
        int calls;
        int lastBits = -1;
        Object lastValue;

        @Override
        public int onResize(final int bits, final Object lastAddedValue) {
            this.calls++;
            this.lastBits = bits;
            this.lastValue = lastAddedValue;
            return RESIZE_SENTINEL;
        }
    }

    /** The original computation: first-match scan, then append while there is room, then the resize call. */
    private static final class Reference {
        private final List<Object> entries = new ArrayList<>();
        private final int capacity;
        int resizeCalls;

        Reference(final int bits, final List<Object> initial) {
            this.capacity = 1 << bits;
            this.entries.addAll(initial);
        }

        int idFor(final Object value) {
            for (int i = 0; i < this.entries.size(); i++) {
                if (this.entries.get(i) == value) {
                    return i;
                }
            }
            if (this.entries.size() < this.capacity) {
                this.entries.add(value);
                return this.entries.size() - 1;
            }
            this.resizeCalls++;
            return RESIZE_SENTINEL;
        }

        List<Object> entries() {
            return this.entries;
        }
    }

    /** The smallest {@link IdMap} {@code LinearPalette#read} can be driven with: identity ids, no registry. */
    private static final class TinyIdMap implements IdMap<Object> {
        private final List<Object> values;

        TinyIdMap(final List<Object> values) {
            this.values = values;
        }

        @Override
        public int getId(final Object thing) {
            for (int i = 0; i < this.values.size(); i++) {
                if (this.values.get(i) == thing) {
                    return i;
                }
            }
            return IdMap.DEFAULT;
        }

        @Override
        public Object byId(final int id) {
            return id >= 0 && id < this.values.size() ? this.values.get(id) : null;
        }

        @Override
        public int size() {
            return this.values.size();
        }

        @Override
        public Iterator<Object> iterator() {
            return this.values.iterator();
        }
    }

    /**
     * The value sequence both a palette and the reference are driven with: 70% repeat of the previous value, a share of
     * existing values (so duplicates come back), and enough brand-new instances that the palette fills up and then has
     * to resize over and over.
     */
    private static List<Object> sequence(final List<Object> initial, final long seed) {
        final Random random = new Random(seed);
        final List<Object> known = new ArrayList<>(initial);
        final List<Object> out = new ArrayList<>(RANDOM_CALLS);
        Object last = known.isEmpty() ? null : known.get(known.size() - 1);
        int fresh = 0;
        for (int i = 0; i < RANDOM_CALLS; i++) {
            final int roll = random.nextInt(100);
            final Object value;
            if (last != null && roll < 70) {
                value = last;
            } else if (roll < 88 && !known.isEmpty()) {
                value = known.get(random.nextInt(known.size()));
            } else if (roll < 94 && !initial.isEmpty()) {
                value = initial.get(random.nextInt(initial.size()));
            } else {
                value = new Object();
                if (++fresh % 2 == 0) {
                    known.add(value);
                }
            }
            out.add(value);
            last = value;
        }
        return out;
    }

    /** Runs the sequence through the palette and the reference and compares every answer, every resize call, the size. */
    private static void compare(final Palette<Object> palette, final Reference reference, final List<Object> sequence, final String label) {
        final RecordingResize resize = new RecordingResize();
        for (int i = 0; i < sequence.size(); i++) {
            final Object value = sequence.get(i);
            final int expected = reference.idFor(value);
            final int actual = palette.idFor(value, resize);
            Assertions.assertEquals(expected, actual, label + ": idFor #" + i);
            Assertions.assertEquals(reference.resizeCalls, resize.calls, label + ": resize calls after #" + i);
            Assertions.assertEquals(reference.entries().size(), palette.getSize(), label + ": palette size after #" + i);
            if (expected != RESIZE_SENTINEL) {
                Assertions.assertSame(value, palette.valueFor(actual), label + ": valueFor(" + actual + ") after #" + i);
            }
        }
        if (reference.resizeCalls == 0) {
            Assertions.assertEquals(-1, resize.lastBits, label + ": the palette never resized");
        } else {
            Assertions.assertTrue(resize.lastBits > 0, label + ": the palette resized");
        }
    }

    /** A palette over {@code initial} and its reference, driven with the same value sequence. */
    private static void drivePalette(final int bits, final List<Object> initial, final long seed, final String label) {
        final Palette<Object> palette = LinearPalette.create(bits, initial);
        final Reference reference = new Reference(bits, initial);
        compare(palette, reference, sequence(initial, seed), label);
    }

    @Test
    void hintMatchesTheFirstMatchScan() {
        bothSwitchStates(this::hintMatchesTheFirstMatchScanBothWays);
    }

    private void hintMatchesTheFirstMatchScanBothWays() {
        // empty: fills to capacity, then resizes on every unseen value
        drivePalette(0, List.of(), 0x5EED_0256_0001L, "bits=0 empty");
        drivePalette(2, List.of(), 0x5EED_0256_0002L, "bits=2 empty");
        drivePalette(4, List.of(), 0x5EED_0256_0003L, "bits=4 empty");

        // lists WITH duplicate entries: entries 0/1 and 0/2 hold the same instance
        final Object a = new Object();
        final Object b = new Object();
        final Object c = new Object();
        drivePalette(2, new ArrayList<>(List.of(a, a)), 0x5EED_0256_0004L, "bits=2 [a,a]");
        drivePalette(2, new ArrayList<>(List.of(a, b, a)), 0x5EED_0256_0005L, "bits=2 [a,b,a]");
        drivePalette(3, new ArrayList<>(List.of(a, b, a, c, c, b, a)), 0x5EED_0256_0006L, "bits=3 duplicates");
    }

    @Test
    void duplicatesKeepTheFirstIndex() {
        bothSwitchStates(this::duplicatesKeepTheFirstIndexBothWays);
    }

    private void duplicatesKeepTheFirstIndexBothWays() {
        final Object d = new Object();
        final RecordingResize resize = new RecordingResize();
        final Palette<Object> palette = LinearPalette.create(2, new ArrayList<>(List.of(d, d, d)));
        for (int i = 0; i < 1000; i++) {
            Assertions.assertEquals(0, palette.idFor(d, resize), "a duplicate entry keeps the first index #" + i);
        }
        Assertions.assertEquals(0, resize.calls);
        Assertions.assertEquals(3, palette.getSize());
    }

    @Test
    void readResetsTheHint() {
        bothSwitchStates(this::readResetsTheHintBothWays);
    }

    private void readResetsTheHintBothWays() {
        final Object a = new Object();
        final Object b = new Object();
        final Object d = new Object();
        final Palette<Object> palette = LinearPalette.create(4, new ArrayList<>(List.of(a, b)));
        Assertions.assertEquals(1, palette.idFor(b, new RecordingResize()), "the hint now holds index 1");

        // the palette is replaced by a list whose slot 1 also holds d: a kept hint would answer 1, the scan answers 0
        final TinyIdMap ids = new TinyIdMap(List.of(d));
        final FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        buffer.writeVarInt(2);
        buffer.writeVarInt(ids.getId(d));
        buffer.writeVarInt(ids.getId(d));
        palette.read(buffer, ids);

        final Reference reference = new Reference(4, List.of(d, d));
        final RecordingResize resize = new RecordingResize();
        Assertions.assertEquals(reference.idFor(d), palette.idFor(d, resize), "read() resets the hint, so the first index wins");
        Assertions.assertEquals(0, palette.idFor(d, resize));
        for (final Object next : List.of(a, b, d, new Object())) {
            Assertions.assertEquals(reference.idFor(next), palette.idFor(next, resize), "after read()");
            Assertions.assertEquals(reference.resizeCalls, resize.calls, "after read()");
        }
        Assertions.assertEquals(reference.entries().size(), palette.getSize());
    }

    @Test
    void copyKeepsTheFirstMatch() {
        bothSwitchStates(this::copyKeepsTheFirstMatchBothWays);
    }

    private void copyKeepsTheFirstMatchBothWays() {
        final Object a = new Object();
        final Object b = new Object();
        final Object c = new Object();
        final List<Object> initial = new ArrayList<>(List.of(a, b, a, c));
        final Palette<Object> original = LinearPalette.create(3, initial);
        // leave a hint behind on the original before copying
        Assertions.assertEquals(1, original.idFor(b, new RecordingResize()));
        Assertions.assertEquals(0, original.idFor(a, new RecordingResize()));

        final Palette<Object> copy = original.copy();
        Assertions.assertEquals(original.getSize(), copy.getSize(), "a copy has the same entries");
        final Reference reference = new Reference(3, initial);
        compare(copy, reference, sequence(initial, 0x5EED_0256_0007L), "copy of [a,b,a,c]");
        compare(original, new Reference(3, initial), sequence(initial, 0x5EED_0256_0007L), "original of [a,b,a,c]");
    }
}