package org.dreeam.leaf.config.modules.misc;

import io.papermc.paper.fastpaper.visibility.VisibilityHooks;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import org.dreeam.leaf.config.ConfigCategory;
import org.dreeam.leaf.config.ConfigModule;
import org.dreeam.leaf.config.LeafConfig;
import org.dreeam.leaf.config.annotations.Experimental;
import org.dreeam.leaf.config.annotations.HotReloadUnsupported;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

public class VisibilityAntiXray extends ConfigModule {

    public String basePath() {
        return ConfigCategory.MISC.basePath() + ".visibility-anti-xray";
    }

    @Experimental
    public static @HotReloadUnsupported boolean enabled = false;
    public static @HotReloadUnsupported List<String> disabledWorlds = List.of();
    public static @HotReloadUnsupported int threads = 2;
    public static @HotReloadUnsupported List<String> valuables = List.of(
        "*_ore", "ancient_debris", "raw_*_block",
        "chest", "trapped_chest", "ender_chest", "*copper_chest", "barrel", "*shulker_box", "decorated_pot",
        "spawner", "trial_spawner", "vault", "beacon", "conduit",
        "furnace", "blast_furnace", "smoker", "hopper", "dispenser", "dropper", "crafter", "brewing_stand", "enchanting_table",
        "gold_block", "diamond_block", "emerald_block", "netherite_block",
        "budding_amethyst", "end_portal_frame", "suspicious_sand", "suspicious_gravel"
    );
    public static boolean usePermission = false;
    public static boolean hideEntities = true;
    public static int eyeMargin = 4;
    public static int maxSweepRadius = 12;
    public static int updateIntervalTicks = 2;
    public static int rehideAfterSeconds = 30;
    private static boolean initialized;

    @Override
    public void onLoaded() {
        globalConfig.addCommentRegionBased(basePath(), """
                Only sends blocks below the surface that the player can see.
                Caves, ores, structures and bases that are out of sight are sent as plain stone,
                so X-ray resource packs, X-ray mods and freecam only show solid stone.
                It replaces Paper's own anti-xray, which should be turned off in worlds that use this.""",
            """
                只发送玩家能够看到的地下方块.
                视线之外的洞穴, 矿物, 结构与基地都会以普通石头的形式发送,
                因此 X-ray 材质包, X-ray 模组与自由视角只能看到实心的石头.
                此功能可替代 Paper 自带的反矿透, 在使用此功能的世界中应关闭后者.""");

        // Levels and players capture these at startup, so a config reload must not change them.
        final boolean configuredEnabled = globalConfig.getBoolean(basePath() + ".enabled", enabled);
        final List<String> configuredWorlds = globalConfig.getList(basePath() + ".disabled-worlds", disabledWorlds,
            globalConfig.pickStringRegionBased(
                "Worlds that are sent normally, by world name or by dimension key such as minecraft:the_end.",
                "正常发送的世界, 填写世界名称或维度 ID, 例如 minecraft:the_end."));
        final int configuredThreads = globalConfig.getInt(basePath() + ".threads", threads,
            globalConfig.pickStringRegionBased(
                "Most threads that work out what players can see. At most a third of the CPUs is used, and at least one thread.",
                "用于计算玩家可见范围的最大线程数. 最多使用三分之一的 CPU, 且至少使用一个线程."));
        final List<String> configuredValuables = globalConfig.getList(basePath() + ".valuables", valuables,
            globalConfig.pickStringRegionBased("""
                    Blocks that are only shown once the player has a direct line of sight to them or is close to them.
                    * stands for any text.""",
                """
                    只有玩家能够直接看到或靠近时才会显示的方块.
                    * 代表任意文本."""));
        if (!initialized) {
            initialized = true;
            enabled = configuredEnabled;
            disabledWorlds = List.copyOf(configuredWorlds);
            threads = Math.clamp(configuredThreads, 1, 64);
            valuables = List.copyOf(configuredValuables);
        }

        usePermission = globalConfig.getBoolean(basePath() + ".use-permission", usePermission,
            globalConfig.pickStringRegionBased(
                "Players with the permission fastpaper.antixray.bypass see everything. Operators have it by default.",
                "拥有 fastpaper.antixray.bypass 权限的玩家可以看到所有方块. 管理员默认拥有此权限."));
        hideEntities = globalConfig.getBoolean(basePath() + ".hide-entities", hideEntities,
            globalConfig.pickStringRegionBased(
                "Whether to also hide entities, including players, that are underground and out of sight.",
                "是否同时隐藏地下视线之外的实体 (包括玩家)."));
        eyeMargin = Math.clamp(globalConfig.getInt(basePath() + ".eye-margin", eyeMargin,
            globalConfig.pickStringRegionBased("""
                    How many blocks around the player's eyes are included, from 2 to 16.
                    Higher values show blocks earlier when moving, but also show more that is out of sight.""",
                """
                    玩家眼睛周围纳入计算的方块距离, 范围为 2 到 16.
                    数值越高, 移动时方块显示越早, 但也会显示更多视线之外的方块.""")), 2, 16);
        maxSweepRadius = Math.clamp(globalConfig.getInt(basePath() + ".max-sweep-radius", maxSweepRadius,
            globalConfig.pickStringRegionBased("""
                    Up to how many chunks away caves and other places below the surface are shown, from 3 to 32.
                    The surface is always shown. CPU and memory use grow quickly above 12.""",
                """
                    地下区域 (例如洞穴) 的最远显示距离, 单位为区块, 范围为 3 到 32.
                    地表始终显示. 超过 12 时 CPU 与内存占用会快速增加.""")), 3, 32);
        updateIntervalTicks = Math.clamp(globalConfig.getInt(basePath() + ".update-interval-ticks", updateIntervalTicks,
            globalConfig.pickStringRegionBased(
                "Least number of ticks between two updates for the same player.",
                "同一玩家两次更新之间的最少 tick 数.")), 1, 20);
        rehideAfterSeconds = globalConfig.getInt(basePath() + ".rehide-after-seconds", rehideAfterSeconds,
            globalConfig.pickStringRegionBased(
                "Seconds after which blocks that are no longer in sight are hidden again. 0 or less keeps them shown.",
                "方块离开视线多少秒后重新隐藏. 小于等于 0 则保持显示."));
    }

    @Override
    public void onPostLoaded() {
        if (enabled) {
            VisibilityHooks.enable(this.valuableBlocks());
        }
    }

    private Set<Block> valuableBlocks() {
        final Set<Block> blocks = new HashSet<>();
        for (final String name : valuables) {
            final String lowerName = name.toLowerCase(Locale.ROOT);
            final String id = lowerName.contains(":") ? lowerName : Identifier.DEFAULT_NAMESPACE + ":" + lowerName;
            final Pattern pattern = Pattern.compile("\\Q" + id.replace("*", "\\E.*\\Q") + "\\E");
            boolean found = false;
            for (final Block block : BuiltInRegistries.BLOCK) {
                if (pattern.matcher(BuiltInRegistries.BLOCK.getKey(block).toString()).matches()) {
                    blocks.add(block);
                    found = true;
                }
            }
            if (!found) {
                LeafConfig.LOGGER.warn("Skip unknown block {}, in {}", name, basePath() + ".valuables");
            }
        }
        return blocks;
    }
}
