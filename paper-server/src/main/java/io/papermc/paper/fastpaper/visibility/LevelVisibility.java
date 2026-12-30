package io.papermc.paper.fastpaper.visibility;

import ca.spottedleaf.moonrise.common.PlatformHooks;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongLists;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * The visibility state of one level. Levels may tick at the same time, so nothing here is shared between them. Everything
 * runs on the level's tick thread, except for block changes, which may also come from parallel entity ticks.
 */
public final class LevelVisibility {

    /** Changes recorded per tick. With more than this, every player is updated. */
    private static final int MAX_CHANGES = 2048;

    /** Time that immediate sweeps may take per tick. Later ones go to the workers. */
    private static final long SYNC_BUDGET_NANOS = 4_000_000L;
    /** The same for players who would otherwise stand inside blocks: after joining, teleporting or falling behind. */
    private static final long URGENT_SYNC_BUDGET_NANOS = 15_000_000L;

    /**
     * {@code fastpaper.lazyVisibilityMasks}: chunks that load away from every player are not read until a player comes near.
     * An unread chunk counts as missing, which hides more and never less.
     */
    private static final boolean LAZY_MASKS = Boolean.parseBoolean(System.getProperty("fastpaper.lazyVisibilityMasks", "true"));
    /**
     * Chunks read around a player beyond the send distance. A sweep looks 2 chunks beyond it and ground heights depend on
     * one more; the last one covers movement within a tick.
     */
    private static final int READ_MARGIN = 4;

    final ServerLevel level;
    final WorldVisibility world;
    final int minSectionY;
    final int maxSectionY;

    private volatile int tick;
    private long syncNanos;

    // Guarded by this object.
    private LongArrayList opened = new LongArrayList();
    private LongArrayList closed = new LongArrayList();
    private LongArrayList loaded = new LongArrayList();
    private boolean overflow;

    /** Loaded chunks that were not read yet, by chunk key. Guarded by itself. */
    private final Long2ObjectOpenHashMap<LevelChunk> unread = new Long2ObjectOpenHashMap<>();

    LevelVisibility(final ServerLevel level) {
        this.level = level;
        this.world = new WorldVisibility(level);
        this.minSectionY = level.getMinSectionY();
        this.maxSectionY = level.getMaxSectionY();
    }

    /**
     * What happened to the masks since the last tick.
     *
     * @param opened cells that a line of sight may pass now, or that held a valuable
     * @param closed cells that became opaque
     * @param loaded keys of loaded chunks
     * @param overflow whether the lists are incomplete
     */
    record Changes(LongList opened, LongList closed, LongList loaded, boolean overflow) {
        static final Changes NONE = new Changes(LongLists.EMPTY_LIST, LongLists.EMPTY_LIST, LongLists.EMPTY_LIST, false);
    }

    int currentTick() {
        return this.tick;
    }

    void chunkLoaded(final LevelChunk chunk) {
        final int cx = chunk.getPos().x();
        final int cz = chunk.getPos().z();
        if (LAZY_MASKS) {
            synchronized (this.unread) {
                if (!this.world.hasChunk(cx, cz) && !this.isNearPlayer(cx, cz)) {
                    this.unread.put(CoordinateUtils.getChunkKey(cx, cz), chunk);
                    return;
                }
                this.unread.remove(CoordinateUtils.getChunkKey(cx, cz));
            }
        }
        this.readChunk(chunk);
    }

    void chunkUnloaded(final LevelChunk chunk) {
        synchronized (this.unread) {
            this.unread.remove(CoordinateUtils.getChunkKey(chunk.getPos().x(), chunk.getPos().z()), chunk);
        }
        this.world.chunkUnloaded(chunk);
    }

    private static int readRadius(final ServerPlayer player) {
        return Math.clamp(PlatformHooks.get().getSendViewDistance(player), 2, 32) + READ_MARGIN;
    }

