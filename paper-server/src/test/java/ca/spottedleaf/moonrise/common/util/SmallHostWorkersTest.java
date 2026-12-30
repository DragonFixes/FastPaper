package ca.spottedleaf.moonrise.common.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class SmallHostWorkersTest {

    private static final String[] PROPERTIES = {
        "fastpaper.smallHostChunkWorkers", "fastpaper.asyncEntities", "fastpaper.asyncEntities.threads", "fastpaper.asyncTracker",
        "fastpaper.asyncPathfinding", "fastpaper.asyncPathfinding.threads"
    };

    @AfterEach
    void reset() {
        for (final String property : PROPERTIES) {
            System.clearProperty(property);
        }
    }

    @Test
    void offKeepsPaperDefault() {
        System.setProperty("fastpaper.smallHostChunkWorkers", "false");
        for (int cores = 1; cores <= 64; cores++) {
            assertEquals(7, MoonriseCommon.fastpaper$smallHostWorkers(cores, 7), "cores=" + cores);
        }
    }

    @Test
    void onByDefault() {
        assertEquals(3, MoonriseCommon.fastpaper$smallHostWorkers(5, 1));
    }

    @Test
    void onRaisesOnlyFourToEightCores() {
        System.setProperty("fastpaper.smallHostChunkWorkers", "true");
        assertEquals(1, MoonriseCommon.fastpaper$smallHostWorkers(3, 1));
        assertEquals(2, MoonriseCommon.fastpaper$smallHostWorkers(4, 1));
        assertEquals(3, MoonriseCommon.fastpaper$smallHostWorkers(5, 1));
        assertEquals(4, MoonriseCommon.fastpaper$smallHostWorkers(6, 1));
        assertEquals(5, MoonriseCommon.fastpaper$smallHostWorkers(7, 1));
        assertEquals(5, MoonriseCommon.fastpaper$smallHostWorkers(8, 2));
        assertEquals(4, MoonriseCommon.fastpaper$smallHostWorkers(16, 4));
        // never lowers a larger default
        assertEquals(6, MoonriseCommon.fastpaper$smallHostWorkers(5, 6));
    }

    @Test
    void enabledPoolsReserveCores() {
        System.setProperty("fastpaper.smallHostChunkWorkers", "true");
        // the parallel tracker on its own: one core reserved for its short phase
        System.setProperty("fastpaper.asyncTracker", "true");
        assertEquals(2, MoonriseCommon.fastpaper$reservedCores(5));
        assertEquals(3, MoonriseCommon.fastpaper$smallHostWorkers(5, 1));
        assertEquals(2, MoonriseCommon.fastpaper$smallHostWorkers(4, 1));
        // async pathfinding runs continuously: its 2 threads are reserved
        System.setProperty("fastpaper.asyncPathfinding", "true");
        assertEquals(4, MoonriseCommon.fastpaper$reservedCores(5));
        assertEquals(1, MoonriseCommon.fastpaper$smallHostWorkers(5, 1));
        assertEquals(4, MoonriseCommon.fastpaper$smallHostWorkers(8, 2));
        System.clearProperty("fastpaper.asyncPathfinding");
        // parallel entity ticking takes its whole pool (automatic = cores - 1, at most 8), which includes the tracker
        System.setProperty("fastpaper.asyncEntities", "true");
        assertEquals(5, MoonriseCommon.fastpaper$reservedCores(5));
        assertEquals(1, MoonriseCommon.fastpaper$smallHostWorkers(5, 1));
        System.setProperty("fastpaper.asyncEntities.threads", "2");
        assertEquals(3, MoonriseCommon.fastpaper$reservedCores(5));
        assertEquals(2, MoonriseCommon.fastpaper$smallHostWorkers(5, 1));
        assertEquals(5, MoonriseCommon.fastpaper$smallHostWorkers(8, 1)); // 8 - 3 reserved = 5, the tracker shares the pool
    }
}
