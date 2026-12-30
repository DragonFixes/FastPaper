package io.papermc.paper.fastpaper.worldgen;

/**
 * FastPaper - a plain Java transcription of the native noise kernels, used as the natives' load-time self
 * test and as the third opinion in {@code portm_parity_noise}.
 * <p>
 * It must agree bit for bit with <em>this fork's</em> Java, not with vanilla: a Perlin corner is
 * {@code fma(g.y, relY, fma(g.z, relZ, g.x * relX))} when the CPU has FMA and
 * {@code (g.x*relX + g.z*relZ) + g.y*relY} when it does not, the coordinate caches come from
 * {@code GradientNoise.wrap} + {@code Mth.smoothstep}, and the biome fiddle offset and the "which
 * corner is closest" order are the fork's. {@code portm_parity_noise} asserts all three
 * implementations - {@code PerlinNoise.addToVolume}, this class and the library - produce the same
 * bits, so a difference between any two of them shows up as a failing test rather than as a seam in
 * a world.
 * <p>
 * Nothing here is on a production path.
 */
public final class FastPaperNoiseReference {

    private static final double HALF_ROUND_OFF = Math.nextDown(1.6777216E7);
    private static final double ROUND_OFF = 3.3554432E7;

    /** GradientNoise.GRADIENT as floats, (x, y, z) per entry. */
    private static final float[][] GRADIENT_F = new float[16][3];

    static {
        for (int i = 0; i < 16; i++) {
            GRADIENT_F[i][0] = (float) net.minecraft.world.level.levelgen.synth.GradientNoise.GRADIENT[i].x();
            GRADIENT_F[i][1] = (float) net.minecraft.world.level.levelgen.synth.GradientNoise.GRADIENT[i].y();
            GRADIENT_F[i][2] = (float) net.minecraft.world.level.levelgen.synth.GradientNoise.GRADIENT[i].z();
        }
    }

    private FastPaperNoiseReference() {
    }

    static double wrap(final double x) {
        return x >= -HALF_ROUND_OFF && x < HALF_ROUND_OFF ? x : x - Math.floor(x / ROUND_OFF + 0.5) * ROUND_OFF;
    }

    static float smoothstep(final float x) {
        return x * x * x * (x * (x * 6.0F - 15.0F) + 10.0F);
    }

    static float lerp(final float alpha, final float p0, final float p1) {
        return p0 + alpha * (p1 - p0);
    }

    static float lerp2(final float a1, final float a2, final float x00, final float x10, final float x01, final float x11) {
        return lerp(a2, lerp(a1, x00, x10), lerp(a1, x01, x11));
    }

    static float lerp3(
        final float a1, final float a2, final float a3,
        final float x000, final float x100, final float x010, final float x110,
        final float x001, final float x101, final float x011, final float x111
    ) {
        return lerp(a3, lerp2(a1, a2, x000, x100, x010, x110), lerp2(a1, a2, x001, x101, x011, x111));
    }

    static float fma(final float a, final float b, final float c, final boolean useFma) {
        return useFma ? Math.fma(a, b, c) : a * b + c;
    }

    private static int perm(final byte[] perms, final int index) {
        return perms[index & 0xFF] & 0xFF;
    }

