package dev.frontier.grid;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.ShapedRecipe;

/** A normal shaped recipe with one dynamic output component. The same assembly
 * path serves the result preview, shift-clicks and vanilla redstone crafters. */
final class MatrixUpgrade extends ShapedRecipe {
    private MatrixUpgrade(ShapedRecipe basic) {
        super(basic.getGroup(), basic.category(), basic.pattern,
            basic.getResultItem(RegistryAccess.EMPTY), basic.showNotification());
    }

    @Override public ItemStack assemble(CraftingInput input, HolderLookup.Provider registries) {
        ItemStack result = super.assemble(input, registries);
        if (!result.is(Grid.Kind.BANK.block().asItem()) || result.getCount() != 1) return result;
        int total = 0;
        for (int i = 0; i < input.size(); i++) {
            ItemStack part = input.getItem(i);
            // Crafting uses one item per occupied slot, even if each contains a stack.
            if (part.is(Grid.Kind.BATTERY.block().asItem()))
                total += Mth.clamp(PowerUnit.itemCharge(part), 0, Grid.Kind.BATTERY.capacity);
        }
        if (total > 0) PowerUnit.setItemCharge(result, Math.min(total, Grid.Kind.BANK.capacity));
        return result;
    }

    @Override public RecipeSerializer<?> getSerializer() { return Grid.MATRIX_UPGRADE.get(); }

    static final class Serializer implements RecipeSerializer<MatrixUpgrade> {
        private static final MapCodec<MatrixUpgrade> DATA =
            ShapedRecipe.Serializer.CODEC.xmap(MatrixUpgrade::new, value -> value);
        private static final StreamCodec<RegistryFriendlyByteBuf, MatrixUpgrade> NETWORK =
            ShapedRecipe.Serializer.STREAM_CODEC.map(MatrixUpgrade::new, value -> value);

        @Override public MapCodec<MatrixUpgrade> codec() { return DATA; }
        @Override public StreamCodec<RegistryFriendlyByteBuf, MatrixUpgrade> streamCodec() { return NETWORK; }
    }
}
