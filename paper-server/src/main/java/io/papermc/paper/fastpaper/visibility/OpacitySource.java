package io.papermc.paper.fastpaper.visibility;

import org.jspecify.annotations.Nullable;

/** Read-only view of which cells block sight. Called from worker threads. */
@FunctionalInterface
interface OpacitySource {

    /**
     * Mask of the opaque cells of a section: {@link SectionBits#FULL} when its chunk is not loaded, {@code null} when
     * every cell is open. Sections above and below the build height are open, so they must return {@code null} too.
     * The returned array must never change afterwards.
     */
    long @Nullable [] opaque(int sectionX, int sectionY, int sectionZ);
}
