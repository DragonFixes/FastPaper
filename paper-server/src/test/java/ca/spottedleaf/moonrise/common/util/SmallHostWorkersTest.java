package ca.spottedleaf.moonrise.common.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class SmallHostWorkersTest {

    private static final String[] PROPERTIES = {
        "swift.smallHostChunkWorkers", "swift.asyncEntities", "swift.asyncEntities.threads", "swift.asyncTracker",
        "swift.asyncPathfinding", "swift.asyncPathfinding.threads"
    };

    @AfterEach
    void reset() {
        for (final String property : PROPERTIES) {
            System.clearProperty(property);
        }
    }

    @Test
    void offKeepsPaperDefault() {
        System.setProperty("swift.smallHostChunkWorkers", "false");
        for (int cores = 1; cores <= 64; cores++) {
            assertEquals(7, MoonriseCommon.swift$smallHostWorkers(cores, 7), "cores=" + cores);
        }
    }

    @Test
    void onByDefault() {
        assertEquals(3, MoonriseCommon.swift$smallHostWorkers(5, 1));
    }

    @Test
    void onRaisesOnlyFourToEightCores() {
        System.setProperty("swift.smallHostChunkWorkers", "true");
        assertEquals(1, MoonriseCommon.swift$smallHostWorkers(3, 1));
        assertEquals(2, MoonriseCommon.swift$smallHostWorkers(4, 1));
        assertEquals(3, MoonriseCommon.swift$smallHostWorkers(5, 1));
        assertEquals(4, MoonriseCommon.swift$smallHostWorkers(6, 1));
        assertEquals(5, MoonriseCommon.swift$smallHostWorkers(7, 1));
        assertEquals(5, MoonriseCommon.swift$smallHostWorkers(8, 2));
        assertEquals(4, MoonriseCommon.swift$smallHostWorkers(16, 4));
        // never lowers a larger default
        assertEquals(6, MoonriseCommon.swift$smallHostWorkers(5, 6));
    }

    @Test
    void enabledPoolsReserveCores() {
        System.setProperty("swift.smallHostChunkWorkers", "true");
        // the parallel tracker on its own: one core reserved for its short phase
        System.setProperty("swift.asyncTracker", "true");
        assertEquals(2, MoonriseCommon.swift$reservedCores(5));
        assertEquals(3, MoonriseCommon.swift$smallHostWorkers(5, 1));
        assertEquals(2, MoonriseCommon.swift$smallHostWorkers(4, 1));
        // async pathfinding runs continuously: its 2 threads are reserved
        System.setProperty("swift.asyncPathfinding", "true");
        assertEquals(4, MoonriseCommon.swift$reservedCores(5));
        assertEquals(1, MoonriseCommon.swift$smallHostWorkers(5, 1));
        assertEquals(4, MoonriseCommon.swift$smallHostWorkers(8, 2));
        System.clearProperty("swift.asyncPathfinding");
        // parallel entity ticking takes its whole pool (automatic = cores - 1, at most 8), which includes the tracker
        System.setProperty("swift.asyncEntities", "true");
        assertEquals(5, MoonriseCommon.swift$reservedCores(5));
        assertEquals(1, MoonriseCommon.swift$smallHostWorkers(5, 1));
        System.setProperty("swift.asyncEntities.threads", "2");
        assertEquals(3, MoonriseCommon.swift$reservedCores(5));
        assertEquals(2, MoonriseCommon.swift$smallHostWorkers(5, 1));
        assertEquals(5, MoonriseCommon.swift$smallHostWorkers(8, 1)); // 8 - 3 reserved = 5, the tracker shares the pool
    }
}
