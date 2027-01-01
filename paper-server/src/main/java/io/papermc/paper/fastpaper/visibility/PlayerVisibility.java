package io.papermc.paper.fastpaper.visibility;

import ca.spottedleaf.concurrentutil.collection.iterator.BaseLongIterator;
import ca.spottedleaf.concurrentutil.map.concurrent.longs.ConcurrentChainedLong2LongHashTable;
import ca.spottedleaf.concurrentutil.map.concurrent.longs.ConcurrentChainedLong2ReferenceHashTable;
import ca.spottedleaf.moonrise.common.PlatformHooks;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.common.util.TickThread;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.dreeam.leaf.config.modules.misc.VisibilityAntiXray;
import org.jspecify.annotations.Nullable;

/**
 * What one player can see and has been shown of one level. It is dropped when the player leaves the level, and with it
 * the result of a job that is still running.
 *
 * <p>Everything runs on the level's tick thread, except where noted. A full sweep runs on a worker, one at a time. When
 * the player would run into masked blocks before that is done, a sweep with a small radius fills in immediately.</p>
 *
 * <p>A chunk is masked for the player exactly while it has a {@link ChunkView}. The mask of a view is always changed
 * before the packets that show the change are sent.</p>
 */
public final class PlayerVisibility {

    private static final String BYPASS_PERMISSION = "fastpaper.antixray.bypass";
    private static final int PERMISSION_CHECK_TICKS = 20;

    /** Radius in chunks of immediate sweeps. */
    private static final int NEAR_RADIUS = 3;
    /** Distance in blocks within which a change is answered with an immediate sweep. */
    private static final int NEAR_CHANGE_DISTANCE = 32;
    /** Immediate sweeps in a row that may show nothing new before changes such as piston clocks get fewer of them. */
    private static final int USELESS_NEAR_SWEEPS = 3;

    /** How many ticks of movement the eye box covers in advance, and the most blocks this may add. */
    private static final int LOOK_AHEAD_TICKS = 10;
    private static final int MAX_LOOK_AHEAD = 16;
    /** Movement per tick above this is a teleport. */
    private static final double MAX_SPEED = 10.0;

    private static final int MIN_DIRTY_INTERVAL = 4;
    private static final int STALE_INTERVAL = 20;

    /** {@code fastpaper.visibilityPacketLimit}: whether what is shown and hidden per tick is limited by its size. */
    private static final boolean LIMIT_PACKETS = Boolean.parseBoolean(System.getProperty("fastpaper.visibilityPacketLimit", "true"));
    /** Far above what one tick can send, and safe to add to. */
    private static final int NO_LIMIT = Integer.MAX_VALUE / 2;

    /**
     * Most bytes, before compression, of block changes sent per tick for sections that came into sight further away than
     * {@link #NEAR_REVEAL_DISTANCE}. A large cave is several megabytes, which would hold up every other packet of the
     * player if it was sent at once.
     */
    private static final int REVEAL_BYTES_PER_TICK = LIMIT_PACKETS ? 48 << 10 : NO_LIMIT;
    /** The same for block changes and light together. */
    private static final int BYTES_PER_TICK = LIMIT_PACKETS ? 72 << 10 : NO_LIMIT;
    /** Hiding is never urgent, so it gets less, and nothing while there is something to show. */
    private static final int HIDE_BYTES_PER_TICK = LIMIT_PACKETS ? 16 << 10 : NO_LIMIT;
    /** Sections within this many blocks of the eye are shown at once, whatever their size. */
    private static final int NEAR_REVEAL_DISTANCE = 16;
    /** Light further away waits this many ticks for more changes around it, so that it is sent once and not with each. */
    private static final int RELIGHT_DELAY = 5;
    private static final int RESENDS_PER_TICK = 8;
    /** Every view is checked for hiding once in this many ticks. */
    private static final int HIDE_CHECK_TICKS = 20;

    /** How long an entity stays tracked after it went out of sight. */
    private static final int ENTITY_LINGER_TICKS = 40;
    /** Least ticks between two updates of the time an entity was seen, so that most checks only read. */
    private static final int ENTITY_SEEN_UPDATE_TICKS = 10;
    private static final long NEVER = Long.MIN_VALUE / 2;
    /** Entities touching more cells than this only need a visible cell in one of their sections. */
    private static final int MAX_ENTITY_CELLS = 512;

    private static final int MAX_FAKE_BLOCKS = 4096;

    final ServerPlayer player;
    final LevelVisibility level;

    /** Where {@link LevelVisibility#readAround} last ran for this player, and how far. */
    int readRadius = -1;
    int readX;
    int readZ;

    /** By chunk key. Read from any thread. */
    private final ConcurrentChainedLong2ReferenceHashTable<ChunkView> views = new ConcurrentChainedLong2ReferenceHashTable<>();
    private final ArrayList<ChunkView> viewList = new ArrayList<>();

