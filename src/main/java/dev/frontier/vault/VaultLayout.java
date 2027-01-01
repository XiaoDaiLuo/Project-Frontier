package dev.frontier.vault;

import dev.frontier.grid.MatrixInput;
import java.util.*;
import java.util.function.ToIntFunction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;

/** Read-only planning shared with the JEI preview. All indices are in menu order. */
public final class VaultLayout {
    public record Placement(List<ItemStack> grid,List<ItemStack> bag,Map<Item,Integer> taken,int sets) {
        public int withdrawn(){return taken.values().stream().mapToInt(n->Math.max(0,n)).sum();}
        public int returned(){return taken.values().stream().mapToInt(n->Math.max(0,-n)).sum();}
    }
    // No transaction can draw more than one legal stack per crafting cell.
    private static final int GRID_LIMIT=9*99;
    private final List<ItemStack> grid,bag;
    private final List<Kind> kinds=new ArrayList<>();
    private final Map<Item,List<Kind>> variants=new IdentityHashMap<>();
    private final CraftingRecipe recipe;
    private final int credit,slotsNeeded;
    private final boolean returnOverflow;

    // Each occupied grid cell can hold exactly one component variant, including for tag ingredients.
    private static final class Kind {
        final ItemStack sample;
        final boolean returnable;
        final List<Integer> slots=new ArrayList<>();
        int grid,bag,stock,returnSpace;
        Kind(ItemStack stack,boolean spill){sample=stack.copyWithCount(1);returnable=spill&&Vault.accepts(sample);}
        int cap(){return Math.min(99,sample.getMaxStackSize());}
        int returnSlots(int used){
            if(returnable)return 0;
            int rest=grid-used-returnSpace;
            return rest<=0?0:Math.ceilDiv(rest,cap());
        }
    }
    private Kind kind(ItemStack stack){
        var options=variants.computeIfAbsent(stack.getItem(),item->new ArrayList<>(1));
        for(Kind k:options)if(ItemStack.isSameItemSameComponents(k.sample,stack))return k;
        var k=new Kind(stack,returnOverflow);
        options.add(k);
        kinds.add(k);
        return k;
    }
    /** Match the server and JEI in the same stable order. Simple ingredients
     * name their items directly, so a common recipe never scans the vault.
     * A refill only needs the current grid and passes null for recipe. */
    public static Map<Item,Integer> candidates(CraftingRecipe recipe,List<ItemStack> grid,
                                                Set<String> listed,ToIntFunction<String> available){
        var names=new TreeSet<String>();
        for(var stack:grid)if(!stack.isEmpty())names.add(Vault.key(stack.getItem()));
        if(recipe!=null)for(var ingredient:recipe.getIngredients()){
            if(ingredient.isEmpty())continue;
            if(ingredient.isCustom()||!ingredient.isSimple()){
                for(String id:listed)if(ingredient.test(Vault.item(id).getDefaultInstance()))names.add(id);
            }else for(var stack:ingredient.getItems())names.add(Vault.key(stack.getItem()));
        }
        var result=new LinkedHashMap<Item,Integer>();
        for(String id:names)if(!id.isEmpty()&&listed.contains(id)){
            int count=available.applyAsInt(id);
            var item=Vault.item(id);
            if(count>0&&Vault.accepts(item.getDefaultInstance()))result.put(item,Math.min(count,GRID_LIMIT));
        }
        return result;
    }
    /** Preserve normal bag returns when possible. Only the personal source
     * can retry with a signed return for displaced ordinary ingredients. */
    public static Placement prepare(List<ItemStack> grid,List<ItemStack> bag,Map<Item,Integer> stock,int credit,
                                    CraftingRecipe recipe,boolean same,boolean max,boolean personal){
        var layout=new VaultLayout(grid,bag,stock,credit,recipe);
        var plan=layout.fill(same,max);
        if(plan!=null||!personal||layout.slotsNeeded==0||grid.stream().noneMatch(Vault::accepts))return plan;
        return new VaultLayout(grid,bag,stock,credit,recipe,true).fill(same,max);
    }
    private static boolean automatic(CraftingRecipe recipe,ItemStack s){
        if(s.isDamaged()||s.isEnchanted()||s.has(DataComponents.CUSTOM_NAME))return false;
        if(!s.getComponentsPatch().isEmpty()||s.has(DataComponents.CUSTOM_DATA))return MatrixInput.transfersCharge(recipe,s);
        return ItemStack.isSameItemSameComponents(s,s.getItem().getDefaultInstance());
    }
    public VaultLayout(List<ItemStack> grid,List<ItemStack> bag,Map<Item,Integer> stock,int credit,CraftingRecipe recipe){
        this(grid,bag,stock,credit,recipe,false);
    }
    private VaultLayout(List<ItemStack> grid,List<ItemStack> bag,Map<Item,Integer> stock,int credit,CraftingRecipe recipe,boolean returnOverflow){
        if(grid.size()!=9||bag.size()!=36)throw new IllegalArgumentException("Expected a 3x3 grid and 36 inventory slots");
        this.recipe=recipe;
        this.returnOverflow=returnOverflow;
        this.grid=List.copyOf(grid);
        this.bag=List.copyOf(bag);
        this.credit=Math.clamp(credit,0,GRID_LIMIT);
        for(var stack:grid)if(!stack.isEmpty())kind(stack).grid+=stack.getCount();
        stock.forEach((item,n)->{
            if(n>0&&this.credit>0)kind(item.getDefaultInstance()).stock=Math.min(n,this.credit);
        });
        int empty=0;
        for(int i=0;i<bag.size();i++){
            var stack=bag.get(i);
            if(stack.isEmpty()){empty++;continue;}
            var k=kind(stack);
            // Allow the player's manually placed variant to return to an identical stack, but
            // never automatically consume a named tool, enchanted bow, loaded container, etc.
            k.returnSpace+=Math.max(0,k.cap()-stack.getCount());
            if(!automatic(recipe,stack))continue;
            k.bag+=stack.getCount();
            k.slots.add(i);
        }
        // Empty the smallest matching stacks first, so a full inventory can still swap with the grid.
        for(var k:kinds)k.slots.sort(Comparator.comparingInt(i->bag.get(i).getCount()));
        slotsNeeded=Math.max(0,kinds.stream().mapToInt(k->k.returnSlots(0)).sum()-empty);
    }

