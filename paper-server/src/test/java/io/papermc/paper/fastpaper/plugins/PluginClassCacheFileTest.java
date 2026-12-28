package io.papermc.paper.fastpaper.plugins;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Normal
public class PluginClassCacheFileTest {

    private static final byte[] MAIN = {1, 2, 3, 4, 5};
    private static final byte[] OTHER = {9, 8, 7};

    @TempDir
    Path directory;
    private Path file;
    private byte[] key;

    @BeforeEach
    void write() throws IOException {
        this.file = this.directory.resolve("cache").resolve("Test.fpclasses");
        this.key = new byte[PluginClassCacheFile.KEY_LENGTH];
        Arrays.fill(this.key, (byte) 42);
        PluginClassCacheFile.write(this.file, this.key, new PluginClassCacheFile.Contents("a,b", Map.of(
            "com/example/Main.class", new PluginClassCacheFile.Slice(MAIN),
            "com/example/Öther.class", new PluginClassCacheFile.Slice(OTHER),
            "com/example/Empty.class", new PluginClassCacheFile.Slice(new byte[0])
        )));
    }

    @Test
    void roundTrip() throws IOException {
        this.assertIntact(this.file);
        assertTrue(PluginClassCacheFile.isCacheFile(this.file));
        try (var files = Files.list(this.file.getParent())) {
            assertEquals(1L, files.count(), "temporary file left behind");
        }
    }

    @Test
    void slicesOfAReadFileCanBeWrittenAgain() throws IOException {
        PluginClassCacheFile.write(this.file, this.key, assertNotNull0(PluginClassCacheFile.read(this.file, this.key)));
        this.assertIntact(this.file);
    }

    @Test
    void otherKeyIsAMiss() {
        final byte[] other = this.key.clone();
        other[other.length - 1]++;
        assertNull(PluginClassCacheFile.read(this.file, other));
    }

    @Test
    void missingFileIsAMiss() {
        assertNull(PluginClassCacheFile.read(this.directory.resolve("missing.fpclasses"), this.key));
    }

    @Test
    void everyChangedByteIsAMiss() throws IOException {
        final byte[] intact = Files.readAllBytes(this.file);
        for (int i = 0; i < intact.length; i++) {
            final byte[] damaged = intact.clone();
            damaged[i] ^= 0x10;
            Files.write(this.file, damaged);
            assertNull(PluginClassCacheFile.read(this.file, this.key), "byte " + i);
        }
    }

    @Test
    void everyWrongLengthIsAMiss() throws IOException {
        final byte[] intact = Files.readAllBytes(this.file);
        for (int length = 0; length < intact.length; length++) {
            Files.write(this.file, Arrays.copyOf(intact, length));
            assertNull(PluginClassCacheFile.read(this.file, this.key), "length " + length);
        }
        Files.write(this.file, Arrays.copyOf(intact, intact.length + 1));
        assertNull(PluginClassCacheFile.read(this.file, this.key));
    }

    @Test
    void foreignFileIsNotACacheFile() throws IOException {
        final Path foreign = Files.writeString(this.directory.resolve("Foreign.fpclasses"), "something else");
        assertFalse(PluginClassCacheFile.isCacheFile(foreign));
        assertNull(PluginClassCacheFile.read(foreign, this.key));
    }

    private void assertIntact(final Path file) {
        final PluginClassCacheFile.Contents contents = assertNotNull0(PluginClassCacheFile.read(file, this.key));
        assertEquals("a,b", contents.compatibilities());
        assertEquals(3, contents.classes().size());
        assertArrayEquals(MAIN, contents.classes().get("com/example/Main.class").copy());
        assertArrayEquals(OTHER, contents.classes().get("com/example/Öther.class").copy());
        assertArrayEquals(new byte[0], contents.classes().get("com/example/Empty.class").copy());
    }

    private static <T> T assertNotNull0(final T value) {
        assertNotNull(value);
        return value;
    }
}