    /** Result of the last full sweep. Read from any thread. */
    private volatile @Nullable VisibleSet full;
    /** Result of an immediate sweep that is newer than {@link #full}. Read from any thread. */
    private volatile @Nullable VisibleSet near;
    private @Nullable EyeBox fullBox;
    private @Nullable EyeBox nearBox;
    private int nearSequence;
    private int nearTick = Integer.MIN_VALUE;
    private int nearChangeCount;
    private int uselessNearSweeps;
    private int nextNearSweep;

    private volatile boolean bypass;
    private boolean permitted;
    private int nextPermissionCheck;
    private LongArrayList resends = new LongArrayList();

    private double speedX;
    private double speedY;
    private double speedZ;
    private @Nullable Vec3 lastEye;

    private @Nullable SweepJob job;
    private int lastJobTick;
    private @Nullable Vec3 sweepEye;
    private @Nullable Vec3 rayEye;
    private int sweepRadius;
    /** A sweep is needed at once, soon, or some time. */
    private boolean urgent;
    private boolean dirty;
    private boolean stale;

    private LongArrayList valuables = new LongArrayList();
    private boolean untestedValuables;
    private List<SweepJob.Cells> pending = List.of();
    private int pendingIndex;

    private int hideCursor;

    /** Light to send again, by chunk key. */
    private final Long2ObjectOpenHashMap<Relight> relights = new Long2ObjectOpenHashMap<>();
    /** Size of what was sent since the end of the last tick, before compression. */
    private int sentBytes;

    /** When each entity was last seen, by entity id. Used by tracker threads. */
    private final ConcurrentChainedLong2LongHashTable seenEntities = new ConcurrentChainedLong2LongHashTable();

    /** Hidden cells that hold a block a plugin sent. Guarded by itself. */
    private final LongOpenHashSet fakeBlocks = new LongOpenHashSet();

    /** The thread that is sending this class's own packets, which are not filtered. */
    private volatile @Nullable Thread sender;

    /**
     * Light sections of one chunk that the client does not have or may have wrong.
     *
     * @param since the tick the first of them was noted
     */
    private record Relight(BitSet sections, int since) {
    }

    PlayerVisibility(final ServerPlayer player, final LevelVisibility level) {
        this.player = player;
        this.level = level;
        this.lastJobTick = level.currentTick() - STALE_INTERVAL;
        this.nextPermissionCheck = level.currentTick();
        this.bypass = this.shouldBypass();
    }

    // ------------------------------------------------------------------ sending

    boolean isSending() {
        return this.sender == Thread.currentThread();
    }

    private void send(final Packet<?> packet) {
        final Thread previous = this.sender;
        this.sender = Thread.currentThread();
        try {
            this.player.connection.send(packet);
        } finally {
            this.sender = previous;
        }
    }

    @Nullable ClientboundLevelChunkWithLightPacket chunkPacket(final LevelChunk chunk) {
        final int cx = chunk.getPos().x();
        final int cz = chunk.getPos().z();
        if (this.bypass) {
            this.forget(cx, cz);
            return null;
        }
        final WorldVisibility world = this.level.world;
        this.level.readAround(this);
        this.level.readForSending(chunk);

        final Vec3 eye = this.player.getEyePosition();
        if (chunkDistance(cx, cz, eye) <= NEAR_RADIUS) {
            if (!this.isInSweptBox(eye)) {
                this.sweepNear(eye, true);
            } else if (this.nearTick != this.level.currentTick() && this.nearChangeCount != world.changeCount()) {
                this.sweepNear(eye, false);
            }
        }

        final ChunkView old = this.views.get(CoordinateUtils.getChunkKey(cx, cz));
        final VisibleSet full = this.full;
        final VisibleSet near = this.near;
        final int minSectionY = this.level.minSectionY;
        final ChunkReveal reveal = new ChunkReveal(cx, cz, minSectionY, this.level.maxSectionY - minSectionY + 1);
        for (int i = 0; i < reveal.sectionCount(); i++) {
            long[] mask = old == null ? null : old.reveal.revealed(i);
            mask = SectionBits.or(mask, SweepJob.missing(world, full, cx, minSectionY + i, cz, mask, eye.x, eye.y, eye.z, null));
            if (near != null) {
                mask = SectionBits.or(mask, SweepJob.missing(world, near, cx, minSectionY + i, cz, mask, eye.x, eye.y, eye.z, null));
            }
            reveal.set(i, mask);
        }
        this.addView(new ChunkView(reveal, this.level.currentTick()));
        // The packet has the light of everything that is shown.
        this.relights.remove(CoordinateUtils.getChunkKey(cx, cz));
        // The next sweep collects the valuables in this chunk.
        this.dirty = true;
        return MaskedChunkPackets.create(chunk, world, reveal);
    }

