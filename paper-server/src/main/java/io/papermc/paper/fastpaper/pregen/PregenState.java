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
import net.minecraft.server.level.ServerLevel;
import org.jspecify.annotations.NullMarked;

/**
 * What a task keeps on disk, in the folder of its dimension: a world that is deleted or replaced takes it along.
 *
 * @param nextCell first spiral position (cell) the task has not opened yet
 * @param unverified earlier positions whose chunks are not all known to be saved; they are checked again on resume
 * @param done chunks in the cells known to be saved
 */
@NullMarked
record PregenState(
    PregenArea area, int limit, boolean paused, long nextCell, List<Long> unverified, long done, long activeMillis
) {
    /** Names the visiting order; positions saved under another order mean nothing in this one. */
    private static final String ORDER = "cells-4x4";
    private static final String FILE = "fastpaper-pregen.properties";

    static Path fileOf(final ServerLevel level) {
        return level.getServer().storageSource.getDimensionPath(level.dimension()).resolve(FILE);
    }

    static PregenState read(final Path file) throws IOException {
        final Properties p = new Properties();
        try (Reader reader = Files.newBufferedReader(file)) {
            p.load(reader);
        }
        try {
            // with another order, the task goes through its area from the start and skips what is saved
            final boolean sameOrder = ORDER.equals(p.getProperty("order"));
            final List<Long> unverified = new ArrayList<>();
            for (final String part : (sameOrder ? required(p, "unverified-cells") : "").split(",")) {
                if (!part.isBlank()) {
                    unverified.add(Long.parseLong(part.trim()));
                }
            }
            return new PregenState(
                new PregenArea(Integer.parseInt(required(p, "center-x")), Integer.parseInt(required(p, "center-z")),
                    Integer.parseInt(required(p, "radius")), "circle".equals(required(p, "shape")),
                    Integer.parseInt(required(p, "inner-radius"))),
                Integer.parseInt(required(p, "max-chunks-per-second")),
                Boolean.parseBoolean(required(p, "paused")),
                sameOrder ? Long.parseLong(required(p, "next-cell")) : 0L,
                unverified,
                sameOrder ? Long.parseLong(required(p, "done-chunks")) : 0L,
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

    void write(final Path file) throws IOException {
        final Properties p = new Properties();
        p.setProperty("center-x", Integer.toString(this.area.centerX()));
        p.setProperty("center-z", Integer.toString(this.area.centerZ()));
        p.setProperty("radius", Integer.toString(this.area.radius()));
        p.setProperty("inner-radius", Integer.toString(this.area.inner()));
        p.setProperty("shape", this.area.circle() ? "circle" : "square");
        p.setProperty("max-chunks-per-second", Integer.toString(this.limit));
        p.setProperty("paused", Boolean.toString(this.paused));
        p.setProperty("order", ORDER);
        p.setProperty("next-cell", Long.toString(this.nextCell));
        p.setProperty("unverified-cells", String.join(",", this.unverified.stream().map(String::valueOf).toList()));
        p.setProperty("done-chunks", Long.toString(this.done));
        p.setProperty("active-millis", Long.toString(this.activeMillis));
        final Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        Files.createDirectories(file.getParent());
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
