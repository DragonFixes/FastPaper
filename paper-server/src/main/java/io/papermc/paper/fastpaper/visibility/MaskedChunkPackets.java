package io.papermc.paper.fastpaper.visibility;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.shorts.ShortArraySet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.Configuration;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.lighting.LightEngine;
import org.jspecify.annotations.Nullable;

/**
 * Builds the packets that show a player only the revealed cells of a chunk. Everything here except {@link #filterLight}
 * reads live chunk data and must run on the level's tick thread; nothing writes to it.
 *
 * <p>Light sections are numbered from one section below the world, so light section {@code i + 1} belongs to section
 * {@code i}. A hidden light section is left out of all four masks. Listing it as empty would tell the client that it is
 * dark, while a section that is in no mask looks the same whether there is light or not.</p>
 */
final class MaskedChunkPackets {

    private MaskedChunkPackets() {
    }

    /**
     * The chunk packet with every cell that is not in {@code reveal} replaced. Block entities in hidden cells are left out,
     * and so is the light of sections that have no revealed cell in them or in the section above or below.
     */
    static ClientboundLevelChunkWithLightPacket create(final LevelChunk chunk, final WorldVisibility world, final ChunkReveal reveal) {
        final LevelChunkSection[] sections = chunk.getSections();
        final MaskedSection[] masked = new MaskedSection[sections.length];
        int size = 0;
        for (int i = 0; i < sections.length; i++) {
            final long[] revealed = reveal.revealed(i);
            if (revealed == SectionBits.FULL) {
                size += sections[i].getSerializedSize();
            } else {
                masked[i] = mask(sections[i], revealed, world.replacement(chunk.getSectionYFromSectionIndex(i) << 4));
                // Two counters of two bytes each, as in LevelChunkSection#getSerializedSize.
                size += 4 + masked[i].states.getSerializedSize() + sections[i].getBiomes().getSerializedSize();
            }
        }

        final byte[] bytes = new byte[size];
        final ByteBuf wrapped = Unpooled.wrappedBuffer(bytes);
        wrapped.writerIndex(0);
        final FriendlyByteBuf buffer = new FriendlyByteBuf(wrapped);
        for (int i = 0; i < sections.length; i++) {
            if (masked[i] == null) {
                sections[i].write(buffer, null, i);
            } else {
                buffer.writeShort(masked[i].nonEmptyBlocks);
                buffer.writeShort(masked[i].fluids);
                masked[i].states.write(buffer, null, i);
                sections[i].getBiomes().write(buffer, null, i);
            }
        }
        if (buffer.writerIndex() != size) {
            throw new IllegalStateException("Didn't fill chunk buffer: expected " + size + " bytes, got " + buffer.writerIndex());
        }

        final LevelLightEngine lightEngine = chunk.getLevel().getLightEngine();
        final BitSet light = shownLight(reveal);
        return new ClientboundLevelChunkWithLightPacket(
            chunk.getPos().x(),
            chunk.getPos().z(),
            new ClientboundLevelChunkPacketData(chunk, bytes, pos -> reveal.isRevealed(pos.getX(), pos.getY(), pos.getZ())),
            new ClientboundLightUpdatePacketData(chunk.getPos(), lightEngine, light, light)
        );
    }

    private static final byte REPLACEMENT = 0;
    private static final byte AIR = 1;
    private static final byte BLOCK = 2;
    private static final byte FLUID = 3;

    private record MaskedSection(PalettedContainer<BlockState> states, int nonEmptyBlocks, int fluids) {
    }

