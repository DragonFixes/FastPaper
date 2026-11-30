package gg.drak.fastpaper.loader;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

/** One published FastPaper build, as the API describes it or as the cache remembers it. */
final class BuildInfo {

    final String mcVersion;
    final long build;
    final String channel;
    final String commit;
    final String changes;
    final String fileName;
    final long sizeBytes;
    final String sha256;
    final String downloadHref;
    final String createdAt;

    BuildInfo(String mcVersion, long build, String channel, String commit, String changes, String fileName,
              long sizeBytes, String sha256, String downloadHref, String createdAt) {
        this.mcVersion = mcVersion;
        this.build = build;
        this.channel = channel;
        this.commit = commit;
        this.changes = changes;
        this.fileName = fileName;
        this.sizeBytes = sizeBytes;
        this.sha256 = sha256;
        this.downloadHref = downloadHref;
        this.createdAt = createdAt;
    }

    static BuildInfo fromApi(Map<String, Object> data) {
        if (data == null) throw new IllegalArgumentException("Response has no build data.");
        String sha = Json.string(data, "sha256");
        String href = Json.string(data, "downloadHref");
        String mc = Json.string(data, "mcVersion");
        long build = Json.number(data, "build", -1);
        if (sha == null || href == null || mc == null || build < 1) {
            throw new IllegalArgumentException("Response is missing build fields.");
        }
        return new BuildInfo(mc, build, Json.string(data, "channel"), Json.string(data, "commit"),
            Json.string(data, "changes"), Json.string(data, "fileName"), Json.number(data, "sizeBytes", -1),
            sha.toLowerCase(java.util.Locale.ROOT), href, Json.string(data, "createdAt"));
    }

    String shortCommit() {
        return commit == null ? null : commit.substring(0, Math.min(8, commit.length()));
    }

    /** {@code 26.3 #12} */
    String label() {
        return mcVersion + " #" + build;
    }

    void save(Path file) throws IOException {
        Properties properties = new Properties();
        put(properties, "mc-version", mcVersion);
        put(properties, "build", String.valueOf(build));
        put(properties, "channel", channel);
        put(properties, "commit", commit);
        put(properties, "changes", changes);
        put(properties, "file-name", fileName);
        put(properties, "size-bytes", String.valueOf(sizeBytes));
        put(properties, "sha256", sha256);
        put(properties, "download-href", downloadHref);
        put(properties, "created-at", createdAt);
        try (OutputStream out = Files.newOutputStream(file)) {
            properties.store(new java.io.OutputStreamWriter(out, StandardCharsets.UTF_8), Brand.NAME + " build in use");
        }
    }

    static BuildInfo load(Path file) {
        if (!Files.isRegularFile(file)) return null;
        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            properties.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
            return new BuildInfo(properties.getProperty("mc-version"),
                Long.parseLong(properties.getProperty("build", "-1")),
                properties.getProperty("channel"), properties.getProperty("commit"),
                properties.getProperty("changes"), properties.getProperty("file-name"),
                Long.parseLong(properties.getProperty("size-bytes", "-1")),
                properties.getProperty("sha256"), properties.getProperty("download-href"),
                properties.getProperty("created-at"));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static void put(Properties properties, String key, String value) {
        if (value != null) properties.setProperty(key, value);
    }
}
