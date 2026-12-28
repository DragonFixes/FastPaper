package io.papermc.paper.fastpaper.plugins;

import com.mojang.logging.LogUtils;
import io.papermc.paper.plugin.entrypoint.Entrypoint;
import io.papermc.paper.plugin.entrypoint.LaunchEntryPointHandler;
import io.papermc.paper.plugin.provider.PluginProvider;
import io.papermc.paper.plugin.provider.type.spigot.SpigotPluginProvider;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.CodeSource;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.jar.JarFile;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftServer;
import org.bukkit.craftbukkit.util.Commodore;
import org.bukkit.plugin.java.ConvertedClassCache;
import org.bukkit.plugin.java.PluginClassLoader;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassWriter;
import org.slf4j.Logger;

/**
 * Keeps the classes that Bukkit plugins load during startup in {@code cache/fastpaper-plugins}, already converted
 * by {@link Commodore}, so the next start neither unzips nor converts them.
 * <p>
 * There is one file per plugin. Its key covers everything the conversion depends on: the jar, the plugin's name and
 * api-version, the server build and the Java version. A file with another key is ignored and later replaced.
 * <p>
 * Paper plugins are not covered, since their classes are not converted.
 */
@NullMarked
public final class PluginClassCache {

    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final Path DIRECTORY = Path.of("cache", "fastpaper-plugins");
    private static final String SUFFIX = ".fpclasses";
    /** Bytes of class data that may be held in memory, over all plugins. */
    private static final long MEMORY_LIMIT = Math.min(256L << 20, Runtime.getRuntime().maxMemory() / 8L);
    /**
     * How long the first class of a plugin waits for that plugin's file. Reading a file takes about as long as
     * converting a few dozen classes, so a longer wait costs more than it saves.
     */
    private static final long FIRST_USE_WAIT_MILLIS = 20L;
    /** Startup work goes on for a while after the last plugin is enabled, such as load events and first-tick tasks. */
    private static final long SAVE_DELAY_MILLIS = 30_000L;

    private static final AtomicLong MEMORY_USED = new AtomicLong();
    private static final Map<Path, JarCache> JARS = new ConcurrentHashMap<>();
    private static final AtomicBoolean SAVE_SCHEDULED = new AtomicBoolean();
    private static boolean prepared; // guarded by the class
    private static volatile boolean closed;

    private PluginClassCache() {
    }

