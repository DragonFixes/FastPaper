package org.dreeam.leaf.config.modules.opt;

import org.dreeam.leaf.config.ConfigModule;
import org.dreeam.leaf.config.ConfigCategory;

public class TileEntitySnapshotCreation extends ConfigModule {

    public String basePath() {
        return ConfigCategory.PERF.basePath();
    }

    public static boolean enabled = false;

    @Override
    public void onLoaded() {
        enabled = globalConfig.getBoolean(basePath() + ".create-snapshot-on-retrieving-blockstate", enabled,
            globalConfig.pickStringRegionBased("""
                    false: an inventory's holder (e.g. a chest's getHolder()) is the live block state, not a copy,
                    which saves building a snapshot of the block entity. Set true if a plugin expects a snapshot.""",
                """
                    false: 容器的持有者 (例如箱子的 getHolder()) 直接使用方块状态, 不创建快照.
                    如有插件依赖快照, 请设为 true."""));
    }
}