    /**
     * One volume of Perlin noise, added into {@code output} exactly as
     * {@code PerlinNoise.addToVolume} (or {@code SmearedPerlinNoise.addToVolume} when
     * {@code fudgeYScale != 0}) does.
     */
    public static void perlinArea(
        final byte[] perms, final double originX, final double originY, final double originZ,
        final double fudgeYScale,
        final float[] output,
        final int sizeX, final int sizeY, final int sizeZ,
        final int minBlockX, final int minBlockY, final int minBlockZ,
        final int stepBlockX, final int stepBlockY, final int stepBlockZ,
        final double xzScale, final double yScale, final float amplitude,
        final boolean useFma
    ) {
        final int[] floorX = new int[sizeX];
        final float[] alphaX = new float[sizeX];
        final float[] relX = new float[sizeX];
        final int[] floorZ = new int[sizeZ];
        final float[] alphaZ = new float[sizeZ];
        final float[] relZ = new float[sizeZ];
        final int[] floorY = new int[sizeY];
        final float[] alphaY = new float[sizeY];
        final float[] relY = new float[sizeY];

        final boolean fudged = fudgeYScale != 0.0;

        double xv = minBlockX;
        for (int x = 0; x < sizeX; x++, xv += stepBlockX) {
            final double val = wrap(xv * xzScale) + originX;
            final double floorD = Math.floor(val);
            final float relative = (float) (val - floorD);
            floorX[x] = (int) (long) floorD;
            relX[x] = relative;
            alphaX[x] = smoothstep(relative);
        }
        double zv = minBlockZ;
        for (int z = 0; z < sizeZ; z++, zv += stepBlockZ) {
            final double val = wrap(zv * xzScale) + originZ;
            final double floorD = Math.floor(val);
            final float relative = (float) (val - floorD);
            floorZ[z] = (int) (long) floorD;
            relZ[z] = relative;
            alphaZ[z] = smoothstep(relative);
        }
        double yv = minBlockY;
        for (int y = 0; y < sizeY; y++, yv += stepBlockY) {
            final double original = yv * yScale;
            final double val = wrap(original) + originY;
            final double floorD = Math.floor(val);
            floorY[y] = (int) (long) floorD;
            if (fudged) {
                final double relative = val - floorD;
                final double limit = original >= 0.0 && original < relative ? original : relative;
                final double fudge = Math.floor(limit / fudgeYScale + (double) 1.0E-7F) * fudgeYScale;
                relY[y] = (float) (relative - fudge);
                alphaY[y] = smoothstep((float) relative);
            } else {
                final float relative = (float) (val - floorD);
                relY[y] = relative;
                alphaY[y] = smoothstep(relative);
            }
        }

        for (int ix = 0; ix < sizeX; ix++) {
            final float rx = relX[ix];
            final float rx1 = relX[ix] - 1.0F;
            final float ax = alphaX[ix];
            final int p0 = perm(perms, floorX[ix]);
            final int p1 = perm(perms, floorX[ix] + 1);
            for (int iz = 0; iz < sizeZ; iz++) {
                final float rz = relZ[iz];
                final float rz1 = relZ[iz] - 1.0F;
                final float az = alphaZ[iz];
                int lastFloorY = Integer.MIN_VALUE;
                int index = sizeY * (ix + iz * sizeX);
                float d000xz = 0.0F;
                float d100xz = 0.0F;
                float d010xz = 0.0F;
                float d110xz = 0.0F;
                float d001xz = 0.0F;
                float d101xz = 0.0F;
                float d011xz = 0.0F;
                float d111xz = 0.0F;
                float g000y = 0.0F;
                float g100y = 0.0F;
                float g010y = 0.0F;
                float g110y = 0.0F;
                float g001y = 0.0F;
                float g101y = 0.0F;
                float g011y = 0.0F;
                float g111y = 0.0F;
                for (int iy = 0; iy < sizeY; iy++) {
                    final int fy = floorY[iy];
                    if (lastFloorY != fy) {
                        lastFloorY = fy;
                        final int xy00 = perm(perms, p0 + fy);
                        final int xy01 = perm(perms, p0 + fy + 1);
                        final int xy10 = perm(perms, p1 + fy);
                        final int xy11 = perm(perms, p1 + fy + 1);
                        final int z000 = perm(perms, xy00 + floorZ[iz]);
                        final int z001 = perm(perms, xy00 + floorZ[iz] + 1);
                        final int z010 = perm(perms, xy01 + floorZ[iz]);
                        final int z011 = perm(perms, xy01 + floorZ[iz] + 1);
                        final int z100 = perm(perms, xy10 + floorZ[iz]);
                        final int z101 = perm(perms, xy10 + floorZ[iz] + 1);
                        final int z110 = perm(perms, xy11 + floorZ[iz]);
                        final int z111 = perm(perms, xy11 + floorZ[iz] + 1);
                        final int g000 = z000 & 15;
                        final int g001 = z001 & 15;
                        final int g010 = z010 & 15;
                        final int g011 = z011 & 15;
                        final int g100 = z100 & 15;
                        final int g101 = z101 & 15;
                        final int g110 = z110 & 15;
                        final int g111 = z111 & 15;
                        d000xz = dotXz(g000, rx, rz, useFma);
                        d001xz = dotXz(g001, rx, rz1, useFma);
                        d010xz = dotXz(g010, rx, rz, useFma);
                        d011xz = dotXz(g011, rx, rz1, useFma);
                        d100xz = dotXz(g100, rx1, rz, useFma);
                        d101xz = dotXz(g101, rx1, rz1, useFma);
                        d110xz = dotXz(g110, rx1, rz, useFma);
                        d111xz = dotXz(g111, rx1, rz1, useFma);
                        g000y = GRADIENT_F[g000][1];
                        g001y = GRADIENT_F[g001][1];
                        g010y = GRADIENT_F[g010][1];
                        g011y = GRADIENT_F[g011][1];
                        g100y = GRADIENT_F[g100][1];
                        g101y = GRADIENT_F[g101][1];
                        g110y = GRADIENT_F[g110][1];
                        g111y = GRADIENT_F[g111][1];
                    }
                    final float ry = relY[iy];
                    final float ry1 = ry - 1.0F;
                    final float value = lerp3(
                        ax, alphaY[iy], az,
                        fma(g000y, ry, d000xz, useFma), fma(g100y, ry, d100xz, useFma),
                        fma(g010y, ry1, d010xz, useFma), fma(g110y, ry1, d110xz, useFma),
                        fma(g001y, ry, d001xz, useFma), fma(g101y, ry, d101xz, useFma),
                        fma(g011y, ry1, d011xz, useFma), fma(g111y, ry1, d111xz, useFma));
                    output[index] = output[index] + amplitude * value;
                    index++;
                }
            }
        }
    }

