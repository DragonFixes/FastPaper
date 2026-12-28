package io.papermc.paper.fastpaper.visibility;

import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.dreeam.leaf.config.modules.misc.VisibilityAntiXray;
import org.jspecify.annotations.Nullable;

/**
 * Entry points of the visibility anti-xray for the Minecraft sources. Every method returns at once while it is disabled,
 * for levels it is disabled in, and for players it has no state for.
 *
 * <p>The state lives in two fields, {@code ServerLevel#fastpaper$visibility} and {@code ServerPlayer#fastpaper$visibility}.
 * A player's state belongs to one level and is made when the first chunk of that level is sent.</p>
 */
public final class VisibilityHooks {

    /** Set once, before any level is created. */
    public static boolean ENABLED;

    private VisibilityHooks() {
    }

    /** Called when the config is loaded and every block is registered. */
    public static void enable(final Set<Block> valuables) {
        if (!ENABLED) {
            WorldVisibility.setValuables(valuables);
            ENABLED = true;
        }
    }

    public static void levelCreated(final ServerLevel level) {
        // Debug worlds never broadcast block changes, so reveals would never be sent either.
        if (ENABLED
            && !level.isDebug()
            && !VisibilityAntiXray.disabledWorlds.contains(level.bukkitName)
            && !VisibilityAntiXray.disabledWorlds.contains(level.dimension().identifier().toString())) {
            level.fastpaper$visibility = new LevelVisibility(level);
        }
    }

    public static void levelClosed(final ServerLevel level) {
        if (ENABLED) {
            level.fastpaper$visibility = null;
        }
    }

    /** Reads the whole chunk. Also for a loaded chunk whose blocks were changed without {@link #blockChanged}. */
    public static void chunkLoaded(final ServerLevel level, final LevelChunk chunk) {
        if (!ENABLED) {
            return;
        }
        final LevelVisibility visibility = level.fastpaper$visibility;
        if (visibility != null) {
            visibility.chunkLoaded(chunk);
        }
    }

    public static void chunkUnloaded(final ServerLevel level, final LevelChunk chunk) {
        if (!ENABLED) {
            return;
        }
        final LevelVisibility visibility = level.fastpaper$visibility;
        if (visibility != null) {
            visibility.world.chunkUnloaded(chunk);
        }
    }

    /** Only records the change. It is called in the middle of block changes, where nothing may be sent. */
    public static void blockChanged(final ServerLevel level, final BlockPos pos, final BlockState old, final BlockState now) {
        if (!ENABLED) {
            return;
        }
        final LevelVisibility visibility = level.fastpaper$visibility;
        if (visibility != null) {
            visibility.blockChanged(pos, old, now);
        }
    }

    /** Must run before block changes and entities are broadcast, so that they meet the reveals of the same tick. */
    public static void tickLevel(final ServerLevel level) {
        if (!ENABLED) {
            return;
        }
        final LevelVisibility visibility = level.fastpaper$visibility;
        if (visibility != null) {
            visibility.tick();
        }
    }

    /**
     * The chunk packet for this player, which the caller must send right away. {@code null} if the player gets the normal
     * packet.
     */
    public static @Nullable ClientboundLevelChunkWithLightPacket chunkPacket(final ServerPlayer player, final LevelChunk chunk) {
        if (!ENABLED) {
            return null;
        }
        final LevelVisibility visibility = ((ServerLevel) chunk.getLevel()).fastpaper$visibility;
        if (visibility == null) {
            return null;
        }
        PlayerVisibility state = player.fastpaper$visibility;
        if (state == null || state.level != visibility) {
            state = new PlayerVisibility(player, visibility);
            player.fastpaper$visibility = state;
        }
        return state.chunkPacket(chunk);
    }

    public static void chunkForgotten(final ServerPlayer player, final int cx, final int cz) {
        if (!ENABLED) {
            return;
        }
        final PlayerVisibility state = player.fastpaper$visibility;
        if (state != null) {
            state.forget(cx, cz);
        }
    }

    /** The player left the level: quit, world change or respawn. */
    public static void playerRemoved(final ServerPlayer player) {
        if (ENABLED) {
            player.fastpaper$visibility = null;
        }
    }

    /** The player clicked a block within reach. Shows the real block before the click is handled. */
    public static void leftClick(final ServerPlayer player, final BlockPos pos) {
        if (!ENABLED) {
            return;
        }
        final PlayerVisibility state = player.fastpaper$visibility;
        if (state != null) {
            state.clicked(pos);
        }
    }

    /** The packet without anything the player must not know; {@code null} if nothing is left. May be called from any thread. */
    public static @Nullable Packet<?> filterOutgoing(final ServerPlayer player, final Packet<?> packet) {
        if (!ENABLED) {
            return packet;
        }
        final PlayerVisibility state = player.fastpaper$visibility;
        return state == null || state.isSending() ? packet : PacketFilter.filter(state, packet);
    }

    /** Whether the player may know about the entity. May be called from parallel tracker threads. */
    public static boolean canTrack(final ServerPlayer player, final Entity entity) {
        if (!ENABLED || !VisibilityAntiXray.hideEntities) {
            return true;
        }
        final PlayerVisibility state = player.fastpaper$visibility;
        return state == null || state.canTrack(entity);
    }
}
