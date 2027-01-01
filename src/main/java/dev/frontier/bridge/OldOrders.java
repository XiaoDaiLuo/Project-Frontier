package dev.frontier.bridge;

import com.mojang.logging.LogUtils;
import dev.frontier.vault.Vault;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.neoforged.fml.ModList;

/**
 * Chapter 16 is read-only. In 2101.1.42 TeamData.saveIfChanged discards SNBT.write's
 * result and clears its dirty flag even on failure. Task screens can also extract
 * unfinished progress. Neither an insert remainder nor a completed flag is a receipt
 * shared with the overworld ledger. Do not accept any payment packet for these rows.
 */
final class OldOrders {
    private OldOrders() {}
    private static final AtomicBoolean WARNED = new AtomicBoolean();
    static final long PIER = 0x09DB6D1A2503EDB7L, TRUNK = 0x0960C749381A467AL;
    record Line(long quest, long task, String item, int amount) {
        ItemStack sample() {
            return BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("frontier", item)).getDefaultInstance();
        }
    }
    static final List<Line> LINES = List.of(
            new Line(PIER,  0x77BE75299464E2CFL, "foundation", 512),
            new Line(PIER,  0x61968E010DF357FCL, "girder", 192),
            new Line(PIER,  0x6785505B41055BDDL, "safety_rail", 128),
            new Line(TRUNK, 0x55C8ED86E7E00BF8L, "express_belt", 288),
            new Line(TRUNK, 0x363858978A99628DL, "sorter", 24),
            new Line(TRUNK, 0x2C73B9D38BF75175L, "merger", 24));
    enum Status { UNAVAILABLE, CHANGED, LOCKED, OPEN, COMPLETE }
    record Row(Status status, int received, int personal, int shared, int inBag) {
        int fetch(Line line) {
            if(status!=Status.OPEN||received<0||received>line.amount||inBag<0)return 0;
            // Only request the outstanding task amount. A stock figure from
            // either warehouse can itself be Integer.MAX_VALUE.
            return Math.max(0,line.amount-received-inBag);
        }
        boolean preferShared(Line line) {
            int missing=fetch(line);
            return missing>0&&shared>0&&personal<missing&&(personal==0||shared>=missing);
        }
    }
    private static final Row CHANGED = new Row(Status.CHANGED, 0, 0, 0, 0);
    private static final List<Row> OFFLINE = Collections.nCopies(LINES.size(), new Row(Status.UNAVAILABLE,0,0,0,0));

    static List<Row> read(ServerPlayer player) {
        if (player.level().dimension()!=Level.OVERWORLD || !player.isAlive() || player.hasInfiniteMaterials()
                || player.isSpectator() || !player.serverLevel().getServer().isSameThread()) return OFFLINE;
        try {
            if (!ModList.get().getModContainerById("ftbquests")
                    .map(mod -> "2101.1.42".equals(mod.getModInfo().getVersion().toString())).orElse(false)) return OFFLINE;
            var session = QuestBridge.session(player);
            if (session == null) return OFFLINE;
            List<Row> result = new ArrayList<>(LINES.size());
            for (Line line : LINES) result.add(readLine(player, session, line));
            return List.copyOf(result);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException error) {
            if (WARNED.compareAndSet(false,true)) LogUtils.getLogger().warn("Cannot read FTB chapter 16 tasks",error);
            return OFFLINE;
        }
    }

    private static Row readLine(ServerPlayer player, QuestBridge.Session session, Line line) throws ReflectiveOperationException {
        Object file = session.file(), team = session.data(), quest = session.quest(line.quest);
        Object task = file.getClass().getMethod("getTask",long.class).invoke(file,line.task);
        if (quest == null || task == null || !task.getClass().getName().equals("dev.ftb.mods.ftbquests.quest.task.ItemTask"))
            return CHANGED;
        var type = task.getClass();
        var data = team.getClass();
        var order = quest.getClass();
        ItemStack sample = line.sample();
        var template = (ItemStack) type.getMethod("getItemStack").invoke(task);
        if (!flag(quest,"isValid") || !flag(task,"isValid") || type.getMethod("getQuest").invoke(task) != quest
                || flag(quest,"canBeRepeated") || !flag(task,"consumesResources") || flag(task,"isTaskScreenOnly")
                || flag(task,"isOnlyFromCrafting") || sample.isEmpty() || template.isEmpty()
                || !ItemStack.isSameItemSameComponents(sample, template)
                || (long) type.getMethod("getMaxProgress").invoke(task) != line.amount) return CHANGED;
        var tasks = (List<?>) order.getMethod("getTasksAsList").invoke(quest);
        int index = tasks.indexOf(task);
        if (index < 0 || tasks.size()!=3) return CHANGED;
        long received = (long) data.getMethod("getProgress",long.class).invoke(team,line.task);
        if (received < 0 || received > line.amount || session.completed(task) != (received == line.amount))
            return CHANGED;
        if (received == line.amount) return new Row(Status.COMPLETE,line.amount,0,0,0);
        if (session.completed(quest) || flag(team,"isLocked") || !(boolean) data.getMethod("canStartTasks",order).invoke(team,quest)
                || !(boolean) data.getMethod("areDependenciesComplete",order).invoke(team,quest)
                || (boolean) order.getMethod("isQuestObjectExcluded",data).invoke(quest,team)
                || (flag(quest,"getRequireSequentialTasks") && index > 0 && !session.completed(tasks.get(index-1))))
            return new Row(Status.LOCKED,(int)received,0,0,0);

        // A normal-sized sample verifies the actual filter, never advances progress.
        var probe = sample.copyWithCount(Math.min(sample.getMaxStackSize(),line.amount-(int)received));
        var rest = (ItemStack) type.getMethod("insert",data,ItemStack.class,boolean.class).invoke(task,team,probe,true);
        if (!rest.isEmpty()) return CHANGED;
        int inBag = 0;
        var matches = type.getMethod("test",ItemStack.class);
        for (var stack : player.getInventory().items)
            if (!stack.isEmpty() && (boolean) matches.invoke(task,stack))
                inBag = Math.clamp((long)inBag+stack.getCount(),0,Integer.MAX_VALUE);
        return new Row(Status.OPEN,(int)received,Vault.available(player,1,sample.getItem(),"quest"),
                Vault.available(player,2,sample.getItem(),"quest"),inBag);
    }

    private static boolean flag(Object object, String method) throws ReflectiveOperationException {
        return (boolean) object.getClass().getMethod(method).invoke(object);
    }
}