    private static MaskedSection mask(final LevelChunkSection section, final long @Nullable [] revealed, final BlockState replacement) {
        final PalettedContainer<BlockState> source = section.getStates();
        // The new container holds the replacement everywhere, and its palette only gains states of revealed cells.
        final PalettedContainer<BlockState> states = new PalettedContainer<>(replacement, source.strategy, null);
        int nonEmpty = 4096;
        int fluids = 0;
        if (revealed != null) {
            final PalettedContainer.Data<BlockState> from = source.data;
            final BitStorage fromStorage = from.storage();
            final Palette<BlockState> palette = from.palette();
            // By id in the source palette: the id in the new palette and what the state counts as. Not used for state ids.
            final int[] ids = new int[from.configuration() instanceof Configuration.Global ? 0 : 1 << fromStorage.getBits()];
            final byte[] kinds = new byte[ids.length];
            Arrays.fill(ids, -1);
            PalettedContainer.Data<BlockState> to = states.data;
            for (int word = 0; word < SectionBits.LONGS; word++) {
                for (long bits = revealed[word]; bits != 0L; bits &= bits - 1L) {
                    final int index = word << 6 | Long.numberOfTrailingZeros(bits);
                    final int fromId = fromStorage.get(index);
                    int id = fromId < ids.length ? ids[fromId] : -1;
                    final byte kind;
                    if (id == -1) {
                        final BlockState state = palette.valueFor(fromId);
                        id = to.palette().idFor(state, states);
                        if (states.data != to) {
                            // The palette grew, which gives the states other ids.
                            to = states.data;
                            Arrays.fill(ids, -1);
                        }
                        kind = state == replacement ? REPLACEMENT : state.isAir() ? AIR : state.getFluidState().isEmpty() ? BLOCK : FLUID;
                        if (fromId < ids.length) {
                            ids[fromId] = id;
                            kinds[fromId] = kind;
                        }
                    } else {
                        kind = kinds[fromId];
                    }
                    if (kind == REPLACEMENT) {
                        continue;
                    }
                    to.storage().set(index, id);
                    if (kind == AIR) {
                        nonEmpty--;
                    } else if (kind == FLUID) {
                        fluids++;
                    }
                }
            }
        }
        return new MaskedSection(states, nonEmpty, fluids);
    }

    /** Rough size of one block change in a packet, before compression. */
    private static final int BLOCK_CHANGE_BYTES = 4;
    private static final int BLOCK_ENTITY_BYTES = 128;

    /**
     * What a change of some cells did.
     *
     * @param bytes rough size of the packets before compression
     * @param disturbed the sections around the changed one whose light the client may now have wrong, as in {@link #disturbed}
     */
    record Sent(int bytes, int disturbed) {
    }

    /** Sends the packets that turn newly revealed cells into their real blocks. The caller sends the light afterwards. */
    static Sent reveal(final LevelChunk chunk, final int sectionIndex, final long @Nullable [] cells, final Consumer<Packet<?>> out) {
        final LevelChunkSection section = chunk.getSection(sectionIndex);
        final SectionPos sectionPos = SectionPos.of(chunk.getPos(), chunk.getSectionYFromSectionIndex(sectionIndex));
        final BlockState replacement = WorldVisibility.replacement(chunk.getLevel(), sectionPos.minBlockY());
        final PalettedContainer<BlockState> states = section.getStates();

        final Changes changes = new Changes(SectionBits.count(cells));
        final List<BlockPos> blockEntities = new ArrayList<>(0);
        SectionBits.forEach(cells, index -> {
            final BlockState state = states.get(index);
            // The client already has the replacement in this cell.
            if (state != replacement) {
                changes.add(index, state);
                if (state.hasBlockEntity()) {
                    blockEntities.add(sectionPos.relativeToBlockPos(packedPos(index)));
                }
            }
        });
        changes.send(sectionPos, out);

        for (final BlockPos pos : blockEntities) {
            final BlockEntity blockEntity = chunk.getBlockEntity(pos);
            final Packet<?> packet = blockEntity == null ? null : blockEntity.getUpdatePacket();
            if (packet != null) {
                out.accept(packet);
            }
        }
        return new Sent(
            changes.count * BLOCK_CHANGE_BYTES + blockEntities.size() * BLOCK_ENTITY_BYTES, disturbed(chunk, sectionPos, changes, replacement)
        );
    }

    /**
     * Sends the packets that turn cells back into the replacement. The client drops their block entities by itself. It also
     * darkens the surroundings of light sources that turned into the replacement, which the caller repairs with
     * {@link #relight}.
     */
    static Sent hide(
        final LevelChunk chunk, final WorldVisibility world, final int sectionIndex, final long @Nullable [] cells, final Consumer<Packet<?>> out
    ) {
        final SectionPos sectionPos = SectionPos.of(chunk.getPos(), chunk.getSectionYFromSectionIndex(sectionIndex));
        final BlockState replacement = world.replacement(sectionPos.minBlockY());
        final PalettedContainer<BlockState> states = chunk.getSection(sectionIndex).getStates();
        final Changes changes = new Changes(SectionBits.count(cells));
        SectionBits.forEach(cells, index -> {
            final BlockState state = states.get(index);
            if (state != replacement) {
                changes.add(index, state);
            }
        });
        final int disturbed = disturbed(chunk, sectionPos, changes, replacement);
        Arrays.fill(changes.states, 0, changes.count, replacement);
        changes.send(sectionPos, out);
        return new Sent(changes.count * BLOCK_CHANGE_BYTES, disturbed);
    }