    public static boolean supports(CraftingRecipe recipe){
        if(recipe.isSpecial()||!recipe.canCraftInDimensions(3,3))return false;
        var inputs=recipe.getIngredients();
        if(inputs.isEmpty()||inputs.size()>9||inputs.stream().allMatch(Ingredient::isEmpty))return false;
        if(recipe instanceof ShapedRecipe s)return s.getWidth()*s.getHeight()==inputs.size();
        return recipe instanceof ShapelessRecipe&&inputs.stream().noneMatch(Ingredient::isEmpty);
    }

    /** Keep the existing orientation, holes, surplus and components. The caller verifies the recipe. */
    Placement refill(boolean max){
        int low=Integer.MAX_VALUE,high=99;
        for(var stack:grid)if(!stack.isEmpty()){
            low=Math.min(low,stack.getCount());
            high=Math.min(high,stack.getMaxStackSize());
        }
        if(low>=high)return null;
        // With fixed variants and no displaced inputs, each additional set only costs more.
        if(!max)high=low+1;
        Placement best=null;
        while(low<high){
            int sets=(low+high+1)/2;
            var target=new ArrayList<ItemStack>(9);
            for(var s:grid)target.add(s.isEmpty()||s.getCount()>=sets?s:s.copyWithCount(sets));
            var plan=allocate(target,sets,Map.of());
            if(plan==null)high=sets-1;
            else{best=plan;low=sets;}
        }
        return best;
    }

    /** Repeated transfers prefer the current arrangement, but may replace a depleted alternative. */
    public Placement fill(boolean same,boolean max){
        if(!same)return place(1,max);
        var kept=refill(max);
        if(kept!=null&&!max)return kept;
        int sets=kept!=null?kept.sets():grid.stream().filter(s->!s.isEmpty()).mapToInt(ItemStack::getCount).min().orElse(0);
        var other=place(sets+1,max);
        return other!=null?other:kept;
    }

