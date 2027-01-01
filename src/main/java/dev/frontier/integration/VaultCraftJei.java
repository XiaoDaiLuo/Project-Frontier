package dev.frontier.integration;

import dev.frontier.vault.VaultCraftMenu;
import dev.frontier.vault.VaultCraftScreen;
import dev.frontier.vault.VaultLayout;
import java.util.List;
import java.util.Optional;
import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.gui.builder.IClickableIngredientFactory;
import mezz.jei.api.gui.builder.ITooltipBuilder;
import mezz.jei.api.gui.handlers.IGuiContainerHandler;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.transfer.IRecipeTransferError;
import mezz.jei.api.recipe.transfer.IRecipeTransferHandler;
import mezz.jei.api.recipe.transfer.IRecipeTransferHandlerHelper;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import mezz.jei.api.runtime.IClickableIngredient;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;

/** JEI looks up the exact menu class before checking its type. Keep vanilla tables untouched. */
record VaultCraftJei(IRecipeTransferHandlerHelper helper)
        implements IRecipeTransferHandler<VaultCraftMenu,RecipeHolder<CraftingRecipe>> {
    @Override public Class<VaultCraftMenu> getContainerClass(){return VaultCraftMenu.class;}
    @Override public Optional<MenuType<VaultCraftMenu>> getMenuType(){return Optional.of(VaultCraftMenu.type());}
    @Override public RecipeType<RecipeHolder<CraftingRecipe>> getRecipeType(){return RecipeTypes.CRAFTING;}

    static void registerGui(IGuiHandlerRegistration registration){
        registration.addRecipeClickArea(VaultCraftScreen.class,87,36,26,28,RecipeTypes.CRAFTING);
        registration.addGuiContainerHandler(VaultCraftScreen.class,new IGuiContainerHandler<VaultCraftScreen>(){
            @Override public Optional<? extends IClickableIngredient<?>> getClickableIngredientUnderMouse(
                    IClickableIngredientFactory factory,VaultCraftScreen screen,double x,double y){
                if(screen.searchFocused())return Optional.empty();
                var bounds=screen.materialBoundsAt(x,y);
                if(bounds==null)return Optional.empty();
                var stack=screen.materialAt(x,y);
                return stack.isEmpty()?Optional.empty():factory.createBuilder(stack).buildWithArea(bounds);
            }
        });
    }

    // JEI 19.64 still requires this overload. Its transfer context delegates here.
    @SuppressWarnings("removal")
    @Override public IRecipeTransferError transferRecipe(VaultCraftMenu menu,RecipeHolder<CraftingRecipe> holder,
            IRecipeSlotsView slots,Player player,boolean max,boolean execute){
        if(player.containerMenu!=menu||!menu.canUse(menu.source()))return helper.createInternalError();
        // JEI also shows synthetic examples for special recipes. Only accept a live, synced recipe.
        var registered=player.level().getRecipeManager().byKey(holder.id()).orElse(null);
        if(registered==null||registered.value()!=holder.value()
                ||holder.value().getType()!=net.minecraft.world.item.crafting.RecipeType.CRAFTING
                ||!VaultLayout.supports(holder.value()))
            return helper.createUserErrorWithTooltip(Component.literal("此配方需手动摆放"));
        if(!menu.getCarried().isEmpty())
            return helper.createUserErrorWithTooltip(Component.literal("请先放下鼠标上的物品"));
        if(!execute)return new Preview(menu,holder,max);
        return menu.trySend(VaultCraftMenu.FILL,holder.id().toString(),max)?null:
            helper.createUserErrorWithTooltip(Component.literal("材料仓暂未响应，请稍后再试"));
    }

    // JEI checks whole pages at once. Only plan a transfer when the player hovers the button.
    // A shared warehouse may change before the click, so a snapshot never vetoes a transfer.
    private static final class Preview implements IRecipeTransferError {
        private final VaultCraftMenu menu;
        private final RecipeHolder<CraftingRecipe> holder;
        private final boolean max;
        private boolean lastMax;
        private List<Component> estimate;

        Preview(VaultCraftMenu menu,RecipeHolder<CraftingRecipe> holder,boolean max){
            this.menu=menu;this.holder=holder;this.max=max;
        }
        @Override public Type getType(){return Type.COSMETIC;}
        @Override public int getButtonHighlightColor(){return 0;}
        @Override public void getTooltip(ITooltipBuilder tooltip){
            if(!menu.canUse(menu.source()))return;
            boolean many=max||Screen.hasShiftDown();
            // JEI refreshes the preview every tick. Reuse it across the frames in that tick.
            if(estimate==null||lastMax!=many){
                lastMax=many;
                estimate=estimate(many);
            }
            tooltip.addAll(estimate);
        }
        private List<Component> estimate(boolean many){
            var action=Component.literal(many?"尽量填满合成格":"填一份  ·  按住 Shift 尽量多填");
            var items=menu.getItems();
            var grid=items.subList(1,10);
            var stock=VaultLayout.candidates(holder.value(),grid,menu.availableIds(),menu::available);
            var plan=VaultLayout.prepare(grid,items.subList(10,46),stock,menu.credit(),holder.value(),
                menu.recipeMatches(holder),many,menu.source()==1&&menu.canStore());
            String source=menu.source()==2?"团队公仓":"我的储备";
            if(plan==null)return List.of(action,
                Component.literal("暂时无法补料，请检查原料、堆叠和背包空间").withStyle(ChatFormatting.GOLD),
                Component.literal("改名、受损或附魔的材料请手动摆放").withStyle(ChatFormatting.GRAY));
            var amount=Component.literal("预计填至 "+plan.sets()+" 份  ·  从"+source+"取 "+plan.withdrawn()+" 件");
            if(plan.returned()>0)return List.of(action,amount,
                Component.literal("另有 "+plan.returned()+" 件退回个人仓，请留意自设限额").withStyle(ChatFormatting.GOLD));
            return List.of(action,amount.withStyle(ChatFormatting.GREEN));
        }
    }
}
