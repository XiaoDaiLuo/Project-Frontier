package dev.frontier.grid;

import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;

/** The matrix upgrade transfers the charge. No other changes to a battery may be auto-selected. */
public final class MatrixInput {
    private MatrixInput() {}

    public static boolean transfersCharge(CraftingRecipe recipe, ItemStack battery) {
        if (!(recipe instanceof MatrixUpgrade upgrade) || !battery.is(Grid.Kind.BATTERY.block().asItem())) return false;
        var output = upgrade.getResultItem(RegistryAccess.EMPTY);
        if (!output.is(Grid.Kind.BANK.block().asItem()) || output.getCount() != 1) return false;
        int charge = PowerUnit.itemCharge(battery);
        if (charge < 0 || charge > Grid.Kind.BATTERY.capacity) return false;
        var expected = battery.getItem().getDefaultInstance();
        PowerUnit.setItemCharge(expected, charge);
        return ItemStack.isSameItemSameComponents(expected, battery);
    }
}
