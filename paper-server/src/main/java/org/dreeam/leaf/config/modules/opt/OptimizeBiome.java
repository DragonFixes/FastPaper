package org.dreeam.leaf.config.modules.opt;

import org.dreeam.leaf.config.ConfigModule;
import org.dreeam.leaf.config.ConfigCategory;

public class OptimizeBiome extends ConfigModule {
    public String basePath() {
        return ConfigCategory.PERF.basePath() + ".cache-biome";
    }

    public static boolean enabled = true;
    public static boolean mobSpawn = true;
    public static boolean advancement = true;

    @Override
    public void onLoaded() {
        enabled = globalConfig.getBoolean(basePath() + ".enabled", enabled);
        mobSpawn = globalConfig.getBoolean(basePath() + ".mob-spawning", mobSpawn);
        advancement = globalConfig.getBoolean(basePath() + ".advancements", advancement);
    }
}
