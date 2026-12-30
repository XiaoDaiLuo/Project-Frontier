package dev.frontier.questnav;

import dev.frontier.research.ResearchClient;
import dev.frontier.research.ResearchScreen;
import dev.ftb.mods.ftblibrary.icon.Icons;
import dev.ftb.mods.ftblibrary.ui.BlankPanel;
import dev.ftb.mods.ftblibrary.ui.ScreenWrapper;
import dev.ftb.mods.ftblibrary.ui.SimpleTextButton;
import dev.ftb.mods.ftblibrary.ui.input.MouseButton;
import dev.ftb.mods.ftblibrary.util.TooltipList;
import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import dev.ftb.mods.ftbquests.client.gui.quests.QuestDescriptionTextField;
import dev.ftb.mods.ftbquests.client.gui.quests.QuestScreen;
import dev.ftb.mods.ftbquests.quest.Quest;
import dev.ftb.mods.ftbquests.quest.TeamData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;

/** One native FTB widget per open quest. No global input interception or local progress cache. */
final class ResearchLink extends SimpleTextButton {
    private final Quest quest;
    private final String code;
    private static ReturnPath back;

    static void install() {
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(ResearchLink::attach);
        bus.addListener(ResearchLink::opening);
        bus.addListener(ResearchLink::returnToBook);
        bus.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> back = null);
    }

    private ResearchLink(BlankPanel parent, Quest quest, String code) {
        super(parent, Component.translatable("frontier.questnav.open", code), Icons.BOOK);
        this.quest = quest;
        this.code = code;
        setHeight(16);
    }

    private static boolean available(Minecraft mc, Quest quest) {
        if (mc.player == null || !mc.player.isAlive() || mc.getConnection() == null ||
                !ClientQuestFile.exists() || quest == null || !quest.isValid()) return false;
        var file = ClientQuestFile.getInstance();
        return quest.getQuestFile() == file && file.selfTeamData != null && !file.selfTeamData.isLocked()
                && !file.isDisableGui() && !file.canEdit();
    }

    private static void attach(ScreenEvent.Render.Pre event) {
        if (!(event.getScreen() instanceof ScreenWrapper wrapper) || !(wrapper.getGui() instanceof QuestScreen book)
                || book.getTopModalPanel().orElse(null) != book.viewQuestPanel) return;
        var quest = book.getViewedQuest();
        if (!available(Minecraft.getInstance(), quest)) return;
        var code = QuestOrders.LINKS.get(quest.id);
        if (code == null) return;

        // 2101.1.42 rebuilds the modal in place on quest changes, page changes and team sync.
        // Its content panel holds separate grids for tasks and rewards, then a description panel.
        // Identify that panel by its public widgets. Leave unknown layouts untouched.
        for (var child : book.viewQuestPanel.getWidgets()) {
            if (!(child instanceof BlankPanel content)) continue;
            BlankPanel description = null;
            int gridBottom = 0;
            for (var widget : content.getWidgets()) {
                if (widget instanceof ResearchLink) return;
                if (widget instanceof BlankPanel panel &&
                        panel.getWidgets().stream().anyMatch(QuestDescriptionTextField.class::isInstance)) {
                    description = panel;
                } else gridBottom = Math.max(gridBottom, widget.getPosY() + widget.getHeight());
            }
            if (description == null || description.getPosY() < gridBottom) continue;
            var link = new ResearchLink(content, quest, code);
            if (link.getWidth() > content.getWidth() - 6) return;
            int row = link.getHeight() + 4;
            link.setPos((content.getWidth() - link.getWidth()) / 2, description.getPosY());
            description.setY(description.getPosY() + row);
            content.add(link); // also invalidates FTB's cached scroll extent

            // Grow short cards. Long ones already use the full available height and scroll.
            var view = book.viewQuestPanel;
            int space = Math.min(row, book.getHeight() - 10 - view.getHeight());
            if (space > 0) {
                content.setHeight(content.getHeight() + space);
                view.setHeight(view.getHeight() + space);
                view.setY((book.getHeight() - view.getHeight()) / 2);
                view.alignWidgets();
            }
            return;
        }
    }

    @Override public void addMouseOverText(TooltipList tip) {
        tip.add(Component.translatable("frontier.questnav.hint"));
    }

    @Override public void onClicked(MouseButton button) {
        var mc = Minecraft.getInstance();
        if (!button.isLeft() || !available(mc, quest) || !mc.player.containerMenu.getCarried().isEmpty()
                || !(mc.screen instanceof ScreenWrapper wrapper) || wrapper.getGui() != getGui()
                || !(getGui() instanceof QuestScreen book) || book.getViewedQuest() != quest
                || book.getTopModalPanel().orElse(null) != book.viewQuestPanel) return;
        playClickSound();
        back = new ReturnPath(book, mc.player, ClientQuestFile.getInstance().selfTeamData, quest);
        ResearchClient.open(code);
    }

    // Only a server-opened research screen immediately following this button gets a return path.
    private static final class ReturnPath {
        final QuestScreen origin;
        final LocalPlayer player;
        final TeamData team;
        final Quest quest;
        ResearchScreen research;

        ReturnPath(QuestScreen origin, LocalPlayer player, TeamData team, Quest quest) {
            this.origin = origin;
            this.player = player;
            this.team = team;
            this.quest = quest;
        }
    }

    private static void opening(ScreenEvent.Opening event) {
        if (back == null) return;
        if (event.getCurrentScreen() instanceof ScreenWrapper current && current.getGui() == back.origin
                && back.origin.getViewedQuest() == back.quest && event.getNewScreen() instanceof ResearchScreen research)
            back.research = research;
        else back = null;
    }

    private static void returnToBook(ClientTickEvent.Post event) {
        var path = back;
        if (path == null) return;
        var mc = Minecraft.getInstance();
        if (mc.player != path.player || !available(mc, path.quest) || ClientQuestFile.getInstance().selfTeamData != path.team) {
            back = null;
            return;
        }
        if (mc.screen instanceof ScreenWrapper current && current.getGui() == path.origin && path.origin.getViewedQuest() == path.quest) return;
        if (path.research != null && mc.screen == path.research) return;
        back = null;
        // setScreen(null) has no Opening event. Wait for the vanilla container close to finish.
        if (path.research != null && mc.screen == null && mc.player.containerMenu == mc.player.inventoryMenu)
            ClientQuestFile.openGui(path.quest, true);
    }
}
