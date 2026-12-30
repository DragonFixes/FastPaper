package io.papermc.paper.fastpaper.gametest;

import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.TestFunctionLoader;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.RedstoneLampBlock;

/**
 * FastPaper - Java gameplay-parity tests. Each one pins down a vanilla behaviour that a FastPaper
 * optimisation could plausibly break. Every function here needs a matching
 * {@code gametests/packs/fastpaper-parity/data/fastpaper/test_instance/<name>.json}.
 * <p>
 * Coordinates are relative to the test structure ({@code fastpaper:platform}: 9x6x9, stone floor at y=0).
 */
public final class FastPaperTestFunctions implements TestFunctionLoader {

    private static ResourceKey<Consumer<GameTestHelper>> key(final String name) {
        return ResourceKey.create(Registries.TEST_FUNCTION, Identifier.fromNamespaceAndPath("fastpaper", name));
    }

    @Override
    public void load(final BiConsumer<ResourceKey<Consumer<GameTestHelper>>, Consumer<GameTestHelper>> register) {
        register.accept(key("hopper_moves_item_into_chest"), FastPaperTestFunctions::hopperMovesItemIntoChest);
        register.accept(key("redstone_dust_lights_lamp"), FastPaperTestFunctions::redstoneDustLightsLamp);
        register.accept(key("selector_nbt_filters_entities"), FastPaperTestFunctions::selectorNbtFiltersEntities);
        register.accept(key("selector_nbt_matrix"), FastPaperNbtTests::matrix);
        register.accept(key("nbt_key_filter_differential"), FastPaperNbtDifferentialTests::differential);
        register.accept(key("bench_nbt_selector"), FastPaperNbtBenchmark::bench);
        register.accept(key("selector_world_scan_matrix"), FastPaperSelectorTests::matrix);
        register.accept(key("selector_index_differential"), FastPaperSelectorDifferentialTests::differential);
        register.accept(key("bench_world_selector"), FastPaperSelectorBenchmark::bench);
        register.accept(key("selector_tag_matrix"), FastPaperTagSelectorTests::matrix);
        register.accept(key("fake_player_basics"), FastPaperPlayerCommandTests::basics);
        register.accept(key("poi_villager_claims_bed"), FastPaperPoiTests::claimsBed);
        register.accept(key("poi_far_job_site"), FastPaperPoiTests::farJobSite);
        register.accept(key("retain_village_distance"), FastPaperRetentionTests::villageDistanceAfterLoad);
        register.accept(key("poi_mirror_differential"), FastPaperRetentionTests::mirrorDifferential);
        register.accept(key("spawn_state_differential"), FastPaperSpawnTests::spawnStateDifferential);
        register.accept(key("spawn_lazy_biome_differential"), FastPaperSpawnTests::lazyBiomeDifferential);
        register.accept(key("boxes_differential"), FastPaperBoxTests::differential);
        register.accept(key("biome_lookup_differential"), FastPaperBiomeTests::differential);
        register.accept(key("bench_packed_boxes"), FastPaperBoxTests::bench);
        register.accept(key("bench_spawn_state"), FastPaperSpawnTests::bench);
        register.accept(key("bench_poi_hall_searches"), FastPaperPoiTests::hallSearches);
        register.accept(key("poi_locked_villager_takes_job_placed_later"), FastPaperPoiTests::lockedVillagerTakesJobPlacedLater);
        register.accept(key("poi_villager_claims_bed_freed_later"), FastPaperPoiTests::claimsBedFreedLater);
        register.accept(key("brain_villager_sleeps_at_night"), FastPaperBrainTests::villagerSleepsAtNight);
        register.accept(key("path_async_differential"), FastPaperPathfindingTests::differential);
        register.accept(key("path_pending_semantics"), FastPaperPathfindingTests::pendingPathSemantics);
        register.accept(key("path_zombie_hunts_through_maze"), FastPaperPathfindingTests::zombieHuntsThroughMaze);
        register.accept(key("path_villager_walks_to_target"), FastPaperPathfindingTests::villagerWalksToTarget);
        register.accept(key("bench_async_pathfinding"), FastPaperPathfindingTests::bench);
        register.accept(key("native_deflate_real_chunks"), FastPaperNativeDeflateTests::realChunksRoundTrip);
        register.accept(key("inside_fire_ignites"), FastPaperInsideBlockTests::fireIgnitesAndHurts);
        register.accept(key("inside_lava_ignites"), FastPaperInsideBlockTests::lavaIgnitesAndHurts);
        register.accept(key("inside_lava_cauldron_ignites"), FastPaperInsideBlockTests::lavaCauldronIgnites);
        register.accept(key("inside_water_extinguishes"), FastPaperInsideBlockTests::waterExtinguishes);
        register.accept(key("inside_water_cauldron_drains"), FastPaperInsideBlockTests::waterCauldronExtinguishesAndDrains);
        register.accept(key("inside_powder_snow_freezes"), FastPaperInsideBlockTests::powderSnowFreezes);
        register.accept(key("inside_burning_melts_powder_snow"), FastPaperInsideBlockTests::burningMobMeltsPowderSnow);
        register.accept(key("inside_mixed_field"), FastPaperInsideBlockTests::mixedField);
        register.accept(key("bench_inside_blocks"), FastPaperInsideBlockTests::bench);
        register.accept(key("brain_piglin_admires_gold"), FastPaperBrainTests::piglinAdmiresGold);
        register.accept(key("brain_all_types"), FastPaperBrainLoopTests::allBrainTypes);
        register.accept(key("bench_brain_loop"), FastPaperBrainLoopTests::bench);
        register.accept(key("bench_brain_switches"), FastPaperBrainLoopTests::benchSwitches);
        register.accept(key("poi_search_differential"), FastPaperPoiSearchTests::differential);
        register.accept(key("bench_poi_search"), FastPaperPoiSearchTests::bench);
        register.accept(key("poi_villager_claims_bed_placed_later"), FastPaperPoiTests::claimsBedPlacedLater);
        register.accept(key("poi_villager_takes_job"), FastPaperPoiTests::takesJob);
        register.accept(key("poi_one_workstation_two_villagers"), FastPaperPoiTests::oneWorkstationTwoVillagers);
        register.accept(key("fake_player_tag_scenario"), FastPaperPlayerCommandTests::tagScenario);
        register.accept(key("modify_player_data"), PlayerDataCommandTests::modifyPlayerData);
        register.accept(key("async_locate_command"), AsyncLocateTests::locateCommand);
        register.accept(key("secure_seed_locate"), AsyncLocateTests::secureSeedLocate);
        register.accept(key("async_mob_crowd"), FastPaperAsyncTests::mobCrowd);
        register.accept(key("async_village_distance_parallel_queries"), FastPaperAsyncTests::villageDistanceParallelQueries);
        register.accept(key("async_item_pickup_no_dupe"), FastPaperAsyncTests::itemPickupNoDupe);
        register.accept(key("async_breeding_one_child_per_pair"), FastPaperAsyncTests::breedingOneChildPerPair);
        register.accept(key("async_villagers_one_job_site_each"), FastPaperAsyncTests::villagersOneJobSiteEach);
        register.accept(key("async_worker_chunk_load"), FastPaperAsyncTests::workerChunkLoad);
        register.accept(key("async_removed_while_moving"), FastPaperAsyncTests::removedWhileMoving);
        register.accept(key("bench_async_entities"), FastPaperAsyncTests::bench);
        register.accept(key("async_cramming_counts"), FastPaperAsyncTests::crammingCounts);
        register.accept(key("tracker_pairs_and_unpairs"), FastPaperTrackerTests::pairsAndUnpairs);
        register.accept(key("tracker_moving_entities_reach_player"), FastPaperTrackerTests::movingEntitiesReachPlayer);
        register.accept(key("bench_async_tracker"), FastPaperTrackerTests::bench);
        register.accept(key("ally_differential"), FastPaperAllyTests::differential);
        register.accept(key("ally_plugin_rule_respected"), FastPaperAllyTests::pluginRuleRespected);
        register.accept(key("ally_zombie_targets_villager"), FastPaperAllyTests::zombieTargetsVillager);
        register.accept(key("bench_ally_target_search"), FastPaperAllyTests::bench);
        register.accept(key("los_differential"), FastPaperTargetingTests::differential);
        register.accept(key("los_zombie_targets_visible_villager"), FastPaperTargetingTests::zombieTargetsVisibleVillager);
        register.accept(key("bench_los_nearest_target"), FastPaperTargetingTests::bench);
        register.accept(key("sort_differential"), FastPaperSortTests::differential);
        register.accept(key("sort_sensor_memory_nearest_first"), FastPaperSortTests::sensorMemoryNearestFirst);
        register.accept(key("bench_sensor_sort"), FastPaperSortTests::bench);
        register.accept(key("look_interact_type_index_differential"), FastPaperLookInteractTests::differential);
        register.accept(key("look_interact_villager_targets_player"), FastPaperLookInteractTests::villagerTargetsNearbyPlayer);
        register.accept(key("bench_look_interact"), FastPaperLookInteractTests::bench);
        register.accept(key("ghastling_grows_on_ground"), GhastlingGrowthTests::onGround);
        register.accept(key("ghastling_grows_in_air"), GhastlingGrowthTests::inAir);
        register.accept(key("ghastling_drops_baby_steering"), GhastlingGrowthTests::dropsBabySteering);
        register.accept(key("ghastling_growth_client_and_save"), GhastlingGrowthTests::clientAndSave);
        register.accept(key("carried_map_stays_held"), CarriedMapTests::staysHeldOutsideHands);
        register.accept(key("dropper_drops_into_up_column"), DropperTests::dropsIntoUpColumn);
        register.accept(key("dropper_drops_into_down_column"), DropperTests::dropsIntoDownColumn);
        register.accept(key("dropper_drops_into_water"), DropperTests::dropsIntoWater);
        register.accept(key("dropper_drops_down_into_up_column"), DropperTests::dropsDownIntoUpColumn);
        register.accept(key("dropper_drops_down_into_down_column"), DropperTests::dropsDownIntoDownColumn);
        register.accept(key("hopper_chain_timing"), HopperSleepTests::chainTiming);
        register.accept(key("hopper_item_stack_changes"), HopperSleepTests::itemStackChanges);
        register.accept(key("hopper_containers_change"), HopperSleepTests::containersChange);
        register.accept(key("hopper_redstone_lock"), HopperSleepTests::redstoneLock);
        register.accept(key("hopper_full_target_cooldown"), HopperSleepTests::fullTargetCooldown);
        register.accept(key("hopper_comparator_output"), HopperSleepTests::comparatorOutput);
        register.accept(key("hopper_minecart_above"), HopperSleepTests::hopperMinecart);
        register.accept(key("hopper_containers_replaced"), HopperSleepTests::containersReplaced);
        register.accept(key("hopper_changed_by_entity_worker"), HopperSleepTests::changedByEntityWorker);
        register.accept(key("upstream_arrow_hits_nearest_box"), UpstreamFixTests::arrowHitsNearestBox);
        register.accept(key("upstream_item_full_inventory"), UpstreamFixTests::itemTouchedWithFullInventory);
        register.accept(key("upstream_recipe_check_input"), UpstreamFixTests::recipeCheckForgetsOtherInput);
        register.accept(key("path_type_cache_block_change"), FastPaperPathTypeCacheTests::blockChangeDuringSearch);
        register.accept(key("path_type_cache_air_gap_wall"), FastPaperPathTypeCacheTests::airGapBecomesAWall);
        register.accept(key("aquifer_anchor_cache_parity"), AquiferAnchorCacheTests::parity);
        register.accept(key("beard_cull_parity"), BeardCullTests::parity); // fastpaper lab: beard cull
        register.accept(key("climate_tree_parity"), ClimateTreeTests::parity); // fastpaper lab: flat climate tree bounds
        register.accept(key("climate_resolver_parity"), ClimateTreeTests::resolverParity); // fastpaper lab: climate resolver state
        register.accept(key("flat_surface_rules_parity"), FlatSurfaceRulesTests::parity);
        register.accept(key("flat_surface_rule_condition_order"), FlatSurfaceRulesTests::conditionOrder);
        register.accept(key("ore_height_hoist_parity"), OreHeightHoistTests::parity);
        register.accept(key("ore_sphere_tables_parity"), OreSphereTablesTests::parity); // fastpaper lab: ore sphere tables
        register.accept(key("positional_random_parity"), PositionalRandomTests::parity); // fastpaper: positional random without allocation
        register.accept(key("shared_density_index_parity"), FastPaperDensityIndexTests::parity);
        register.accept(key("masked_parity_chunks"), FastPaperMaskedTests::parityChunks);
        register.accept(key("masked_bench_fill"), FastPaperMaskedTests::benchFill);
        register.accept(key("masked_bench_density_split"), FastPaperMaskedTests::benchDensitySplit);
        register.accept(key("masked_dump_tree"), FastPaperMaskedTests::dumpTree);
        register.accept(key("portk_bench_noise"), FastPaperPortTestsK::benchNoise);
        register.accept(key("portk_parity_chunks"), FastPaperPortTestsK::parityChunks);
        register.accept(key("portk_parity_antixray"), FastPaperPortTestsK::parityAntiXray);
        register.accept(key("portk_parity_end_guard"), FastPaperPortTestsK::parityEndGuard);
        register.accept(key("portl_bench_surface"), FastPaperPortTestsL::benchSurface);
        register.accept(key("portl_parity_surface"), FastPaperPortTestsL::paritySurface);
        register.accept(key("portm_bench_noise"), FastPaperPortTestsM::benchNoise);
        register.accept(key("portm_parity_noise"), FastPaperPortTestsM::parityNoise);
        register.accept(key("portm_parity_chunks"), FastPaperPortTestsM::parityChunks);
        register.accept(key("level_array_follows_map"), FastPaperLevelArrayTests::snapshotFollowsTheLevelMap);
        register.accept(key("ticket_update_blocked_guard"), FastPaperTicketUpdateTests::blockedTicketUpdatesStillThrow);
        register.accept(key("in_wall_section_boundary"), FastPaperInWallTests::eyeOnSectionBoundary);
        register.accept(key("in_wall_damage"), FastPaperInWallTests::suffocationTakesDamage);
        register.accept(key("tracker_visibility_parity"), FastPaperTrackerVisibilityTests::parity);
        register.accept(key("entity_write_skip_parity"), FastPaperEntityWriteTests::entityWriteSkipParity);
        register.accept(key("class_presence_parity"), FastPaperClassPresenceTests::parity);
        register.accept(key("fluid_slope_differential"), FluidAndVillageSearchTests::fluidSlope);
        register.accept(key("bench_fluid_village_search"), FluidAndVillageSearchTests::bench);
        register.accept(key("village_spot_differential"), FluidAndVillageSearchTests::villageSpot);
        register.accept(key("lab2_spread_base_block"), FastPaperLabBatch2Tests::spreadBaseBlock);
        register.accept(key("lab2_random_tick_light"), FastPaperLabBatch2Tests::randomTickLight);
    }

