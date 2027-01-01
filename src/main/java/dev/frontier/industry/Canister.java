package dev.frontier.industry;

import dev.frontier.grid.ClaimAccess;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.FluidUtil;
import net.neoforged.neoforge.fluids.capability.templates.FluidHandlerItemStack;

/** Portable wet commissioning tool. Uses the same non-world fluid capabilities as production lines. */
public final class Canister extends Item {
    public static final int CAPACITY=8000;
    Canister(Properties props){super(props);}
    static FluidHandlerItemStack tank(ItemStack stack){return new FluidHandlerItemStack(Industry.CONTENTS,stack,CAPACITY);}
    private static FluidStack contents(ItemStack stack){return tank(stack).getFluid();}
    @Override public boolean isBarVisible(ItemStack stack){return !contents(stack).isEmpty();}
    @Override public int getBarWidth(ItemStack stack){return Mth.clamp((int)Math.ceil(13d*contents(stack).getAmount()/CAPACITY),0,13);}
    @Override public int getBarColor(ItemStack stack){
        var fluid=contents(stack).getFluid();
        if(fluid==Fluids.WATER)return 0x5cabf5;
        if(fluid==net.minecraft.core.registries.BuiltInRegistries.FLUID.get(Industry.id("petroleum")))return 0xac7560;
        if(fluid==net.minecraft.core.registries.BuiltInRegistries.FLUID.get(Industry.id("distillate")))return 0xffbd52;
        return 0x60e2c1;
    }
    private static net.minecraft.network.chat.MutableComponent desc(ItemStack s){
        var fluid=contents(s);
        return Component.empty().append(fluid.isEmpty()?Component.literal("空"):fluid.getHoverName()).append("  "+fluid.getAmount()+" / "+CAPACITY+" mB");
    }
    @Override public void appendHoverText(ItemStack stack,TooltipContext context,List<Component> tips,TooltipFlag flag){
        tips.add(desc(stack).withStyle(net.minecraft.ChatFormatting.AQUA));
        tips.add(Component.literal("§7右击抽出液体 · 潜行右击灌入"));
        tips.add(Component.literal("§7打开机器面板后拿起液罐，左键点液槽就能抽走液体。"));
        tips.add(Component.literal("§8大型机器要对准背面接口：蓝色进液，紫色出液。"));
    }
    @Override public boolean doesSneakBypassUse(ItemStack stack,LevelReader level,BlockPos pos,Player player){return true;}
    @Override public InteractionResult onItemUseFirst(ItemStack stack,UseOnContext ctx){
        var w=ctx.getLevel();var pos=ctx.getClickedPos();var player=ctx.getPlayer();
        if(player==null||player.isSpectator()||stack.getCount()!=1)return InteractionResult.PASS;
        var state=w.getBlockState(pos);
        var block=state.getBlock();
        if(Mill.formed(state)){
            var port=Mill.port(pos,state);
            if(port==null || port.face()!=ctx.getClickedFace() || !port.role().startsWith("fluid_"))
                return InteractionResult.PASS;
            if(!w.isClientSide&&!Mill.permits(player,pos,state))return InteractionResult.FAIL;
            boolean pour=player.isShiftKeyDown();
            if(!port.role().equals(pour?"fluid_in":"fluid_out")){
                if(!w.isClientSide)player.displayClientMessage(Component.literal(pour?
                    "§e要灌液，请对准蓝色进液口潜行右击":"§e要抽液，请对准紫色出液口右击。进液槽里的液体请在机器面板里抽回"),true);
                return InteractionResult.sidedSuccess(w.isClientSide);
            }
        }
        var port=w.getCapability(Capabilities.FluidHandler.BLOCK,pos,
            block instanceof LineBlock||block instanceof PlantBlock?null:ctx.getClickedFace());
        if(port==null)return InteractionResult.PASS;
        if(w.isClientSide)return InteractionResult.SUCCESS;
        if(!ClaimAccess.canEdit(player,pos))return InteractionResult.FAIL;
        var store=tank(stack);
        boolean pour=player.isShiftKeyDown();
        var moved=pour?FluidUtil.tryFluidTransfer(port,store,CAPACITY,true):FluidUtil.tryFluidTransfer(store,port,CAPACITY,true);
        String feedback=moved.isEmpty()?"§e转不过去。请检查液体种类、接口方向和剩余容量":
            "§a"+(pour?"灌入 ":"抽出 ")+moved.getAmount()+" mB";
        player.getInventory().setChanged();
        player.displayClientMessage(Component.literal(feedback+"  §7/  §b").append(desc(stack)),true);
        return InteractionResult.CONSUME;
    }
}
