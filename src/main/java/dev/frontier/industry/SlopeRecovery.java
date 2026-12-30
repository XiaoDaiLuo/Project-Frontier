package dev.frontier.industry;

import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.event.level.BlockEvent;

/** A break at either end dismantles the same root. Reserve room for cargo and material together.
 * Never let an inventory helper eject a surplus as an item entity, even in creative mode. */
final class SlopeRecovery {
    private SlopeRecovery() {}

    private static final class Return {
        private final Player player;
        private final Map<Integer,ItemStack> slots=new LinkedHashMap<>();
        Return(Player player){this.player=player;}
        boolean fit(ItemStack stack) {
            int left=stack.getCount();
            var items=player.getInventory().items;
            for (int pass=0;pass<2 && left>0;pass++) {
                for (int i=0;i<items.size() && left>0;i++) {
                    var original=slots.getOrDefault(i,items.get(i));
                    if (pass==0 ? original.isEmpty() || !ItemStack.isSameItemSameComponents(stack,original) : !original.isEmpty()) continue;
                    int n=Math.min(left,Math.min(player.getInventory().getMaxStackSize(),stack.getMaxStackSize())-original.getCount());
                    if (n<=0) continue;
                    slots.put(i,stack.copyWithCount(n+original.getCount()));
                    left-=n;
                }
            }
            if (left>0) player.displayClientMessage(Component.translatable("frontier.slope.full"),true);
            return left==0;
        }
        void deliver() {
            slots.forEach((i,item)->player.getInventory().setItem(i,item));
            player.getInventory().setChanged();
            player.inventoryMenu.broadcastChanges();
        }
    }
    static boolean unload(Player player,ItemStack cargo) {
        var refund=new Return(player);
        if (!refund.fit(cargo)) return false;
        refund.deliver();
        return true;
    }
    static boolean occupied(Level w,BlockPos root) {
        return !(w.getBlockEntity(root) instanceof LineEntity line) || !line.display().isEmpty();
    }
    private static Return prepare(Level w,BlockPos root,Player player,boolean harvest) {
        if (!BeltSlope.surrounded(w,root) || !BeltSlope.editable(player,root)
                || w.captureBlockSnapshots || w.restoringBlockSnapshots || SlopeTransaction.pending(w,root)
                || !(w.getBlockEntity(root) instanceof LineEntity line) || line.isRemoved()) return null;
        var lower=w.getBlockState(root);
        if (!(lower.getBlock() instanceof BeltBlock) || BeltSlope.rise(lower)==0) return null;
        var refund=new Return(player);
        if (!refund.fit(line.display())) return null;
        if (harvest && !player.hasInfiniteMaterials() && !refund.fit(new ItemStack(lower.getBlock()))) return null;
        return refund;
    }
    static void protect(BlockEvent.BreakEvent event) {
        if (!(event.getPlayer() instanceof ServerPlayer player) || BeltSlope.rise(event.getState())==0) return;
        var root=BeltSlope.root(event.getPos(),event.getState());
        if (BeltSlope.isCap(event.getState()) && !BeltSlope.paired(player.level().getBlockState(root),event.getState())) return;
        if (prepare(player.level(),root,player,true)==null) event.setCanceled(true);
    }
    static boolean remove(Level w,BlockPos pos,BlockState s,Player p,boolean harvest) {
        if (w.getBlockState(pos)!=s) return false;
        var root=BeltSlope.root(pos,s);
        var refund=prepare(w,root,p,harvest);
        if (refund==null || !w.removeBlock(root,false)) return false;
        refund.deliver();
        return true;
    }
}
