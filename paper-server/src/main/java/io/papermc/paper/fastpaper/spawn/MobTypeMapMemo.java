package io.papermc.paper.fastpaper.spawn;

import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.common.misc.NearbyPlayers;
import io.papermc.paper.fastpaper.FastPaperVerify;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;

/**
 * FastPaper - one {@code NearbyPlayers#getPlayers(chunk, TICK_VIEW_DISTANCE)} lookup per run of consecutive
 * entities in the same chunk, for {@code ChunkMap#updatePlayerMobTypeMap}.
 * <p>
 * {@code NaturalSpawner#createState} walks every counted mob and asks
 * {@code ChunkMap#updatePlayerMobTypeMap(entity)} for the players, by chunk, that should have their
 * {@code mobCounts} bumped. Mobs are walked in the entity lookup's order, so many consecutive entities
 * share a chunk, and the lookup allocates nothing but still hashes the chunk key and walks the
 * {@code directByChunk} table. Within one {@code createState} call nothing can move a player: the loop
 * only reads entities, {@code updatePlayerMobTypeMap} only increments {@code ServerPlayer#mobCounts},
 * and {@code NearbyPlayers} is updated from the level tick's player movement ({@code ChunkMap#move} ->
 * {@code tickPlayer}), never from this loop.
 * <p>
 * A memo belongs to exactly one {@code createState} call: it is a local created at the start of the
 * call (and dropped at the end), so it cannot leak across ticks and cannot be shared between threads -
 * {@code createState} itself may run on a worker thread (async mob spawning) or from several levels in
 * parallel. It remembers only the last chunk key and its list, which is all a sorted entity walk reuses.
 * <p>
 * Same players, same increments, same order: the memo hands back the very {@link ReferenceList} the
 * lookup would. With {@code -Dfastpaper.verify=true} every hit also performs the lookup and reports a
 * mismatch unless it returns the identical list object. Disable with
 * {@code -Dfastpaper.mobTypeMapChunkMemo=false}.
 */
public final class MobTypeMapMemo {
    /** Patch 0200. Not final so tests can compare both paths. */
    public static volatile boolean enabled = Boolean.parseBoolean(System.getProperty("fastpaper.mobTypeMapChunkMemo", "true"));

    private long chunkKey;
    private boolean filled;
    private @Nullable ReferenceList<ServerPlayer> players;

    /**
     * {@code NearbyPlayers#getPlayers(pos, TICK_VIEW_DISTANCE)} for this level, from the memo when the
     * previous call asked for the same chunk.
     */
    public @Nullable ReferenceList<ServerPlayer> players(final ServerLevel level, final ChunkPos pos) {
        final long key = pos.longKey();
        if (this.filled && key == this.chunkKey) {
            if (FastPaperVerify.ENABLED) {
                final ReferenceList<ServerPlayer> real =
                    level.moonrise$getNearbyPlayers().getPlayers(pos, NearbyPlayers.NearbyMapType.TICK_VIEW_DISTANCE);
                FastPaperVerify.checked();
                if (real != this.players) {
                    FastPaperVerify.mismatch("mob type map chunk memo", "chunk " + pos + ": memo " + this.players + ", lookup " + real);
                }
                return real;
            }
            return this.players;
        }
        final ReferenceList<ServerPlayer> real =
            level.moonrise$getNearbyPlayers().getPlayers(pos, NearbyPlayers.NearbyMapType.TICK_VIEW_DISTANCE);
        this.chunkKey = key;
        this.players = real;
        this.filled = true;
        return real;
    }
}