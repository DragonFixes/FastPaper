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
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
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

    private record MaskedSection(PalettedContainer<BlockState> states, int nonEmptyBlocks, int fluids) {
    }

    private static MaskedSection mask(final LevelChunkSection section, final long @Nullable [] revealed, final BlockState replacement) {
        final PalettedContainer<BlockState> source = section.getStates();
        // The new container holds the replacement everywhere, and its palette only gains states of revealed cells.
        final PalettedContainer<BlockState> states = new PalettedContainer<>(replacement, source.strategy, null);
        int nonEmpty = 4096;
        int fluids = 0;
        if (revealed != null) {
            for (int word = 0; word < SectionBits.LONGS; word++) {
                for (long bits = revealed[word]; bits != 0L; bits &= bits - 1L) {
                    final int index = word << 6 | Long.numberOfTrailingZeros(bits);
                    final BlockState state = source.get(index);
                    if (state == replacement) {
                        continue;
                    }
                    states.set(index, state);
                    if (state.isAir()) {
                        nonEmpty--;
                    } else if (!state.getFluidState().isEmpty()) {
                        fluids++;
                    }
                }
            }
        }
        return new MaskedSection(states, nonEmpty, fluids);
    }

    /**
     * The packets that turn newly revealed cells into their real blocks. Light comes last: the client recalculates the
     * light around changed blocks, and only light data that arrives afterwards overrules that.
     */
    static void reveal(
        final LevelChunk chunk, final int sectionIndex, final long @Nullable [] cells, final boolean sectionWasHidden, final Consumer<Packet<?>> out
    ) {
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

        if (sectionWasHidden || disturbsLight(chunk, sectionPos, changes, replacement)) {
            final BitSet light = new BitSet();
            light.set(sectionIndex, sectionIndex + 3);
            sendLight(chunk, light, out);
        }
    }

    /** The packets that turn cells back into the replacement. The client drops their block entities by itself. */
    static void hide(
        final LevelChunk chunk, final WorldVisibility world, final int sectionIndex, final long @Nullable [] cells, final Consumer<Packet<?>> out
    ) {
        final SectionPos sectionPos = SectionPos.of(chunk.getPos(), chunk.getSectionYFromSectionIndex(sectionIndex));
        final BlockState replacement = world.replacement(sectionPos.minBlockY());
        final PalettedContainer<BlockState> states = chunk.getSection(sectionIndex).getStates();
        final Changes changes = new Changes(SectionBits.count(cells));
        SectionBits.forEach(cells, index -> {
            if (states.get(index) != replacement) {
                changes.add(index, replacement);
            }
        });
        changes.send(sectionPos, out);
    }

    /**
     * Sends the light of the given sections again, as far as {@code reveal} allows. After {@link #hide} the client darkens
     * the surroundings of light sources that turned into the replacement. This repairs the parts the player still sees.
     */
    static void relight(
        final LevelChunk chunk, final ChunkReveal reveal, final int minSectionIndex, final int maxSectionIndex, final Consumer<Packet<?>> out
    ) {
        final BitSet light = shownLight(reveal);
        final BitSet range = new BitSet();
        range.set(Math.max(minSectionIndex + 1, 0), Math.max(maxSectionIndex + 2, 0));
        light.and(range);
        sendLight(chunk, light, out);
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

    private static void sendLight(final LevelChunk chunk, final BitSet lightSections, final Consumer<Packet<?>> out) {
        if (lightSections.isEmpty()) {
            return;
        }
        final ClientboundLightUpdatePacket packet = new ClientboundLightUpdatePacket(
            chunk.getPos(), chunk.getLevel().getLightEngine(), lightSections, lightSections
        );
        if (!isEmpty(packet.lightData())) {
            out.accept(packet);
        }
    }

    /**
     * Whether the client's own light calculation can go wrong for these changes. It clears the light of a changed cell and
     * pulls it back in from the neighbours, which fails when the source is in a section the client has no light for. Cells
     * without light have nothing to clear.
     */
    private static boolean disturbsLight(final LevelChunk chunk, final SectionPos sectionPos, final Changes changes, final BlockState replacement) {
        if (changes.count == 0) {
            return false;
        }
        final LevelLightEngine lightEngine = chunk.getLevel().getLightEngine();
        final boolean hasSky = chunk.getLevel().dimensionType().hasSkyLight();
        final DataLayer sky = hasSky ? lightEngine.getLayerListener(LightLayer.SKY).getDataLayerData(sectionPos) : null;
        final DataLayer block = lightEngine.getLayerListener(LightLayer.BLOCK).getDataLayerData(sectionPos);
        // Missing sky light data means that the light comes from the sections above, so the cells may be lit.
        final boolean skyUnknown = hasSky && sky == null;
        final boolean skyDark = sky == null || sky.isEmpty();
        final boolean blockDark = block == null || block.isEmpty();
        for (int i = 0; i < changes.count; i++) {
            final BlockState state = changes.states[i];
            if (!LightEngine.hasDifferentLightProperties(replacement, state)) {
                continue;
            }
            if (skyUnknown || state.getLightEmission() > 0) {
                return true;
            }
            final short pos = changes.positions[i];
            final int x = SectionPos.sectionRelativeX(pos);
            final int y = SectionPos.sectionRelativeY(pos);
            final int z = SectionPos.sectionRelativeZ(pos);
            if (!skyDark && sky.get(x, y, z) > 0 || !blockDark && block.get(x, y, z) > 0) {
                return true;
            }
        }
        return false;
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
