# native/noise - chunk-generation noise kernels

The C kernels are ported from **c2me-opts-natives-math**, part of
[C2ME](https://github.com/RelativityMC/C2ME-fabric) by ishland <ishlandmc@yeah.net>, as ported by
[DivineMC](https://github.com/BX-Team/DivineMC) (patch `0063-C2ME-native-math-optimization.patch`), and
licensed under the MIT licence. `src/flibc.c` is musl's `floor`/`floorf`/`sqrtf`/`fmodf`/`roundf`/`memset`
(MIT, Copyright (c) 2005-2020 Rich Felker, et al.). `src/system_isa_x86_64.c` is C2ME's CPUID probe.

**The arithmetic is not C2ME's.** C2ME's kernels compute a Perlin corner as a plain three-term dot and are
built with `-ffp-contract=off` and no FMA, which reproduces vanilla. This server's noise is Moonrise's:
`NoiseGradients.USE_FMA` (and `PerlinNoise.addToVolume`'s `Math.fma`) is on whenever the CPU has FMA, and the
corner is `fma(g.y, relY, fma(g.z, relZ, g.x * relX))`. The kernels here issue exactly that sequence, and
`(g.x*rx + g.z*rz) + g.y*ry` when the caller says the CPU has no FMA, so the output is bit-for-bit what the
Java path produces (see `portm_parity_noise` / `portm_parity_chunks`). Everything else that differs from
vanilla - `GradientNoise.wrap`, the y-cell cache, the 256-byte permutation table, the biome fiddle offset and
the per-corner End island distance test - follows this fork's Java, not C2ME and not vanilla.

## Building

    native/noise/build.sh                      # or: CLANG=/path/to/clang native/noise/build.sh

Builds ten x86_64 ISA variants of `fastpaper_noise_perlin_{base,legacy}_area`,
`fastpaper_noise_end_islands_sample` and `fastpaper_noise_biome_access_sample` into one library per target OS
(`windows_x86_64/fastpaper-noise.dll`, `linux_x86_64/fastpaper-noise.so`) and copies them into
`paper-server/src/main/resources/io/papermc/paper/fastpaper/natives/`. The libraries are committed, like the
bundled libdeflate.

The C is freestanding (`-ffreestanding`, `-nostdlib`, its own `flibc.c`), so the Linux build needs no sysroot.
`-ffp-contract=off` is load-bearing: the only fused operations are the explicit `fmaf()` calls that mirror
`Math.fma`. `fastpaper_noise_get_system_isa` (CPUID + XCR0) picks the variant the JVM binds to; entries that are
not built fall down to the next one that is.