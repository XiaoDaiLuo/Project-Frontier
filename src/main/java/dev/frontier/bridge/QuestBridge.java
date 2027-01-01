package dev.frontier.bridge;

import com.mojang.logging.LogUtils;
import dev.frontier.core.IndustryLedger;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.util.FakePlayer;

/** Read the original quest's completion flag. Never infer it from items, rewards or task sums. */
public final class QuestBridge {
    private static final long FIRST_LOT = 0x2D399FD818D2487FL;
    private static final AtomicBoolean WARNED = new AtomicBoolean();

    private QuestBridge() {}

    public static boolean firstLot(ServerPlayer player) {
        try {
            Session session = session(player);
            if (session == null) return false;
            Object target = session.quest(FIRST_LOT);
            return target != null && Boolean.TRUE.equals(Api.INSTANCE.valid.invoke(target))
                    && (long) Api.INSTANCE.effectiveId.invoke(target) == FIRST_LOT && session.completed(target);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException error) {
            warn(error);
            return false;
        }
    }

    private static void warn(Throwable error) {
        if (WARNED.compareAndSet(false, true))
            LogUtils.getLogger().warn("Unable to verify Frontier's first lot with FTB Quests. Leaving it locked.", error);
    }

    static Session session(ServerPlayer player) throws ReflectiveOperationException {
        if (player == null || player instanceof FakePlayer || !player.serverLevel().getServer().isSameThread()
                || !ModList.get().isLoaded("ftbquests")) return null;
        UUID team = IndustryLedger.ftbTeam(player);
        var api = Api.INSTANCE;
        if (api == null || team == null) return null;
        Object file = ((Optional<?>) api.instance.invoke(null)).orElse(null);
        if (file == null || api.server.get(file) != player.getServer()) return null;
        Object data = api.team.invoke(file, team);
        if (data == null || !team.equals(api.teamId.invoke(data)) || !Boolean.TRUE.equals(api.member.invoke(file,player,data)))
            return null;
        return new Session(file,data);
    }

    record Session(Object file, Object data) {
        Object quest(long id) throws ReflectiveOperationException {
            return Api.INSTANCE.quest.invoke(file, id);
        }
        boolean completed(Object target) throws ReflectiveOperationException {
            return Boolean.TRUE.equals(Api.INSTANCE.isCompleted.invoke(data,target));
        }
    }

    // Quests is optional and absent from the compile classpath. Cache only methods,
    // never a server, a player, a quest definition or team data across world/team changes.
    private record Api(Method instance, Field server, Method team, Method teamId, Method member, Method quest,
                       Method valid, Method effectiveId, Method isCompleted) {
        private static final Api INSTANCE = bind();

        private static Api bind() {
            try {
                String pkg = "dev.ftb.mods.ftbquests.quest.";
                Class<?> file = Class.forName(pkg + "ServerQuestFile");
                Class<?> data = Class.forName(pkg + "TeamData");
                Class<?> target = Class.forName(pkg + "QuestObject");
                return new Api(file.getMethod("getInstance"), file.getField("server"),
                        file.getMethod("getNullableTeamData", UUID.class), data.getMethod("getTeamId"),
                        file.getMethod("isPlayerOnTeam", Player.class, data), file.getMethod("getQuest", long.class),
                        target.getMethod("isValid"), target.getMethod("getEffectiveId"), data.getMethod("isCompleted", target));
            } catch (ReflectiveOperationException | LinkageError | RuntimeException error) {
                warn(error);
                return null;
            }
        }
    }
}