    private static float dotXz(final int hash, final float x, final float z, final boolean useFma) {
        return fma(GRADIENT_F[hash][2], z, GRADIENT_F[hash][0] * x, useFma);
    }

    // ---------------------------------------------------------------- end islands

    private static double corner(final int hash, final double x, final double y) {
        double d = 0.5 - x * x - y * y - 0.0;
        if (d < 0.0) {
            return 0.0;
        }
        d *= d;
        final double dot = net.minecraft.world.level.levelgen.synth.GradientNoise.GRADIENT[hash].x() * x
            + net.minecraft.world.level.levelgen.synth.GradientNoise.GRADIENT[hash].y() * y
            + net.minecraft.world.level.levelgen.synth.GradientNoise.GRADIENT[hash].z() * 0.0;
        return d * d * dot;
    }

    private static float sample2d(final byte[] perms, final double x, final double y) {
        final double s = (x + y) * (0.5 * (Math.sqrt(3.0) - 1.0));
        final int i = (int) Math.floor(x + s);
        final int j = (int) Math.floor(y + s);
        final double t = (i + j) * ((3.0 - Math.sqrt(3.0)) / 6.0);
        final double x0 = x - (i - t);
        final double y0 = y - (j - t);
        final int i1 = x0 > y0 ? 1 : 0;
        final int j1 = x0 > y0 ? 0 : 1;
        final double g2 = (3.0 - Math.sqrt(3.0)) / 6.0;
        final int ii = i & 0xFF;
        final int jj = j & 0xFF;
        final int gi0 = perm(perms, ii + perm(perms, jj)) % 12;
        final int gi1 = perm(perms, ii + i1 + perm(perms, jj + j1)) % 12;
        final int gi2 = perm(perms, ii + 1 + perm(perms, jj + 1)) % 12;
        final double n0 = corner(gi0, x0, y0);
        final double n1 = corner(gi1, x0 - i1 + g2, y0 - j1 + g2);
        final double n2 = corner(gi2, x0 - 1.0 + 2.0 * g2, y0 - 1.0 + 2.0 * g2);
        return (float) (70.0 * (n0 + n1 + n2));
    }

