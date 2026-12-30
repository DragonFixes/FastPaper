package io.papermc.paper.fastpaper.gametest;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.cubemob.Slime;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CampfireCookingRecipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

/** Behaviour fixed upstream (Paper and Leaf) that FastPaper carries on 26.3. */
public final class UpstreamFixTests {

    private UpstreamFixTests() {
    }

    // The slime is centred behind the pig, but its wide box begins in front of it, so the arrow reaches the slime first.
    static void arrowHitsNearestBox(final GameTestHelper helper) {
        for (final int pierceLevel : new int[] {0, 2}) {
            final Pig pig = helper.spawn(EntityTypes.PIG, new Vec3(5.0, 1.0, 4.5));
            final Slime slime = helper.spawn(EntityTypes.SLIME, new Vec3(5.5, 1.0, 4.5));
            pig.setNoAi(true);
            slime.setNoAi(true);
            slime.setSize(4, true);
            slime.setPos(helper.absoluteVec(new Vec3(5.5, 1.0, 4.5)));
            helper.assertTrue(slime.getBoundingBox().minX < pig.getBoundingBox().minX, "the slime's box must begin in front of the pig's");

            shoot(helper, pierceLevel);
            final String health = "slime " + slime.getHealth() + ", pig " + pig.getHealth() + ", pierce level " + pierceLevel;
            helper.assertTrue(hurt(slime), "the arrow skipped the nearer box: " + health);
            helper.assertTrue(hurt(pig) == (pierceLevel > 0), "only a piercing arrow may reach the pig: " + health);
            pig.discard();
            slime.discard();
        }
        helper.succeed();
    }

    private static boolean hurt(final LivingEntity entity) {
        return entity.getHealth() < entity.getMaxHealth();
    }

    private static void shoot(final GameTestHelper helper, final int pierceLevel) {
        final Vec3 from = helper.absoluteVec(new Vec3(3.0, 1.5, 4.5));
        final Arrow arrow = new Arrow(helper.getLevel(), from.x, from.y, from.z, new ItemStack(Items.ARROW), null);
        arrow.setPierceLevel((byte) pierceLevel);
        arrow.setDeltaMovement(1.8, 0.0, 0.0);
        helper.getLevel().addFreshEntity(arrow);
        arrow.tick();
        arrow.discard();
    }

    // Touching an item without room for it leaves its pickup delay alone. In creative, the item is consumed anyway.
    static void itemTouchedWithFullInventory(final GameTestHelper helper) {
        try {
            final FastPaperFakePlayer fake = FastPaperFakePlayer.join(helper, "FullInv", new BlockPos(1, 1, 1), false);
            final Inventory inventory = fake.player().getInventory();
            for (int i = 0; i < inventory.getContainerSize(); i++) {
                inventory.setItem(i, new ItemStack(Items.STONE, 64));
            }
            final ItemEntity item = helper.spawnItem(Items.DIAMOND, new Vec3(7.5, 1.0, 7.5));
            item.setNoPickUpDelay();

            item.playerTouch(fake.player());
            helper.assertTrue(!item.isRemoved() && item.getItem().getCount() == 1, "an item was picked up without room for it");
            final int delay = ((org.bukkit.entity.Item) item.getBukkitEntity()).getPickupDelay();
            helper.assertTrue(delay == 0, "the pickup delay became " + delay);

            fake.player().setGameMode(GameType.CREATIVE);
            item.playerTouch(fake.player());
            helper.assertTrue(item.isRemoved(), "a creative player with a full inventory did not pick the item up");
            helper.succeed();
        } finally {
            FastPaperFakePlayer.leaveAll(helper);
        }
    }

    // Two campfire recipes of the test pack both accept an amethyst shard. Which one it gets may not depend on what
    // the same block cooked before.
    static void recipeCheckForgetsOtherInput(final GameTestHelper helper) {
        final RecipeManager.CachedCheck<SingleRecipeInput, CampfireCookingRecipe> check = RecipeManager.createCheck(RecipeType.CAMPFIRE_COOKING);
        final String first = recipe(helper, check, Items.AMETHYST_SHARD);
        final String echo = recipe(helper, check, Items.ECHO_SHARD);
        final String second = recipe(helper, check, Items.AMETHYST_SHARD);
        final String prismarine = recipe(helper, check, Items.PRISMARINE_SHARD);
        final String third = recipe(helper, check, Items.AMETHYST_SHARD);
        helper.assertTrue(!echo.equals(prismarine), "the test recipes are not distinct: " + echo);
        helper.assertTrue(first.equals(second) && first.equals(third), "amethyst cooked with " + first + ", then " + second + ", then " + third);
        helper.succeed();
    }

    private static String recipe(final GameTestHelper helper, final RecipeManager.CachedCheck<SingleRecipeInput, CampfireCookingRecipe> check, final Item item) {
        final String id = check.getRecipeFor(new SingleRecipeInput(new ItemStack(item)), helper.getLevel()).map(holder -> holder.id().toString()).orElse("none");
        helper.assertTrue(!id.equals("none"), "no campfire recipe for " + item);
        return id;
    }
}
