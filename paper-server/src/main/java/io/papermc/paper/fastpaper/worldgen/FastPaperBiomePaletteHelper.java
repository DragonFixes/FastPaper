/*
 * FastPaper - direct biome-section packing.
 *
 * Based on FastNoise by ZenXArch, https://codeberg.org/ZenXArch/FastNoise, MPL-2.0
 * (zfastnoise/src/main/java/org/codeberg/zenxarch/fastnoise/noise/FastNoisePaletteHelper.java).
 * This file is licensed under the Mozilla Public License 2.0.
 *
 * Only the single-value and four-value packers are carried over. The generic multi-value packer
 * ({@code FastNoisePaletteHelper#pack}, up to six bits) is deliberately not ported: its bit loops read past the end
 * of the 64-byte scratch array for three-bit palettes (five to eight distinct biomes in a section), and the fork's own
 * {@code LevelChunkSection#fillBiomesFromNoise} already builds the same palettes.
 */
package io.papermc.paper.fastpaper.worldgen;

import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.util.BitStorage;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.util.ZeroBitStorage;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.Configuration;
import net.minecraft.world.level.chunk.LinearPalette;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.SingleValuePalette;
import net.minecraft.world.level.chunk.Strategy;

/** FastPaper - FastNoise's biome palette/storage installers. A biome section holds four quart-y layers of sixteen cells. */
public final class FastPaperBiomePaletteHelper {

    private static final Palette.Factory PALETTE_FACTORY = LinearPalette::create;
    private static final Configuration SINGLE = new Configuration.Simple(Strategy.SINGLE_VALUE_PALETTE_FACTORY, 0);
    private static final Configuration ONE_BIT = new Configuration.Simple(PALETTE_FACTORY, 1);
    private static final Configuration TWO_BITS = new Configuration.Simple(PALETTE_FACTORY, 2);

    private FastPaperBiomePaletteHelper() {
    }

    /** Fills a section's biome container with one value for every cell. */
    public static void packSingleElement(final PalettedContainer<Holder<Biome>> container, final Holder<Biome> biome) {
        container.data = new PalettedContainer.Data<>(
            SINGLE,
            new ZeroBitStorage(64),
            new SingleValuePalette<>(List.of(biome))
        );
    }

    /**
     * Fills a section's biome container from the four quart-y layers {@code a, b, c, d} (lowest first), each covering
     * all sixteen cells of its layer.
     */
    @SuppressWarnings("unchecked")
    public static void packFourEntries(
        final PalettedContainer<Holder<Biome>> container,
        final Holder<Biome> a,
        final Holder<Biome> b,
        final Holder<Biome> c,
        final Holder<Biome> d
    ) {
        if (a == b && b == c && c == d) {
            packSingleElement(container, a);
            return;
        }

        final Holder<Biome>[] palette = new Holder[4];
        final int[] index = new int[4];
        int size = 1;
        palette[0] = a;
        index[0] = 0;
        {
            final int next = indexOf(palette, size, b);
            index[1] = next;
            palette[next] = b;
            if (next == size) {
                size++;
            }
        }
        {
            final int next = indexOf(palette, size, c);
            index[2] = next;
            palette[next] = c;
            if (next == size) {
                size++;
            }
        }
        {
            final int next = indexOf(palette, size, d);
            index[3] = next;
            palette[next] = d;
            if (next == size) {
                size++;
            }
        }

        final BitStorage storage = FastPaperEndBiomeStorageCache.get(index);
        if (size == 2) {
            container.data = new PalettedContainer.Data<>(
                ONE_BIT,
                storage.copy(),
                PALETTE_FACTORY.create(1, List.of(palette[0], palette[1]))
            );
        } else {
            container.data = new PalettedContainer.Data<>(
                TWO_BITS,
                storage.copy(),
                PALETTE_FACTORY.create(2, List.of(palette.clone()))
            );
        }
    }

    private static int indexOf(final Holder<Biome>[] palette, final int size, final Holder<Biome> value) {
        for (int i = 0; i < size; i++) {
            if (palette[i] == value) {
                return i;
            }
        }
        return size;
    }
}