    /**
     * Sends the light of the given light sections as it is now, as far as {@code reveal} allows. The client recalculates the
     * light around changed blocks, and only light data that arrives after them overrules that. Returns the size in bytes
     * before compression.
     */
    static int relight(final LevelChunk chunk, final ChunkReveal reveal, final BitSet lightSections, final Consumer<Packet<?>> out) {
        final BitSet light = and(shownLight(reveal), lightSections);
        if (light.isEmpty()) {
            return 0;
        }
        final ClientboundLightUpdatePacket packet = new ClientboundLightUpdatePacket(
            chunk.getPos(), chunk.getLevel().getLightEngine(), light, light
        );
        if (isEmpty(packet.lightData())) {
            return 0;
        }
        out.accept(packet);
        return (packet.lightData().skyUpdates().size() + packet.lightData().blockUpdates().size()) * DataLayer.SIZE;
    }

    /** The packet without hidden light sections: {@code null} if nothing is left, the same instance if nothing was removed. */
    static @Nullable ClientboundLightUpdatePacket filterLight(final ClientboundLightUpdatePacket packet, final ChunkReveal reveal) {
        final ClientboundLightUpdatePacketData data = packet.lightData();
        final BitSet shown = shownLight(reveal);
        if (isSubset(data.skyYMask(), shown) && isSubset(data.blockYMask(), shown)
            && isSubset(data.emptySkyYMask(), shown) && isSubset(data.emptyBlockYMask(), shown)) {
            return packet;
        }

        final ClientboundLightUpdatePacketData filtered = new ClientboundLightUpdatePacketData(
            and(data.skyYMask(), shown),
            and(data.blockYMask(), shown),
            and(data.emptySkyYMask(), shown),
            and(data.emptyBlockYMask(), shown),
            keep(data.skyYMask(), data.skyUpdates(), shown),
            keep(data.blockYMask(), data.blockUpdates(), shown)
        );
        return isEmpty(filtered) ? null : new ClientboundLightUpdatePacket(packet.x(), packet.z(), filtered);
    }

    /** Light sections with a revealed cell in them or in the section above or below. */
    private static BitSet shownLight(final ChunkReveal reveal) {
        final int sections = reveal.sectionCount();
        final BitSet shown = new BitSet(sections + 2);
        for (int i = 0; i < sections; i++) {
            if (reveal.anyRevealed(i)) {
                shown.set(i, i + 3);
            }
        }
        return shown;
    }