    private void addView(final ChunkView view) {
        final ChunkView old = this.views.put(CoordinateUtils.getChunkKey(view.reveal.cx, view.reveal.cz), view);
        if (old != null) {
            view.listIndex = old.listIndex;
            this.viewList.set(old.listIndex, view);
        } else {
            view.listIndex = this.viewList.size();
            this.viewList.add(view);
        }
    }

    void forget(final int cx, final int cz) {
        final long key = CoordinateUtils.getChunkKey(cx, cz);
        final ChunkView view = this.views.remove(key);
        if (view == null) {
            return;
        }
        this.relights.remove(key);
        final ChunkView last = this.viewList.removeLast();
        if (last != view) {
            last.listIndex = view.listIndex;
            this.viewList.set(view.listIndex, last);
        }
        synchronized (this.fakeBlocks) {
            if (!this.fakeBlocks.isEmpty()) {
                this.fakeBlocks.removeIf((final long pos) -> BlockPos.getX(pos) >> 4 == cx && BlockPos.getZ(pos) >> 4 == cz);
            }
        }
    }

    // ------------------------------------------------------------------ tick

    void tick(final LevelVisibility.Changes changes) {
        final int now = this.level.currentTick();
        this.updateBypass(now);
        this.resendChunks();

        final Vec3 eye = this.player.getEyePosition();
        this.updateSpeed(eye);
        if (this.bypass || this.viewList.isEmpty()) {
            return;
        }

        final SweepJob job = this.job;
        if (job != null && job.isDone()) {
            this.job = null;
            this.finish(job);
        }

        final boolean changedNearby = this.applyChanges(changes, eye);
        if (!this.isInSweptBox(eye)) {
            this.urgent = true;
            this.sweepNear(eye, true);
        } else if (changedNearby && now - this.nextNearSweep >= 0) {
            this.sweepAfterChange(now, eye);
        }

        for (; this.pendingIndex < this.pending.size(); this.pendingIndex++) {
            final SweepJob.Cells cells = this.pending.get(this.pendingIndex);
            if (this.sentBytes >= REVEAL_BYTES_PER_TICK && !isNear(cells.sectionX(), cells.sectionY(), cells.sectionZ(), eye)) {
                break;
            }
            this.reveal(cells);
        }
        this.startJob(now, eye);
        this.hideUnseen(now, eye);
        this.sendRelights(now, eye);
        this.sentBytes = 0;
        if (now % 100 == 0) {
            this.forgetEntities(now);
        }
    }

    private void updateSpeed(final Vec3 eye) {
        final Vec3 last = this.lastEye;
        this.lastEye = eye;
        if (last == null || last.distanceToSqr(eye) > MAX_SPEED * MAX_SPEED) {
            this.speedX = 0.0;
            this.speedY = 0.0;
            this.speedZ = 0.0;
        } else {
            this.speedX = eye.x - last.x;
            this.speedY = eye.y - last.y;
            this.speedZ = eye.z - last.z;
        }
    }

    /** Marks what the changes require; true if one of them may open up something close to the player. */
    private boolean applyChanges(final LevelVisibility.Changes changes, final Vec3 eye) {
        if (changes.overflow()) {
            this.urgent = true;
            return true;
        }

        // Sight can only spread through a cell that was in sight itself while it was opaque.
        boolean nearby = false;
        final LongList opened = changes.opened();
        for (int i = 0; i < opened.size() && !nearby; i++) {
            final long pos = opened.getLong(i);
            final int x = BlockPos.getX(pos);
            final int y = BlockPos.getY(pos);
            final int z = BlockPos.getZ(pos);
            if (this.isInSight(x, y, z)) {
                this.dirty = true;
                nearby = Math.abs(x - eye.x) <= NEAR_CHANGE_DISTANCE
                    && Math.abs(y - eye.y) <= NEAR_CHANGE_DISTANCE
                    && Math.abs(z - eye.z) <= NEAR_CHANGE_DISTANCE;
            }
        }

        final LongList closed = changes.closed();
        for (int i = 0; i < closed.size() && !this.stale; i++) {
            final long pos = closed.getLong(i);
            this.stale = this.isInSight(BlockPos.getX(pos), BlockPos.getY(pos), BlockPos.getZ(pos));
        }

        final LongList loaded = changes.loaded();
        for (int i = 0; i < loaded.size() && !this.dirty; i++) {
            final long key = loaded.getLong(i);
            this.dirty = this.mayAffect(CoordinateUtils.getChunkX(key), CoordinateUtils.getChunkZ(key));
        }
        return nearby;
    }

