package dev.frontier.grid;

import dev.frontier.client.FrontierUi;
import dev.frontier.client.FrontierWidgets;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.PacketDistributor;

import static dev.frontier.grid.Wiring.text;

/** A second page of the existing meter. Keep its real server menu open and
 * covered by a modal layer, so inventory clicks cannot overlap the controls. */
final class WireControls extends Screen {
    private final GridMenu menu;
    private List<Component> lines = List.of(text("checking"));
    private int x, y, age;
    private static final int W = 300, H = 204;

    private WireControls(GridMenu menu) {
        super(text("title"));
        this.menu = menu;
    }

    static void install() { NeoForge.EVENT_BUS.addListener(WireControls::attach); }

    private static void attach(ScreenEvent.Init.Post event) {
        if (!(event.getScreen() instanceof GridScreen meter) || !meter.getMenu().kind.node()) return;
        int left = (meter.width - GridMenu.WIDTH) / 2;
        int top = (meter.height - GridMenu.HEIGHT) / 2;
        var tab = FrontierWidgets.button(Math.max(0, left - 40), top + 4, 40, 20, text("tab"), button -> {
            if (meter.getMenu().getCarried().isEmpty()) Minecraft.getInstance().pushGuiLayer(new WireControls(meter.getMenu()));
        });
        tab.setTooltip(Tooltip.create(text("title")));
        event.addListener(tab);
    }

    static void report(WirePanel.Report report) {
        if (Minecraft.getInstance().screen instanceof WireControls screen && screen.menu.containerId == report.menu())
            screen.lines = report.lines();
    }

    private void send(int action) {
        age = 0;
        PacketDistributor.sendToServer(new WirePanel.Action(menu.containerId, action));
    }

    @Override protected void init() {
        x = (width - W) / 2;
        y = (height - H) / 2;
        for (int i = 0; i < 5; i++) {
            int action = i;
            int style = switch (action) {
                case TowerNetwork.RUN -> FrontierWidgets.PRIMARY;
                case TowerNetwork.RETURN -> FrontierWidgets.ACCENT;
                case TowerNetwork.STOP -> FrontierWidgets.DANGER;
                default -> FrontierWidgets.NORMAL;
            };
            var button = FrontierWidgets.button(x + 9 + (i % 3) * 95, y + 151 + (i / 3) * 22, 92, 20,
                text("action." + i), b -> send(action)).style(style);
            button.setTooltip(Tooltip.create(text("help." + i)));
            addRenderableWidget(button);
        }
        addRenderableWidget(FrontierWidgets.button(x + 199, y + 173, 92, 20, text("back"), b -> onClose()));
        send(TowerNetwork.CHECK);
    }

    @Override public void tick() {
        if (minecraft.player == null || minecraft.player.containerMenu != menu) { onClose(); return; }
        if (++age >= 60) send(TowerNetwork.CHECK);
    }

    @Override public void render(GuiGraphics g, int mx, int my, float partial) {
        g.fill(0, 0, width, height, 0xac061119);
        FrontierUi.panel(g, x, y, W, H);
        FrontierUi.header(g, x + 4, y + 4, W - 8, 21);
        g.drawString(font, title, x + 14, y + 10, 0xffeceff0, false);
        FrontierUi.well(g, x + 8, y + 29, W - 16, 117);
        int row = y + 36;
        for (Component line : lines) {
            for (var part : font.split(line, W - 30)) {
                if (row > y + 134) break;
                g.drawString(font, part, x + 15, row, row == y + 36 ? 0xff70e3c9 : 0xffc5d7df, false);
                row += 11;
            }
        }
        super.render(g, mx, my, partial);
    }

    @Override public void renderBackground(GuiGraphics g, int mx, int my, float partial) {}
    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { minecraft.popGuiLayer(); }
}
