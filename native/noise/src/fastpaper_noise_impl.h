/*
 * FastPaper - native noise maths for chunk generation (DivineMC dv0063)
 *
 * Based on c2me-opts-natives-math by ishland <ishlandmc@yeah.net>, part of C2ME
 * (https://github.com/RelativityMC/C2ME-fabric), MIT (https://opensource.org/licenses/MIT),
 * as ported by DivineMC. See fastpaper_noise.h for the list of places where this fork's arithmetic
 * differs from both vanilla and C2ME and why.
 */
#include "fastpaper_noise.h"

/*
 * ---------------------------------------------------------------------------------------------
 * Perlin noise volume fill
 * ---------------------------------------------------------------------------------------------
 */

#if defined(__FMA__)
#define FASTPAPER_HAVE_HW_FMA 1
#else
#define FASTPAPER_HAVE_HW_FMA 0
#endif

/* `useFma` is a compile-time constant at every call site (see the two area entry points), so this
 * collapses to the vfmadd sequence or to the separate multiply/add of the fork's non-FMA branch. */
static inline __attribute__((const, always_inline)) float fastpaper_fmaf(float a, float b, float c, const bool useFma) {
    return (useFma && FASTPAPER_HAVE_HW_FMA) ? __builtin_fmaf(a, b, c) : a * b + c;
}

/* NoiseGradients.dotXz */
static inline __attribute__((const, always_inline)) float fastpaper_grad_dotxz(const float *restrict const g, float x, float z,
                                                                          const bool useFma) {
    return fastpaper_fmaf(g[2], z, g[0] * x, useFma);
}

typedef struct fastpaper_coord {
    int32_t floor;
    float alpha;
    float relative;
    double relativeD;
} fastpaper_coord_t;

typedef struct fastpaper_run {
    int32_t start;
    int32_t end;
} fastpaper_run_t;

/* Fills the per-axis coordinate cache exactly as Moonrise's addToVolume does. */
static inline __attribute__((always_inline)) void fastpaper_perlin_coords(
        fastpaper_coord_t *restrict const cache, const int32_t size, const int32_t minBlock, const int32_t stepBlock,
        const double scale, const double origin, const double fudgeScale) {
    double v = (double)minBlock;
    const double vi = (double)stepBlock;
    for (int32_t i = 0; i < size; ++i, v += vi) {
        if (fudgeScale == 0.0) {
            /* PerlinNoise.addToVolume */
            const double val = fastpaper_wrap(v * scale) + origin;
            const double floorD = fastpaper_floor(val);
            const float relative = (float)(val - floorD);
            cache[i].floor = (int32_t)floorD;
            cache[i].relative = relative;
            cache[i].relativeD = 0.0;
            cache[i].alpha = fastpaper_smoothstep(relative);
        } else {
            /* SmearedPerlinNoise.addToVolume: the alpha comes from the unfudged relative, the
             * interpolated values from the fudged one. */
            const double original = v * scale;
            const double val = fastpaper_wrap(original) + origin;
            const double floorD = fastpaper_floor(val);
            const double relative = val - floorD;
            const double limit = (original >= 0.0 && original < relative) ? original : relative;
            const double fudge = fastpaper_floor(limit / fudgeScale + (double)1.0e-7f) * fudgeScale;
            cache[i].floor = (int32_t)floorD;
            cache[i].relative = (float)(relative - fudge);
            cache[i].relativeD = relative;
            cache[i].alpha = fastpaper_smoothstep((float)relative);
        }
    }
}

/* Splits the y axis into runs of one noise cell, which is where the eight gradient lookups are
 * reused (Moonrise's lastFloorY cache). Returns the number of runs. */
static inline int32_t fastpaper_runs(const fastpaper_coord_t *restrict const cache, const int32_t size,
                                 fastpaper_run_t *restrict const runs) {
    int32_t count = 0;
    int32_t start = 0;
    for (int32_t i = 1; i < size; ++i) {
        if (cache[i].floor != cache[start].floor) {
            runs[count++] = (fastpaper_run_t){start, i};
            start = i;
        }
    }
    runs[count++] = (fastpaper_run_t){start, size};
    return count;
}