    /**
     * Starts reading the files of all registered plugins in the background. Does nothing after the first call:
     * plugins loaded by a reload are not cached.
     */
    public static synchronized void prepare() {
        // Without old API support nothing is converted, so there is nothing to keep.
        if (!PluginLoading.CLASS_CACHE || Boolean.getBoolean("paper.disableOldApiSupport") || prepared || closed) {
            return;
        }
        prepared = true;

        final int threads = Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 1, 4);
        final ExecutorService executor = Executors.newFixedThreadPool(threads, task -> daemon(task, "FastPaper Plugin Class Cache Reader"));
        final CompletableFuture<byte @Nullable []> build = CompletableFuture.supplyAsync(PluginClassCache::hashServerBuild, executor);
        final List<CompletableFuture<Void>> reads = new ArrayList<>();
        for (final PluginProvider<?> provider : LaunchEntryPointHandler.INSTANCE.get(Entrypoint.PLUGIN).getRegisteredProviders()) {
            if (provider instanceof final SpigotPluginProvider spigot) {
                final JarCache jar = new JarCache(
                    spigot.getSource(), spigot.file(), spigot.getMeta().getName(), String.valueOf(spigot.getMeta().getAPIVersion())
                );
                JARS.put(normalize(spigot.getSource()), jar);
                // Chained instead of joined, so that a waiting jar never occupies the thread that hashes the build.
                reads.add(build.thenAcceptAsync(jar::read, executor));
            }
        }
        // The reads are only submitted once the build is hashed, and a shut down executor would refuse them.
        CompletableFuture.allOf(reads.toArray(CompletableFuture[]::new)).whenComplete((result, error) -> executor.shutdown());
        PluginClassLoader.CLASS_CACHE_FACTORY = PluginClassCache::forJar;
    }

    /** Saves the classes loaded so far after a delay, from a background thread. */
    public static void saveLater() {
        if (closed || !isPrepared() || !SAVE_SCHEDULED.compareAndSet(false, true)) {
            return;
        }
        daemon(() -> {
            try {
                Thread.sleep(SAVE_DELAY_MILLIS);
            } catch (final InterruptedException e) {
                return;
            }
            save();
        }, "FastPaper Plugin Class Cache Writer").start();
    }

    /**
     * Saves the classes loaded so far and frees the memory they used. Classes loaded later are read from their jar.
     * Only the first call does anything; a call made during it returns once it is done.
     */
    public static synchronized void save() {
        if (!prepared || closed) {
            return;
        }
        closed = true;
        PluginClassLoader.CLASS_CACHE_FACTORY = null;
        final Set<String> current = new HashSet<>();
        for (final JarCache jar : JARS.values()) {
            current.add(jar.file.getFileName().toString().toLowerCase(Locale.ROOT));
            try {
                jar.saveAndRelease();
            } catch (final IOException | RuntimeException e) {
                LOGGER.warn("Could not save the converted classes of {}", jar.jar, e);
            }
        }
        JARS.clear();
        deleteUnused(current);
    }

    private static synchronized boolean isPrepared() {
        return prepared;
    }

    private static @Nullable ConvertedClassCache forJar(final File file) {
        return JARS.get(normalize(file.toPath()));
    }

    private static Path normalize(final Path path) {
        return path.toAbsolutePath().normalize();
    }

    private static Thread daemon(final Runnable task, final String name) {
        final Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    }

    /** Deletes the files of plugins that are no longer installed. Files not written by this class are left alone. */
    private static void deleteUnused(final Set<String> current) {
        if (!Files.isDirectory(DIRECTORY)) {
            return;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(DIRECTORY, "*" + SUFFIX)) {
            for (final Path file : files) {
                if (!current.contains(file.getFileName().toString().toLowerCase(Locale.ROOT)) && PluginClassCacheFile.isCacheFile(file)) {
                    Files.deleteIfExists(file);
                }
            }
        } catch (final IOException | RuntimeException e) {
            LOGGER.warn("Could not clean up {}", DIRECTORY, e);
        }
    }

    private static boolean reserve(final long bytes) {
        if (MEMORY_USED.addAndGet(bytes) <= MEMORY_LIMIT) {
            return true;
        }
        MEMORY_USED.addAndGet(-bytes);
        return false;
    }

    private static String activeCompatibilities() {
        return String.join(",", new TreeSet<>(((CraftServer) Bukkit.getServer()).activeCompatibilities));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java platform has SHA-256
        }
    }

    private static byte[] hash(final Path file) throws IOException {
        final MessageDigest digest = sha256();
        final byte[] buffer = new byte[1 << 16];
        try (InputStream in = Files.newInputStream(file)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return digest.digest();
    }

    /**
     * Hashes the jars that hold the converter and the library it writes classes with. Hashing the contents tells
     * local builds with the same version apart.
     *
     * @return the hash, or {@code null} if the server does not run from jars
     */
    private static byte @Nullable [] hashServerBuild() {
        try {
            final MessageDigest digest = sha256();
            for (final Class<?> type : new Class<?>[]{Commodore.class, ClassWriter.class}) {
                final CodeSource source = type.getProtectionDomain().getCodeSource();
                final Path jar = source == null ? null : Path.of(source.getLocation().toURI());
                if (jar == null || !Files.isRegularFile(jar)) {
                    return null;
                }
                digest.update(hash(jar));
            }
            return digest.digest();
        } catch (final Exception e) {
            LOGGER.debug("Could not identify the server build", e);
            return null;
        }
    }

    /** The classes of one plugin jar. */
    private static final class JarCache implements ConvertedClassCache {

        private final Path jar;
        private final JarFile jarFile;
        private final String pluginName;
        private final String apiVersion;
        private final Path file;
        /** What the background read found; {@code null} if this jar is not cached. */
        private final CompletableFuture<@Nullable ReadResult> read = new CompletableFuture<>();
        private final AtomicBoolean waited = new AtomicBoolean();
        /** Classes from the file, once they are known to fit the active compatibilities. */
        private volatile @Nullable Map<String, PluginClassCacheFile.Slice> stored;
        private volatile @Nullable Map<String, PluginClassCacheFile.Slice> added = new ConcurrentHashMap<>();

        private record ReadResult(byte[] key, long size, FileTime modified, PluginClassCacheFile.@Nullable Contents contents) {
        }

        private JarCache(final Path jar, final JarFile jarFile, final String pluginName, final String apiVersion) {
            this.jar = jar;
            this.jarFile = jarFile;
            this.pluginName = pluginName;
            this.apiVersion = apiVersion;
            this.file = DIRECTORY.resolve(pluginName.replaceAll("[^A-Za-z0-9_.-]", "_") + SUFFIX);
        }

        private void read(final byte @Nullable [] build) {
            ReadResult result = null;
            try {
                result = build == null || closed ? null : this.readFile(build);
            } catch (final IOException | RuntimeException e) {
                LOGGER.debug("Not caching the classes of {}", this.jar, e);
            } finally {
                this.read.complete(result);
            }
        }

        private @Nullable ReadResult readFile(final byte[] build) throws IOException {
            final long size = Files.size(this.jar);
            final FileTime modified = Files.getLastModifiedTime(this.jar);
            // A jar replaced after the server opened it would pair the new jar's hash with classes of the old one.
            if (modified.toMillis() >= ManagementFactory.getRuntimeMXBean().getStartTime() || this.isSigned()) {
                return null;
            }
            final byte[] key = this.key(build);
            final long fileSize = Files.isRegularFile(this.file) ? Files.size(this.file) : 0L;
            if (!reserve(fileSize)) {
                return null;
            }
            final PluginClassCacheFile.Contents contents = PluginClassCacheFile.read(this.file, key);
            if (contents == null) {
                MEMORY_USED.addAndGet(-fileSize);
            }
            return new ReadResult(key, size, modified, contents);
        }

        /** The signers of a class are only known after its jar entry has been read, which the cache skips. */
        private boolean isSigned() {
            return this.jarFile.stream().anyMatch(entry -> {
                final String name = entry.getName().toUpperCase(Locale.ROOT);
                return name.startsWith("META-INF/") && name.endsWith(".SF");
            });
        }

        private byte[] key(final byte[] build) throws IOException {
            final MessageDigest digest = sha256();
            try (DataOutputStream out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
                out.write(build);
                out.write(hash(this.jar));
                out.writeUTF(this.pluginName);
                out.writeUTF(this.apiVersion);
                // A multi-release jar can hold other classes for another Java version.
                out.writeInt(Runtime.version().feature());
            }
            return digest.digest();
        }

        @Override
        public byte @Nullable [] get(final String path) {
            if (this.added == null) {
                return null;
            }
            Map<String, PluginClassCacheFile.Slice> classes = this.stored;
            if (classes == null) {
                if (!this.isRead()) {
                    return null;
                }
                classes = this.openStored();
            }
            final PluginClassCacheFile.Slice slice = classes.get(path);
            return slice == null ? null : slice.copy();
        }

        @Override
        public void put(final String path, final byte[] converted) {
            final Map<String, PluginClassCacheFile.Slice> added = this.added;
            if (added == null || (this.read.isDone() && this.read.join() == null) || !reserve(converted.length)) {
                return;
            }
            if (added.putIfAbsent(path, new PluginClassCacheFile.Slice(converted)) != null) {
                MEMORY_USED.addAndGet(-converted.length);
            }
        }

        private boolean isRead() {
            if (!this.read.isDone() && this.waited.compareAndSet(false, true)) {
                try {
                    this.read.get(FIRST_USE_WAIT_MILLIS, TimeUnit.MILLISECONDS);
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (final ExecutionException | TimeoutException ignored) {
                    // the class is read from the jar instead
                }
            }
            return this.read.isDone();
        }

        /** The server, and with it the active compatibilities, does not exist yet when the file is read. */
        private synchronized Map<String, PluginClassCacheFile.Slice> openStored() {
            Map<String, PluginClassCacheFile.Slice> classes = this.stored;
            if (classes == null) {
                final ReadResult result = this.read.join();
                final PluginClassCacheFile.Contents contents = result == null ? null : result.contents();
                classes = contents != null && contents.compatibilities().equals(activeCompatibilities()) ? contents.classes() : Map.of();
                this.stored = classes;
            }
            return classes;
        }

        private void saveAndRelease() throws IOException {
            final Map<String, PluginClassCacheFile.Slice> added = Objects.requireNonNull(this.added);
            this.added = null;
            try {
                if (added.isEmpty() || !this.read.isDone()) {
                    return;
                }
                final ReadResult result = this.read.join();
                if (result == null || Files.size(this.jar) != result.size() || !Files.getLastModifiedTime(this.jar).equals(result.modified())) {
                    return;
                }
                final Map<String, PluginClassCacheFile.Slice> classes = new HashMap<>(this.openStored());
                final int before = classes.size();
                added.forEach(classes::putIfAbsent);
                if (classes.size() > before) {
                    PluginClassCacheFile.write(this.file, result.key(), new PluginClassCacheFile.Contents(activeCompatibilities(), classes));
                }
            } finally {
                this.stored = Map.of();
                // The loader keeps this object for as long as the plugin exists, so the file's data must not hang on it.
                this.read.obtrudeValue(null);
            }
        }
    }
}
