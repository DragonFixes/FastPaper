package gg.drak.fastpaper.loader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LoaderTest {

    private static final long GIB = JvmPlan.GIB;

    @Test
    void autoHeapUsesHalfOfRamOrMostOfAContainer() {
        JvmPlan plan = JvmPlan.build("auto", "aikar", true, List.of(), List.of(), 16 * GIB, false);
        assertTrue(plan.args.contains("-Xmx8192M"), plan.args.toString());
        assertTrue(plan.args.contains("-Xms8192M"));
        JvmPlan container = JvmPlan.build("auto", "aikar", true, List.of(), List.of(), 8 * GIB, true);
        assertTrue(container.args.contains("-Xmx6656M"), container.args.toString());
        JvmPlan small = JvmPlan.build("auto", "aikar", true, List.of(), List.of(), 3 * GIB, true);
        assertTrue(small.args.contains("-Xmx1536M"), small.args.toString());
        JvmPlan tiny = JvmPlan.build("auto", "aikar", true, List.of(), List.of(), 2 * GIB, true);
        assertTrue(tiny.args.contains("-Xmx1024M"), tiny.args.toString());
        assertTrue(plan.args.contains("-XX:+UseG1GC"));
        assertTrue(plan.args.contains("--add-modules=jdk.incubator.vector"));
    }

    @Test
    void loaderXmxIsPassedOn() {
        JvmPlan plan = JvmPlan.build("auto", "aikar", false, List.of(), List.of("-Xms128M", "-Xmx8G", "-Dfoo=bar"),
            64 * GIB, false);
        assertTrue(plan.args.contains("-Xmx8G"));
        assertTrue(plan.args.contains("-Xms128M"));
        assertTrue(plan.args.contains("-Dfoo=bar"));
        assertEquals(1, plan.args.stream().filter(a -> a.startsWith("-Xmx")).count());
    }

    @Test
    void explicitMemoryWinsAndLargeHeapsGetLargeFlags() {
        JvmPlan plan = JvmPlan.build("16G", "aikar", false, List.of(), List.of("-Xmx2G"), 64 * GIB, false);
        assertTrue(plan.args.contains("-Xmx16384M"));
        assertTrue(plan.args.contains("-XX:G1HeapRegionSize=16M"));
    }

    @Test
    void ownGcReplacesThePreset() {
        JvmPlan plan = JvmPlan.build("4G", "aikar", false, List.of(), List.of("-XX:+UseZGC"), 64 * GIB, false);
        assertFalse(plan.args.contains("-XX:+UseG1GC"));
        assertTrue(plan.args.contains("-XX:+UseZGC"));
    }

    @Test
    void ramPercentageLeavesHeapToTheJvm() {
        JvmPlan plan = JvmPlan.build("auto", "none", false, List.of(),
            List.of("-Xms128M", "-XX:MaxRAMPercentage=95.0"), 8 * GIB, false);
        assertFalse(plan.args.stream().anyMatch(a -> a.startsWith("-Xmx")));
        assertTrue(plan.args.contains("-XX:MaxRAMPercentage=95.0"));
    }

    @Test
    void debuggerAgentStaysWithTheLoader() {
        JvmPlan plan = JvmPlan.build("2G", "none", false, List.of(),
            List.of("-agentlib:jdwp=transport=dt_socket,server=y,address=5005"), 8 * GIB, false);
        assertFalse(plan.args.stream().anyMatch(a -> a.contains("jdwp")));
    }

    @Test
    void parsesApiJson() {
        Object parsed = Json.parse("{\"success\":true,\"data\":{\"build\":12,\"sha256\":\"AB\",\"mcVersion\":\"26.3\","
            + "\"downloadHref\":\"/x\",\"changes\":\"line\\nnext \\u00e9\",\"commit\":null,\"sizeBytes\":84219245}}");
        BuildInfo build = BuildInfo.fromApi(Json.object(Json.object(parsed).get("data")));
        assertEquals(12, build.build);
        assertEquals("ab", build.sha256);
        assertEquals("line\nnext \u00e9", build.changes);
        assertEquals(84219245L, build.sizeBytes);
    }

    /** Resolves a channel against a local API that, like the real one, answers for exactly the channel asked for. */
    private static long newest(String channel, Map<String, Integer> builds, int missingStatus) throws Exception {
        com.sun.net.httpserver.HttpServer api = com.sun.net.httpserver.HttpServer.create(
            new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
        api.createContext("/", exchange -> {
            String query = exchange.getRequestURI().getQuery();
            Integer build = builds.get(query.substring(query.indexOf("channel=") + 8));
            byte[] body = (build == null ? "{\"message\":\"none\"}" : "{\"data\":{\"mcVersion\":\"26.3\",\"build\":" + build
                + ",\"sha256\":\"ab\",\"downloadHref\":\"/x\"}}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(build == null ? missingStatus : 200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        api.start();
        try {
            return new Updater(null, "http://127.0.0.1:" + api.getAddress().getPort(), "test", Path.of("."))
                .fetchBuild("26.3", channel, "latest").build;
        } finally {
            api.stop(0);
        }
    }

    @Test
    void channelsIncludeTheMoreStableOnes() throws Exception {
        Map<String, Integer> betaNewest = Map.of("stable", 2, "beta", 3);
        assertEquals(2, newest("stable", betaNewest, 404));
        assertEquals(3, newest("beta", betaNewest, 404));
        assertEquals(3, newest("experimental", betaNewest, 404));
        Map<String, Integer> stableNewest = Map.of("stable", 5, "beta", 3, "experimental", 4);
        assertEquals(5, newest("beta", stableNewest, 404));
        assertEquals(5, newest("experimental", stableNewest, 404));
        assertEquals(6, newest("experimental", Map.of("stable", 5, "experimental", 6), 404));
        assertEquals(5, newest("beta", Map.of("stable", 5, "experimental", 6), 404));
    }

    @Test
    void channelFailuresAreNotTakenForMissingBuilds() {
        org.junit.jupiter.api.Assertions.assertThrows(Updater.NoBuild.class, () -> newest("beta", Map.of(), 404));
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
            () -> newest("beta", Map.of("stable", 2), 503));
    }

    @Test
    void newerMinecraftVersionBeatsAHigherBuildNumber() {
        BuildInfo old = new BuildInfo("26.3", 40, null, null, null, null, 0, "a", "/", null);
        BuildInfo current = new BuildInfo("26.10.1", 1, null, null, null, null, 0, "b", "/", null);
        assertTrue(Updater.isNewer(current, old));
        assertFalse(Updater.isNewer(old, current));
    }

    @Test
    void configKeepsWindowsPathsAndAppendsNewKeys(@TempDir Path dir) throws Exception {
        Files.write(dir.resolve(LoaderConfig.FILE_NAME), List.of("java=C:\\Program Files\\Java\\bin\\java.exe"));
        LoaderConfig config = LoaderConfig.load(dir, "26.3");
        assertEquals("C:\\Program Files\\Java\\bin\\java.exe", config.get("java"));
        assertEquals("26.3", config.get("minecraft-version"));
        Map<String, String> written = LoaderConfig.parse(Files.readAllLines(dir.resolve(LoaderConfig.FILE_NAME)));
        assertTrue(written.containsKey("auto-update"));
        assertEquals("C:\\Program Files\\Java\\bin\\java.exe", written.get("java"));
    }

    @Test
    void splitsQuotedArguments() {
        assertEquals(List.of("-Da=1", "-Dpath=C:\\My Server", "nogui"),
            LoaderConfig.splitArgs(" -Da=1  \"-Dpath=C:\\My Server\" nogui "));
    }

    @Test
    void formatsSizes() {
        assertEquals(4L * GIB, Format.parseHeap("4G"));
        assertEquals(512L * 1024 * 1024, Format.parseHeap("512m"));
        assertEquals(-1, Format.parseHeap("lots"));
        assertEquals("80.3 MiB", Format.bytes(84_219_245));
        assertEquals("21st", FastPaperLoader.ordinal(21));
        assertEquals("12th", FastPaperLoader.ordinal(12));
    }
}
