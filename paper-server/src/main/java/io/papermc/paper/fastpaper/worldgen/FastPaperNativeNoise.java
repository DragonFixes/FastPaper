package io.papermc.paper.fastpaper.worldgen;

import com.mojang.logging.LogUtils;
import java.io.InputStream;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * FastPaper - the C2ME native noise kernels (DivineMC dv0063) reached through the Foreign Function &amp;
 * Memory API.
 * <p>
 * These kernels compute <em>this fork's</em> noise, not vanilla's: they issue the same
 * {@code Math.fma} sequence Moonrise uses when the CPU has FMA and the same separately-rounded
 * multiplications when it does not, so a chunk generated through them is bit for bit the chunk the
 * Java path would have produced. That is the whole point - old and new chunks never show a seam.
 * <p>
 * Loading mirrors {@link io.papermc.paper.fastpaper.compression.FastPaperNativeDeflate}: one library per OS/arch
 * under {@code resources}, copied to a temp file, bound with FFM, and validated by a self test before
 * any worldgen calls it. Any failure (no library for the platform, a self test that disagrees with
 * the reference implementation, a target the CPU does not support) leaves {@link #NATIVES} null and
 * every call site takes the Java path; that is logged once.
 * <p>
 * Kill switch {@code -Dfastpaper.nativeNoise=false} (the default; see {@link #FASTPAPER_NATIVE_NOISE}).
 * Target selection: {@code -Dfastpaper.nativeNoise.allowAvx512=false} caps the ISA at AVX2, and
 * {@code -Dfastpaper.nativeNoise.isa=<0..13>} forces one target (see {@link Isa}).
 * {@code -Dfastpaper.nativeNoise.library=<path>} uses that library instead of the bundled one.
 * <p>
 * Thread safety: the permutation table and the output buffer are owned by the caller (the buffer is
 * the thread's own {@code DensityBuffer}), and the kernels keep no state of their own, so there is no
 * shared native scratch at all.
 */
public final class FastPaperNativeNoise {
    private static final Logger LOGGER = LogUtils.getLogger();

    /** The switch. Not final: tests compare both paths. */
    public static boolean FASTPAPER_NATIVE_NOISE = Boolean.parseBoolean(System.getProperty("fastpaper.nativeNoise", "true"));

    /** Largest volume the kernels fill; the coordinate caches live on the C stack. */
    public static final int MAX_COORD = 512;
    /** Smallest volume worth a downcall (C2ME's own threshold). */
    public static final int MIN_CELLS = 8;

    private static final boolean ALLOW_AVX512 = Boolean.parseBoolean(System.getProperty("fastpaper.nativeNoise.allowAvx512", "true"));
    private static final int ISA_OVERRIDE = Integer.getInteger("fastpaper.nativeNoise.isa", -1);

    private static final @Nullable Natives NATIVES = Natives.load();

    private FastPaperNativeNoise() {
    }

    /** True when the library loaded, passed its self test and the switch is on. */
    public static boolean enabled() {
        return FASTPAPER_NATIVE_NOISE && NATIVES != null;
    }

    public static boolean available() {
        return NATIVES != null;
    }

    public static String status() {
        final Natives natives = NATIVES;
        return natives == null ? "unavailable" : "available, target " + natives.target;
    }

    /**
     * True when {@code volume} is one the kernels handle: the caller already checked the switch, the
     * permutation table and {@code NoiseGradients.USE_FMA} agreement.
     */
    public static boolean fits(final int sizeX, final int sizeY, final int sizeZ) {
        return sizeX > 0 && sizeY > 0 && sizeZ > 0
            && sizeX <= MAX_COORD && sizeY <= MAX_COORD && sizeZ <= MAX_COORD
            && (long) sizeX * sizeY * sizeZ >= MIN_CELLS;
    }

    public static boolean noisePerlinBaseArea(
        final MemorySegment permutations, final double originX, final double originY, final double originZ,
        final MemorySegment output,
        final int sizeX, final int sizeY, final int sizeZ,
        final int minBlockX, final int minBlockY, final int minBlockZ,
        final int stepBlockX, final int stepBlockY, final int stepBlockZ,
        final double xzScale, final double yScale, final float amplitude, final boolean useFma
    ) {
        final Natives natives = NATIVES;
        try {
            return (int) natives.noisePerlinBaseArea.invokeExact(permutations, originX, originY, originZ, output,
                sizeX, sizeY, sizeZ, minBlockX, minBlockY, minBlockZ, stepBlockX, stepBlockY, stepBlockZ,
                xzScale, yScale, amplitude, useFma ? 1 : 0) == 0;
        } catch (final Throwable throwable) {
            throw new IllegalStateException(throwable);
        }
    }

    public static boolean noisePerlinLegacyArea(
        final MemorySegment permutations, final double originX, final double originY, final double originZ,
        final double fudgeYScale, final MemorySegment output,
        final int sizeX, final int sizeY, final int sizeZ,
        final int minBlockX, final int minBlockY, final int minBlockZ,
        final int stepBlockX, final int stepBlockY, final int stepBlockZ,
        final double xzScale, final double yScale, final float amplitude, final boolean useFma
    ) {
        final Natives natives = NATIVES;
        try {
            return (int) natives.noisePerlinLegacyArea.invokeExact(permutations, originX, originY, originZ, fudgeYScale,
                output, sizeX, sizeY, sizeZ, minBlockX, minBlockY, minBlockZ, stepBlockX, stepBlockY, stepBlockZ,
                xzScale, yScale, amplitude, useFma ? 1 : 0) == 0;
        } catch (final Throwable throwable) {
            throw new IllegalStateException(throwable);
        }
    }


    public static float endIslandsSample(final MemorySegment permissions, final int x, final int z) {
        final Natives natives = NATIVES;
        try {
            return (float) natives.endIslandsSample.invokeExact(permissions, x, z);
        } catch (final Throwable throwable) {
            throw new IllegalStateException(throwable);
        }
    }

    public static int biomeAccessSample(final long seed, final int x, final int y, final int z) {
        final Natives natives = NATIVES;
        try {
            return (int) natives.biomeAccessSample.invokeExact(seed, x, y, z);
        } catch (final Throwable throwable) {
            throw new IllegalStateException(throwable);
        }
    }

    // ---- ISA targets -------------------------------------------------------------------------

    /**
     * The x86_64 targets the library ships, in the order the C library's CPUID probe returns them
     * ({@code fastpaper_noise_get_system_isa}). Entries that are not built fall down to the entry below,
     * which is what {@code target} does.
     */
    public enum Isa {
        SSE2("_sse2", true, false),
        SSE4_1("_sse2", false, false),
        SSE4_2("_sse4_2", true, false),
        AVX("_avx", true, false),
        AVX11("_avx", false, false),
        AVX2("_avx2", true, true),
        AVX2VNNI("_avx2vnni", true, true),
        KNL_AVX512("_avx2", false, true),
        SKX_AVX512("_avx512skx", true, true),
        ICL_AVX512("_avx512icl", true, true),
        SPR_AVX512("_avx512spr", true, true),
        GNR_AVX512("_avx512spr", false, true),
        NVL_AVX10_2("_avx10_2nvl", true, true),
        DMR_AVX10_2("_avx10_2dmr", true, true);

        private final String suffix;
        private final boolean built;
        /** Whether the variant is compiled with -mfma, i.e. can run the fork's FMA branch. */
        private final boolean fma;

        Isa(final String suffix, final boolean built, final boolean fma) {
            this.suffix = suffix;
            this.built = built;
            this.fma = fma;
        }

        public String suffix() {
            return this.suffix;
        }

        public boolean fma() {
            return this.fma;
        }
    }

    /** The target that was bound, or null when the library is not in use. */
    public static @Nullable Isa target() {
        final Natives natives = NATIVES;
        return natives == null ? null : natives.target;
    }

    // ---- library -----------------------------------------------------------------------------

    private record Natives(
        Isa target,
        MethodHandle noisePerlinBaseArea,
        MethodHandle noisePerlinLegacyArea,
        MethodHandle endIslandsSample,
        MethodHandle biomeAccessSample
    ) {

        static @Nullable Natives load() {
            try {
                final Path library = locate();
                if (library == null) {
                    LOGGER.info("[FastPaper] No bundled native noise library for {}/{}; world generation stays on the Java path",
                        System.getProperty("os.name"), System.getProperty("os.arch"));
                    return null;
                }
                final Linker linker = Linker.nativeLinker();
                final SymbolLookup lookup = SymbolLookup.libraryLookup(library, java.lang.foreign.Arena.global());

                final int detected = (int) linker.downcallHandle(
                    lookup.findOrThrow("fastpaper_noise_get_system_isa"),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
                ).invokeExact(ALLOW_AVX512 ? 1 : 0);

                Isa target = pick(detected);
                if (target == null) {
                    LOGGER.warn("[FastPaper] Native noise library reports no supported ISA target ({}); world generation stays on the Java path", detected);
                    return null;
                }
                LOGGER.info("[FastPaper] Native noise library loaded, ISA target {} (cpuid {})", target, detected);

                final Linker.Option critical = Linker.Option.critical(true);
                final Natives natives = new Natives(
                    target,
                    bind(linker, lookup, "fastpaper_noise_perlin_base_area", target, FunctionDescriptor.of(
                        ValueLayout.JAVA_INT,
                        ValueLayout.ADDRESS, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE,
                        ValueLayout.ADDRESS,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                        ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_FLOAT,
                        ValueLayout.JAVA_INT), critical),
                    bind(linker, lookup, "fastpaper_noise_perlin_legacy_area", target, FunctionDescriptor.of(
                        ValueLayout.JAVA_INT,
                        ValueLayout.ADDRESS, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE,
                        ValueLayout.JAVA_DOUBLE, ValueLayout.ADDRESS,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                        ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_FLOAT,
                        ValueLayout.JAVA_INT), critical),
                    bind(linker, lookup, "fastpaper_noise_end_islands_sample", target, FunctionDescriptor.of(
                        ValueLayout.JAVA_FLOAT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT), critical),
                    bind(linker, lookup, "fastpaper_noise_biome_access_sample", target, FunctionDescriptor.of(
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT), critical)
                );
                if (!selfTest(natives)) {
                    LOGGER.warn("[FastPaper] Native noise library failed its self test; world generation stays on the Java path");
                    return null;
                }
                LOGGER.info("[FastPaper] Native noise kernels passed their self test (FMA and non-FMA arithmetic)");
                return natives;
            } catch (final Throwable throwable) {
                LOGGER.warn("[FastPaper] Could not load the native noise library ({}); world generation stays on the Java path", throwable.toString());
                return null;
            }
        }

        private static MethodHandle bind(final Linker linker, final SymbolLookup lookup, final String name,
                                         final Isa target, final FunctionDescriptor descriptor,
                                         final Linker.Option option) {
            return linker.downcallHandle(lookup.findOrThrow(name + target.suffix()), descriptor, option);
        }

        /** The CPUID result (or the forced override) mapped to the best target this library ships. */
        static @Nullable Isa pick(final int detected) {
            final Isa[] values = Isa.values();
            int index = detected;
            if (ISA_OVERRIDE >= 0) {
                if (ISA_OVERRIDE >= values.length) {
                    LOGGER.warn("[FastPaper] fastpaper.nativeNoise.isa={} is out of range (max {}), ignoring", ISA_OVERRIDE, values.length - 1);
                } else {
                    index = ISA_OVERRIDE;
                }
            }
            if (index < 0 || index >= values.length) {
                return null;
            }
            while (index > 0 && !values[index].built) {
                index--;
            }
            return values[index].built ? values[index] : null;
        }

        private static @Nullable Path locate() throws java.io.IOException {
            final String override = System.getProperty("fastpaper.nativeNoise.library");
            if (override != null && !override.isBlank()) {
                return Path.of(override);
            }
            final String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            final String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
            if (!arch.equals("amd64") && !arch.equals("x86_64")) {
                return null;
            }
            final String resource;
            final String suffix;
            if (os.startsWith("windows")) {
                resource = "windows_x86_64/fastpaper-noise.dll";
                suffix = ".dll";
            } else if (os.startsWith("linux")) {
                resource = "linux_x86_64/fastpaper-noise.so";
                suffix = ".so";
            } else {
                return null;
            }
            try (InputStream in = FastPaperNativeNoise.class.getResourceAsStream("/io/papermc/paper/fastpaper/natives/" + resource)) {
                if (in == null) {
                    return null;
                }
                final Path tmp = Files.createTempFile("fastpaper-noise-", suffix);
                tmp.toFile().deleteOnExit();
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
                return tmp;
            }
        }

        /**
         * Both arithmetic modes, all four entry points, against {@link FastPaperNoiseReference}. A target that
         * was built without FMA must still agree with the non-FMA arm; when the FMA arm disagrees the
         * library is rejected, which is how a wrong ISA binding (or a wrong fused multiply) is caught
         * before it can write one block.
         */
        private static boolean selfTest(final Natives natives) throws Throwable {
            final byte[] perms = new byte[256];
            long state = 0x5317_FA11_5EEDL;
            for (int i = 0; i < 256; i++) {
                perms[i] = (byte) i;
            }
            for (int i = 0; i < 256; i++) {
                state = state * 6364136223846793005L + 1442695040888963407L;
                final int offset = i + (int) ((state >>> 33) % (256 - i));
                final byte tmp = perms[i];
                perms[i] = perms[offset];
                perms[offset] = tmp;
            }

            for (final boolean useFma : new boolean[]{false, true}) {
                if (useFma && !natives.target.fma()) {
                    continue;
                }
                if (!checkPerlin(natives, perms, useFma)) {
                    LOGGER.warn("[FastPaper] Native noise self test: perlin volume disagreed with the reference (useFma={})", useFma);
                    return false;
                }
            }
            if (!checkPerlinLegacy(natives, perms)) {
                LOGGER.warn("[FastPaper] Native noise self test: smeared perlin volume disagreed with the reference");
                return false;
            }
            for (int i = 0; i < 64; i++) {
                final int x = i * 37 - 1184;
                final int z = i * 61 - 1952;
                final float expected = FastPaperNoiseReference.endIslands(perms, x, z);
                final float actual = (float) natives.endIslandsSample.invokeExact(MemorySegment.ofArray(perms), x, z);
                if (Float.floatToRawIntBits(expected) != Float.floatToRawIntBits(actual)) {
                    LOGGER.warn("[FastPaper] Native noise self test: end islands disagreed at ({}, {}) {} vs {}", x, z, expected, actual);
                    return false;
                }
            }
            for (int i = 0; i < 256; i++) {
                final long seed = 0x5EEDL + i * 977L;
                final int x = i * 29 - 3712;
                final int y = i * 17 - 2176;
                final int z = i * 41 - 5248;
                final int expected = FastPaperNoiseReference.biomeAccess(seed, x, y, z);
                final int actual = (int) natives.biomeAccessSample.invokeExact(seed, x, y, z);
                if (expected != actual) {
                    LOGGER.warn("[FastPaper] Native noise self test: biome corner disagreed at seed {} ({}, {}, {}) {} vs {}",
                        seed, x, y, z, expected, actual);
                    return false;
                }
            }
            return true;
        }

        private static boolean checkPerlin(final Natives natives, final byte[] perms, final boolean useFma) throws Throwable {
            final int sizeX = 3;
            final int sizeY = 5;
            final int sizeZ = 2;
            final int minBlockX = 16;
            final int minBlockY = -63;
            final int minBlockZ = -32;
            final double originX = 123.456789;
            final double originY = -78.9012345;
            final double originZ = 3.14159;
            final double xzScale = 0.0125;
            final double yScale = 0.0083;
            final float amplitude = 0.75F;

            final float[] expected = new float[sizeX * sizeY * sizeZ];
            FastPaperNoiseReference.perlinArea(perms, originX, originY, originZ, 0.0, expected,
                sizeX, sizeY, sizeZ, minBlockX, minBlockY, minBlockZ, 1, 1, 1, xzScale, yScale, amplitude, useFma);
            final float[] actual = new float[expected.length];
            final boolean ok = (int) natives.noisePerlinBaseArea.invokeExact(MemorySegment.ofArray(perms), originX, originY,
                originZ, MemorySegment.ofArray(actual), sizeX, sizeY, sizeZ, minBlockX, minBlockY, minBlockZ, 1, 1, 1,
                xzScale, yScale, amplitude, useFma ? 1 : 0) == 0;
            if (!ok) {
                return false;
            }
            for (int i = 0; i < expected.length; i++) {
                if (Float.floatToRawIntBits(expected[i]) != Float.floatToRawIntBits(actual[i])) {
                    LOGGER.warn("[FastPaper]   at cell {}: {} vs {}", i, expected[i], actual[i]);
                    return false;
                }
            }
            return true;
        }

        private static boolean checkPerlinLegacy(final Natives natives, final byte[] perms) throws Throwable {
            final int sizeX = 2;
            final int sizeY = 5;
            final int sizeZ = 3;
            final double originX = -12.345;
            final double originY = 87.6543;
            final double originZ = 0.789;
            final double fudgeYScale = 0.5;

            for (final boolean useFma : new boolean[]{false, true}) {
                if (useFma && !natives.target.fma()) {
                    continue;
                }
                final float[] expected = new float[sizeX * sizeY * sizeZ];
                FastPaperNoiseReference.perlinArea(perms, originX, originY, originZ, fudgeYScale, expected,
                    sizeX, sizeY, sizeZ, -16, -64, 32, 4, 1, 4, 0.02, 0.03, 1.0F, useFma);
                final float[] actual = new float[expected.length];
                final boolean ok = (int) natives.noisePerlinLegacyArea.invokeExact(MemorySegment.ofArray(perms), originX,
                    originY, originZ, fudgeYScale, MemorySegment.ofArray(actual), sizeX, sizeY, sizeZ, -16, -64, 32, 4, 1, 4,
                    0.02, 0.03, 1.0F, useFma ? 1 : 0) == 0;
                if (!ok) {
                    return false;
                }
                for (int i = 0; i < expected.length; i++) {
                    if (Float.floatToRawIntBits(expected[i]) != Float.floatToRawIntBits(actual[i])) {
                        LOGGER.warn("[FastPaper]   smeared cell {} (useFma={}): {} vs {}", i, useFma, expected[i], actual[i]);
                        return false;
                    }
                }
            }
            return true;
        }
    }

    /** Only used by the tests, to report which target a run bound to. */
    public static Optional<String> targetSuffix() {
        final Natives natives = NATIVES;
        return natives == null ? Optional.empty() : Optional.of(natives.target.name());
    }
}