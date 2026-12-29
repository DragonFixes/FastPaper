package ca.spottedleaf.moonrise.common.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class AdaptiveChunkWorkersTest {

    private static int run(final AdaptiveChunkWorkers workers, final int checks, final double load, final boolean waiting, final int max) {
        int ret = -1;
        for (int i = 0; i < checks; ++i) {
            ret = workers.next(load, load, waiting, max);
        }
        return ret;
    }

    @Test
    void maximumByCores() {
        assertEquals(1, AdaptiveChunkWorkers.maxWorkers(1, 1));
        assertEquals(2, AdaptiveChunkWorkers.maxWorkers(2, 1));
        assertEquals(2, AdaptiveChunkWorkers.maxWorkers(3, 1));
        assertEquals(3, AdaptiveChunkWorkers.maxWorkers(4, 1));
        assertEquals(7, AdaptiveChunkWorkers.maxWorkers(8, 2));
        assertEquals(7, AdaptiveChunkWorkers.maxWorkers(9, 2));
        assertEquals(8, AdaptiveChunkWorkers.maxWorkers(16, 4));
        assertEquals(16, AdaptiveChunkWorkers.maxWorkers(64, 16));
        // never below the base count
        assertEquals(32, AdaptiveChunkWorkers.maxWorkers(128, 32));
    }

    @Test
    void growsOneByOneUpToTheMaximum() {
        final AdaptiveChunkWorkers workers = new AdaptiveChunkWorkers(1, 4);
        assertEquals(1, run(workers, AdaptiveChunkWorkers.GROW_CHECKS - 1, 0.1, true, 3));
        assertEquals(2, run(workers, 1, 0.1, true, 3));
        assertEquals(3, run(workers, AdaptiveChunkWorkers.GROW_CHECKS, 0.1, true, 3));
        assertEquals(3, run(workers, 50, 0.1, true, 3));
    }

    @Test
    void staysWithoutWaitingTasksOrWithBusyTicks() {
        final AdaptiveChunkWorkers workers = new AdaptiveChunkWorkers(1, 2);
        assertEquals(1, run(workers, 20, 0.1, false, 2));
        assertEquals(1, run(workers, 20, 0.5, true, 2));
        assertEquals(1, run(workers, 20, 1.5, true, 2));
    }

    @Test
    void longTicksRemoveEveryExtraWorkerAndStartTheCooldown() {
        final AdaptiveChunkWorkers workers = new AdaptiveChunkWorkers(1, 8);
        assertEquals(4, run(workers, 3 * AdaptiveChunkWorkers.GROW_CHECKS, 0.1, true, 7));
        assertEquals(4, workers.next(0.5, 0.5, true, 7));
        assertEquals(1, workers.next(AdaptiveChunkWorkers.SHRINK_FROM, 0.2, true, 7));
        assertEquals(1, run(workers, AdaptiveChunkWorkers.COOLDOWN_CHECKS - 1, 0.1, true, 7));
        assertEquals(2, run(workers, AdaptiveChunkWorkers.GROW_CHECKS, 0.1, true, 7));
    }

    @Test
    void followsAContainerThatLosesCores() {
        final AdaptiveChunkWorkers workers = new AdaptiveChunkWorkers(1, 4);
        assertEquals(3, run(workers, 2 * AdaptiveChunkWorkers.GROW_CHECKS, 0.1, true, 3));
        assertEquals(2, workers.next(0.1, 0.1, true, 2));
    }
}