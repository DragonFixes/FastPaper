/*
 * FastPaper - native noise maths for chunk generation (DivineMC dv0063)
 *
 * Based on c2me-opts-natives-math by ishland <ishlandmc@yeah.net>, part of C2ME
 * (https://github.com/RelativityMC/C2ME-fabric), MIT (https://opensource.org/licenses/MIT),
 * as ported by DivineMC.
 *
 * One entry point per ISA variant: every exported symbol carries the variant's suffix, and the
 * library's own CPUID probe (fastpaper_noise_get_system_isa) picks which one the JVM binds to.
 */
#include "fastpaper_noise.h"
#include "fastpaper_noise_impl.h"
#include "target_macros.h"

TARGET_IMPL(fastpaper_noise_perlin_base_area, int32_t, (const uint8_t *restrict const permutations,
                const double originX, const double originY, const double originZ,
                float *restrict const output,
                const int32_t sizeX, const int32_t sizeY, const int32_t sizeZ,
                const int32_t minBlockX, const int32_t minBlockY, const int32_t minBlockZ,
                const int32_t stepBlockX, const int32_t stepBlockY, const int32_t stepBlockZ,
                const double scaleXz, const double scaleY, const float outputScale,
                const int32_t useFma) {
    const fastpaper_region_t region = fastpaper_region_make(sizeX, sizeY, sizeZ, minBlockX, minBlockY, minBlockZ,
                                                    stepBlockX, stepBlockY, stepBlockZ);
    return fastpaper_noise_perlin_base_area(permutations, originX, originY, originZ, output, region, scaleXz, scaleY,
                                        outputScale, useFma);
})

TARGET_IMPL(fastpaper_noise_perlin_legacy_area, int32_t, (const uint8_t *restrict const permutations,
                const double originX, const double originY, const double originZ,
                const double fudgeYScale,
                float *restrict const output,
                const int32_t sizeX, const int32_t sizeY, const int32_t sizeZ,
                const int32_t minBlockX, const int32_t minBlockY, const int32_t minBlockZ,
                const int32_t stepBlockX, const int32_t stepBlockY, const int32_t stepBlockZ,
                const double scaleXz, const double scaleY, const float outputScale,
                const int32_t useFma) {
    const fastpaper_region_t region = fastpaper_region_make(sizeX, sizeY, sizeZ, minBlockX, minBlockY, minBlockZ,
                                                    stepBlockX, stepBlockY, stepBlockZ);
    return fastpaper_noise_perlin_legacy_area(permutations, originX, originY, originZ, fudgeYScale, output, region, scaleXz,
                                          scaleY, outputScale, useFma);
})

TARGET_IMPL(fastpaper_noise_perlin_legacy_area_masked, int32_t, (const uint8_t *restrict const permutations,
                const double originX, const double originY, const double originZ,
                const double fudgeYScale,
                float *restrict const output,
                const int32_t sizeX, const int32_t sizeY, const int32_t sizeZ,
                const int32_t minBlockX, const int32_t minBlockY, const int32_t minBlockZ,
                const int32_t stepBlockX, const int32_t stepBlockY, const int32_t stepBlockZ,
                const double scaleXz, const double scaleY, const float outputScale,
                const int32_t useFma, const int32_t *restrict const bounds) {
    const fastpaper_region_t region = fastpaper_region_make(sizeX, sizeY, sizeZ, minBlockX, minBlockY, minBlockZ,
                                                    stepBlockX, stepBlockY, stepBlockZ);
    return fastpaper_noise_perlin_legacy_area_masked(permutations, originX, originY, originZ, fudgeYScale, output, region,
                                                 scaleXz, scaleY, outputScale, useFma, bounds);
})

TARGET_IMPL(fastpaper_noise_end_islands_sample, float, (const uint8_t *restrict const permutations,
                const int32_t x, const int32_t z) {
    return fastpaper_noise_end_islands_sample(permutations, x, z);
})

TARGET_IMPL(fastpaper_noise_biome_access_sample, uint32_t, (const int64_t theSeed,
                const int32_t x, const int32_t y, const int32_t z) {
    return fastpaper_noise_biome_access_sample(theSeed, x, y, z);
})
