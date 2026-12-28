package plt;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapelessRecipe;

final class Recipes {
    private Recipes() {
    }

    static ShapelessRecipe make(final NamespacedKey key) {
        return new ShapelessRecipe(key, new ItemStack(Material.STONE)).addIngredient(Material.BARRIER);
    }
}