    /** Whether a chunk that loaded lies next to something in sight. A missing chunk counts as solid, so its border was in sight. */
    private boolean mayAffect(final int cx, final int cz) {
        final VisibleSet full = this.full;
        if (full == null) {
            return true;
        }
        for (int sy = this.level.minSectionY; sy <= this.level.maxSectionY; sy++) {
            if (full.section(cx, sy, cz) != null) {
                return true;
            }
        }
        // Loading also changes the ground heights of the chunks around it.
        for (int z = cz - 1; z <= cz + 1; z++) {
            for (int x = cx - 1; x <= cx + 1; x++) {
                if (this.views.get(CoordinateUtils.getChunkKey(x, z)) != null) {
                    return true;
                }
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ sweeps

    private boolean isInSweptBox(final Vec3 eye) {
        return contains(this.nearBox, eye, 0) || contains(this.fullBox, eye, 0);
    }

    private static boolean contains(final @Nullable EyeBox box, final Vec3 eye, final int extra) {
        return box != null
            && eye.x >= box.minX() - extra && eye.x < box.maxX() + 1 + extra
            && eye.y >= box.minY() - extra && eye.y < box.maxY() + 1 + extra
            && eye.z >= box.minZ() - extra && eye.z < box.maxZ() + 1 + extra;
    }

    private EyeBox eyeBox(final Vec3 eye) {
        final int margin = VisibilityAntiXray.eyeMargin;
        final int x = Mth.floor(eye.x);
        final int y = Mth.floor(eye.y);
        final int z = Mth.floor(eye.z);
        final int aheadX = lookAhead(this.speedX, margin);
        final int aheadY = lookAhead(this.speedY, margin);
        final int aheadZ = lookAhead(this.speedZ, margin);
        return new EyeBox(
            x, y, z,
            x - margin + Math.min(aheadX, 0), y - margin + Math.min(aheadY, 0), z - margin + Math.min(aheadZ, 0),
            x + margin + Math.max(aheadX, 0), y + margin + Math.max(aheadY, 0), z + margin + Math.max(aheadZ, 0)
        );
    }

    /** The part of the expected movement that the margin does not cover. Walking stays within half the margin. */
    private static int lookAhead(final double speed, final int margin) {
        final double distance = Math.abs(speed) * LOOK_AHEAD_TICKS - margin * 0.5;
        return distance <= 0.0 ? 0 : (int) Math.signum(speed) * Math.min(Mth.ceil(distance), MAX_LOOK_AHEAD);
    }

    /** An immediate sweep after a change close to the player. Changes that keep showing nothing new get fewer of them. */
    private void sweepAfterChange(final int now, final Vec3 eye) {
        final int sequence = this.nearSequence;
        if (this.sweepNear(eye, false)) {
            this.uselessNearSweeps = 0;
        } else if (this.nearSequence != sequence && ++this.uselessNearSweeps > USELESS_NEAR_SWEEPS) {
            this.nextNearSweep = now + MIN_DIRTY_INTERVAL;
        }
    }

    /**
     * Sweeps the surroundings of the player and reveals what is close, as far as this tick's time budget allows. A full
     * sweep follows and brings the rest. True if there was anything new in sight.
     */
    private boolean sweepNear(final Vec3 eye, final boolean urgent) {
        if (!this.level.maySweepNow(urgent)) {
            this.urgent = true;
            return false;
        }
        final long start = System.nanoTime();
        if (!contains(this.fullBox, eye, MAX_LOOK_AHEAD)) {
            // The player is somewhere else now, and entities there must no longer count as in sight.
            this.full = null;
            this.fullBox = null;
        }
        final WorldVisibility world = this.level.world;
        final EyeBox box = this.eyeBox(eye);
        this.nearChangeCount = world.changeCount();
        final VisibleSet visible = VisibilitySweep.compute(world, box, NEAR_RADIUS, this.level.minSectionY, this.level.maxSectionY, this.near);
        this.near = visible;
        this.nearBox = box;
        this.nearSequence++;
        this.nearTick = this.level.currentTick();

        boolean found = false;
        for (int cz = visible.minSectionZ(); cz <= visible.maxSectionZ(); cz++) {
            for (int cx = visible.minSectionX(); cx <= visible.maxSectionX(); cx++) {
                final ChunkView view = this.views.get(CoordinateUtils.getChunkKey(cx, cz));
                if (view == null) {
                    continue;
                }
                for (int sy = this.level.minSectionY; sy <= this.level.maxSectionY; sy++) {
                    final long[] missing = SweepJob.missing(
                        world, visible, cx, sy, cz, view.reveal.revealed(sy - this.level.minSectionY), eye.x, eye.y, eye.z, null
                    );
                    if (missing != null) {
                        found |= !isNear(cx, sy, cz, eye) || this.reveal(cx, sy, cz, missing);
                    }
                }
            }
        }

        this.urgent |= urgent | found;
        this.dirty = true;
        this.level.addSyncTime(System.nanoTime() - start);
        return found;
    }

    private void startJob(final int now, final Vec3 eye) {
        if (this.job != null) {
            return;
        }
        final int waited = now - this.lastJobTick;
        final int interval = VisibilityAntiXray.updateIntervalTicks;
        final int viewRadius = Math.clamp(PlatformHooks.get().getSendViewDistance(this.player) + 2, 2, 34);
        final int radius = Math.min(viewRadius, VisibilityAntiXray.maxSweepRadius);
        final boolean moved = hasMoved(this.sweepEye, eye, VisibilityAntiXray.eyeMargin * 0.5);
        if (this.urgent || radius != this.sweepRadius
            || moved && waited >= interval
            || this.dirty && waited >= Math.max(interval, MIN_DIRTY_INTERVAL)
            || this.stale && waited >= STALE_INTERVAL) {
            this.urgent = false;
            this.dirty = false;
            this.stale = false;
            this.sweepRadius = radius;
            this.sweepEye = eye;
            this.job = new SweepJob(
                this.level, this.views, eye.x, eye.y, eye.z, this.eyeBox(eye), radius, viewRadius, this.nearSequence, this.valuables,
                this.full
            );
        } else if (waited >= interval && !this.valuables.isEmpty() && this.pendingIndex >= this.pending.size()
            && (this.untestedValuables || hasMoved(this.rayEye, eye, 0.05))) {
            this.job = new SweepJob(this.level, this.views, eye.x, eye.y, eye.z, null, 0, 0, this.nearSequence, this.valuables, null);
        } else {
            return;
        }
        this.rayEye = eye;
        this.lastJobTick = now;
        VisibilityWorkers.execute(this.job);
    }

    private static boolean hasMoved(final @Nullable Vec3 from, final Vec3 to, final double distance) {
        return from == null
            || Math.abs(from.x - to.x) > distance || Math.abs(from.y - to.y) > distance || Math.abs(from.z - to.z) > distance;
    }

    private void finish(final SweepJob job) {
        if (job.failed) {
            this.dirty = true;
            return;
        }
        if (job.box != null) {
            this.full = job.visible;
            this.fullBox = job.box;
            if (job.nearSequence == this.nearSequence) {
                this.near = null;
                this.nearBox = null;
            }
        }
        this.valuables = job.valuables;
        this.untestedValuables = job.untested;
        // A sweep finds everything in sight that is not revealed yet, which includes what was still pending.
        this.pending = job.found;
        this.pendingIndex = 0;
    }

    // ------------------------------------------------------------------ revealing and hiding

    private boolean reveal(final SweepJob.Cells cells) {
        return this.reveal(cells.sectionX(), cells.sectionY(), cells.sectionZ(), cells.mask());
    }

    /** Shows the cells that are not revealed yet; false if there are none or the player does not have the chunk. */
    private boolean reveal(final int sx, final int sy, final int sz, final long[] mask) {
        final ChunkView view = this.views.get(CoordinateUtils.getChunkKey(sx, sz));
        final LevelChunk chunk = view == null ? null : this.level.level.getChunkIfLoaded(sx, sz);
        if (chunk == null) {
            return false;
        }
        final int index = sy - this.level.minSectionY;
        final long[] revealed = view.reveal.revealed(index);
        final long[] cells = SectionBits.andNot(mask, revealed);
        if (cells == null) {
            return false;
        }
        // Light section i shows with any of the sections i - 2 to i. The client has no light yet where none did.
        for (int light = index; light <= index + 2; light++) {
            if (!view.reveal.anyRevealed(light - 2) && !view.reveal.anyRevealed(light - 1) && !view.reveal.anyRevealed(light)) {
                this.markLight(sx, light, sz);
            }
        }
        view.reveal.set(index, SectionBits.or(revealed, cells));
        view.lastSeen[index] = this.level.currentTick();
        this.sent(MaskedChunkPackets.reveal(chunk, index, cells, this::send), sx, index, sz);
        return true;
    }

    private void hideUnseen(final int now, final Vec3 eye) {
        final int delay = VisibilityAntiXray.rehideAfterSeconds * 20;
        final VisibleSet full = this.full;
        if (delay <= 0 || full == null) {
            return;
        }
        final VisibleSet near = this.near;
        final int limit = this.pendingIndex < this.pending.size() ? 0 : Math.min(this.sentBytes + HIDE_BYTES_PER_TICK, BYTES_PER_TICK);
        for (int i = this.viewList.size() / HIDE_CHECK_TICKS; i >= 0; i--) {
            this.hideCursor = this.hideCursor + 1 < this.viewList.size() ? this.hideCursor + 1 : 0;
            final ChunkView view = this.viewList.get(this.hideCursor);
            final int cx = view.reveal.cx;
            final int cz = view.reveal.cz;
            // Nothing is known about chunks outside the sweep's window.
            final boolean keep = !isInWindow(full, cx, cz) || chunkDistance(cx, cz, eye) <= 1;
            for (int index = 0; index < view.lastSeen.length; index++) {
                final int sy = this.level.minSectionY + index;
                if (keep || full.section(cx, sy, cz) != null || near != null && near.section(cx, sy, cz) != null) {
                    view.lastSeen[index] = now;
                } else if (now - view.lastSeen[index] >= delay && view.reveal.anyRevealed(index) && this.sentBytes < limit) {
                    view.lastSeen[index] = now;
                    this.hide(view, index);
                }
            }
        }
    }

    private void hide(final ChunkView view, final int index) {
        final int cx = view.reveal.cx;
        final int cz = view.reveal.cz;
        final LevelChunk chunk = this.level.level.getChunkIfLoaded(cx, cz);
        final long[] revealed = view.reveal.revealed(index);
        final long[] cells = SectionBits.andNot(revealed, this.level.world.alwaysVisible(cx, this.level.minSectionY + index, cz));
        if (chunk == null || cells == null) {
            return;
        }
        view.reveal.set(index, SectionBits.andNot(revealed, cells));
        this.sent(MaskedChunkPackets.hide(chunk, this.level.world, index, cells, this::send), cx, index, cz);
    }

    /** Counts what was sent for a section and notes the light to send again. */
    private void sent(final MaskedChunkPackets.Sent sent, final int cx, final int index, final int cz) {
        this.sentBytes += sent.bytes();
        for (int bits = sent.disturbed(); bits != 0; bits &= bits - 1) {
            final int bit = Integer.numberOfTrailingZeros(bits);
            this.markLight(cx + bit % 3 - 1, index + bit / 9, cz + bit / 3 % 3 - 1);
        }
    }

    /** Notes that the client needs a light section. Light section {@code i + 1} belongs to section {@code i}. */
    private void markLight(final int cx, final int lightSection, final int cz) {
        final long key = CoordinateUtils.getChunkKey(cx, cz);
        if (this.views.get(key) == null) {
            return;
        }
        Relight relight = this.relights.get(key);
        if (relight == null) {
            relight = new Relight(new BitSet(), this.level.currentTick());
            this.relights.put(key, relight);
        }
        relight.sections().set(lightSection);
    }

    /**
     * Sends the noted light, which must happen after the block changes that disturbed it. Chunks next to the player get it
     * at once. Others get it closest first within the tick's limit, and at least one of them does.
     */
    private void sendRelights(final int now, final Vec3 eye) {
        if (this.relights.isEmpty()) {
            return;
        }
        final boolean settled = this.pendingIndex >= this.pending.size();
        final LongArrayList due = new LongArrayList();
        for (final Long2ObjectMap.Entry<Relight> entry : this.relights.long2ObjectEntrySet()) {
            final long key = entry.getLongKey();
            if (settled || now - entry.getValue().since() >= RELIGHT_DELAY || chunkDistance(key, eye) <= 1) {
                due.add(key);
            }
        }
        due.sort((final long a, final long b) -> Integer.compare(chunkDistance(a, eye), chunkDistance(b, eye)));
        boolean any = false;
        for (int i = 0; i < due.size(); i++) {
            final long key = due.getLong(i);
            final boolean adjacent = chunkDistance(key, eye) <= 1;
            if (any && !adjacent && this.sentBytes >= BYTES_PER_TICK) {
                break;
            }
            any |= !adjacent;
            final Relight relight = this.relights.remove(key);
            final ChunkView view = this.views.get(key);
            final LevelChunk chunk = view == null ? null : this.level.level.getChunkIfLoaded(view.reveal.cx, view.reveal.cz);
            if (chunk != null) {
                this.sentBytes += MaskedChunkPackets.relight(chunk, view.reveal, relight.sections(), this::send);
            }
        }
    }

    /**
     * Shows a clicked block. A sweep covers every block a player can click, except for a valuable without a tested line of
     * sight; clicks on anything else come from a modified client and show nothing.
     */
    void clicked(final BlockPos pos) {
        final int x = pos.getX();
        final int y = pos.getY();
        final int z = pos.getZ();
        if (this.isHidden(x, y, z) && this.isInSight(x, y, z)) {
            this.reveal(x >> 4, y >> 4, z >> 4, SectionBits.with(null, SectionBits.index(x, y, z), true));
        }
    }

    /** The player's position was set and is about to be sent. Shows the surroundings first, so the client does not land in stone. */
    void teleported() {
        if (this.bypass || this.viewList.isEmpty() || this.player.level() != this.level.level || !TickThread.isTickThreadFor(this.player)) {
            return;
        }
        final Vec3 eye = this.player.getEyePosition();
        if (!this.isInSweptBox(eye)) {
            this.updateSpeed(eye);
            this.sweepNear(eye, true);
            this.sendRelights(this.level.currentTick(), eye);
        }
    }

    // ------------------------------------------------------------------ bypass

    private boolean shouldBypass() {
        final int now = this.level.currentTick();
        if (now - this.nextPermissionCheck >= 0) {
            this.nextPermissionCheck = now + PERMISSION_CHECK_TICKS;
            this.permitted = VisibilityAntiXray.usePermission && this.player.getBukkitEntity().hasPermission(BYPASS_PERMISSION);
        }
        return this.permitted || this.player.isSpectator();
    }

    private void updateBypass(final int now) {
        final boolean bypass = this.shouldBypass();
        if (bypass == this.bypass) {
            return;
        }
        this.bypass = bypass;
        this.full = null;
        this.near = null;
        this.fullBox = null;
        this.nearBox = null;
        this.job = null;
        this.valuables = new LongArrayList();
        this.pending = List.of();
        this.pendingIndex = 0;
        this.relights.clear();
        this.urgent = true;

        // Chunks keep their old treatment until they are sent again.
        final var loader = this.player.moonrise$getChunkLoader();
        this.resends = loader == null ? new LongArrayList() : new LongArrayList(loader.getSentChunksRaw());
        final Vec3 eye = this.player.getEyePosition();
        // Taken from the end, so the closest chunk is last.
        this.resends.sort((final long a, final long b) -> Integer.compare(chunkDistance(b, eye), chunkDistance(a, eye)));
    }

    private void resendChunks() {
        final var loader = this.resends.isEmpty() ? null : this.player.moonrise$getChunkLoader();
        if (loader == null) {
            this.resends.clear();
            return;
        }
        for (int i = 0; i < RESENDS_PER_TICK && !this.resends.isEmpty(); i++) {
            final long key = this.resends.removeLong(this.resends.size() - 1);
            final LevelChunk chunk = this.level.level.getChunkIfLoaded(CoordinateUtils.getChunkX(key), CoordinateUtils.getChunkZ(key));
            if (chunk == null || !loader.getSentChunksRaw().contains(key)) {
                continue;
            }
            ClientboundLevelChunkWithLightPacket packet = this.chunkPacket(chunk);
            if (packet == null) {
                final boolean modify = this.level.level.chunkPacketBlockController.shouldModify(this.player, chunk);
                packet = new ClientboundLevelChunkWithLightPacket(chunk, this.level.level.getLightEngine(), null, null, modify);
            }
            this.player.connection.send(packet);
        }
    }

    // ------------------------------------------------------------------ queries

    private static int chunkDistance(final int cx, final int cz, final Vec3 eye) {
        return Math.max(Math.abs(cx - (Mth.floor(eye.x) >> 4)), Math.abs(cz - (Mth.floor(eye.z) >> 4)));
    }

    private static int chunkDistance(final long key, final Vec3 eye) {
        return chunkDistance(CoordinateUtils.getChunkX(key), CoordinateUtils.getChunkZ(key), eye);
    }

    /** Whether any part of the section is within {@link #NEAR_REVEAL_DISTANCE} of the eye on every axis. */
    private static boolean isNear(final int sx, final int sy, final int sz, final Vec3 eye) {
        return Math.abs((sx << 4) + 8 - eye.x) <= 8 + NEAR_REVEAL_DISTANCE
            && Math.abs((sy << 4) + 8 - eye.y) <= 8 + NEAR_REVEAL_DISTANCE
            && Math.abs((sz << 4) + 8 - eye.z) <= 8 + NEAR_REVEAL_DISTANCE;
    }

    private static boolean isInWindow(final @Nullable VisibleSet visible, final int cx, final int cz) {
        return visible != null
            && cx >= visible.minSectionX() && cx <= visible.maxSectionX()
            && cz >= visible.minSectionZ() && cz <= visible.maxSectionZ();
    }

    /** Whether the last sweeps reached the cell. */
    private boolean isInSight(final int x, final int y, final int z) {
        final VisibleSet full = this.full;
        final VisibleSet near = this.near;
        return full != null && full.contains(x, y, z) || near != null && near.contains(x, y, z);
    }

    /** The view of a masked chunk; {@code null} if the player gets the chunk unchanged or not at all. Safe on any thread. */
    @Nullable ChunkView view(final int cx, final int cz) {
        return this.views.get(CoordinateUtils.getChunkKey(cx, cz));
    }

    /** Whether the player was sent the replacement for this cell. Safe on any thread. */
    boolean isHidden(final int x, final int y, final int z) {
        final ChunkView view = this.view(x >> 4, z >> 4);
        return view != null && !view.reveal.isRevealed(x, y, z);
    }

    /** Whether the player was sent the replacement for this cell and the six around it. Safe on any thread. */
    boolean isHiddenAround(final int x, final int y, final int z) {
        return this.isHidden(x, y, z)
            && this.isHidden(x - 1, y, z) && this.isHidden(x + 1, y, z)
            && this.isHidden(x, y - 1, z) && this.isHidden(x, y + 1, z)
            && this.isHidden(x, y, z - 1) && this.isHidden(x, y, z + 1);
    }

    /** Remembers that a plugin's block is shown in a hidden cell. Safe on any thread. */
    void addFakeBlock(final BlockPos pos) {
        synchronized (this.fakeBlocks) {
            if (this.fakeBlocks.size() < MAX_FAKE_BLOCKS) {
                this.fakeBlocks.add(pos.asLong());
            }
        }
    }

    /** Whether a plugin's block was shown in this hidden cell; forgets it. Safe on any thread. */
    boolean removeFakeBlock(final BlockPos pos) {
        synchronized (this.fakeBlocks) {
            return !this.fakeBlocks.isEmpty() && this.fakeBlocks.remove(pos.asLong());
        }
    }

    BlockState replacement(final int y) {
        return this.level.world.replacement(y);
    }

    // ------------------------------------------------------------------ entities

    /** Safe on parallel tracker threads. */
    boolean canTrack(final Entity entity) {
        if (this.bypass || entity == this.player) {
            return true;
        }
        final int now = this.level.currentTick();
        final int id = entity.getId();
        final long lastSeen = this.seenEntities.getOrDefault(id, NEVER);
        if (this.isInSight(entity)) {
            if (now - lastSeen >= ENTITY_SEEN_UPDATE_TICKS) {
                this.seenEntities.put(id, now);
            }
            return true;
        }
        return now - lastSeen < ENTITY_LINGER_TICKS + ENTITY_SEEN_UPDATE_TICKS || this.isAttached(entity);
    }

    private boolean isAttached(final Entity entity) {
        return entity.getRootVehicle() == this.player.getRootVehicle()
            || entity == this.player.fishing
            || entity instanceof Leashable leashable && leashable.getLeashHolder() == this.player;
    }

    private boolean isInSight(final Entity entity) {
        // Models and name tags reach a little beyond the bounding box.
        final AABB box = entity.getBoundingBox();
        final int minX = Mth.floor(box.minX - 0.5);
        final int minY = Mth.floor(box.minY - 0.5);
        final int minZ = Mth.floor(box.minZ - 0.5);
        final int maxX = Mth.floor(box.maxX + 0.5);
        final int maxY = Mth.floor(box.maxY + 0.5);
        final int maxZ = Mth.floor(box.maxZ + 0.5);
        if (minY >> 4 < this.level.minSectionY || maxY >> 4 > this.level.maxSectionY) {
            return true;
        }

        final VisibleSet full = this.full;
        final VisibleSet near = this.near;
        final VisibleSet known = full != null ? full : near;
        final boolean big = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1) > MAX_ENTITY_CELLS;
        for (int sz = minZ >> 4; sz <= maxZ >> 4; sz++) {
            for (int sx = minX >> 4; sx <= maxX >> 4; sx++) {
                final boolean inWindow = isInWindow(known, sx, sz);
                final ChunkView view = inWindow ? null : this.view(sx, sz);
                for (int sy = minY >> 4; sy <= maxY >> 4; sy++) {
                    final long[] always = this.level.world.alwaysVisible(sx, sy, sz);
                    if (always == SectionBits.FULL) {
                        return true;
                    }
                    final long[] a = full == null ? null : full.section(sx, sy, sz);
                    final long[] b = near == null ? null : near.section(sx, sy, sz);
                    // The sweeps say nothing about cells outside their window; there it counts what the player was shown.
                    final long[] c = view == null ? null : view.reveal.revealed(sy - this.level.minSectionY);
                    if (always == null && a == null && b == null && c == null) {
                        continue;
                    }
                    if (big) {
                        return true;
                    }
                    for (int y = Math.max(minY, sy << 4); y <= Math.min(maxY, (sy << 4) + 15); y++) {
                        for (int z = Math.max(minZ, sz << 4); z <= Math.min(maxZ, (sz << 4) + 15); z++) {
                            for (int x = Math.max(minX, sx << 4); x <= Math.min(maxX, (sx << 4) + 15); x++) {
                                final int index = SectionBits.index(x, y, z);
                                if (SectionBits.get(a, index) || SectionBits.get(always, index)
                                    || SectionBits.get(b, index) || SectionBits.get(c, index)) {
                                    return true;
                                }
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    private void forgetEntities(final int now) {
        final BaseLongIterator ids = this.seenEntities.keyIterator();
        while (ids.hasNext()) {
            final long id = ids.nextLong();
            if (now - this.seenEntities.getOrDefault(id, NEVER) > ENTITY_LINGER_TICKS + ENTITY_SEEN_UPDATE_TICKS) {
                this.seenEntities.remove(id);
            }
        }
    }
}
