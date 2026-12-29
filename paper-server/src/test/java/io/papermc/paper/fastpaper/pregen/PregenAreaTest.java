package io.papermc.paper.fastpaper.pregen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PregenAreaTest {

    @ParameterizedTest
    @CsvSource({
        "0, 0, 1500, false, 1000", "0, 0, 1500, true, 1000", "137, -2210, 900, false, 1", "-75, 33, 1200, true, 600",
        "0, 0, 800, false, 0", "0, 0, 800, true, 0", "8, 8, 640, false, 639"
    })
    void visitsEachChunkOfTheAreaOnce(final int x, final int z, final int radius, final boolean circle, final int inner) {
        final PregenArea area = new PregenArea(x, z, radius, circle, inner);
        final Set<Long> seen = new HashSet<>();
        for (long region = 0L; region < area.regionCount(); ++region) {
            for (final long key : area.chunksOf(region)) {
                assertTrue(seen.add(key), "visited twice");
                final int chunkX = CoordinateUtils.getChunkX(key);
                final int chunkZ = CoordinateUtils.getChunkZ(key);
                assertTrue(gap(chunkX, x) <= radius && gap(chunkZ, z) <= radius, "outside the radius");
                if (inner > 0) {
                    final long dx = gap(chunkX, x);
                    final long dz = gap(chunkZ, z);
                    final boolean outside = circle ? dx * dx + dz * dz >= (long) (inner - 1) * (inner - 1) : Math.max(dx, dz) >= inner;
                    assertTrue(outside, "inside the inner radius");
                }
            }
        }
        assertEquals(area.totalChunks(), seen.size());
    }

    /** Blocks between the centre and the nearest block of a chunk along one axis. */
    private static long gap(final int chunk, final int center) {
        final long low = ((long) chunk << 4) - center;
        return Math.max(0L, Math.max(low, -(low + 15L)));
    }
}
