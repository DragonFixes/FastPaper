package gg.drak.fastpaper.loader;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The server JVM's arguments: heap, a flag preset, the Vector API module, and whatever
 * the loader itself was started with.
 *
 * <p>Arguments given to the loader come last, so on duplicates the owner's own flags
 * win (HotSpot keeps the last occurrence). A garbage collector chosen there replaces
 * the preset entirely, since two collectors in one command line refuse to start.
 */
final class JvmPlan {

    static final long MIB = 1024L * 1024;
    static final long GIB = 1024L * MIB;
    /** Share of RAM given to the heap when nothing else decides it, on a machine shared with other programs. */
    static final double AUTO_HEAP_SHARE = 0.50;
    /** Share inside a container or panel, where the memory limit is the server's alone. */
    static final double AUTO_HEAP_SHARE_CONTAINER = 0.85;
    static final long MIN_AUTO_HEAP = GIB;
    /** Memory a container keeps outside the heap: off-heap buffers, metaspace, threads, the loader. */
    static final long CONTAINER_HEADROOM = 1536 * MIB;
    /** Heap used when the machine's memory cannot be read. */
    static final long FALLBACK_HEAP = 2 * GIB;
    /** Aikar's flags switch to larger young-generation and region settings above this heap. */
    static final long LARGE_HEAP = 12 * GIB;

    final List<String> args;
    final String heapSummary;
    final String flagsSummary;

    private JvmPlan(List<String> args, String heapSummary, String flagsSummary) {
        this.args = Collections.unmodifiableList(args);
        this.heapSummary = heapSummary;
        this.flagsSummary = flagsSummary;
    }

    /**
     * @param memory      the {@code memory} setting: {@code auto} or a size such as {@code 4G}
     * @param preset      {@code aikar}, {@code zgc} or {@code none}
     * @param simd        add {@code --add-modules=jdk.incubator.vector}
     * @param extra       {@code jvm-args} from the config
     * @param forwarded   the loader's own JVM input arguments
     * @param totalMemory physical memory in bytes, or -1 when unknown
     * @param container   whether the server runs in a container or panel with its own memory limit
     */
    static JvmPlan build(String memory, String preset, boolean simd, List<String> extra, List<String> forwarded,
                         long totalMemory, boolean container) {
        List<String> passOn = new ArrayList<>();
        String forwardedXmx = null;
        String forwardedXms = null;
        boolean forwardedRamPercentage = false;
        boolean forwardedGc = false;
        boolean forwardedVector = false;
        for (String arg : forwarded) {
            if (arg.startsWith("-Xmx")) {
                forwardedXmx = arg.substring(4);
                continue;
            }
            if (arg.startsWith("-Xms")) {
                forwardedXms = arg.substring(4);
                continue;
            }
            if (isLoaderOnly(arg)) continue;
            if (arg.startsWith("-XX:MaxRAMPercentage") || arg.startsWith("-XX:MaxRAM=")) forwardedRamPercentage = true;
            if (isGcSelection(arg)) forwardedGc = true;
            if (arg.contains("jdk.incubator.vector")) forwardedVector = true;
            passOn.add(arg);
        }
        for (String arg : extra) {
            if (isGcSelection(arg)) forwardedGc = true;
            if (arg.contains("jdk.incubator.vector")) forwardedVector = true;
        }

        List<String> args = new ArrayList<>();
        String heapSummary;
        long heapBytes;
        long configured = Format.parseHeap(memory);
        if (configured > 0) {
            heapBytes = configured;
            args.add("-Xms" + Format.heapArg(configured));
            args.add("-Xmx" + Format.heapArg(configured));
            heapSummary = Format.heapArg(configured) + " (memory=" + memory.trim() + ")";
        } else if (forwardedXmx != null) {
            heapBytes = Math.max(0, Format.parseHeap(forwardedXmx));
            args.add("-Xms" + (forwardedXms != null ? forwardedXms : forwardedXmx));
            args.add("-Xmx" + forwardedXmx);
            heapSummary = forwardedXmx + " (from the loader's -Xmx)";
        } else if (forwardedRamPercentage) {
            heapBytes = 0;
            if (forwardedXms != null) args.add("-Xms" + forwardedXms);
            heapSummary = "set by your -XX:MaxRAM flags";
        } else if (totalMemory > 0) {
            double fraction = container ? AUTO_HEAP_SHARE_CONTAINER : AUTO_HEAP_SHARE;
            long share = (long) (totalMemory * fraction);
            // Small containers also need room for the server JVM's native memory and the loader's own JVM.
            boolean capped = container && totalMemory - CONTAINER_HEADROOM < share;
            if (capped) share = totalMemory - CONTAINER_HEADROOM;
            share = share / (256 * MIB) * (256 * MIB);
            heapBytes = Math.max(MIN_AUTO_HEAP, share);
            args.add("-Xms" + Format.heapArg(heapBytes));
            args.add("-Xmx" + Format.heapArg(heapBytes));
            String rule = capped ? "RAM minus " + Format.bytes(CONTAINER_HEADROOM) + " headroom"
                : Math.round(fraction * 100) + "% of RAM";
            heapSummary = Format.heapArg(heapBytes) + " (" + rule + ", " + Format.bytes(totalMemory)
                + (container ? " container" : "") + ")";
        } else {
            heapBytes = FALLBACK_HEAP;
            args.add("-Xms" + Format.heapArg(heapBytes));
            args.add("-Xmx" + Format.heapArg(heapBytes));
            heapSummary = Format.heapArg(heapBytes) + " (RAM unknown)";
        }

        String flagsSummary;
        String name = preset == null ? "aikar" : preset.trim().toLowerCase(Locale.ROOT);
        if (forwardedGc) {
            flagsSummary = "your own GC flags";
        } else if (name.equals("none") || name.isEmpty()) {
            flagsSummary = "none";
        } else if (name.equals("zgc")) {
            args.addAll(zgcFlags());
            flagsSummary = "ZGC";
        } else {
            args.addAll(aikarFlags(heapBytes > LARGE_HEAP));
            flagsSummary = heapBytes > LARGE_HEAP ? "Aikar's G1 (large heap)" : "Aikar's G1";
        }

        if (simd && !forwardedVector) {
            args.add("--add-modules=jdk.incubator.vector");
            flagsSummary += " + SIMD";
        }

        args.addAll(passOn);
        args.addAll(extra);
        return new JvmPlan(args, heapSummary, flagsSummary);
    }