    /** Match shaped and shapeless recipes using their real server ingredients, including alternatives. */
    private Placement place(int minimum,boolean max){
        if(!supports(recipe)||minimum<1||minimum>99)return null;
        var inputs=recipe.getIngredients();
        int width=recipe instanceof ShapedRecipe s?s.getWidth():3;
        int height=recipe instanceof ShapedRecipe s?s.getHeight():3;
        int[] slots=new int[9];
        List<Ingredient> required=new ArrayList<>();
        for(int i=0;i<inputs.size();i++)if(!inputs.get(i).isEmpty()){
            slots[required.size()]=i%width+(3-width)/2+3*(i/width+(3-height)/2);
            required.add(inputs.get(i));
        }
        int[] matches=new int[kinds.size()];
        int local=0,stock=0,maxStack=0;
        for(int i=0;i<kinds.size();i++){
            Kind k=kinds.get(i);
            for(int j=0;j<required.size();j++)if(required.get(j).test(k.sample))matches[i]|=1<<j;
            if(matches[i]!=0){
                local+=k.grid+k.bag;
                stock=Math.min(credit,stock+k.stock);
                maxStack=Math.max(maxStack,k.cap());
            }
        }
        int limit=Math.min(maxStack,(local+stock)/required.size());
        if(limit<minimum)return null;
        int full=(1<<required.size())-1;
        var redundant=redundantMasks(matches,full);
        // Space is not monotone: taking the last item in a stack may free a slot to return old inputs.
        for(int n=max?limit:Math.min(limit,minimum);n>=minimum;n--){
            var best=assign(matches,full,redundant,n);
            if(best==null)continue;
            var target=new ArrayList<>(Collections.nCopies(9,ItemStack.EMPTY));
            Map<Kind,Integer> limits=new HashMap<>();
            for(var p=best;p.kind!=null;p=p.previous){
                limits.put(p.kind,p.limit);
                for(int j=0;j<required.size();j++)if((p.mask&(1<<j))!=0)target.set(slots[j],p.kind.sample.copyWithCount(n));
            }
            return allocate(target,n,limits);
        }
        return null;
    }

    // If exactly the same variants fit two cells, filling the earlier cell first loses no plans.
    // For e.g. a chest this reduces the 256 subsets of eight plank positions to nine counts.
    private static boolean[] redundantMasks(int[] matches,int full){
        boolean[] redundant=new boolean[full+1];
        for(int bit=1;bit<=full;bit<<=1){
            int earlier=bit-1;
            for(int mask:matches)earlier&=(mask&bit)==0?~mask:mask;
            if(earlier==0)continue;
            for(int used=bit;used<=full;used++)if((used&bit)!=0&&(used&earlier)!=earlier)redundant[used]=true;
        }
        return redundant;
    }

    // A mask covers at most nine recipe cells. For the same mask keep only choices that could
    // improve the shared credit cost, the space for displaced inputs, or the source preference.
    private record Choice(Choice previous,Kind kind,int mask,int limit,int cost,int space,int score) {
        boolean dominates(Choice other){
            return cost<=other.cost&&space>=other.space&&score>=other.score;
        }
    }
    private Choice assign(int[] matches,int full,boolean[] redundant,int n){
        int[] later=new int[kinds.size()+1];
        int capacity=0,spaceBound=0;
        for(int i=kinds.size()-1;i>=0;i--){
            Kind k=kinds.get(i);
            later[i]=later[i+1];
            if(n>k.cap()||matches[i]==0)continue;
            int cells=Math.min(Integer.bitCount(matches[i]),(k.grid+k.bag+k.stock)/n);
            if(cells<=0)continue;
            later[i]|=matches[i];capacity+=cells;
            if(spaceBound<slotsNeeded){
                int count=cells*n;
                spaceBound+=k.returnSlots(0)-k.returnSlots(count);
                for(int slot:k.slots){
                    count-=bag.get(slot).getCount();
                    if(count<k.grid)break;
                    spaceBound++;
                }
            }
        }
        if(later[0]!=full||capacity<Integer.bitCount(full)||spaceBound<slotsNeeded)return null;
        List<List<Choice>> plans=new ArrayList<>(Collections.nCopies(full+1,null));
        plans.set(0,List.of(new Choice(null,null,0,0,0,0,0)));
        for(int i=0;i<kinds.size();i++){
            Kind k=kinds.get(i);
            if(n>k.cap()||matches[i]==0||k.grid+k.bag+k.stock<n)continue;
            // Descending masks prevent using one kind twice. A later kind cannot fill forced cells.
            for(int used=full-1;used>=0;used--){
                var prior=plans.get(used);
                if(prior==null)continue;
                int open=matches[i]&~used,forced=full&~(used|later[i+1]);
                if((forced&~open)!=0)continue;
                for(int mask=open;mask!=0;mask=(mask-1)&open){
                    if((mask&forced)!=forced||redundant[used|mask])continue;
                    int count=n*Integer.bitCount(mask);
                    int need=Math.max(0,count-k.grid);
                    int cost=Math.max(0,need-k.bag);
                    if(cost>k.stock)continue;
                    int freed=k.returnSlots(0)-k.returnSlots(count);
                    int limit=Math.min(need,k.stock);
                    int fromBag=0;
                    // Spending less warehouse stock can release extra bag slots when necessary.
                    for(int j=0;limit>=cost;j++){
                        for(Choice prev:prior){
                            if(prev.cost+cost>credit)continue;
                            int space=Math.min(slotsNeeded,prev.space+freed+j);
                            // 1000 exceeds the entire 9 x 99 grid. Grid first, then vault, then bag.
                            int score=prev.score+1000*Math.min(k.grid,count)+limit;
                            int next=used|mask;
                            var choices=plans.get(next);
                            if(choices==null){choices=new ArrayList<>();plans.set(next,choices);}
                            var choice=new Choice(prev,k,mask,limit,prev.cost+cost,space,score);
                            boolean dominated=false;
                            for(var old:choices)if(old.dominates(choice)){dominated=true;break;}
                            if(!dominated){choices.removeIf(choice::dominates);choices.add(choice);}
                        }
                        if(j>=k.slots.size()||freed+j>=slotsNeeded)break;
                        fromBag+=bag.get(k.slots.get(j)).getCount();
                        limit=Math.min(limit,need-fromBag);
                    }
                }
            }
        }
        Choice best=null;
        if(plans.get(full)!=null)for(var p:plans.get(full))if(p.space>=slotsNeeded&&(best==null||p.score>best.score))best=p;
        return best;
    }

