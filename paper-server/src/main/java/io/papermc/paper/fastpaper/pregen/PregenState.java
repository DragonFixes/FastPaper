package io.papermc.paper.fastpaper.pregen;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.jspecify.annotations.NullMarked;

/**
 * What a task keeps on disk.
 *
 * @param nextRegion first spiral position the task has not opened yet
 * @param unverified earlier positions whose chunks are not all known to be saved; they are checked again on resume
 * @param done chunks in the regions known to be saved
 */
@NullMarked
record PregenState(
    String world, PregenArea area, int limit, boolean paused, long nextRegion, List<Long> unverified, long done, long activeMillis
) {
    static final Path FOLDER = Path.of("fastpaper-pregen");

    static Path fileOf(final String world) {
        return FOLDER.resolve(world.replace(':', '.').replace('/', '-') + ".properties");
    }

    static PregenState read(final Path file) throws IOException {
        final Properties p = new Properties();
        try (Reader reader = Files.newBufferedReader(file)) {
            p.load(reader);
        }
        try {
            final List<Long> unverified = new ArrayList<>();
            for (final String part : required(p, "unverified-regions").split(",")) {
                if (!part.isBlank()) {
                    unverified.add(Long.parseLong(part.trim()));
                }
            }
            return new PregenState(
                required(p, "world"),
                new PregenArea(Integer.parseInt(required(p, "center-x")), Integer.parseInt(required(p, "center-z")),
                    Integer.parseInt(required(p, "radius")), "circle".equals(required(p, "shape")),
                    Integer.parseInt(required(p, "inner-radius"))),
                Integer.parseInt(required(p, "max-chunks-per-second")),
                Boolean.parseBoolean(required(p, "paused")),
                Long.parseLong(required(p, "next-region")),
                unverified,
                Long.parseLong(required(p, "done-chunks")),
                Long.parseLong(required(p, "active-millis"))
            );
        } catch (final NumberFormatException e) {
            throw new IOException("bad number: " + e.getMessage(), e);
        }
    }

    private static String required(final Properties p, final String key) throws IOException {
        final String value = p.getProperty(key);
        if (value == null) {
            throw new IOException("missing " + key);
        }
        return value;
    }

    void write() throws IOException {
        final Properties p = new Properties();
        p.setProperty("world", this.world);
        p.setProperty("center-x", Integer.toString(this.area.centerX()));
        p.setProperty("center-z", Integer.toString(this.area.centerZ()));
        p.setProperty("radius", Integer.toString(this.area.radius()));
        p.setProperty("inner-radius", Integer.toString(this.area.inner()));
        p.setProperty("shape", this.area.circle() ? "circle" : "square");
        p.setProperty("max-chunks-per-second", Integer.toString(this.limit));
        p.setProperty("paused", Boolean.toString(this.paused));
        p.setProperty("next-region", Long.toString(this.nextRegion));
        p.setProperty("unverified-regions", String.join(",", this.unverified.stream().map(String::valueOf).toList()));
        p.setProperty("done-chunks", Long.toString(this.done));
        p.setProperty("active-millis", Long.toString(this.activeMillis));
        final Path file = fileOf(this.world);
        final Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        Files.createDirectories(FOLDER);
        try (Writer writer = Files.newBufferedWriter(temporary)) {
            p.store(writer, "FastPaper pregeneration progress. Managed by /pregen.");
        }
        try {
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (final AtomicMoveNotSupportedException e) {
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