    // Hopper above a chest pulls a dropped item and pushes it down. Guards hopper / item-entity optimisations.
    private static void hopperMovesItemIntoChest(final GameTestHelper helper) {
        final BlockPos chest = new BlockPos(4, 1, 4);
        final BlockPos hopper = chest.above();
        helper.setBlock(chest, Blocks.CHEST);
        helper.setBlock(hopper, Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING, Direction.DOWN));
        helper.spawnItem(Items.DIAMOND, hopper.above());
        helper.succeedWhen(() -> helper.assertContainerContains(chest, Items.DIAMOND));
    }

    // A redstone block powers a 3-long dust line into a lamp. Guards redstone-implementation changes.
    private static void redstoneDustLightsLamp(final GameTestHelper helper) {
        for (int x = 2; x <= 4; x++) {
            helper.setBlock(new BlockPos(x, 1, 4), Blocks.REDSTONE_WIRE);
        }
        final BlockPos lamp = new BlockPos(5, 1, 4);
        helper.setBlock(lamp, Blocks.REDSTONE_LAMP);
        // setBlock places the wire's default state, which is a "dot" that powers nothing sideways.
        // Start from the cross state like a player placement does and let the neighbours shape it.
        final var cross = Blocks.REDSTONE_WIRE.defaultBlockState()
            .setValue(net.minecraft.world.level.block.RedstoneWireBlock.NORTH, net.minecraft.world.level.block.state.properties.RedstoneSide.SIDE)
            .setValue(net.minecraft.world.level.block.RedstoneWireBlock.SOUTH, net.minecraft.world.level.block.state.properties.RedstoneSide.SIDE)
            .setValue(net.minecraft.world.level.block.RedstoneWireBlock.EAST, net.minecraft.world.level.block.state.properties.RedstoneSide.SIDE)
            .setValue(net.minecraft.world.level.block.RedstoneWireBlock.WEST, net.minecraft.world.level.block.state.properties.RedstoneSide.SIDE);
        for (int x = 2; x <= 4; x++) {
            final BlockPos abs = helper.absolutePos(new BlockPos(x, 1, 4));
            helper.getLevel().setBlock(abs, net.minecraft.world.level.block.Block.updateFromNeighbourShapes(cross, helper.getLevel(), abs), 3);
        }
        helper.setBlock(new BlockPos(1, 1, 4), Blocks.REDSTONE_BLOCK);
        helper.succeedWhen(() -> {
            helper.assertBlockPresent(Blocks.STONE, new BlockPos(2, 0, 4));
            helper.assertBlockPresent(Blocks.REDSTONE_BLOCK, new BlockPos(1, 1, 4));
            helper.assertBlockPresent(Blocks.REDSTONE_WIRE, new BlockPos(2, 1, 4));
            helper.assertBlockProperty(new BlockPos(2, 1, 4), net.minecraft.world.level.block.RedstoneWireBlock.POWER, 15);
            helper.assertBlockProperty(new BlockPos(4, 1, 4), net.minecraft.world.level.block.RedstoneWireBlock.EAST,
                net.minecraft.world.level.block.state.properties.RedstoneSide.SIDE);
            helper.assertBlockProperty(new BlockPos(4, 1, 4), net.minecraft.world.level.block.RedstoneWireBlock.POWER, 13);
            helper.assertBlockProperty(lamp, RedstoneLampBlock.LIT, true);
        });
    }

    // `execute if entity @e[..., nbt={...}]` must match exactly the entities whose saved NBT
    // contains the compound - and nothing else. Guards any fast path for nbt= selectors
    // (in profile qJwhW316qQ, nbt= selectors cost ~7 ms/tick by serialising whole players).
    private static void selectorNbtFiltersEntities(final GameTestHelper helper) {
        final Zombie tagged = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(2, 1, 2));
        tagged.setNoAi(true);
        tagged.addTag("fastpaper_nbt_a");
        tagged.setCustomName(net.minecraft.network.chat.Component.literal("fastpaper_match"));
        final Zombie other = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(6, 1, 6));
        other.setNoAi(true);
        other.addTag("fastpaper_nbt_a");

        final BlockPos hit = helper.absolutePos(new BlockPos(4, 1, 1));
        final BlockPos miss = helper.absolutePos(new BlockPos(4, 1, 7));
        final BlockPos count = helper.absolutePos(new BlockPos(4, 1, 4));
        helper.runAfterDelay(2, () -> {
            run(helper, "scoreboard objectives add fastpaper_test dummy");
            run(helper, "execute if entity @e[type=zombie,tag=fastpaper_nbt_a,nbt={CustomName:\"fastpaper_match\"}] run setblock "
                + xyz(hit) + " minecraft:gold_block");
            run(helper, "execute if entity @e[type=zombie,tag=fastpaper_nbt_a,nbt={CustomName:\"nobody\"}] run setblock "
                + xyz(miss) + " minecraft:gold_block");
            // exactly one zombie matches the compound: store the count as a comparator-free block choice
            run(helper, "execute store result score #fastpaper_nbt fastpaper_test if entity @e[type=zombie,tag=fastpaper_nbt_a,nbt={Tags:[\"fastpaper_nbt_a\"]}]");
            run(helper, "execute if score #fastpaper_nbt fastpaper_test matches 2 run setblock " + xyz(count) + " minecraft:diamond_block");
        });
        helper.succeedWhen(() -> {
            helper.assertBlockPresent(Blocks.GOLD_BLOCK, new BlockPos(4, 1, 1));
            helper.assertBlockNotPresent(Blocks.GOLD_BLOCK, new BlockPos(4, 1, 7));
            helper.assertBlockPresent(Blocks.DIAMOND_BLOCK, new BlockPos(4, 1, 4));
        });
    }

    private static void run(final GameTestHelper helper, final String command) {
        final var server = helper.getLevel().getServer();
        final var source = server.createCommandSourceStack().withLevel(helper.getLevel()).withSuppressedOutput();
        server.getCommands().performPrefixedCommand(source, command);
    }

    private static String xyz(final BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }
}