    private Placement allocate(List<ItemStack> target,int sets,Map<Kind,Integer> limits){
        Map<Kind,Integer> amounts=new LinkedHashMap<>();
        for(var s:grid)if(!s.isEmpty())amounts.merge(kind(s),-s.getCount(),Integer::sum);
        for(var s:target)if(!s.isEmpty())amounts.merge(kind(s),s.getCount(),Integer::sum);
        // Reserve the mandatory warehouse amounts for ALL ingredients before preferring it for any.
        int extra=credit;
        for(var entry:amounts.entrySet()){
            var k=entry.getKey();
            int min=Math.max(0,entry.getValue()-k.bag);
            if(min>k.stock||(extra-=min)<0)return null;
        }
        var result=new ArrayList<>(bag);
        Map<Item,Integer> taken=new LinkedHashMap<>();
        for(var entry:amounts.entrySet())if(entry.getValue()>0){
            var k=entry.getKey();
            int need=entry.getValue(),min=Math.max(0,need-k.bag);
            int fromStock=Math.min(Math.min(need,limits.getOrDefault(k,k.stock)),min+extra);
            if(fromStock>0)taken.put(k.sample.getItem(),fromStock);
            extra-=fromStock-min;
            int left=need-fromStock;
            for(int i:k.slots){
                if(left<=0)break;
                var s=result.get(i);
                int amount=Math.min(left,s.getCount());
                result.set(i,s.copyWithCount(s.getCount()-amount));
                left-=amount;
            }
            if(left!=0)return null;
        }
        // Save scarce free bag slots for variants that cannot enter storage.
        for(int pass=0;pass<2;pass++)for(var entry:amounts.entrySet())if(entry.getValue()<0){
            var k=entry.getKey();
            if(k.returnable!=(pass==1))continue;
            int extraItems=put(result,k.sample,-entry.getValue());
            if(extraItems>0){
                if(!k.returnable)return null;
                taken.merge(k.sample.getItem(),-extraItems,Integer::sum);
            }
        }
        return new Placement(target,result,taken,sets);
    }

    /** Replace entries in a working list only. Returns the quantity that still needs space. */
    static int put(List<ItemStack> bag,ItemStack sample,int count){
        for(int pass=0;pass<2;pass++)for(int i=0;i<bag.size()&&count>0;i++){
            var s=bag.get(i);
            if(pass==0?s.isEmpty()||!ItemStack.isSameItemSameComponents(s,sample):!s.isEmpty())continue;
            int add=Math.min(count,Math.min(99,sample.getMaxStackSize())-s.getCount());
            if(add<=0)continue;
            bag.set(i,sample.copyWithCount(s.getCount()+add));
            count-=add;
        }
        return count;
    }
}
