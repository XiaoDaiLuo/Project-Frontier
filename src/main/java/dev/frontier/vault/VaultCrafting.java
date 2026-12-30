package dev.frontier.vault;

import java.util.*;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.GameRules;

/** One synchronous terminal action. Slot zero in these private copies represents the cursor.
 * The real result slot is owned exclusively by CraftingMenu and ResultSlot. */
final class VaultCrafting {
    private static final String CHANGED="物品或仓储状态已变化，请重试";
    private final VaultCraftMenu menu;
    private final Vault.Access access;
    private final int source;
    private final List<ItemStack> before=new ArrayList<>(46),after;
    private final List<ItemStack> grid,bag;
    private final Map<Item,Integer> taken=new LinkedHashMap<>();

    private VaultCrafting(VaultCraftMenu menu,Vault.Access access){
        this.menu=menu;this.access=access;source=menu.source();
        before.add(menu.getCarried().copy());
        for(int i=1;i<46;i++)before.add(menu.getSlot(i).getItem().copy());
        after=new ArrayList<>(before);
        grid=after.subList(1,10);
        bag=after.subList(10,46);
    }
    static String apply(VaultCraftMenu menu,Vault.Access a,int action,String id,boolean max){
        if(!VaultCraftMenu.allowed(a,menu.source())||!menu.stillValid(a.player()))return "材料仓未解锁或没有取包权限";
        if(action!=VaultCraftMenu.STORE&&!menu.getCarried().isEmpty())return "请先放下鼠标上的物品";
        var tx=new VaultCrafting(menu,a);
        return switch(action){
            case VaultCraftMenu.PICK,VaultCraftMenu.ONE,VaultCraftMenu.TAKE->tx.withdraw(id,action);
            case VaultCraftMenu.STORE->tx.store(id,max);
            case VaultCraftMenu.CLEAR->tx.clear();
            case VaultCraftMenu.FILL,VaultCraftMenu.REFILL->tx.fill(id,action==VaultCraftMenu.REFILL,max);
            default->"操作无效";
        };
    }
    private String withdraw(String id,int action){
        var sample=Vault.item(id).getDefaultInstance();
        if(!Vault.accepts(sample))return "物品不在清单中";
        int count=Math.min(action==VaultCraftMenu.ONE?1:sample.getMaxStackSize(),access.available(source,id,VaultRules.TAKE));
        if(count<=0)return "没有可取余量或周转额度";
        if(action==VaultCraftMenu.TAKE){
            count-=VaultLayout.put(bag,sample,count);
            if(count<=0)return "背包已满";
        }else after.set(0,sample.copyWithCount(count));
        taken.put(sample.getItem(),count);
        return commit("已取出 "+count+" 件");
    }
    private String store(String id,boolean all){
        if(!access.allow(source,VaultRules.STORE))return "没有存入权限";
        if(access.mine().data.getInt("cool")>0)return "请稍候再存入";
        var held=before.getFirst();
        if(!Vault.accepts(held))return "只可存入清单中的普通物品";
        String key=Vault.key(held.getItem());
        if(!id.isEmpty()&&!id.equals(key))return CHANGED;
        int count=Math.min(all?held.getCount():1,access.stock(source).room(key));
        if(count<=0)return "该物、分类、种数或仓容已满";
        after.set(0,held.copyWithCount(held.getCount()-count));
        taken.put(held.getItem(),-count);
        return commit("已存入 "+count+" 件");
    }
    private String clear(){
        for(var s:grid)if(!s.isEmpty()&&VaultLayout.put(bag,s,s.getCount())!=0)return "背包空间不足，合成格已保留";
        Collections.fill(grid,ItemStack.EMPTY);
        return commit("合成格已退回背包");
    }
    private String fill(String id,boolean refill,boolean max){
        var player=access.player();
        var level=player.serverLevel();
        var recipes=level.getRecipeManager();
        var input=craftInput(grid);
        var key=ResourceLocation.tryParse(id);
        var holder=refill?recipes.getRecipeFor(RecipeType.CRAFTING,input,level).orElse(null):
            key==null?null:recipes.byKey(key).orElse(null);
        if(holder==null||!(holder.value() instanceof CraftingRecipe recipe)||recipe.getType()!=RecipeType.CRAFTING)
            return refill?"请先摆好一份完整配方":"未找到工作台配方";
        if(!refill&&!VaultLayout.supports(recipe))return "此配方需手动摆放";
        if(!recipe.isSpecial()&&level.getGameRules().getBoolean(GameRules.RULE_LIMITED_CRAFTING)
                &&!player.getRecipeBook().contains(holder))return "尚未解锁此配方";

        var stock=new LinkedHashMap<Item,Integer>();
        for(String name:access.stock(source).data.getCompound("stock").getAllKeys().stream().sorted().toList()){
            int n=access.available(source,name,VaultRules.TAKE);
            if(n>0&&Vault.accepts(Vault.item(name).getDefaultInstance()))stock.put(Vault.item(name),n);
        }
        var layout=new VaultLayout(grid,bag,stock,access.burst(source),recipe);
        var plan=refill?layout.refill(max):layout.fill(recipe.matches(input,level),max);
        if(plan==null)return refill?"无法再补一份，请检查原料、堆叠和周转额度":"无法配齐，请检查原料、周转额度和背包空间";
        // ResultSlot will select the first matching recipe again for its remainders. Require the
        // same recipe now, even if another data pack registered an overlapping pattern.
        var target=craftInput(plan.grid());
        var actual=recipes.getRecipeFor(RecipeType.CRAFTING,target,level).orElse(null);
        if(actual==null||!actual.id().equals(holder.id()))return "摆放结果与所选配方不符";
        var result=recipe.assemble(target,level.registryAccess());
        if(result.isEmpty()||!result.isItemEnabled(level.enabledFeatures()))return "此配方当前不可用";
        Collections.copy(grid,plan.grid());
        Collections.copy(bag,plan.bag());
        taken.putAll(plan.taken());
        int n=taken.values().stream().mapToInt(Integer::intValue).sum();
        return commit("已摆好 "+plan.sets()+" 份，取仓料 "+n+" 件");
    }

