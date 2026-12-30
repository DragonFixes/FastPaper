package io.papermc.paper.fastpaper.gametest;

import ca.spottedleaf.moonrise.patches.chunk_system.level.ChunkSystemServerLevel;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import net.minecraft.gametest.framework.GameTestHelper;

/**
 * FastPaper - ticket update ThreadLocal ({@code fastpaper.ticketUpdateThreadLocal}, patch 0249).
 * <p>
 * {@code ChunkHolderManager#processTicketUpdates} reads {@code BLOCK_TICKET_UPDATES} once per call now and reuses that
 * value for the block/unblock pair, instead of reading it a second time inside {@code blockTicketUpdates()}. The values
 * are the same by construction (only the current thread writes the ThreadLocal and nothing writes it in between), so what
 * this test pins down is the guard the read feeds: a blocked thread still refuses to process ticket updates, and the same
 * thread processes them again once it is unblocked. Both with the switch off and with it on. It cannot count the reads;
 * that is what the change is, not what it proves.
 */
public final class FastPaperTicketUpdateTests {
    private FastPaperTicketUpdateTests() {
    }

    private static ChunkHolderManager manager(final GameTestHelper helper) {
        return ((ChunkSystemServerLevel) helper.getLevel()).moonrise$getChunkTaskScheduler().chunkHolderManager;
    }

    private static void blockedThenUnblocked(final GameTestHelper helper, final String when) {
        final ChunkHolderManager manager = manager(helper);

        final Boolean before = manager.blockTicketUpdates();
        try {
            manager.processTicketUpdates();
            helper.fail(when + ": processTicketUpdates did not throw while ticket updates were blocked");
            return;
        } catch (final IllegalStateException expected) {
            // the guard is what the cached read feeds; it must still see TRUE
        } finally {
            manager.unblockTicketUpdates(before);
        }

        // and the same thread is usable again afterwards
        manager.processTicketUpdates();
    }

    static void blockedTicketUpdatesStillThrow(final GameTestHelper helper) {
        final boolean previous = ChunkHolderManager.TICKET_UPDATE_THREAD_LOCAL;
        try {
            ChunkHolderManager.TICKET_UPDATE_THREAD_LOCAL = false;
            blockedThenUnblocked(helper, "switch off");
            ChunkHolderManager.TICKET_UPDATE_THREAD_LOCAL = true;
            blockedThenUnblocked(helper, "switch on");
        } finally {
            ChunkHolderManager.TICKET_UPDATE_THREAD_LOCAL = previous;
        }
        helper.succeed();
    }
}