    /** Arguments meaningful only to the loader's JVM, such as a debugger agent port it already holds. */
    private static boolean isLoaderOnly(String arg) {
        return arg.startsWith("-agentlib:jdwp") || arg.startsWith("-Xrunjdwp");
    }

    static boolean isGcSelection(String arg) {
        return arg.startsWith("-XX:+Use") && arg.endsWith("GC");
    }

    static List<String> aikarFlags(boolean largeHeap) {
        List<String> flags = new ArrayList<>();
        flags.add("-XX:+UseG1GC");
        flags.add("-XX:+ParallelRefProcEnabled");
        flags.add("-XX:MaxGCPauseMillis=200");
        flags.add("-XX:+UnlockExperimentalVMOptions");
        flags.add("-XX:+DisableExplicitGC");
        flags.add("-XX:+AlwaysPreTouch");
        flags.add("-XX:G1NewSizePercent=" + (largeHeap ? 40 : 30));
        flags.add("-XX:G1MaxNewSizePercent=" + (largeHeap ? 50 : 40));
        flags.add("-XX:G1HeapRegionSize=" + (largeHeap ? "16M" : "8M"));
        flags.add("-XX:G1ReservePercent=" + (largeHeap ? 15 : 20));
        flags.add("-XX:G1HeapWastePercent=5");
        flags.add("-XX:G1MixedGCCountTarget=4");
        flags.add("-XX:InitiatingHeapOccupancyPercent=" + (largeHeap ? 20 : 15));
        flags.add("-XX:G1MixedGCLiveThresholdPercent=90");
        flags.add("-XX:G1RSetUpdatingPauseTimePercent=5");
        flags.add("-XX:SurvivorRatio=32");
        flags.add("-XX:+PerfDisableSharedMem");
        flags.add("-XX:MaxTenuringThreshold=1");
        flags.add("-Dusing.aikars.flags=https://mcflags.emc.gs");
        flags.add("-Daikars.new.flags=true");
        return flags;
    }

    static List<String> zgcFlags() {
        List<String> flags = new ArrayList<>();
        flags.add("-XX:+UseZGC");
        flags.add("-XX:+DisableExplicitGC");
        flags.add("-XX:+AlwaysPreTouch");
        flags.add("-XX:+PerfDisableSharedMem");
        return flags;
    }
}