    private static CraftingInput craftInput(List<ItemStack> grid){
        return CraftingInput.of(3,3,grid.stream().map(ItemStack::copy).toList());
    }
    private record Goods(Item item,DataComponentMap components) {}
    private static void count(Map<Goods,Integer> balance,ItemStack stack,int amount){
        if(!stack.isEmpty())balance.merge(new Goods(stack.getItem(),stack.getComponents()),amount,Integer::sum);
    }
    private String commit(String feedback){
        if(menu.source()!=source||!menu.stillValid(access.player()))return CHANGED;
        var stock=access.stock(source);
        var trial=taken.isEmpty()?null:new Stock(stock.data.copy(),stock.size);
        Map<Goods,Integer> balance=new HashMap<>();
        int charge=0;
        boolean deposit=false,updateGrid=false;
        for(var entry:taken.entrySet()){
            var item=entry.getKey();
            String id=Vault.key(item);
            int n=entry.getValue();
            if(!Vault.accepts(item.getDefaultInstance()))return CHANGED;
            if(n>0){
                if(access.available(source,id,VaultRules.TAKE)<n||!trial.remove(id,n))return CHANGED;
                charge+=n;
            }else{
                if(!access.allow(source,VaultRules.STORE)||access.mine().data.getInt("cool")>0||!trial.add(id,-n))return CHANGED;
                deposit=true;
            }
            count(balance,item.getDefaultInstance(),n);
        }
        if(charge>access.burst(source))return CHANGED;
        // Recheck every live stack, including unchanged inputs. A balanced transaction must
        // conserve each item AND component variant across grid, bag, cursor and the selected page.
        for(int i=0;i<before.size();i++){
            var old=before.get(i);
            var next=after.get(i);
            if(!ItemStack.matches(old,i==0?menu.getCarried():menu.getSlot(i).getItem()))return CHANGED;
            if(ItemStack.matches(old,next))continue;
            if(i>0){
                var slot=menu.getSlot(i);
                if(!old.isEmpty()&&!slot.mayPickup(access.player()))return CHANGED;
                if(!next.isEmpty()&&(!slot.mayPlace(next)||next.getCount()>slot.getMaxStackSize(next)))return CHANGED;
                if(i<10)updateGrid=true;
            }
            count(balance,old,old.getCount());
            count(balance,next,-next.getCount());
        }
        if(balance.values().stream().anyMatch(n->n!=0))return CHANGED;

        // The menu owns plain vanilla slots. Suppress all recipe callbacks until the whole
        // material movement, including both credit counters, is visible on the server thread.
        if(updateGrid)menu.beginGridUpdate();
        try{
            try{
                write(after);
            }catch(RuntimeException failure){
                write(before);
                throw failure;
            }
            if(trial!=null){
                stock.data.put("stock",trial.data.getCompound("stock"));
                if(charge>0){
                    Stock.charge(access.mine().data,charge);
                    if(source==2)Stock.charge(access.shared().data,charge);
                }
                if(deposit)access.mine().data.putInt("cool",5);
                access.dirty();
            }
        }finally{
            if(updateGrid)menu.endGridUpdate();
        }
        return feedback;
    }
    private void write(List<ItemStack> state){
        for(int i=0;i<state.size();i++)if(!ItemStack.matches(before.get(i),after.get(i))){
            var stack=state.get(i);
            if(stack.isEmpty())stack=ItemStack.EMPTY;
            if(i==0)menu.setCarried(stack);
            else menu.getSlot(i).set(stack);
        }
    }
}
