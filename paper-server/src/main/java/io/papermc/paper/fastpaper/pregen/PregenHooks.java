package io.papermc.paper.fastpaper.pregen;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.bukkit.event.world.AsyncStructureSpawnEvent;
import org.jspecify.annotations.NullMarked;

/** What the chunk system asks about running pregeneration tasks. */
@NullMarked
public final class PregenHooks {
    private static final boolean DROP_EARLY_CHUNKS = Boolean.parseBoolean(System.getProperty("fastpaper.pregen.dropEarlyChunks", "true"));
    static final Set<ServerLevel> ACTIVE = ConcurrentHashMap.newKeySet();

    private PregenHooks() {
    }

    /**
     * Whether an unloading chunk can be thrown away instead of saved. Before the terrain step a chunk holds only
     * structure starts, references and biomes, which the seed alone decides, and no neighbour has written into it:
     * features need terrain. Generating it again gives the same chunk for less than writing and reading it back.
     * An older copy on disk stays valid, since later steps continue from any status.
     */
    public static boolean canDrop(final ServerLevel level, final ProtoChunk chunk) {
        if (!DROP_EARLY_CHUNKS || ACTIVE.isEmpty() || !ACTIVE.contains(level)) {
            return false;
        }
        if (!chunk.getPersistedStatus().isBefore(ChunkStatus.TERRAIN) || chunk.getBelowZeroRetrogen() != null
            || !chunk.getUpgradeData().isEmpty() || !chunk.persistentDataContainer.isEmpty() || !chunk.getEntities().isEmpty()) {
            return false;
        }
        // a plugin may decide differently the next time a structure is about to generate
        if (AsyncStructureSpawnEvent.getHandlerList().getRegisteredListeners().length != 0) {
            return false;
        }
        for (final StructureStart start : chunk.getAllStarts().values()) {
            if (start.getReferences() != 0) { // counted when a map or a search handed the structure out
                return false;
            }
        }
        return true;
    }
}