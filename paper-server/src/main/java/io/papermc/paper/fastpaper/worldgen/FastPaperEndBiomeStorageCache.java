/*
 * FastPaper - cached one/two-bit biome section storages for the End shortcut.
 *
 * Based on FastNoise by ZenXArch, https://codeberg.org/ZenXArch/FastNoise, MPL-2.0
 * (zfastnoise/src/main/java/org/codeberg/zenxarch/fastnoise/noise/EndBiomeStorageCache.java).
 * This file is licensed under the Mozilla Public License 2.0.
 */
package io.papermc.paper.fastpaper.worldgen;

import net.minecraft.util.BitStorage;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.util.ZeroBitStorage;

/**
 * FastPaper - FastNoise's precomputed storages for a 4-value biome section. A section's four quart-y layers can only be
 * laid out in 15 ways, so the packed arrays are built once and copied per section.
 */
public final class FastPaperEndBiomeStorageCache {

    private FastPaperEndBiomeStorageCache() {
    }

    private static final int[][] PALETTES = {
        {},
        {0, 0, 0, 1},
        {0, 0, 1, 0},
        {0, 0, 1, 1},
        {0, 0, 1, 2},
        {0, 1, 0, 0},
        {0, 1, 0, 1},
        {0, 1, 0, 2},
        {0, 1, 1, 0},
        {0, 1, 1, 1},
        {0, 1, 1, 2},
        {0, 1, 2, 0},
        {0, 1, 2, 1},
        {0, 1, 2, 2},
        {0, 1, 2, 3},
    };
    private static final BitStorage[] CACHES = new BitStorage[15];

    static {
        for (int i = 0; i < 15; i++) {
            CACHES[i] = createCache(i);
        }
    }

    private static int getBits(final int[] values) {
        final boolean[] seen = new boolean[4];
        for (int i = 0; i < 4; i++) {
            seen[values[i]] = true;
        }
        return seen[2] ? 2 : 1;
    }

    private static BitStorage createCache(final int[] values) {
        final BitStorage storage = new SimpleBitStorage(getBits(values), 64);
        int idx = 0;
        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 16; j++) {
                storage.set(idx++, values[i]);
            }
        }
        return storage;
    }

    private static BitStorage createCache(final int idx) {
        if (idx == 0) {
            return new ZeroBitStorage(64);
        }
        return createCache(PALETTES[idx]);
    }

    private static int indexFromValues(final int[] values) {
        if (values[1] == 0) {
            if (values[2] == 0) {
                return 1;
            }
            return 2 + values[3];
        }
        return 5 + (values[2] * 3) + values[3];
    }

    public static BitStorage get(final int[] values) {
        return CACHES[indexFromValues(values)];
    }

    public static int bits(final int[] values) {
        return getBits(values);
    }
}