static inline __attribute__((always_inline)) int32_t fastpaper_perlin_area_impl(
        const uint8_t *restrict const perms, const double originX, const double originY, const double originZ,
        float *restrict const output, const fastpaper_region_t region, const double scaleXz, const double scaleY,
        const float outputScale, const double fudgeScale, const bool useFma, const int32_t *restrict const bounds) {
    if (region.sizeX > FASTPAPER_MAX_COORD || region.sizeY > FASTPAPER_MAX_COORD || region.sizeZ > FASTPAPER_MAX_COORD) {
        return 1;
    }

    fastpaper_coord_t cxbuf[FASTPAPER_MAX_COORD];
    fastpaper_coord_t czbuf[FASTPAPER_MAX_COORD];
    fastpaper_coord_t cybuf[FASTPAPER_MAX_COORD];
    fastpaper_run_t runsbuf[FASTPAPER_MAX_COORD];
    fastpaper_coord_t *const cacheX = cxbuf;
    fastpaper_coord_t *const cacheZ = czbuf;
    fastpaper_coord_t *const cacheY = cybuf;

    fastpaper_perlin_coords(cacheX, region.sizeX, region.minBlockX, region.stepBlockX, scaleXz, originX, 0.0);
    fastpaper_perlin_coords(cacheZ, region.sizeZ, region.minBlockZ, region.stepBlockZ, scaleXz, originZ, 0.0);
    fastpaper_perlin_coords(cacheY, region.sizeY, region.minBlockY, region.stepBlockY, scaleY, originY, fudgeScale);

    const int32_t runCount = fastpaper_runs(cacheY, region.sizeY, runsbuf);

    for (int32_t offX = 0; offX < region.sizeX; ++offX) {
        const int32_t floorX = cacheX[offX].floor;
        const float alphaX = cacheX[offX].alpha;
        const float relativeX = cacheX[offX].relative;
        const float relativeX1 = relativeX - 1.0f;
        /* pAdj low/high byte are p(floorX) and p(floorX + 1) */
        const uint32_t p0 = perms[floorX & 0xFF];
        const uint32_t p1 = perms[(floorX + 1) & 0xFF];

        for (int32_t offZ = 0; offZ < region.sizeZ; ++offZ) {
            /* FastPaper - masked area: bounds holds, per column (offX + offZ * sizeX), the y range [lo, hi) whose
             * values are needed; elements outside it are left untouched (the caller never reads them) */
            int32_t colLo = 0;
            int32_t colHi = region.sizeY;
            if (bounds) {
                const int32_t col = offX + offZ * region.sizeX;
                colLo = bounds[col << 1];
                colHi = bounds[(col << 1) + 1];
                if (colLo >= colHi) {
                    continue;
                }
            }
            const int32_t floorZ = cacheZ[offZ].floor;
            const float alphaZ = cacheZ[offZ].alpha;
            const float relativeZ = cacheZ[offZ].relative;
            const float relativeZ1 = relativeZ - 1.0f;

            for (int32_t r = 0; r < runCount; ++r) {
                const int32_t runFirst = runsbuf[r].start;
                if (runFirst >= colHi) {
                    break;
                }
                const int32_t runStart = runFirst > colLo ? runFirst : colLo;
                const int32_t runEnd = runsbuf[r].end < colHi ? runsbuf[r].end : colHi;
                if (runStart >= runEnd) {
                    continue;
                }
                const int32_t floorY = cacheY[runFirst].floor;
                const int32_t floorY1 = floorY + 1;

                const uint32_t xy00 = perms[(p0 + (uint32_t)floorY) & 0xFF];
                const uint32_t xy01 = perms[(p0 + (uint32_t)floorY1) & 0xFF];
                const uint32_t xy10 = perms[(p1 + (uint32_t)floorY) & 0xFF];
                const uint32_t xy11 = perms[(p1 + (uint32_t)floorY1) & 0xFF];

                const uint32_t z000 = perms[(xy00 + (uint32_t)floorZ) & 0xFF];
                const uint32_t z001 = perms[(xy00 + (uint32_t)floorZ + 1) & 0xFF];
                const uint32_t z010 = perms[(xy01 + (uint32_t)floorZ) & 0xFF];
                const uint32_t z011 = perms[(xy01 + (uint32_t)floorZ + 1) & 0xFF];
                const uint32_t z100 = perms[(xy10 + (uint32_t)floorZ) & 0xFF];
                const uint32_t z101 = perms[(xy10 + (uint32_t)floorZ + 1) & 0xFF];
                const uint32_t z110 = perms[(xy11 + (uint32_t)floorZ) & 0xFF];
                const uint32_t z111 = perms[(xy11 + (uint32_t)floorZ + 1) & 0xFF];

                const float *const g000 = FASTPAPER_GRADIENT_F32 + ((z000 & 15) << 2);
                const float *const g001 = FASTPAPER_GRADIENT_F32 + ((z001 & 15) << 2);
                const float *const g010 = FASTPAPER_GRADIENT_F32 + ((z010 & 15) << 2);
                const float *const g011 = FASTPAPER_GRADIENT_F32 + ((z011 & 15) << 2);
                const float *const g100 = FASTPAPER_GRADIENT_F32 + ((z100 & 15) << 2);
                const float *const g101 = FASTPAPER_GRADIENT_F32 + ((z101 & 15) << 2);
                const float *const g110 = FASTPAPER_GRADIENT_F32 + ((z110 & 15) << 2);
                const float *const g111 = FASTPAPER_GRADIENT_F32 + ((z111 & 15) << 2);

                const float d000xz = fastpaper_grad_dotxz(g000, relativeX, relativeZ, useFma);
                const float d001xz = fastpaper_grad_dotxz(g001, relativeX, relativeZ1, useFma);
                const float d010xz = fastpaper_grad_dotxz(g010, relativeX, relativeZ, useFma);
                const float d011xz = fastpaper_grad_dotxz(g011, relativeX, relativeZ1, useFma);
                const float d100xz = fastpaper_grad_dotxz(g100, relativeX1, relativeZ, useFma);
                const float d101xz = fastpaper_grad_dotxz(g101, relativeX1, relativeZ1, useFma);
                const float d110xz = fastpaper_grad_dotxz(g110, relativeX1, relativeZ, useFma);
                const float d111xz = fastpaper_grad_dotxz(g111, relativeX1, relativeZ1, useFma);

                const float g000y = g000[1];
                const float g001y = g001[1];
                const float g010y = g010[1];
                const float g011y = g011[1];
                const float g100y = g100[1];
                const float g101y = g101[1];
                const float g110y = g110[1];
                const float g111y = g111[1];

                int32_t index = (runStart + (offX + offZ * region.sizeX) * region.sizeY);

                for (int32_t offY = runStart; offY < runEnd; ++offY, ++index) {
                    const float alphaY = cacheY[offY].alpha;
                    const float relativeY = cacheY[offY].relative;
                    const float relativeY1 = relativeY - 1.0f;

                    const float v = fastpaper_lerp3f(
                            alphaX, alphaY, alphaZ,
                            fastpaper_fmaf(g000y, relativeY, d000xz, useFma),
                            fastpaper_fmaf(g100y, relativeY, d100xz, useFma),
                            fastpaper_fmaf(g010y, relativeY1, d010xz, useFma),
                            fastpaper_fmaf(g110y, relativeY1, d110xz, useFma),
                            fastpaper_fmaf(g001y, relativeY, d001xz, useFma),
                            fastpaper_fmaf(g101y, relativeY, d101xz, useFma),
                            fastpaper_fmaf(g011y, relativeY1, d011xz, useFma),
                            fastpaper_fmaf(g111y, relativeY1, d111xz, useFma));
                    output[index] = output[index] + outputScale * v;
                }
            }
        }
    }

    return 0;
}

