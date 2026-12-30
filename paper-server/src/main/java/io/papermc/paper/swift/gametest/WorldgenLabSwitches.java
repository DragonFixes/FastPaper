package io.papermc.paper.swift.gametest;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * Swift - every worldgen speed-up switch of the noise/surface work (all exact, all default on), so a parity test can
 * generate with all of them off (the vanilla path) and with all of them on, instead of one switch at a time.
 * Missing classes or fields fail loudly: a renamed switch must not silently drop out of the gate.
 */
final class WorldgenLabSwitches {

    private WorldgenLabSwitches() {
    }

    private static final String[][] SWITCHES = {
        // noise fill
        {"io.papermc.paper.swift.worldgen.SwiftFastNoise", "SWIFT_UNIFORM_SECTIONS"},
        {"io.papermc.paper.swift.worldgen.SwiftFastNoise", "SWIFT_FILL_COUNTS"},
        {"io.papermc.paper.swift.worldgen.SwiftFastNoise", "SWIFT_FILL_FAST_PATH"},
        {"io.papermc.paper.swift.worldgen.SwiftFastNoise", "SWIFT_CLASSIFY_FROM_PROOFS"},
        {"io.papermc.paper.swift.worldgen.SwiftLazyDensity", "ENABLED"},
        {"io.papermc.paper.swift.worldgen.SwiftLazyDensity$CornerShare", "ENABLED"},
        {"io.papermc.paper.swift.worldgen.SwiftAquifer", "TOP2_LAZY"},
        {"io.papermc.paper.swift.worldgen.SwiftAquifer", "COLUMN_RUN"},
        {"io.papermc.paper.swift.worldgen.SwiftAquifer", "ANCHOR_TABLE"},
        {"io.papermc.paper.swift.worldgen.SwiftFastSurface", "SWIFT_SURFACE_UNLOCKED_WRITES"},
        {"io.papermc.paper.swift.worldgen.SwiftFastNoise", "SWIFT_FILL_COLUMNS"},
        {"net.minecraft.world.level.levelgen.densityfunction.op.InterpolatedFunction", "SWIFT_INTERPOLATE_COLUMNS"},
        // biomes
        {"io.papermc.paper.swift.worldgen.SwiftClimateTree", "FLAT_BOUNDS"},
        {"io.papermc.paper.swift.worldgen.SwiftClimateTree", "HOIST_STATE"},
        {"io.papermc.paper.swift.worldgen.SwiftClimateTree", "COLUMNS"},
        // surface
        {"io.papermc.paper.swift.worldgen.SwiftSurfaceRuleBytecode", "SWIFT_SURFACE_RULE_BYTECODE"},
        {"io.papermc.paper.swift.worldgen.SwiftFastSurface", "SWIFT_SURFACE_DIRECT_WRITES"},
        {"io.papermc.paper.swift.worldgen.SwiftFastSurface", "SWIFT_SURFACE_DEEP_LAYERS"},
        {"net.minecraft.world.level.levelgen.material.MaterialRuleContext", "SWIFT_ORE_VEIN_SECTIONS"},
        {"net.minecraft.world.level.levelgen.material.MaterialRuleContext", "SWIFT_ORE_VEIN_COLUMNS"},
        {"net.minecraft.world.level.levelgen.material.MaterialRuleContext", "SWIFT_ORE_VEIN_LAZY_RICHNESS"},
        {"net.minecraft.world.level.levelgen.material.MaterialRuleContext", "SWIFT_SURFACE_TEST_ONCE"},
        {"io.papermc.paper.swift.worldgen.SwiftPositionalRandom", "ENABLED"},
        // structures and features (their own parity tests use structures; harmless elsewhere)
        {"net.minecraft.world.level.levelgen.Beardifier", "SWIFT_BEARD_CULL"},
        {"io.papermc.paper.swift.worldgen.SwiftOreHeight", "SPHERE_TABLES"},
        {"io.papermc.paper.swift.feature.SwiftFeatures", "ORE_FAST_PLACE"},
        {"io.papermc.paper.swift.feature.SwiftFeatures", "BIOME_FILTER_SKIP"},
        {"io.papermc.paper.swift.feature.SwiftFeatures", "FEATURE_INDEX_CACHE"},
        {"io.papermc.paper.swift.feature.SwiftFeatures", "MULTIFACE_LOOPS"},
        {"io.papermc.paper.swift.feature.SwiftFeatures", "LAZY_REGION_ATTRIBUTES"},
        {"io.papermc.paper.swift.feature.SwiftFeatures", "FAST_HEIGHTMAP_PRIMING"},
        {"io.papermc.paper.swift.feature.SwiftFeatures", "UNIFORM_BLOCK_COUNTS"},
    };

    private static List<Field> fields() {
        final List<Field> out = new ArrayList<>(SWITCHES.length);
        for (final String[] s : SWITCHES) {
            try {
                final Field field = Class.forName(s[0]).getDeclaredField(s[1]);
                field.setAccessible(true);
                out.add(field);
            } catch (final ReflectiveOperationException e) {
                throw new IllegalStateException("worldgen lab switch " + s[0] + "#" + s[1] + " is missing", e);
            }
        }
        return out;
    }

    /** Current values, in list order, for {@link #restore}. */
    static boolean[] save() {
        final List<Field> fields = fields();
        final boolean[] values = new boolean[fields.size()];
        try {
            for (int i = 0; i < values.length; i++) {
                values[i] = fields.get(i).getBoolean(null);
            }
        } catch (final IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        return values;
    }

    static void setAll(final boolean value) {
        try {
            for (final Field field : fields()) {
                field.setBoolean(null, value);
            }
        } catch (final IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    static void restore(final boolean[] values) {
        final List<Field> fields = fields();
        try {
            for (int i = 0; i < values.length; i++) {
                fields.get(i).setBoolean(null, values[i]);
            }
        } catch (final IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    static int count() {
        return SWITCHES.length;
    }
}
