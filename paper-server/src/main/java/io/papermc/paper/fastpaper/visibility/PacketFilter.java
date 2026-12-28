package io.papermc.paper.fastpaper.visibility;

import it.unimi.dsi.fastutil.shorts.Short2ObjectLinkedOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.particles.VibrationParticleOption;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddTransientBlockPacket;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundBlockEventPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LevelEvent;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Removes what happens in hidden cells from outgoing packets. It sees every packet of a player, on any thread, so it
 * decides by the packet's class first.
 *
 * <p>Sounds pass, also those of explosions and level events: hearing what is close is part of the game. Chunk packets pass
 * together with their extra packets, as they are masked when they are built.</p>
 */
final class PacketFilter {

    /** Level events from this number on show particles, the ones below play sounds. */
    private static final int FIRST_PARTICLE_EVENT = LevelEvent.PARTICLES_SHOOT_SMOKE;

    private PacketFilter() {
    }

    static @Nullable Packet<?> filter(final PlayerVisibility player, final Packet<?> packet) {
        final Class<?> type = packet.getClass();
        if (type == ClientboundBundlePacket.class) {
            return bundle(player, (ClientboundBundlePacket) packet);
        }
        if (type == ClientboundBlockUpdatePacket.class) {
            return blockUpdate(player, (ClientboundBlockUpdatePacket) packet);
        }
        if (type == ClientboundSectionBlocksUpdatePacket.class) {
            return sectionUpdate(player, (ClientboundSectionBlocksUpdatePacket) packet);
        }
        if (type == ClientboundLightUpdatePacket.class) {
            final ClientboundLightUpdatePacket light = (ClientboundLightUpdatePacket) packet;
            final ChunkView view = player.view(light.x(), light.z());
            return view == null ? light : MaskedChunkPackets.filterLight(light, view.reveal);
        }
        if (type == ClientboundLevelParticlesPacket.class) {
            return particles(player, (ClientboundLevelParticlesPacket) packet);
        }
        if (type == ClientboundLevelEventPacket.class) {
            return levelEvent(player, (ClientboundLevelEventPacket) packet);
        }
        if (type == ClientboundBlockEntityDataPacket.class) {
            return unlessHidden(player, packet, ((ClientboundBlockEntityDataPacket) packet).getPos());
        }
        if (type == ClientboundBlockEventPacket.class) {
            return unlessHidden(player, packet, ((ClientboundBlockEventPacket) packet).getPos());
        }
        if (type == ClientboundBlockDestructionPacket.class) {
            return unlessHidden(player, packet, ((ClientboundBlockDestructionPacket) packet).getPos());
        }
        if (type == ClientboundAddTransientBlockPacket.class) {
            return unlessHidden(player, packet, ((ClientboundAddTransientBlockPacket) packet).getPos());
        }
        if (type == ClientboundPlayerPositionPacket.class) {
            player.teleported();
        }
        return packet;
    }

    private static @Nullable Packet<?> unlessHidden(final PlayerVisibility player, final Packet<?> packet, final BlockPos pos) {
        return player.isHidden(pos.getX(), pos.getY(), pos.getZ()) ? null : packet;
    }

    @SuppressWarnings("unchecked")
    private static @Nullable Packet<?> bundle(final PlayerVisibility player, final ClientboundBundlePacket bundle) {
        final List<Packet<? super ClientGamePacketListener>> kept = new ArrayList<>();
        boolean changed = false;
        for (final Packet<? super ClientGamePacketListener> packet : bundle.subPackets()) {
            final Packet<?> filtered = filter(player, packet);
            changed |= filtered != packet;
            if (filtered != null) {
                // A replacement is of the same class as the original.
                kept.add((Packet<? super ClientGamePacketListener>) filtered);
            }
        }
        if (!changed) {
            return bundle;
        }
        return kept.isEmpty() ? null : new ClientboundBundlePacket(kept);
    }

    private static @Nullable Packet<?> blockUpdate(final PlayerVisibility player, final ClientboundBlockUpdatePacket packet) {
        final BlockPos pos = packet.getPos();
        if (!player.isHidden(pos.getX(), pos.getY(), pos.getZ())) {
            return packet;
        }
        final BlockState shown = hiddenUpdate(player, pos, packet.getBlockState());
        if (shown == packet.getBlockState()) {
            return packet;
        }
        return shown == null ? null : new ClientboundBlockUpdatePacket(pos, shown);
    }

    /**
     * The state to send for an update of a hidden cell; {@code null} to send nothing. A state that differs from the world
     * was made up by a plugin and passes. When the plugin takes it back, the cell returns to its replacement.
     */
    private static @Nullable BlockState hiddenUpdate(final PlayerVisibility player, final BlockPos pos, final BlockState state) {
        final LevelChunk chunk = player.level.level.getChunkIfLoaded(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk != null && chunk.getBlockState(pos) != state) {
            player.addFakeBlock(pos);
            return state;
        }
        return player.removeFakeBlock(pos) ? player.replacement(pos.getY()) : null;
    }

    private static @Nullable Packet<?> sectionUpdate(final PlayerVisibility player, final ClientboundSectionBlocksUpdatePacket packet) {
        final boolean[] anyHidden = new boolean[1];
        packet.runUpdates((pos, state) -> anyHidden[0] |= player.isHidden(pos.getX(), pos.getY(), pos.getZ()));
        if (!anyHidden[0]) {
            return packet;
        }
        final Short2ObjectLinkedOpenHashMap<BlockState> kept = new Short2ObjectLinkedOpenHashMap<>();
        final SectionPos[] section = new SectionPos[1];
        packet.runUpdates((pos, state) -> {
            final BlockState shown = player.isHidden(pos.getX(), pos.getY(), pos.getZ()) ? hiddenUpdate(player, pos, state) : state;
            if (shown != null) {
                section[0] = SectionPos.of(pos);
                kept.put(SectionPos.sectionRelativePos(pos), shown);
            }
        });
        return kept.isEmpty() ? null : new ClientboundSectionBlocksUpdatePacket(section[0], kept);
    }

    private static @Nullable Packet<?> levelEvent(final PlayerVisibility player, final ClientboundLevelEventPacket packet) {
        final BlockPos pos = packet.getPos();
        if (packet.isGlobalEvent() || packet.getType() < FIRST_PARTICLE_EVENT || !player.isHidden(pos.getX(), pos.getY(), pos.getZ())) {
            return packet;
        }
        if (packet.getType() == LevelEvent.PARTICLES_AND_SOUND_DESTROY_BLOCK) {
            // The data is the broken block. The sound stays, but as that of the block the player was sent.
            return new ClientboundLevelEventPacket(packet.getType(), pos, Block.getId(player.replacement(pos.getY())), false);
        }
        return null;
    }

    private static @Nullable Packet<?> particles(final PlayerVisibility player, final ClientboundLevelParticlesPacket packet) {
        // Particles on the face of a block may have their position just inside it.
        if (player.isHiddenAround(Mth.floor(packet.x()), Mth.floor(packet.y()), Mth.floor(packet.z()))) {
            return null;
        }
        if (packet.particle() instanceof VibrationParticleOption vibration) {
            // The particle flies to the sensor and would give its place away.
            final Vec3 target = vibration.getDestination().getPosition(player.level.level).orElse(null);
            if (target != null && player.isHidden(Mth.floor(target.x), Mth.floor(target.y), Mth.floor(target.z))) {
                return null;
            }
        }
        return packet;
    }
}