/* Returns 0 when the volume was filled, 1 when it is too large for the stack coordinate caches (the
 * caller must then take the Java path). */
static inline __attribute__((always_inline)) int32_t fastpaper_noise_perlin_base_area(const uint8_t *restrict const perms, const double originX, const double originY,
                                     const double originZ, float *restrict const output, const fastpaper_region_t region,
                                     const double scaleXz, const double scaleY, const float outputScale,
                                     const int32_t useFma) {
    if (useFma) {
        return fastpaper_perlin_area_impl(perms, originX, originY, originZ, output, region, scaleXz, scaleY, outputScale, 0.0, true, NULL);
    }
    return fastpaper_perlin_area_impl(perms, originX, originY, originZ, output, region, scaleXz, scaleY, outputScale, 0.0, false, NULL);
}

static inline __attribute__((always_inline)) int32_t fastpaper_noise_perlin_legacy_area(const uint8_t *restrict const perms, const double originX, const double originY,
                                       const double originZ, const double fudgeYScale, float *restrict const output,
                                       const fastpaper_region_t region, const double scaleXz, const double scaleY,
                                       const float outputScale, const int32_t useFma) {
    if (useFma) {
        return fastpaper_perlin_area_impl(perms, originX, originY, originZ, output, region, scaleXz, scaleY, outputScale,
                                      fudgeYScale, true, NULL);
    }
    return fastpaper_perlin_area_impl(perms, originX, originY, originZ, output, region, scaleXz, scaleY, outputScale,
                                  fudgeYScale, false, NULL);
}

