package io.papermc.paper.fastpaper.pregen;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.nbt.visitors.FieldSelector;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.jspecify.annotations.NullMarked;

/** Reads from the region files how far chunks are generated, without loading them. */
@NullMarked
final class ChunkScan {
    enum Saved {
        /** Not saved, or saved before generation finished. */
        INCOMPLETE,
        FULL,
        /** Saved, but its status cannot be read; loading the chunk settles it. */
        UNKNOWN
    }

    private ChunkScan() {
    }

    /** True when no region file covers the chunk, so none of that region's chunks are saved. */
    static boolean regionMissing(final ServerLevel level, final long chunkKey) {
        try {
            return storage(level).moonrise$getRegionFileIfExists(CoordinateUtils.getChunkX(chunkKey), CoordinateUtils.getChunkZ(chunkKey)) == null;
        } catch (final Exception e) {
            return false;
        }
    }

    static Saved read(final ServerLevel level, final long chunkKey) {
        final int chunkX = CoordinateUtils.getChunkX(chunkKey);
        final int chunkZ = CoordinateUtils.getChunkZ(chunkKey);
        try {
            final RegionFileStorage storage = storage(level);
            final me.earthme.luminol.data.RegionFile region = storage.moonrise$getRegionFileIfExists(chunkX, chunkZ);
            final ChunkPos pos = new ChunkPos(chunkX, chunkZ);
            if (region == null || !region.hasChunk(pos)) {
                return Saved.INCOMPLETE;
            }
            // Parsing stops at the last wanted field, so each scan asks for one only.
            final CollectFields fields = new CollectFields(new FieldSelector(StringTag.TYPE, "Status"));
            storage.scanChunk(pos, fields);
            String status = fields.getResult() instanceof final CompoundTag tag ? tag.getStringOr("Status", "") : "";
            if (status.isEmpty()) {
                // chunks from before 1.18 keep their status under "Level"
                final CollectFields old = new CollectFields(new FieldSelector("Level", StringTag.TYPE, "Status"));
                storage.scanChunk(pos, old);
                status = old.getResult() instanceof final CompoundTag tag ? tag.getCompoundOrEmpty("Level").getStringOr("Status", "") : "";
            }
            if (status.isEmpty()) {
                return Saved.UNKNOWN;
            }
            return status.equals("minecraft:full") || status.equals("full") ? Saved.FULL : Saved.INCOMPLETE;
        } catch (final Exception e) {
            return Saved.UNKNOWN;
        }
    }

    private static RegionFileStorage storage(final ServerLevel level) {
        return MoonriseRegionFileIO.getControllerFor(level, MoonriseRegionFileIO.RegionFileType.CHUNK_DATA).getCache();
    }
}
