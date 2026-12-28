package io.papermc.paper.fastpaper.visibility;

import java.util.Arrays;

/** A masked chunk that one player has. Only {@link #reveal} may be used off the tick thread. */
final class ChunkView {

    final ChunkReveal reveal;
    /** The tick each section was last known to be in sight. */
    final int[] lastSeen;
    /** Position in the player's list of views. */
    int listIndex;

    ChunkView(final ChunkReveal reveal, final int tick) {
        this.reveal = reveal;
        this.lastSeen = new int[reveal.sectionCount()];
        Arrays.fill(this.lastSeen, tick);
    }
}