    /** {@code EndIslandFunction.getHeightValue} on a permutation table. */
    public static float endIslands(final byte[] perms, final int sectionX, final int sectionZ) {
        final int chunkX = sectionX / 2;
        final int chunkZ = sectionZ / 2;
        final int subSectionX = sectionX % 2;
        final int subSectionZ = sectionZ % 2;
        float doffs = -100.0F;
        for (int xo = -12; xo <= 12; xo++) {
            for (int zo = -12; zo <= 12; zo++) {
                final long totalChunkX = chunkX + xo;
                final long totalChunkZ = chunkZ + zo;
                if (totalChunkX * totalChunkX + totalChunkZ * totalChunkZ > 4096L
                    && sample2d(perms, totalChunkX, totalChunkZ) < -0.9F) {
                    final float islandSize = (Math.abs((float) totalChunkX) * 3439.0F + Math.abs((float) totalChunkZ) * 147.0F) % 13.0F + 9.0F;
                    final float xd = subSectionX - xo * 2;
                    final float zd = subSectionZ - zo * 2;
                    float value = 100.0F - (float) Math.sqrt(xd * xd + zd * zd) * islandSize;
                    value = Math.clamp(value, -100.0F, 80.0F);
                    doffs = Math.max(doffs, value);
                }
            }
        }
        return doffs;
    }

    // ---------------------------------------------------------------- biome corner

    /** {@code BiomeManager.getBiome}'s corner mask (bit 4 = x, bit 2 = y, bit 1 = z, first minimum wins). */
    public static int biomeAccess(final long theSeed, final int x, final int y, final int z) {
        final int var0 = x - 2;
        final int var1 = y - 2;
        final int var2 = z - 2;
        final int var3 = var0 >> 2;
        final int var4 = var1 >> 2;
        final int var5 = var2 >> 2;
        final double var6 = (var0 & 3) / 4.0;
        final double var7 = (var1 & 3) / 4.0;
        final double var8 = (var2 & 3) / 4.0;
        int found = 0;
        double smallest = Double.MAX_VALUE;
        for (int var11 = 0; var11 < 8; ++var11) {
            final boolean var12 = (var11 & 4) != 0;
            final boolean var13 = (var11 & 2) != 0;
            final boolean var14 = (var11 & 1) != 0;
            final long var15 = var12 ? var3 + 1 : var3;
            final long var16 = var13 ? var4 + 1 : var4;
            final long var17 = var14 ? var5 + 1 : var5;
            final double var18 = var12 ? var6 - 1.0 : var6;
            final double var19 = var13 ? var7 - 1.0 : var7;
            final double var20 = var14 ? var8 - 1.0 : var8;
            long var21 = theSeed * (theSeed * 6364136223846793005L + 1442695040888963407L) + var15;
            var21 = var21 * (var21 * 6364136223846793005L + 1442695040888963407L) + var16;
            var21 = var21 * (var21 * 6364136223846793005L + 1442695040888963407L) + var17;
            var21 = var21 * (var21 * 6364136223846793005L + 1442695040888963407L) + var15;
            var21 = var21 * (var21 * 6364136223846793005L + 1442695040888963407L) + var16;
            var21 = var21 * (var21 * 6364136223846793005L + 1442695040888963407L) + var17;
            final double var23 = fiddle(var21);
            var21 = var21 * (var21 * 6364136223846793005L + 1442695040888963407L) + theSeed;
            final double var25 = fiddle(var21);
            var21 = var21 * (var21 * 6364136223846793005L + 1442695040888963407L) + theSeed;
            final double var27 = fiddle(var21);
            final double distance = (var20 + var27) * (var20 + var27)
                + (var19 + var25) * (var19 + var25)
                + (var18 + var23) * (var18 + var23);
            if (smallest > distance) {
                found = var11;
                smallest = distance;
            }
        }
        return found;
    }

    static double fiddle(final long rval) {
        return (double) (((rval >> 24) & (1024 - 1)) - (1024 / 2)) * (0.9 / 1024.0);
    }
}