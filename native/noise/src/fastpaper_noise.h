/*
 * FastPaper - native noise maths for chunk generation (DivineMC dv0063)
 *
 * This file is based on c2me-opts-natives-math
 * By: ishland <ishlandmc@yeah.net>
 * As part of: C2ME (https://github.com/RelativityMC/C2ME-fabric)
 * As ported by: DivineMC (https://github.com/BX-Team/DivineMC)
 * Licensed under: MIT (https://opensource.org/licenses/MIT)
 *
 * FastPaper changes - the arithmetic is NOT vanilla's and NOT C2ME's, it is this fork's:
 *
 *  - Moonrise computes a Perlin corner as dotXz(g, relX, relZ) then adds g.y * relY, and uses
 *    Math.fma for each of those two steps when the CPU has FMA (NoiseGradients.USE_FMA). C2ME's
 *    kernels evaluate a plain three-term dot (gx*x + gy*y + gz*z) and are built with
 *    -ffp-contract=off, so they round differently from this fork on every x86 CPU with FMA.
 *    Here the corner value is exactly `fma(gy, ry, fma(gz, rz, gx * rx))`, or
 *    `(gx*rx + gz*rz) + gy*ry` when the caller says the CPU has no FMA.
 *  - coordinate handling mirrors Moonrise's addToVolume: per-axis coordinate caches (floor,
 *    smoothstep alpha, relative), the permutation table read as this fork's 256-byte table, and
 *    the y-floor cache that reuses the eight gradient lookups while the y cell does not change.
 *  - the End island shortcut is taken per corner (`o*o + p*p > 4096`), not once for the whole
 *    25x25 window from a bound that C2ME gets wrong for |chunk| < 12.
 *  - BiomeManager's fiddle offset uses this fork's `(n - 512) * (0.9 / 1024.0)`, not `n/1024 - 0.5`.
 */
#pragma once

#include <float.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

/* Math.nextDown(1.6777216E7), exactly as GradientNoise.HALF_ROUND_OFF */
#define FASTPAPER_HALF_ROUND_OFF 0x1.fffffffffffffp23
/* GradientNoise.ROUND_OFF */
#define FASTPAPER_ROUND_OFF 33554432.0

#define FASTPAPER_MAX_COORD 512

typedef const uint8_t *restrict fastpaper_perm_ptr;

typedef struct fastpaper_region {
    int32_t sizeX, sizeY, sizeZ;
    int32_t minBlockX, minBlockY, minBlockZ;
    int32_t stepBlockX, stepBlockY, stepBlockZ;
} fastpaper_region_t;

static inline __attribute__((const)) fastpaper_region_t fastpaper_region_make(int32_t sizeX, int32_t sizeY, int32_t sizeZ,
                                                                    int32_t minBlockX, int32_t minBlockY, int32_t minBlockZ,
                                                                    int32_t stepBlockX, int32_t stepBlockY, int32_t stepBlockZ) {
    return (fastpaper_region_t){sizeX, sizeY, sizeZ, minBlockX, minBlockY, minBlockZ, stepBlockX, stepBlockY, stepBlockZ};
}

static inline __attribute__((const)) double fastpaper_floor(double x) { return __builtin_floor(x); }
/* True when a volume fits the stack coordinate caches in fastpaper_noise.c. */
static inline __attribute__((const)) float fastpaper_sqrtf(float x) { return __builtin_sqrtf(x); }
static inline __attribute__((const)) float fastpaper_fmodf(float x, float y) { return __builtin_fmodf(x, y); }

static inline __attribute__((const)) float fastpaper_absf(float x) {
    union {
        float f;
        uint32_t i;
    } u = {x};
    u.i &= 0x7fffffffu;
    return u.f;
}

