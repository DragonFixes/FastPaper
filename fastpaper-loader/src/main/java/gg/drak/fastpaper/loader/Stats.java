package gg.drak.fastpaper.loader;

import java.io.BufferedReader;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Facts about the machine and the server folder, gathered before the server starts. */
final class Stats {

    /** World folders are measured within this budget so a huge world never delays startup. */
    private static final long WORLD_SCAN_BUDGET_MS = 1_500;

    private Stats() {
    }

    static String osName() {
        String name = System.getProperty("os.name", "?");
        if (name.toLowerCase(Locale.ROOT).startsWith("linux")) {
            String pretty = linuxPrettyName();
            if (pretty != null) name = pretty;
        }
        return name + " (" + System.getProperty("os.arch", "?") + ")";
    }

    private static String linuxPrettyName() {
        Path file = java.nio.file.Paths.get("/etc/os-release");
        if (!Files.isReadable(file)) return null;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.startsWith("PRETTY_NAME=")) return line.substring(12).replace("\"", "").trim();
            }
        } catch (IOException ignored) {
            // Fall back to os.name.
        }
        return null;
    }

    static String cpuName() {
        String env = System.getenv("PROCESSOR_IDENTIFIER");
        Path cpuinfo = java.nio.file.Paths.get("/proc/cpuinfo");
        if (Files.isReadable(cpuinfo)) {
            try (BufferedReader reader = Files.newBufferedReader(cpuinfo, StandardCharsets.UTF_8)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("model name") || line.startsWith("Model")) {
                        int colon = line.indexOf(':');
                        if (colon > 0) return line.substring(colon + 1).trim().replaceAll("\\s+", " ");
                    }
                }
            } catch (IOException ignored) {
                // Fall back below.
            }
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.startsWith("windows")) {
            String output = runQuietly("reg", "query", "HKLM\\HARDWARE\\DESCRIPTION\\System\\CentralProcessor\\0",
                "/v", "ProcessorNameString");
            if (output != null) {
                int marker = output.indexOf("REG_SZ");
                if (marker >= 0) {
                    String name = output.substring(marker + 6).trim();
                    if (!name.isEmpty()) return name.replaceAll("\\s+", " ");
                }
            }
        } else if (os.startsWith("mac")) {
            String output = runQuietly("sysctl", "-n", "machdep.cpu.brand_string");
            if (output != null && !output.trim().isEmpty()) return output.trim();
        }
        if (env != null && !env.isEmpty()) return env;
        return null;
    }

    /** Output of a short system command, or null if it fails or takes over three seconds. */
    private static String runQuietly(String... command) {
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                new java.io.InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) output.append(line).append('\n');
            }
            if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return null;
            }
            return process.exitValue() == 0 ? output.toString() : null;
        } catch (IOException | InterruptedException e) {
            return null;
        }
    }

    static int cores() {
        return Runtime.getRuntime().availableProcessors();
    }

    /** Physical memory as the JVM sees it (container limits included on modern JVMs); -1 when unknown. */
    static long totalMemory() {
        return osBeanLong("getTotalMemorySize", "getTotalPhysicalMemorySize");
    }

    static long freeMemory() {
        return osBeanLong("getFreeMemorySize", "getFreePhysicalMemorySize");
    }

    private static long osBeanLong(String... methods) {
        OperatingSystemMXBean bean = ManagementFactory.getOperatingSystemMXBean();
        Class<?> api;
        try {
            // The exported interface, not the bean's internal class, which strong encapsulation blocks.
            api = Class.forName("com.sun.management.OperatingSystemMXBean");
        } catch (ClassNotFoundException e) {
            return -1;
        }
        if (!api.isInstance(bean)) return -1;
        for (String name : methods) {
            try {
                Method method = api.getMethod(name);
                Object value = method.invoke(bean);
                if (value instanceof Long && (Long) value > 0) return (Long) value;
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Try the next name; older and newer JDKs spell these differently.
            }
        }
        return -1;
    }

    static String javaDescription() {
        String vendor = System.getProperty("java.vendor", "");
        String version = System.getProperty("java.runtime.version", System.getProperty("java.version", "?"));
        return version + (vendor.isEmpty() ? "" : " (" + vendor + ")");
    }

    /** Major Java version of the running JVM: 8 for {@code 1.8}, 25 for {@code 25.0.1}. */
    static int javaMajor() {
        String spec = System.getProperty("java.specification.version", "0");
        if (spec.startsWith("1.")) spec = spec.substring(2);
        try {
            return Integer.parseInt(spec);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Where the server is hosted, when a known panel or container says so. */
    static String hostEnvironment() {
        if (System.getenv("P_SERVER_UUID") != null || System.getenv("P_SERVER_LOCATION") != null) return "Pterodactyl";
        if (System.getenv("KUBERNETES_SERVICE_HOST") != null) return "Kubernetes";
        if (Files.exists(java.nio.file.Paths.get("/.dockerenv"))) return "Docker";
        if (System.getenv("container") != null) return "Container";
        return null;
    }

    static long freeDisk(Path dir) {
        try {
            return Files.getFileStore(dir.toAbsolutePath()).getUsableSpace();
        } catch (IOException e) {
            return -1;
        }
    }

    static int countJars(Path dir) {
        if (!Files.isDirectory(dir)) return 0;
        int count = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.jar")) {
            for (Path ignored : stream) count++;
        } catch (IOException ignored) {
            // Report what was counted.
        }
        return count;
    }

    /** A world folder and its size; {@code size < 0} when the scan ran out of time. */
    static final class World {
        final String name;
        final long size;

        World(String name, long size) {
            this.name = name;
            this.size = size;
        }
    }

    /** Folders holding a {@code level.dat}, largest first. */
    static List<World> worlds(Path serverDir) {
        List<World> worlds = new ArrayList<>();
        if (!Files.isDirectory(serverDir)) return worlds;
        long deadline = System.currentTimeMillis() + WORLD_SCAN_BUDGET_MS;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(serverDir)) {
            for (Path dir : stream) {
                if (!Files.isDirectory(dir) || !Files.isRegularFile(dir.resolve("level.dat"))) continue;
                worlds.add(new World(dir.getFileName().toString(), folderSize(dir, deadline)));
            }
        } catch (IOException ignored) {
            // Report the worlds found so far.
        }
        worlds.sort((a, b) -> Long.compare(b.size, a.size));
        return worlds;
    }

    private static long folderSize(Path dir, final long deadline) {
        final long[] total = {0};
        final boolean[] timedOut = {false};
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    total[0] += attrs.size();
                    if (System.currentTimeMillis() > deadline) {
                        timedOut[0] = true;
                        return FileVisitResult.TERMINATE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
            // Use the partial total.
        }
        return timedOut[0] ? -1 : total[0];
    }

    /** {@code server.properties} values, or an empty map before the first start. */
    static Map<String, String> serverProperties(Path serverDir) {
        Path file = serverDir.resolve("server.properties");
        if (!Files.isRegularFile(file)) return new java.util.HashMap<>();
        try {
            return LoaderConfig.parse(Files.readAllLines(file, StandardCharsets.ISO_8859_1));
        } catch (IOException e) {
            return new java.util.HashMap<>();
        }
    }

    static boolean eulaAccepted(Path serverDir) {
        Map<String, String> eula;
        try {
            Path file = serverDir.resolve("eula.txt");
            if (!Files.isRegularFile(file)) return false;
            eula = LoaderConfig.parse(Files.readAllLines(file, StandardCharsets.ISO_8859_1));
        } catch (IOException e) {
            return false;
        }
        return "true".equalsIgnoreCase(eula.get("eula"));
    }
}