    /**
     * The sections whose light the client may get wrong when cells change between the replacement and the given states. It
     * clears the light of a changed cell and everything lit through it, up to as far as the light level reaches, and pulls
     * it back in from the neighbours. That fails when the source is in a section the client has no light for. Cells without
     * light have nothing to clear.
     *
     * <p>Bit {@code (dy + 1) * 9 + (dz + 1) * 3 + dx + 1} stands for the section at that offset.</p>
     */
    private static int disturbed(final LevelChunk chunk, final SectionPos sectionPos, final Changes changes, final BlockState replacement) {
        if (changes.count == 0) {
            return 0;
        }
        final LevelLightEngine lightEngine = chunk.getLevel().getLightEngine();
        final boolean hasSky = chunk.getLevel().dimensionType().hasSkyLight();
        final DataLayer sky = hasSky ? lightEngine.getLayerListener(LightLayer.SKY).getDataLayerData(sectionPos) : null;
        final DataLayer block = lightEngine.getLayerListener(LightLayer.BLOCK).getDataLayerData(sectionPos);
        // Missing sky light data means that the light comes from the sections above, so the cells may be lit at any level.
        final boolean skyUnknown = hasSky && sky == null;
        final boolean skyDark = sky == null || sky.isEmpty();
        final boolean blockDark = block == null || block.isEmpty();
        final int all = (1 << 27) - 1;
        int reached = 0;
        for (int i = 0; i < changes.count && reached != all; i++) {
            final BlockState state = changes.states[i];
            if (!LightEngine.hasDifferentLightProperties(replacement, state)) {
                continue;
            }
            final short pos = changes.positions[i];
            final int x = SectionPos.sectionRelativeX(pos);
            final int y = SectionPos.sectionRelativeY(pos);
            final int z = SectionPos.sectionRelativeZ(pos);
            int light = skyUnknown ? LightEngine.MAX_LEVEL : state.getLightEmission();
            if (!skyDark) {
                light = Math.max(light, sky.get(x, y, z));
            }
            if (!blockDark) {
                light = Math.max(light, block.get(x, y, z));
            }
            if (light == 0) {
                continue;
            }
            reached |= 1 << 13;
            // The nearest neighbour section is this far away; most light does not leave the section.
            if (light <= 1 + Math.min(Math.min(Math.min(x, 15 - x), Math.min(y, 15 - y)), Math.min(z, 15 - z))) {
                continue;
            }
            for (int dy = -1, bit = 0; dy <= 1; dy++) {
                final int distanceY = distanceToSection(dy, y);
                for (int dz = -1; dz <= 1; dz++) {
                    final int distanceYZ = distanceY + distanceToSection(dz, z);
                    for (int dx = -1; dx <= 1; dx++, bit++) {
                        if (light > distanceYZ + distanceToSection(dx, x)) {
                            reached |= 1 << bit;
                        }
                    }
                }
            }
        }
        return reached;
    }

    /** Steps along one axis from a local coordinate into the section at the given offset. */
    private static int distanceToSection(final int offset, final int local) {
        return offset < 0 ? local + 1 : offset > 0 ? 16 - local : 0;
    }

    /** From a mask index, {@code y << 8 | z << 4 | x}, to the order of the section update packet, {@code x << 8 | z << 4 | y}. */
    private static short packedPos(final int index) {
        return (short) ((index & 15) << 8 | index & 0xF0 | index >> 8);
    }

    private static boolean isSubset(final BitSet bits, final BitSet of) {
        for (int i = bits.nextSetBit(0); i >= 0; i = bits.nextSetBit(i + 1)) {
            if (!of.get(i)) {
                return false;
            }
        }
        return true;
    }

    private static BitSet and(final BitSet a, final BitSet b) {
        final BitSet result = (BitSet) a.clone();
        result.and(b);
        return result;
    }

    /** The light arrays are listed in the order of the bits in the mask. */
    private static List<byte[]> keep(final BitSet mask, final List<byte[]> updates, final BitSet shown) {
        final List<byte[]> kept = new ArrayList<>(updates.size());
        int next = 0;
        for (int i = mask.nextSetBit(0); i >= 0; i = mask.nextSetBit(i + 1)) {
            final byte[] update = updates.get(next++);
            if (shown.get(i)) {
                kept.add(update);
            }
        }
        return kept;
    }

    private static boolean isEmpty(final ClientboundLightUpdatePacketData data) {
        return data.skyYMask().isEmpty() && data.blockYMask().isEmpty() && data.emptySkyYMask().isEmpty() && data.emptyBlockYMask().isEmpty();
    }

    /**
     * Block changes of one section. A section update has room for all 4096 cells: the count and every entry are variable
     * length numbers, and an entry takes at most four bytes with the present number of block states.
     */
    private static final class Changes {
        final short[] positions;
        final BlockState[] states;
        int count;

        Changes(final int capacity) {
            this.positions = new short[capacity];
            this.states = new BlockState[capacity];
        }

        void add(final int index, final BlockState state) {
            this.positions[this.count] = packedPos(index);
            this.states[this.count++] = state;
        }

        void send(final SectionPos sectionPos, final Consumer<Packet<?>> out) {
            if (this.count == 1) {
                out.accept(new ClientboundBlockUpdatePacket(sectionPos.relativeToBlockPos(this.positions[0]), this.states[0]));
            } else if (this.count > 1) {
                // The set wraps the array, so the packet reads the positions in the order of the states.
                out.accept(new ClientboundSectionBlocksUpdatePacket(
                    sectionPos, new ShortArraySet(this.positions, this.count), Arrays.copyOf(this.states, this.count)
                ));
            }
        }
    }
}
