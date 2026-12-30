package io.papermc.paper.fastpaper.gametest;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * FastPaper - every worldgen speed-up switch of the noise/surface work (all exact, all default on), so a parity test can
 * generate with all of them off (the vanilla path) and with all of them on, instead of one switch at a time.
 * Missing classes or fields fail loudly: a renamed switch must not silently drop out of the gate.
 */
final class WorldgenLabSwitches {

    private WorldgenLabSwitches() {
    }

    private static final String[][] SWITCHES = {
        // noise fill
        {"io.papermc.paper.fastpaper.worldgen.FastPaperFastNoise", "FASTPAPER_UNIFORM_SECTIONS"},
        {"io.papermc.paper.fastpaper.worldgen.FastPaperFastNoise", "FASTPAPER_FILL_COUNTS"},
        {"io.papermc.paper.fastpaper.worldgen.FastPaperFastNoise", "FASTPAPER_FILL_FAST_PATH"},
        {"io.papermc.paper.fastpaper.worldgen.FastPaperFastNoise", "FASTPAPER_CLASSIFY_FROM_PROOFS"},
        {"io.papermc.paper.fastpaper.worldgen.FastPaperLazyDensity", "ENABLED"},
        {"io.papermc.paper.fastpaper.worldgen.FastPaperLazyDensity$CornerShare", "ENABLED"},
        {"io.papermc.paper.fastpaper.worldgen.FastPaperAquifer", "TOP2_LAZY"},
        {"io.papermc.paper.fastpaper.worldgen.FastPaperAquifer", "COLUMN_RUN"},
        {"io.papermc.paper.fastpaper.worldgen.FastPaperAquifer", "ANCHOR_TABLE"},
        {"io.papermc.paper.fastpaper.worldgen.FastPaperFastSurface", "FASTPAPER_SURFACE_UNLOCKED_WRITES"},
        {"io.papermc.paper.fastpaper.worldgen.FastPaperFastNoise", "FASTPAPER_FILL_COLUMNS"},
        {"net.minecraft.world.level.levelgen.densityfunction.op.InterpolatedFunction", "FASTPAPER_INTERPOLATE_COLUMNS"},
        // biomes
        {"io.papermc.paper.fastpaper.worldgen.FastPaperClimateTree", "FLAT_BOUNDS"},
        {"io.papermc.paper.fastpaper.worldgen.FastPaperClimateTree", "HOIST_STATE"},
        {"io.papermc.paper.fastpaper.worldgen.FastPaperClimateTree", "COLUMNS"},
        // surface
        {"io.papermc.paper.fastpaper.worldgen.FastPaperSurfaceRuleBytecode", "FASTPAPER_SURFACE_RULE_BYTECODE"},
        {"io.papermc.paper.fastpaper.worldgen.FastPaperFastSurface", "FASTPAPER_SURFACE_DIRECT_WRITES"},
        {"io.papermc.paper.fastpaper.worldgen.FastPaperFastSurface", "FASTPAPER_SURFACE_DEEP_LAYERS"},
        {"net.minecraft.world.level.levelgen.material.MaterialRuleContext", "FASTPAPER_ORE_VEIN_SECTIONS"},
        {"net.minecraft.world.level.levelgen.material.MaterialRuleContext", "FASTPAPER_ORE_VEIN_COLUMNS"},
        {"net.minecraft.world.level.levelgen.material.MaterialRuleContext", "FASTPAPER_ORE_VEIN_LAZY_RICHNESS"},
        {"net.minecraft.world.level.levelgen.material.MaterialRuleContext", "FASTPAPER_SURFACE_TEST_ONCE"},
        {"io.papermc.paper.fastpaper.worldgen.FastPaperPositionalRandom", "ENABLED"},
        // structures and features (their own parity tests use structures; harmless elsewhere)
        {"net.minecraft.world.level.levelgen.Beardifier", "FASTPAPER_BEARD_CULL"},
        {"io.papermc.paper.fastpaper.worldgen.FastPaperOreHeight", "SPHERE_TABLES"},
        {"io.papermc.paper.fastpaper.feature.FastPaperFeatures", "ORE_FAST_PLACE"},
        {"io.papermc.paper.fastpaper.feature.FastPaperFeatures", "BIOME_FILTER_SKIP"},
        {"io.papermc.paper.fastpaper.feature.FastPaperFeatures", "FEATURE_INDEX_CACHE"},
        {"io.papermc.paper.fastpaper.feature.FastPaperFeatures", "MULTIFACE_LOOPS"},
        {"io.papermc.paper.fastpaper.feature.FastPaperFeatures", "LAZY_REGION_ATTRIBUTES"},
        {"io.papermc.paper.fastpaper.feature.FastPaperFeatures", "FAST_HEIGHTMAP_PRIMING"},
        {"io.papermc.paper.fastpaper.feature.FastPaperFeatures", "UNIFORM_BLOCK_COUNTS"},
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
