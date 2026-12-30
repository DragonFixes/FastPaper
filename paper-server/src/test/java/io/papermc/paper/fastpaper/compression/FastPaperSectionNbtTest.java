package io.papermc.paper.fastpaper.compression;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Random;
import java.util.zip.InflaterInputStream;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import org.bukkit.support.RegistryHelper;
import org.bukkit.support.environment.VanillaFeature;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** FastPaper - tags written by {@link FastPaperSectionNbt} equal the ones the section codecs encode. */
@VanillaFeature
public class FastPaperSectionNbtTest {

    private static final int[] PALETTE_SIZES = {1, 2, 3, 15, 16, 17, 32, 33, 64, 65, 200, 300};

    @Test
    public void blockStatesEqualCodec() {
        final PalettedContainerFactory factory = PalettedContainerFactory.create(RegistryHelper.registryAccess());
        final Random random = new Random(1);
        for (final int size : PALETTE_SIZES) {
            for (int round = 0; round < 8; round++) {
                final BlockState[] states = new BlockState[size];
                for (int i = 0; i < size; i++) {
                    states[i] = Block.BLOCK_STATE_REGISTRY.byId(random.nextInt(Block.BLOCK_STATE_REGISTRY.size()));
                }
                final PalettedContainer<BlockState> container = new PalettedContainer<>(Blocks.AIR.defaultBlockState(), factory.blockStatesStrategy(), null);
                // Odd rounds leave air in, even ones leave the palette's first entry unused.
                for (int i = round & 1; i < 4096; i++) {
                    container.set(i & 15, i >> 8, i >> 4 & 15, states[i < size ? i : random.nextInt(size)]);
                }
                final CompoundTag expected = new CompoundTag();
                expected.store("block_states", factory.blockStatesContainerCodec(), container);
                final CompoundTag actual = new CompoundTag();
                FastPaperSectionNbt.storeBlockStates(actual, container, factory.blockStatesContainerCodec());
                Assertions.assertEquals(expected, actual, "palette of " + size);
            }
        }
    }

    @Test
    public void biomesEqualCodec() {
        final PalettedContainerFactory factory = PalettedContainerFactory.create(RegistryHelper.registryAccess());
        final Registry<Biome> registry = RegistryHelper.registryAccess().lookupOrThrow(Registries.BIOME);
        final Random random = new Random(2);
        for (int size = 1; size <= 12; size++) {
            final PalettedContainer<Holder<Biome>> container = new PalettedContainer<>(factory.defaultBiome(), factory.biomeStrategy(), null);
            for (int i = 0; i < 64; i++) {
                container.set(i & 3, i >> 4, i >> 2 & 3, registry.asHolderIdMap().byId(random.nextInt(size)));
            }
            final CompoundTag expected = new CompoundTag();
            expected.store("biomes", factory.biomeContainerCodec(), container);
            final CompoundTag actual = new CompoundTag();
            FastPaperSectionNbt.storeBiomes(actual, container, factory.biomeContainerCodec());
            Assertions.assertEquals(expected, actual, size + " biomes");
        }
    }

    @Test
    public void emptyListEqualsCodec() {
        final CompoundTag expected = new CompoundTag();
        expected.store("list", BlockState.CODEC.listOf(), List.of());
        final CompoundTag actual = new CompoundTag();
        FastPaperSectionNbt.storeList(actual, "list", BlockState.CODEC.listOf(), List.of());
        Assertions.assertEquals(expected, actual);
    }

    /** Consecutive and overlapping streams of one thread must not see each other's bytes. */
    @Test
    public void reusedBuffersKeepStreamsApart() throws Exception {
        final Random random = new Random(3);
        for (int i = 0; i < 50; i++) {
            final byte[] first = new byte[random.nextInt(200_000)];
            final byte[] second = new byte[random.nextInt(50_000)];
            random.nextBytes(first);
            random.nextBytes(second);
            final ByteArrayOutputStream firstOut = new ByteArrayOutputStream();
            final ByteArrayOutputStream secondOut = new ByteArrayOutputStream();
            final OutputStream outer = new FastPaperNativeDeflate.DeflatingOutputStream(firstOut);
            outer.write(first, 0, first.length / 2);
            try (OutputStream inner = new FastPaperNativeDeflate.DeflatingOutputStream(secondOut)) {
                inner.write(second);
            }
            outer.write(first, first.length / 2, first.length - first.length / 2);
            outer.close();
            Assertions.assertArrayEquals(first, new InflaterInputStream(new ByteArrayInputStream(firstOut.toByteArray())).readAllBytes());
            Assertions.assertArrayEquals(second, new InflaterInputStream(new ByteArrayInputStream(secondOut.toByteArray())).readAllBytes());
        }
    }
}