/* FastPaper - masked legacy area: as fastpaper_noise_perlin_legacy_area, computing only the per-column y ranges in bounds */
static inline __attribute__((always_inline)) int32_t fastpaper_noise_perlin_legacy_area_masked(const uint8_t *restrict const perms, const double originX, const double originY,
                                       const double originZ, const double fudgeYScale, float *restrict const output,
                                       const fastpaper_region_t region, const double scaleXz, const double scaleY,
                                       const float outputScale, const int32_t useFma, const int32_t *restrict const bounds) {
    if (useFma) {
        return fastpaper_perlin_area_impl(perms, originX, originY, originZ, output, region, scaleXz, scaleY, outputScale,
                                      fudgeYScale, true, bounds);
    }
    return fastpaper_perlin_area_impl(perms, originX, originY, originZ, output, region, scaleXz, scaleY, outputScale,
                                  fudgeYScale, false, bounds);
}

/*
 * ---------------------------------------------------------------------------------------------
 * End islands (SimplexNoise.get(x, y) over the 25x25 window)
 * ---------------------------------------------------------------------------------------------
 */

static inline __attribute__((const)) uint32_t fastpaper_perm_byte(const uint8_t *restrict const perms, const uint32_t input) {
    return perms[input & 0xFF];
}

/* SimplexNoise.getCornerNoise3D with z = 0 and base 0.5 */
static inline __attribute__((const)) double fastpaper_simplex_corner(const int32_t hash, const double x, const double y) {
    double t = 0.5 - x * x - y * y - 0.0;
    if (t < 0.0) {
        return 0.0;
    }
    t *= t;
    const int32_t loc = hash << 2;
    const double dot = FASTPAPER_GRADIENT_F64[loc + 0] * x + FASTPAPER_GRADIENT_F64[loc + 1] * y + FASTPAPER_GRADIENT_F64[loc + 2] * 0.0;
    return t * t * dot;
}

/* SimplexNoise.get(x, y), returned as the float the Java method returns (the call site compares it
 * against -0.9F, so the double -> float rounding is part of the answer). */
static inline __attribute__((const)) float fastpaper_simplex_sample2d(const uint8_t *restrict const perms, const double x,
                                                                 const double y) {
    const double s = (x + y) * FASTPAPER_SKEW_FACTOR_2D;
    const double i = fastpaper_floor(x + s);
    const double j = fastpaper_floor(y + s);
    const double t = (i + j) * FASTPAPER_UNSKEW_FACTOR_2D;
    const double x0 = x - (i - t);
    const double y0 = y - (j - t);
    const int32_t i1 = x0 > y0 ? 1 : 0;
    const int32_t j1 = x0 > y0 ? 0 : 1;
    const double x1 = x0 - (double)i1 + FASTPAPER_UNSKEW_FACTOR_2D;
    const double y1 = y0 - (double)j1 + FASTPAPER_UNSKEW_FACTOR_2D;
    const double x2 = x0 - 1.0 + 2.0 * FASTPAPER_UNSKEW_FACTOR_2D;
    const double y2 = y0 - 1.0 + 2.0 * FASTPAPER_UNSKEW_FACTOR_2D;
    const uint32_t ii = (uint32_t)(int32_t)i & 0xFFu;
    const uint32_t jj = (uint32_t)(int32_t)j & 0xFFu;
    const int32_t gi0 = (int32_t)(fastpaper_perm_byte(perms, ii + fastpaper_perm_byte(perms, jj)) % 12u);
    const int32_t gi1 = (int32_t)(fastpaper_perm_byte(perms, ii + (uint32_t)i1 + fastpaper_perm_byte(perms, jj + (uint32_t)j1)) % 12u);
    const int32_t gi2 = (int32_t)(fastpaper_perm_byte(perms, ii + 1u + fastpaper_perm_byte(perms, jj + 1u)) % 12u);
    const double n0 = fastpaper_simplex_corner(gi0, x0, y0);
    const double n1 = fastpaper_simplex_corner(gi1, x1, y1);
    const double n2 = fastpaper_simplex_corner(gi2, x2, y2);
    return (float)(70.0 * (n0 + n1 + n2));
}

