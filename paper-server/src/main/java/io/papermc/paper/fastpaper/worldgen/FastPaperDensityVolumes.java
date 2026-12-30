package io.papermc.paper.fastpaper.worldgen;

import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;

/** FastPaper - copies between a density volume's buffer and a sub-volume on the same grid (lazy section density). */
public final class FastPaperDensityVolumes {

    private FastPaperDensityVolumes() {
    }

    /** Copies the values of a sub-volume into their places in the full volume's buffer. */
    public static void scatter(final DensityVolume volume, final DensityVolume sub, final DensityBuffer subBuffer, final DensityBuffer out) {
        final int offX = (sub.minBlockX() - volume.minBlockX()) / volume.stepBlockX();
        final int offY = (sub.minBlockY() - volume.minBlockY()) / volume.stepBlockY();
        final int offZ = (sub.minBlockZ() - volume.minBlockZ()) / volume.stepBlockZ();
        final int subY = sub.sizeY();
        final float[] src = subBuffer.values;
        final float[] dst = out.values;
        int j = 0;
        for (int z = 0; z < sub.sizeZ(); z++) {
            for (int x = 0; x < sub.sizeX(); x++) {
                System.arraycopy(src, j, dst, volume.indexUnchecked(offX + x, offY, offZ + z), subY);
                j += subY;
            }
        }
    }

    /**
     * Copies a sub-volume out of a cached full volume when {@code sub} lies on its grid; returns false when it does not
     * (then the caller samples as usual).
     */
    public static boolean gather(final DensityVolume cached, final DensityBuffer cachedBuffer, final DensityVolume sub, final DensityBuffer out) {
        if (cached.stepBlockX() != sub.stepBlockX() || cached.stepBlockY() != sub.stepBlockY() || cached.stepBlockZ() != sub.stepBlockZ()) {
            return false;
        }
        final int dx = sub.minBlockX() - cached.minBlockX();
        final int dy = sub.minBlockY() - cached.minBlockY();
        final int dz = sub.minBlockZ() - cached.minBlockZ();
        if (dx < 0 || dy < 0 || dz < 0 || dx % sub.stepBlockX() != 0 || dy % sub.stepBlockY() != 0 || dz % sub.stepBlockZ() != 0) {
            return false;
        }
        final int offX = dx / sub.stepBlockX();
        final int offY = dy / sub.stepBlockY();
        final int offZ = dz / sub.stepBlockZ();
        if (offX + sub.sizeX() > cached.sizeX() || offY + sub.sizeY() > cached.sizeY() || offZ + sub.sizeZ() > cached.sizeZ()) {
            return false;
        }
        final int subY = sub.sizeY();
        final float[] src = cachedBuffer.values;
        final float[] dst = out.values;
        int j = 0;
        for (int z = 0; z < sub.sizeZ(); z++) {
            for (int x = 0; x < sub.sizeX(); x++) {
                System.arraycopy(src, cached.indexUnchecked(offX + x, offY, offZ + z), dst, j, subY);
                j += subY;
            }
        }
        return true;
    }
}
