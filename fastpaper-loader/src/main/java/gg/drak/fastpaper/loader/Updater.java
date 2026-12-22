package gg.drak.fastpaper.loader;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Finds the server build to run and keeps it in {@code cache/<project>/} ({@link Brand#PROJECT}).
 *
 * <p>The API is asked for the wanted build on every start; the jar is downloaded only
 * when its SHA-256 differs from the cached one. A download goes to a temporary file
 * and is moved into place only after its hash checks out, so an interrupted or
 * corrupted download never replaces a working jar. When the API cannot be reached
 * the cached jar runs instead.
 */
final class Updater {

    static final String PROJECT = Brand.PROJECT;
    private static final int CONNECT_TIMEOUT_MS = 8_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    /** Jars kept besides the current one, so a bad build can be rolled back by pinning. */
    private static final int KEEP_PREVIOUS = 2;

    /**
     * The API answered but refused the request, e.g. no build for that version or channel.
     * Unlike a network failure, retrying or checking the connection does not help.
     */
    static class ApiRefusal extends IOException {
        ApiRefusal(String message) {
            super(message);
        }

        ApiRefusal(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** The API has no such build. */
    static final class NoBuild extends ApiRefusal {
        NoBuild(String message) {
            super(message);
        }
    }

    /** What {@link #resolve} settled on. */
    static final class Result {
        final Path jar;
        final BuildInfo build;
        final BuildInfo previous;
        final boolean downloaded;
        final boolean offline;
        final String note;

        Result(Path jar, BuildInfo build, BuildInfo previous, boolean downloaded, boolean offline, String note) {
            this.jar = jar;
            this.build = build;
            this.previous = previous;
            this.downloaded = downloaded;
            this.offline = offline;
            this.note = note;
        }
    }

    private final Console console;
    private final String apiUrl;
    private final String userAgent;
    private final Path cacheDir;

    Updater(Console console, String apiUrl, String loaderVersion, Path serverDir) {
        this.console = console;
        this.apiUrl = apiUrl.replaceAll("/+$", "");
        this.userAgent = Brand.NAME + "Loader/" + loaderVersion + " (+" + Brand.GITHUB + ")";
        this.cacheDir = serverDir.resolve("cache").resolve(PROJECT);
    }

    Path cacheDir() {
        return cacheDir;
    }

    Result resolve(String mcVersion, String channel, String pinnedBuild, boolean autoUpdate) throws IOException {
        Files.createDirectories(cacheDir);
        Path stateFile = cacheDir.resolve("current.properties");
        BuildInfo cached = BuildInfo.load(stateFile);
        Path cachedJar = cached == null ? null : jarFor(cached);
        boolean cachedUsable = cachedJar != null && Files.isRegularFile(cachedJar);

        if (!autoUpdate && cachedUsable) {
            return new Result(cachedJar, cached, null, false, false, "auto-update is off");
        }

        BuildInfo wanted;
        try {
            wanted = fetchBuild(mcVersion, channel, pinnedBuild);
        } catch (IOException | RuntimeException e) {
            if (cachedUsable) {
                return new Result(cachedJar, cached, null, false, true, describe(e));
            }
            if (e instanceof ApiRefusal) {
                throw new ApiRefusal(apiUrl + " has no build to run: " + describe(e)
                    + " No " + Brand.NAME + " jar is cached yet.", e);
            }
            throw new IOException("Could not reach " + apiUrl + " (" + describe(e)
                + ") and no " + Brand.NAME + " jar is cached yet.", e);
        }

        Path target = jarFor(wanted);
        if (Files.isRegularFile(target) && wanted.sha256.equals(sha256(target))) {
            if (cached == null || cached.build != wanted.build || !wanted.mcVersion.equals(cached.mcVersion)) {
                wanted.save(stateFile);
            }
            return new Result(target, wanted, cached, false, false, null);
        }

        try {
            download(wanted, target);
        } catch (IOException e) {
            if (!cachedUsable) throw e;
            console.endProgress();
            return new Result(cachedJar, cached, null, false, true, "download failed: " + describe(e));
        }
        wanted.save(stateFile);
        prune(target);
        return new Result(target, wanted, cached, true, false, null);
    }

    private Path jarFor(BuildInfo build) {
        String mc = build.mcVersion == null ? "unknown" : build.mcVersion.replaceAll("[^0-9A-Za-z._-]", "_");
        return cacheDir.resolve(PROJECT + "-" + mc + "-" + build.build + ".jar");
    }

    BuildInfo fetchBuild(String mcVersion, String channel, String pinnedBuild) throws IOException {
        boolean latestMc = mcVersion == null || mcVersion.isEmpty() || mcVersion.equalsIgnoreCase("latest");
        boolean latestBuild = pinnedBuild == null || pinnedBuild.isEmpty() || pinnedBuild.equalsIgnoreCase("latest");
        if (latestBuild) {
            BuildInfo newest = null;
            NoBuild refusal = null;
            // The API answers for exactly one channel. Only "no such build" skips a channel: ignoring any other
            // failure could move the server back to an older build.
            for (String wanted : channelsFor(channel)) {
                try {
                    BuildInfo build = fetch(latestPath(latestMc ? null : mcVersion, wanted));
                    if (newest == null || isNewer(build, newest)) newest = build;
                } catch (NoBuild e) {
                    if (refusal == null) refusal = e;
                }
            }
            if (newest == null) throw refusal;
            return newest;
        } else {
            if (latestMc) throw new IOException("build=" + pinnedBuild + " needs minecraft-version set to a version.");
            long build;
            try {
                build = Long.parseLong(pinnedBuild.trim());
            } catch (NumberFormatException e) {
                throw new IOException("build must be \"latest\" or a number, not \"" + pinnedBuild + "\".");
            }
            return fetch("/api/v1/software/" + PROJECT + "/builds/" + encode(mcVersion) + "/" + build);
        }
    }

    /** The channels a setting takes builds from: its own and every more stable one. */
    static List<String> channelsFor(String channel) {
        String name = channel == null ? "" : channel.trim().toLowerCase(Locale.ROOT);
        switch (name) {
            case "experimental":
                return Arrays.asList("experimental", "beta", "stable");
            case "beta":
                return Arrays.asList("beta", "stable");
            default:
                return Collections.singletonList(name);
        }
    }

    /** Build numbers count up per Minecraft version, across all channels. */
    static boolean isNewer(BuildInfo a, BuildInfo b) {
        int versions = compareVersions(a.mcVersion, b.mcVersion);
        return versions != 0 ? versions > 0 : a.build > b.build;
    }

    private static int compareVersions(String a, String b) {
        String[] left = a.split("[^0-9]+");
        String[] right = b.split("[^0-9]+");
        for (int i = 0; i < Math.max(left.length, right.length); i++) {
            int order = Integer.compare(versionPart(left, i), versionPart(right, i));
            if (order != 0) return order;
        }
        return 0;
    }

    private static int versionPart(String[] parts, int index) {
        return index >= parts.length || parts[index].isEmpty() ? 0 : Integer.parseInt(parts[index]);
    }

    private static String latestPath(String mcVersion, String channel) {
        StringBuilder query = new StringBuilder();
        if (mcVersion != null) query.append("mc=").append(encode(mcVersion));
        if (!channel.isEmpty()) {
            if (query.length() > 0) query.append('&');
            query.append("channel=").append(encode(channel));
        }
        return "/api/v1/software/" + PROJECT + "/latest" + (query.length() > 0 ? "?" + query : "");
    }

    private BuildInfo fetch(String path) throws IOException {
        HttpURLConnection connection = open(apiUrl + path);
        connection.setRequestProperty("Accept", "application/json");
        int status = connection.getResponseCode();
        String body = readBody(status >= 400 ? connection.getErrorStream() : connection.getInputStream());
        if (status >= 400) {
            // Error bodies from a proxy in front of the API (a 502/503 page) are not JSON.
            String message = null;
            try {
                message = Json.string(Json.object(Json.parse(body)), "message");
            } catch (RuntimeException ignored) {
                // falls back to the status line below
            }
            String text = message != null ? message : "HTTP " + status + (body.trim().isEmpty() ? ""
                : ": " + firstLine(body.trim()));
            // A 5xx means the API is down for now; a 4xx is its answer to this request.
            if (status >= 500) throw new IOException(text);
            throw status == 404 ? new NoBuild(text) : new ApiRefusal(text);
        }
        Map<String, Object> json = Json.object(Json.parse(body));
        return BuildInfo.fromApi(Json.object(json == null ? null : json.get("data")));
    }

    private void download(BuildInfo build, Path target) throws IOException {
        String url = build.downloadHref.startsWith("http") ? build.downloadHref : apiUrl + build.downloadHref;
        console.info("Downloading " + Brand.NAME + " " + console.paint(Console.BOLD, build.label())
            + (build.sizeBytes > 0 ? " (" + Format.bytes(build.sizeBytes) + ")" : "") + "...");

        Path part = target.resolveSibling(target.getFileName() + ".part");
        MessageDigest digest = sha256Digest();
        HttpURLConnection connection = open(url);
        connection.setReadTimeout(READ_TIMEOUT_MS * 2);
        int status = connection.getResponseCode();
        if (status >= 400) throw new IOException("Download failed: HTTP " + status);
        long total = connection.getContentLengthLong() > 0 ? connection.getContentLengthLong() : build.sizeBytes;

        long started = System.nanoTime();
        long lastDraw = 0;
        long done = 0;
        try (InputStream in = connection.getInputStream(); OutputStream out = Files.newOutputStream(part)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                digest.update(buffer, 0, read);
                done += read;
                long now = System.nanoTime();
                if (now - lastDraw > 500_000_000L) {
                    lastDraw = now;
                    console.progress(done, total, rate(done, now - started));
                }
            }
        } catch (IOException e) {
            Files.deleteIfExists(part);
            throw e;
        }
        console.progress(done, total, rate(done, System.nanoTime() - started));
        console.endProgress();

        String actual = hex(digest.digest());
        if (!actual.equals(build.sha256)) {
            Files.deleteIfExists(part);
            throw new IOException("Downloaded jar failed its SHA-256 check (expected " + build.sha256
                + ", got " + actual + "). Nothing was replaced.");
        }
        try {
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        }
        console.success("Verified SHA-256 " + build.sha256.substring(0, 16) + "...");
    }

    /** Deletes cached jars beyond the current one and the newest {@link #KEEP_PREVIOUS}; they are re-downloadable. */
    private void prune(Path keep) {
        List<Path> jars = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(cacheDir, PROJECT + "-*.jar")) {
            for (Path jar : stream) if (!jar.equals(keep)) jars.add(jar);
        } catch (IOException e) {
            return;
        }
        jars.sort((a, b) -> Long.compare(modified(b), modified(a)));
        for (int i = KEEP_PREVIOUS; i < jars.size(); i++) {
            try {
                Files.deleteIfExists(jars.get(i));
            } catch (IOException ignored) {
                // A jar still in use on Windows stays until the next update.
            }
        }
    }

    private static long modified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }

    private HttpURLConnection open(String url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(READ_TIMEOUT_MS);
        connection.setInstanceFollowRedirects(true);
        connection.setRequestProperty("User-Agent", userAgent);
        return connection;
    }

    private static String readBody(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = stream.read(buffer)) != -1) out.write(buffer, 0, read);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static String sha256(Path file) throws IOException {
        MessageDigest digest = sha256Digest();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) digest.update(buffer, 0, read);
        }
        return hex(digest.digest());
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) builder.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        return builder.toString();
    }

    private static long rate(long bytes, long nanos) {
        return nanos <= 0 ? 0 : (long) (bytes / (nanos / 1_000_000_000.0));
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String firstLine(String text) {
        int newline = text.indexOf('\n');
        String line = newline >= 0 ? text.substring(0, newline).trim() : text;
        return line.length() > 120 ? line.substring(0, 117) + "..." : line;
    }

    private static String describe(Throwable e) {
        String message = e.getMessage();
        return message == null || message.isEmpty() ? e.getClass().getSimpleName() : message;
    }
}