static inline __attribute__((always_inline)) float fastpaper_noise_end_islands_sample(const uint8_t *restrict const perms, const int32_t x, const int32_t z) {
    const int32_t i = x / 2;
    const int32_t j = z / 2;
    const int32_t k = x % 2;
    const int32_t l = z % 2;
    float f = -100.0f;

    for (int32_t m = -12; m <= 12; ++m) {
        for (int32_t n = -12; n <= 12; ++n) {
            const int64_t o = (int64_t)i + (int64_t)m;
            const int64_t p = (int64_t)j + (int64_t)n;
            /* EndIslandFunction.getHeightValue tests the distance per corner, not once per window */
            if (o * o + p * p > 4096L && fastpaper_simplex_sample2d(perms, (double)o, (double)p) < -0.9f) {
                const float g1 = fastpaper_absf((float)o) * 3439.0f;
                const float g2 = fastpaper_absf((float)p) * 147.0f;
                const float g = fastpaper_fmodf(g1 + g2, 13.0f) + 9.0f;
                const float h = (float)(k - m * 2);
                const float q = (float)(l - n * 2);
                float r = 100.0f - fastpaper_sqrtf(h * h + q * q) * g;
                r = r < -100.0f ? -100.0f : (r > 80.0f ? 80.0f : r);
                f = f > r ? f : r;
            }
        }
    }

    return f;
}

/*
 * ---------------------------------------------------------------------------------------------
 * BiomeManager.getBiome corner selection
 * ---------------------------------------------------------------------------------------------
 */

/* BiomeManager.getFiddle */
static inline __attribute__((const)) double fastpaper_fiddle(const int64_t rval) {
    return (double)(((rval >> 24) & 1023L) - 512L) * (0.9 / 1024.0);
}

static inline __attribute__((always_inline)) uint32_t fastpaper_noise_biome_access_sample(const int64_t theSeed, const int32_t x, const int32_t y, const int32_t z) {
    const int32_t var0 = x - 2;
    const int32_t var1 = y - 2;
    const int32_t var2 = z - 2;
    const int32_t var3 = var0 >> 2;
    const int32_t var4 = var1 >> 2;
    const int32_t var5 = var2 >> 2;
    const double var6 = (double)(var0 & 3) / 4.0;
    const double var7 = (double)(var1 & 3) / 4.0;
    const double var8 = (double)(var2 & 3) / 4.0;
    uint32_t found = 0;
    double smallest = DBL_MAX;
    double distances[8];

    for (uint32_t var11 = 0; var11 < 8; ++var11) {
        const uint32_t var12 = var11 & 4;
        const uint32_t var13 = var11 & 2;
        const uint32_t var14 = var11 & 1;
        const int64_t var15 = var12 ? var3 + 1 : var3;
        const int64_t var16 = var13 ? var4 + 1 : var4;
        const int64_t var17 = var14 ? var5 + 1 : var5;
        const double var18 = var12 ? var6 - 1.0 : var6;
        const double var19 = var13 ? var7 - 1.0 : var7;
        const double var20 = var14 ? var8 - 1.0 : var8;
        int64_t var21 = theSeed * (theSeed * 6364136223846793005LL + 1442695040888963407LL) + var15;
        var21 = var21 * (var21 * 6364136223846793005LL + 1442695040888963407LL) + var16;
        var21 = var21 * (var21 * 6364136223846793005LL + 1442695040888963407LL) + var17;
        var21 = var21 * (var21 * 6364136223846793005LL + 1442695040888963407LL) + var15;
        var21 = var21 * (var21 * 6364136223846793005LL + 1442695040888963407LL) + var16;
        var21 = var21 * (var21 * 6364136223846793005LL + 1442695040888963407LL) + var17;
        const double var23 = fastpaper_fiddle(var21);
        var21 = var21 * (var21 * 6364136223846793005LL + 1442695040888963407LL) + theSeed;
        const double var25 = fastpaper_fiddle(var21);
        var21 = var21 * (var21 * 6364136223846793005LL + 1442695040888963407LL) + theSeed;
        const double var27 = fastpaper_fiddle(var21);
        const double sqrZ = (var20 + var27) * (var20 + var27);
        const double sqrY = (var19 + var25) * (var19 + var25);
        const double sqrX = (var18 + var23) * (var18 + var23);
        distances[var11] = sqrZ + sqrY + sqrX;
    }

    for (int32_t i = 0; i < 8; ++i) {
        if (smallest > distances[i]) {
            found = (uint32_t)i;
            smallest = distances[i];
        }
    }

    return found;
}