package io.papermc.paper.fastpaper.plugins;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.CRC32C;
import java.util.zip.CheckedOutputStream;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * The file format of {@link PluginClassCache}. All numbers are big-endian ints:
 * <pre>
 * magic (8 bytes) | key ({@value #KEY_LENGTH} bytes) | payload length | CRC-32C of the payload | payload
 * payload: compatibilities | class count | (path | class)*
 * </pre>
 * Strings and classes are written as their length followed by their bytes.
 */
@NullMarked
final class PluginClassCacheFile {

    static final int KEY_LENGTH = 32;
    private static final byte[] MAGIC = "FPCLASS1".getBytes(StandardCharsets.US_ASCII);
    private static final int HEADER_LENGTH = MAGIC.length + KEY_LENGTH + 2 * Integer.BYTES;

    /** A class inside a larger array, so that a whole file can stay one array. */
    record Slice(byte[] data, int offset, int length) {

        Slice(final byte[] data) {
            this(data, 0, data.length);
        }

        byte[] copy() {
            return Arrays.copyOfRange(this.data, this.offset, this.offset + this.length);
        }
    }

    record Contents(String compatibilities, Map<String, Slice> classes) {
    }

    private PluginClassCacheFile() {
    }

    /**
     * @return the contents of {@code file}, or {@code null} if it is missing, damaged or was written for another key
     */
    static @Nullable Contents read(final Path file, final byte[] key) {
        final byte[] data;
        try {
            if (!Files.isRegularFile(file)) {
                return null;
            }
            data = Files.readAllBytes(file);
        } catch (final IOException e) {
            return null;
        }
        if (data.length < HEADER_LENGTH
            || !Arrays.equals(data, 0, MAGIC.length, MAGIC, 0, MAGIC.length)
            || !Arrays.equals(data, MAGIC.length, MAGIC.length + KEY_LENGTH, key, 0, key.length)) {
            return null;
        }
        final ByteBuffer in = ByteBuffer.wrap(data).position(MAGIC.length + KEY_LENGTH);
        final int length = in.getInt();
        final int checksum = in.getInt();
        if (length != in.remaining()) {
            return null;
        }
        final CRC32C crc = new CRC32C();
        crc.update(data, HEADER_LENGTH, length);
        if ((int) crc.getValue() != checksum) {
            return null;
        }
        try {
            final String compatibilities = readString(in);
            final int count = in.getInt();
            final Map<String, Slice> classes = new HashMap<>();
            for (int i = 0; i < count; i++) {
                final String path = readString(in);
                classes.put(path, readSlice(in));
            }
            return in.hasRemaining() ? null : new Contents(compatibilities, classes);
        } catch (final RuntimeException e) {
            return null;
        }
    }

    /** Replaces {@code file} in one step, so a reader never sees half of it. */
    static void write(final Path file, final byte[] key, final Contents contents) throws IOException {
        if (key.length != KEY_LENGTH) {
            throw new IllegalArgumentException("key of " + key.length + " bytes");
        }
        final CheckedOutputStream checked = new CheckedOutputStream(OutputStream.nullOutputStream(), new CRC32C());
        final DataOutputStream measure = new DataOutputStream(checked);
        writePayload(measure, contents);
        // DataOutputStream#size stops counting at Integer.MAX_VALUE
        if (measure.size() > Integer.MAX_VALUE - HEADER_LENGTH - 16) {
            throw new IOException("too many classes for one file");
        }

        Files.createDirectories(file.toAbsolutePath().getParent());
        final Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp), 1 << 16))) {
                out.write(MAGIC);
                out.write(key);
                out.writeInt(measure.size());
                out.writeInt((int) checked.getChecksum().getValue());
                writePayload(out, contents);
            }
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE);
            } catch (final AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** Whether {@code file} starts like a file written by {@link #write}. */
    static boolean isCacheFile(final Path file) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try (InputStream in = Files.newInputStream(file)) {
            return Arrays.equals(in.readNBytes(MAGIC.length), MAGIC);
        } catch (final IOException e) {
            return false;
        }
    }

    private static void writePayload(final DataOutputStream out, final Contents contents) throws IOException {
        writeBytes(out, new Slice(contents.compatibilities().getBytes(StandardCharsets.UTF_8)));
        out.writeInt(contents.classes().size());
        for (final Map.Entry<String, Slice> entry : contents.classes().entrySet()) {
            writeBytes(out, new Slice(entry.getKey().getBytes(StandardCharsets.UTF_8)));
            writeBytes(out, entry.getValue());
        }
    }

    private static void writeBytes(final DataOutputStream out, final Slice slice) throws IOException {
        out.writeInt(slice.length());
        out.write(slice.data(), slice.offset(), slice.length());
    }

    private static String readString(final ByteBuffer in) {
        final Slice slice = readSlice(in);
        return new String(slice.data(), slice.offset(), slice.length(), StandardCharsets.UTF_8);
    }

    private static Slice readSlice(final ByteBuffer in) {
        final int length = in.getInt();
        final int offset = in.position();
        in.position(Math.addExact(offset, length));
        if (length < 0) {
            throw new IllegalArgumentException("negative length");
        }
        return new Slice(in.array(), offset, length);
    }
}