    private boolean isNearPlayer(final int cx, final int cz) {
        for (final ServerPlayer player : this.level.players()) {
            final int radius = readRadius(player);
            if (Math.abs((player.getBlockX() >> 4) - cx) <= radius && Math.abs((player.getBlockZ() >> 4) - cz) <= radius) {
                return true;
            }
        }
        return false;
    }

    /** Reads the unread chunks around a player. Does nothing unless the player changed chunk or view distance. */
    void readAround(final PlayerVisibility state) {
        if (!LAZY_MASKS) {
            return;
        }
        final int centerX = state.player.getBlockX() >> 4;
        final int centerZ = state.player.getBlockZ() >> 4;
        final int radius = readRadius(state.player);
        if (state.readRadius == radius && state.readX == centerX && state.readZ == centerZ) {
            return;
        }
        state.readRadius = radius;
        state.readX = centerX;
        state.readZ = centerZ;

        final List<LevelChunk> chunks = new ArrayList<>();
        synchronized (this.unread) {
            if (this.unread.isEmpty()) {
                return;
            }
            for (int cz = centerZ - radius; cz <= centerZ + radius; cz++) {
                for (int cx = centerX - radius; cx <= centerX + radius; cx++) {
                    final LevelChunk chunk = this.unread.remove(CoordinateUtils.getChunkKey(cx, cz));
                    if (chunk != null) {
                        chunks.add(chunk);
                    }
                }
            }
        }
        for (final LevelChunk chunk : chunks) {
            this.readChunk(chunk);
        }
    }

    private void readChunk(final LevelChunk chunk) {
        final int before = this.world.changeCount();
        this.world.chunkLoaded(chunk);
        if (this.world.changeCount() != before) {
            synchronized (this) {
                if (this.loaded.size() < MAX_CHANGES) {
                    this.loaded.add(CoordinateUtils.getChunkKey(chunk.getPos().x(), chunk.getPos().z()));
                } else {
                    this.overflow = true;
                }
            }
        }
    }

    void blockChanged(final BlockPos pos, final BlockState old, final BlockState now) {
        final int x = pos.getX();
        final int y = pos.getY();
        final int z = pos.getZ();
        final boolean wasValuable = SectionBits.get(this.world.valuables(x >> 4, y >> 4, z >> 4), x, y, z);
        if (!this.world.blockChanged(pos, old, now)) {
            return;
        }
        final boolean isOpaque = SectionBits.get(this.world.opaque(x >> 4, y >> 4, z >> 4), x, y, z);
        synchronized (this) {
            final LongArrayList changes = isOpaque && !wasValuable ? this.closed : this.opened;
            if (changes.size() < MAX_CHANGES) {
                changes.add(BlockPos.asLong(x, y, z));
            } else {
                this.overflow = true;
            }
        }
    }

    private synchronized Changes takeChanges() {
        if (this.opened.isEmpty() && this.closed.isEmpty() && this.loaded.isEmpty()) {
            return Changes.NONE;
        }
        final Changes changes = new Changes(this.opened, this.closed, this.loaded, this.overflow);
        this.opened = new LongArrayList();
        this.closed = new LongArrayList();
        this.loaded = new LongArrayList();
        this.overflow = false;
        return changes;
    }

    void tick() {
        // Only this thread writes the counter.
        this.tick = this.tick + 1;
        this.syncNanos = 0L;
        final Changes changes = this.takeChanges();
        for (final ServerPlayer player : this.level.players()) {
            final PlayerVisibility state = player.fastpaper$visibility;
            if (state != null && state.level == this && player.connection != null) {
                this.readAround(state);
                state.tick(changes);
            }
        }
    }

    boolean maySweepNow(final boolean urgent) {
        return this.syncNanos < (urgent ? URGENT_SYNC_BUDGET_NANOS : SYNC_BUDGET_NANOS);
    }

    void addSyncTime(final long nanos) {
        this.syncNanos += nanos;
    }
}
