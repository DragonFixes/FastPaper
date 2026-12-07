package org.dreeam.leaf.util;

public final class LeafConstants {

    private LeafConstants() {
    }

    // Performance switches are on unless the property is set to false.
    public static final boolean DISABLE_VANILLA_PROFILER = flag("Leaf.disable-vanilla-profiler", true);
    // Math.fma is only fast where the CPU has the instruction (software fma is 10x+ slower), so the default
    // follows Moonrise's detection.
    public static final boolean ENABLE_FMA = flag("Leaf.enableFMA", ca.spottedleaf.moonrise.common.util.FMA.isFMASupported());
    public static final boolean ENABLE_IO_URING = flag("Leaf.enable-io-uring", true); // used only where IoUring.isAvailable()
    public static final boolean ENABLE_BASE64CODER_WARNING = Boolean.getBoolean("Leaf.enable-base64coder-warning");
    public static final boolean DISABLE_VANILLA_DEBUG_FEATURE = flag("Leaf.disable-vanilla-debug-feature", true);
    public static final boolean ASYNC_TRACKER_PROTOCOL_LIB_FIX = Boolean.getBoolean("Leaf.async-tracker-protocol-lib-fix");

    public static final String DISABLE_VANILLA_PROFILER_DOCS_URL = "https://www.leafmc.one/docs/config/system-properties#dleaf-disable-vanilla-profiler";

    private static boolean flag(final String property, final boolean def) {
        final String value = System.getProperty(property);
        return value == null ? def : Boolean.parseBoolean(value);
    }
}