/* GradientNoise.wrap */
static inline __attribute__((const)) double fastpaper_wrap(double x) {
    return (x >= -FASTPAPER_HALF_ROUND_OFF && x < FASTPAPER_HALF_ROUND_OFF) ? x
                                                                   : x - fastpaper_floor(x / FASTPAPER_ROUND_OFF + 0.5) * FASTPAPER_ROUND_OFF;
}

/* Mth.smoothstep */
static inline __attribute__((const)) float fastpaper_smoothstep(float x) {
    return x * x * x * (x * (x * 6.0f - 15.0f) + 10.0f);
}

/* Mth.lerp */
static inline __attribute__((const)) float fastpaper_lerpf(float alpha, float p0, float p1) {
    return p0 + alpha * (p1 - p0);
}

/* Mth.lerp2 */
static inline __attribute__((const)) float fastpaper_lerp2f(float a1, float a2, float x00, float x10, float x01, float x11) {
    return fastpaper_lerpf(a2, fastpaper_lerpf(a1, x00, x10), fastpaper_lerpf(a1, x01, x11));
}

/* Mth.lerp3 */
static inline __attribute__((const)) float fastpaper_lerp3f(
        float a1, float a2, float a3,
        float x000, float x100, float x010, float x110,
        float x001, float x101, float x011, float x111) {
    return fastpaper_lerpf(a3, fastpaper_lerp2f(a1, a2, x000, x100, x010, x110), fastpaper_lerp2f(a1, a2, x001, x101, x011, x111));
}

/* GradientNoise.GRADIENT, both as floats (NoiseGradients.GRADIENTF_FLAT layout: x, y, z, 0) and as the
 * doubles SimplexNoise uses. Order is the fork's GRADIENT array order; a mismatch here shows up as a
 * parity difference immediately. */
__attribute__((aligned(32))) static const float FASTPAPER_GRADIENT_F32[16 * 4] = {
    1, 1, 0, 0, /**/
    -1, 1, 0, 0, /**/
    1, -1, 0, 0, /**/
    -1, -1, 0, 0, /**/
    1, 0, 1, 0, /**/
    -1, 0, 1, 0, /**/
    1, 0, -1, 0, /**/
    -1, 0, -1, 0, /**/
    0, 1, 1, 0, /**/
    0, -1, 1, 0, /**/
    0, 1, -1, 0, /**/
    0, -1, -1, 0, /**/
    1, 1, 0, 0, /**/
    0, -1, 1, 0, /**/
    -1, 1, 0, 0, /**/
    0, -1, -1, 0, /**/
};

__attribute__((aligned(64))) static const double FASTPAPER_GRADIENT_F64[16 * 4] = {
    1, 1, 0, 0, /**/
    -1, 1, 0, 0, /**/
    1, -1, 0, 0, /**/
    -1, -1, 0, 0, /**/
    1, 0, 1, 0, /**/
    -1, 0, 1, 0, /**/
    1, 0, -1, 0, /**/
    -1, 0, -1, 0, /**/
    0, 1, 1, 0, /**/
    0, -1, 1, 0, /**/
    0, 1, -1, 0, /**/
    0, -1, -1, 0, /**/
    1, 1, 0, 0, /**/
    0, -1, 1, 0, /**/
    -1, 1, 0, 0, /**/
    0, -1, -1, 0, /**/
};

static const double FASTPAPER_SKEW_FACTOR_2D = 0.3660254037844386;   /* 0.5 * (SQRT_3 - 1.0) */
static const double FASTPAPER_UNSKEW_FACTOR_2D = 0.21132486540518713; /* (3.0 - SQRT_3) / 6.0 */

#define FASTPAPER_MAX(a, b)                                    \
    ({                                                     \
        __typeof__(a) _a = (a);                            \
        __typeof__(b) _b = (b);                            \
        _a >= _b ? _a : _b;                                \
    })
#define FASTPAPER_MIN(a, b)                                    \
    ({                                                     \
        __typeof__(a) _a = (a);                            \
        __typeof__(b) _b = (b);                            \
        _a <= _b ? _a : _b;                                \
    })


