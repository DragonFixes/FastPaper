package io.papermc.paper.fastpaper.compression;

import com.mojang.serialization.Codec;
import io.papermc.paper.fastpaper.FastPaperVerify;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Function;
import java.util.stream.LongStream;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.BitStorage;
import net.minecraft.util.Mth;
import net.minecraft.util.ZeroBitStorage;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.Configuration;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import org.jspecify.annotations.Nullable;

/**
 * FastPaper - writes the {@code block_states} and {@code biomes} tags of a chunk section without going through their codecs.
 * <p>
 * The tags equal what {@code PalettedContainerFactory}'s codecs encode. A palette entry is encoded by the codec once and
 * then reused. A container whose palette has no unused entry is stored as it is; any other goes through
 * {@link PalettedContainer#pack}, which renumbers the palette.
 * <p>
 * Kill switch {@code -Dfastpaper.directSectionNbt=false}; {@code -Dfastpaper.verify=true} compares every tag with the codec's.
 */
public final class FastPaperSectionNbt {
    public static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("fastpaper.directSectionNbt", "true"));

    private static final int BLOCK_ENTRIES = 16 * 16 * 16;
    /** Used palette entries are collected in one long. */
    private static final int MAX_DIRECT_BITS = 6;

    /** Encoded states by state id. */
    private static volatile @Nullable AtomicReferenceArray<Tag> states;
    private static final ConcurrentHashMap<ResourceKey<Biome>, Tag> BIOMES = new ConcurrentHashMap<>();

    private FastPaperSectionNbt() {
    }

    public static void storeBlockStates(final CompoundTag section, final PalettedContainer<BlockState> container, final Codec<PalettedContainer<BlockState>> codec) {
        if (!ENABLED) {
            section.store("block_states", codec, container);
            return;
        }
        final CompoundTag tag = encode(container, FastPaperSectionNbt::encodeState);
        if (FastPaperVerify.ENABLED) {
            verify("block_states", tag, codec.encodeStart(NbtOps.INSTANCE, container).getOrThrow());
        }
        section.put("block_states", tag);
    }

    public static void storeBiomes(final CompoundTag section, final PalettedContainerRO<Holder<Biome>> container, final Codec<PalettedContainerRO<Holder<Biome>>> codec) {
        if (!ENABLED || !(container instanceof PalettedContainer<Holder<Biome>> biomes) || !allRegistered(biomes)) {
            section.store("biomes", codec, container);
            return;
        }
        final CompoundTag tag = encode(biomes, FastPaperSectionNbt::encodeBiome);
        if (FastPaperVerify.ENABLED) {
            verify("biomes", tag, codec.encodeStart(NbtOps.INSTANCE, container).getOrThrow());
        }
        section.put("biomes", tag);
    }

    /** A list codec's result for a list that is usually empty. */
    public static <T> void storeList(final CompoundTag target, final String name, final Codec<List<T>> codec, final List<T> list) {
        if (ENABLED && list.isEmpty()) {
            target.put(name, new ListTag());
        } else {
            target.store(name, codec, list);
        }
    }

    private static void verify(final String what, final Tag fast, final Tag expected) {
        FastPaperVerify.checked();
        if (!expected.equals(fast)) {
            FastPaperVerify.mismatch("directSectionNbt." + what, "codec " + expected + ", direct " + fast);
        }
    }

    private static Tag encodeState(final BlockState state) {
        AtomicReferenceArray<Tag> cache = states;
        if (cache == null) {
            states = cache = new AtomicReferenceArray<>(Block.BLOCK_STATE_REGISTRY.size());
        }
        final int id = Block.getId(state);
        Tag tag = cache.getAcquire(id);
        if (tag == null) {
            tag = BlockState.CODEC.encodeStart(NbtOps.INSTANCE, state).getOrThrow();
            cache.setRelease(id, tag);
        }
        // String tags are immutable. Compound tags are not, and each saved chunk owns its data.
        return tag instanceof CompoundTag compound ? compound.copy() : tag;
    }

    /** Anything but a registered biome is left to the codec, which reports it. */
    private static boolean allRegistered(final PalettedContainer<Holder<Biome>> container) {
        return !container.maybeHas(biome -> !(biome instanceof Holder.Reference<Biome> reference) || !reference.isBound());
    }

    private static Tag encodeBiome(final Holder<Biome> biome) {
        final ResourceKey<Biome> key = ((Holder.Reference<Biome>) biome).key();
        final Tag tag = BIOMES.get(key);
        return tag != null ? tag : BIOMES.computeIfAbsent(key, k -> StringTag.valueOf(k.identifier().toString()));
    }

    static <T> CompoundTag encode(final PalettedContainer<T> container, final Function<T, Tag> encoder) {
        final ListTag entries = new ListTag();
        long[] values = null;
        // The monitor keeps the palette and the stored values in step, as in PalettedContainer#pack.
        synchronized (container) {
            final PalettedContainer.Data<T> data = container.data;
            final Palette<T> palette = data.palette();
            final BitStorage storage = data.storage();
            final int size = palette.getSize();
            if (storage instanceof ZeroBitStorage || size == 1) {
                entries.add(encoder.apply(palette.valueFor(0)));
            } else {
                values = data.configuration() instanceof Configuration.Global ? null : copyIfPacked(storage, size);
                if (values != null) {
                    for (int i = 0; i < size; i++) {
                        entries.add(encoder.apply(palette.valueFor(i)));
                    }
                } else {
                    final PalettedContainerRO.PackedData<T> packed = container.pack(container.strategy);
                    for (final T entry : packed.paletteEntries()) {
                        entries.add(encoder.apply(entry));
                    }
                    values = packed.storage().map(LongStream::toArray).orElse(null);
                }
            }
        }
        final CompoundTag tag = new CompoundTag();
        tag.put("palette", entries);
        if (values != null) {
            tag.put("data", new LongArrayTag(values));
        }
        return tag;
    }

    /** A copy of the stored values if they use every palette entry and no more bits than the palette needs, else null. */
    private static long @Nullable [] copyIfPacked(final BitStorage storage, final int paletteSize) {
        final int bits = storage.getBits();
        final int entries = storage.getSize();
        if (bits > MAX_DIRECT_BITS || paletteSize > 1 << bits
            || bits != Math.max(Mth.ceillog2(paletteSize), entries == BLOCK_ENTRIES ? 4 : 1)) {
            return null;
        }
        // The values are checked in the copy, so a write from another thread cannot get between the check and the copy.
        final long[] copy = storage.getRaw().clone();
        final int perLong = Long.SIZE / bits;
        final int mask = (1 << bits) - 1;
        long used = 0L;
        int left = entries;
        for (long packed : copy) {
            for (int i = Math.min(perLong, left); i > 0; i--) {
                used |= 1L << (packed & mask);
                packed >>>= bits;
            }
            left -= perLong;
        }
        return used == (paletteSize == Long.SIZE ? -1L : (1L << paletteSize) - 1L) ? copy : null;
    }
}
