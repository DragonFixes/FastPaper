/*
 * FastPaper - biome fill shortcuts for fixed-biome and End dimensions.
 *
 * Based on FastNoise by ZenXArch, https://codeberg.org/ZenXArch/FastNoise, MPL-2.0
 * (zfastnoise/src/main/java/org/codeberg/zenxarch/fastnoise/biome/FastBiomeGen.java,
 *  biome/TheEndBiomeSupplier.java, mixin/perf/biome/TheEndBiomeSourceMixin.java).
 * This file is licensed under the Mozilla Public License 2.0.
 */
package io.papermc.paper.fastpaper.worldgen;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctions;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;

/**
 * FastPaper - FastNoise's biome-fill shortcuts.
 * <p>
 * The mod fills a chunk's biomes twice over: once from a single biome when the source is fixed, and once for the End
 * by sampling one biome per quart-y layer at the chunk's quart corner instead of all sixteen x/z cells (the End biome
 * only depends on the chunk and the absolute y, so the sixteen cells of a layer always agree).
 * <p>
 * The End shortcut is taken only while the level's End erosion function is the built-in {@code minecraft:end/islands}
 * one; a datapack that replaces it falls back to the vanilla fill.
 * <p>
 * The generic multi-noise path is not ported - see {@link FastPaperBiomePaletteHelper}.
 */
public final class FastPaperFastBiome {

    /** {@code fastpaper.fastBiomeFill} - fill a fixed-biome chunk's sections directly. Default on: the parity harness
     *  sees no difference, and the biome step is 13x faster on a fixed-biome world. */
    public static boolean FASTPAPER_FAST_BIOME_FILL = Boolean.parseBoolean(System.getProperty("fastpaper.fastBiomeFill", "true"));
    /** {@code fastpaper.fastEndBiome} - sample the End's biomes once per quart-y layer instead of per cell. Default on:
     *  the parity harness sees no difference, and the End biome step is 1.45x faster. */
    public static boolean FASTPAPER_FAST_END_BIOME = Boolean.parseBoolean(System.getProperty("fastpaper.fastEndBiome", "true"));

    private static final Identifier VANILLA_END_EROSION = Identifier.withDefaultNamespace("end/islands");

    private FastPaperFastBiome() {
    }

    /**
     * Fills {@code chunk}'s biomes when a shortcut applies, and reports whether it did. Returns {@code false} (the
     * caller runs the vanilla fill) for anything the shortcut is not proven identical for: below-zero retrogen,
     * active blending, a replaced End erosion function, or any other biome source.
     */
    public static boolean tryFill(
        final ChunkGenerator generator,
        final RandomState randomState,
        final Blender blender,
        final ChunkAccess chunk
    ) {
        if (chunk.getBelowZeroRetrogen() != null || blender != Blender.empty()) {
            return false;
        }

        final BiomeSource source = generator.getBiomeSource();

        if (FASTPAPER_FAST_BIOME_FILL && source instanceof FixedBiomeSource fixed) {
            final Holder<Biome> biome = ((BiomeResolver) fixed).getNoiseBiome(0, 0, 0);
            for (final LevelChunkSection section : chunk.getSections()) {
                FastPaperBiomePaletteHelper.packSingleElement(biomeContainer(section), biome);
            }
            return true;
        }

        if (FASTPAPER_FAST_END_BIOME
            && source instanceof net.minecraft.world.level.biome.TheEndBiomeSource
            && generator instanceof NoiseBasedChunkGenerator noiseGenerator
            && isVanillaEndErosion(noiseGenerator.generatorSettings().value().noiseRouter().erosion())) {
            fillEnd(source, randomState, chunk);
            return true;
        }

        return false;
    }

    /** True while the End's erosion function is the built-in {@code minecraft:end/islands}. */
    public static boolean isVanillaEndErosion(final DensityFunction erosion) {
        return erosion instanceof DensityFunctions.HolderHolder(Holder<DensityFunction> holder)
            && holder.unwrapKey().filter(key -> key.identifier().equals(VANILLA_END_EROSION)).isPresent();
    }

    private static void fillEnd(final BiomeSource source, final RandomState randomState, final ChunkAccess chunk) {
        // the same caching context the vanilla per-chunk fill uses; caches never change the sampled values
        final Climate.Sampler sampler = randomState.createClimateSampler(SamplerContext.builder().enableCaches().build());
        final int quartMinX = QuartPos.fromBlock(chunk.getPos().getMinBlockX());
        final int quartMinZ = QuartPos.fromBlock(chunk.getPos().getMinBlockZ());
        final BiomeResolver resolver = source.createResolverForChunk(
            sampler,
            quartMinX,
            QuartPos.fromBlock(chunk.getMinY()),
            quartMinZ,
            QuartPos.fromBlock(16),
            QuartPos.fromBlock(chunk.getHeight()),
            QuartPos.fromBlock(16)
        );

        final LevelChunkSection[] sections = chunk.getSections();
        for (int i = 0; i < sections.length; i++) {
            final int quartMinY = QuartPos.fromSection(chunk.getSectionYFromSectionIndex(i));
            final Holder<Biome> a = resolver.getNoiseBiome(quartMinX, quartMinY, quartMinZ);
            final Holder<Biome> b = resolver.getNoiseBiome(quartMinX, quartMinY + 1, quartMinZ);
            final Holder<Biome> c = resolver.getNoiseBiome(quartMinX, quartMinY + 2, quartMinZ);
            final Holder<Biome> d = resolver.getNoiseBiome(quartMinX, quartMinY + 3, quartMinZ);
            FastPaperBiomePaletteHelper.packFourEntries(biomeContainer(sections[i]), a, b, c, d);
        }
    }

    @SuppressWarnings("unchecked")
    private static PalettedContainer<Holder<Biome>> biomeContainer(final LevelChunkSection section) {
        return (PalettedContainer<Holder<Biome>>) section.getBiomes();
    }
}
