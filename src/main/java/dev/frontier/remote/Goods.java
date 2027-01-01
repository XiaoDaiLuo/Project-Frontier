package dev.frontier.remote;

import dev.frontier.field.Seam;
import dev.frontier.industry.Catalog;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

final class Goods {
    private static final Map<String, Item> ITEMS = new HashMap<>();

    private Goods() {}

    // Initialized after registries are frozen, on the server thread.
    private static void include(String key) {
        if (!key.equals("frontier:ark") && !key.equals("frontier:fluid_canister")) {
            BuiltInRegistries.ITEM.getOptional(ResourceLocation.parse(key)).ifPresent(item -> ITEMS.put(key, item));
        }
    }

    static void initialize() {
        ITEMS.clear();
        include("minecraft:coal");
        include("minecraft:charcoal");
        include("minecraft:cobblestone");
        for (Seam seam : Seam.values()) include(seam.itemId);
        for (Catalog.Process recipe : Catalog.DATA.recipes) {
            for (Catalog.Amount a : recipe.inputs) include(a.key);
            for (Catalog.Amount a : recipe.outputs) include(a.key);
        }
    }

    static boolean allowed(String key) { return ITEMS.containsKey(key); }

    static int max(String key) {
        Item item = ITEMS.get(key);
        if (item == null) throw new IllegalArgumentException("这种物品不能托管，要留在现场 " + key);
        return item.getDefaultMaxStackSize();
    }

    static ItemStack stack(String key, int count) {
        if (count < 1 || count > max(key)) throw new IllegalArgumentException("数量不对 " + key);
        return new ItemStack(ITEMS.get(key), count);
    }

    static boolean liquid(String key) {
        return switch (key) {
            case "minecraft:water","frontier:petroleum","frontier:distillate","frontier:brine" -> true;
            default -> false;
        };
    }
}
