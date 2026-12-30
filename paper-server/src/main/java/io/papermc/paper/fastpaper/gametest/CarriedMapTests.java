package io.papermc.paper.fastpaper.gametest;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.dreeam.leaf.config.modules.opt.OptimizeItemTicking;

/** A map stays held while it is anywhere in the inventory, also when only the items in the hands are ticked. */
final class CarriedMapTests {
    private CarriedMapTests() {
    }

    static void staysHeldOutsideHands(final GameTestHelper helper) {
        final boolean before = OptimizeItemTicking.onlyTickItemsInHand;
        try {
            for (final boolean handOnly : new boolean[] {true, false}) {
                OptimizeItemTicking.onlyTickItemsInHand = handOnly;
                check(helper, "hand only " + handOnly + ": ");
            }
        } finally {
            OptimizeItemTicking.onlyTickItemsInHand = before;
            FastPaperFakePlayer.leaveAll(helper);
        }
        helper.succeed();
    }

    private static void check(final GameTestHelper helper, final String mode) {
        final ServerPlayer player = FastPaperFakePlayer.join(helper, "Map", new BlockPos(4, 1, 4), false).player();
        final BlockPos at = player.blockPosition();
        final ItemStack map = MapItem.create(helper.getLevel(), at.getX(), at.getZ(), (byte) 0, true, false);
        final MapItemSavedData data = MapItem.getSavedData(map, helper.getLevel());
        player.getInventory().setSelectedSlot(0);
        player.getInventory().setItem(0, map);
        player.doTick();
        helper.assertTrue(held(player, data), mode + "held in the hand");

        player.getInventory().setSelectedSlot(1);
        for (int i = 0; i < 3; i++) {
            player.doTick();
        }
        helper.assertTrue(held(player, data), mode + "held after switching to another slot");

        player.getInventory().setItem(0, ItemStack.EMPTY);
        player.doTick();
        helper.assertTrue(!held(player, data) && !player.subscribedMaps.contains(data), mode + "released after leaving the inventory");
    }

    private static boolean held(final ServerPlayer player, final MapItemSavedData data) {
        return player.inventoryMaps.contains(data) && data.decorations.containsKey(player.getPlainTextName());
    }
}
