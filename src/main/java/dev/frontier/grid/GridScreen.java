package dev.frontier.grid;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.frontier.client.FrontierUi;
import dev.frontier.client.FrontierWidgets;
import java.util.ArrayList;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import static dev.frontier.grid.GridMenu.*;

/** One meter for the entire connected grid. No client-side topology queries or modal controls. */
final class GridScreen extends AbstractContainerScreen<GridMenu> {
    private static final int BAR = 0xff1c3542, COPPER = 0xfff1a252, MINT = 0xff5ae0c3,
        TEXT = 0xffedf6f7, DIM = 0xff93b2bd, EDGE = 0xff456675, SLOT = 0xff0a161e,
        WARN = 0xffff9271;
    private final MeterHistory history = new MeterHistory();
    private int elapsed;
    private final ItemStack icon;
    private FrontierWidgets.Action direction;
    private int shownMode;

    GridScreen(GridMenu menu, Inventory inv, Component title) {
        super(menu, inv, title);
        imageWidth = WIDTH;
        imageHeight = HEIGHT;
        icon = new ItemStack(menu.kind.block());
    }

    @Override protected void init() {
        super.init();
        if (!menu.kind.terminal()) return;
        // Most taps stay automatic. An explicit override is useful for storage and
        // third-party ports, and lets players re-enable old isolated taps in place.
        direction = addRenderableWidget(FrontierWidgets.button(leftPos + 10, topPos + 106,
            96, 15, Component.empty(), button -> {
                if (menu.getCarried().isEmpty() && minecraft != null && minecraft.gameMode != null)
                    minecraft.gameMode.handleInventoryButtonClick(menu.containerId, 0);
            }));
        shownMode = -1;
        updateMode();
    }

    private void updateMode() {
        if (direction == null) return;
        direction.active = menu.getCarried().isEmpty();
        int mode = menu.get(MODE);
        if (shownMode == mode) return;
        shownMode = mode;
        direction.setMessage(Component.translatable("grid.frontier.mode." + mode));
        direction.style(mode == WireNode.ISOLATE ? FrontierWidgets.ACCENT : FrontierWidgets.NORMAL);
    }

    @Override protected void containerTick() {
        super.containerTick();
        updateMode();
        if (++elapsed % MeterHistory.PERIOD == 0) history.sample(menu.get(menu.kind.node() ? FLOW : SENT));
    }

    private static String t(String key, Object... args) {
        return Component.translatable("grid.frontier." + key, args).getString();
    }

    private static String amount(int value) {
        // Keep the on-screen limit and tooltip exact, including totals above 65,535 FE/t.
        String s = Integer.toString(value);
        if (value < 1000) return s;
        StringBuilder result = new StringBuilder(s);
        for (int i = s.length() - 3; i > 0; i -= 3) result.insert(i, ',');
        return result.toString();
    }

    private void line(GuiGraphics g, String text, int x, int y, int max, int color, boolean right) {
        int width = font.width(text);
        if (width == 0) return;
        float scale = Math.min(1f, (float)max / width);
        PoseStack poses = g.pose();
        poses.pushPose();
        poses.translate(right ? x - Math.round(width * scale) : x, y + Math.round((1 - scale) * 4), 0);
        poses.scale(scale, scale, 1);
        g.drawString(font, text, 0, 0, color, false);
        poses.popPose();
    }

    private static void slot(GuiGraphics g, int x, int y, int accent) {
        FrontierUi.slot(g, x - 1, y - 1, accent == COPPER ? 2 : accent == MINT ? 1 : 0);
    }

    private static void gauge(GuiGraphics g, int x, int y, int width, int value, int limit, int color) {
        float frac = Math.clamp((float)value / Math.max(1, limit), 0f, 1f);
        int kind = color == COPPER ? 1 : color == WARN ? 3 : 0;
        FrontierUi.bar(g, x, y, width, 6, frac, kind);
    }

    private void chart(GuiGraphics g, int hover) {
        g.fill(128, 73, 212, 101, SLOT);
        g.fill(130, 85, 210, 86, BAR);
        g.fill(130, 99, 210, 100, EDGE);
        for (int n = MeterHistory.COLUMNS - history.count(); n < MeterHistory.COLUMNS; n++) {
            int sample = history.at(n);
            int x = 130 + 2 * n;
            boolean selected = hover == n;
            if (selected) g.fill(x, 74, x + 2, 100, 0xff624628);
            if (sample == 0) {
                if (selected) g.fill(x, 99, x + 2, 100, COPPER);
                continue;
            }
            int h = Math.max(1, (int)(24L * sample / history.peak()));
            g.fill(x, 99 - h, x + 2, 99, selected ? COPPER : 0xff22645e);
            g.fill(x, 99 - h, x + 2, 100 - h, selected ? TEXT : MINT);
        }
    }

    private void chartTooltip(GuiGraphics g, int mx, int my) {
        if (history.count() == 0) {
            g.renderTooltip(font, Component.translatable("grid.frontier.history_wait"), mx, my);
            return;
        }
        int index = MeterHistory.columnAt(mx - leftPos, my - topPos);
        var lines = new ArrayList<Component>(5);
        lines.add(Component.translatable("grid.frontier." + (menu.kind.node() ? "history_bus" : "history_output"),
            MeterHistory.seconds(history.count())).withStyle(ChatFormatting.AQUA));
        lines.add(Component.translatable("grid.frontier.history_mean", history.average()));
        lines.add(Component.translatable("grid.frontier.history_peak", history.peak()));
        int rate = history.at(index);
        if (rate >= 0) {
            int age = MeterHistory.COLUMNS - 1 - index;
            lines.add((age == 0 ? Component.translatable("grid.frontier.history_latest", rate)
                : Component.translatable("grid.frontier.history_sample", MeterHistory.seconds(age), rate))
                .withStyle(ChatFormatting.GOLD));
        }
        lines.add(Component.translatable("grid.frontier.history").withStyle(ChatFormatting.GRAY));
        g.renderComponentTooltip(font, lines, mx, my);
    }

    private String machineDetail(int status, int issue) {
        if (issue != 0) return Wiring.text("fix." + issue).getString();
        if (status == 1 && menu.kind.fueled()) {
            return menu.getSlot(0).hasItem() ? t("clear_fuel") : t("hint." + menu.kind.id);
        }
        if (status == 3) return t("clear_redstone");
        if (status == 4) return t("clear_sky");
        if (status == 6) return t("hint.wind_rotor");
        if (menu.kind.fueled()) return t("fuel_time", (menu.get(BURN) + 19L) / 20L);
        if (menu.kind.renewable()) return t("peak", amount(menu.kind.production));
        return t("rate", amount(menu.kind.rate));
    }

    private void machine(GuiGraphics g, int status, int issue) {
        int energy = menu.get(ENERGY);
        g.fill(11, 31, 41, 70, BAR);
        if (menu.kind.fueled()) {
            slot(g, FUEL_X, FUEL_Y, COPPER);
            gauge(g, 15, 64, 22, menu.get(BURN), menu.get(TOTAL), COPPER);
        } else {
            g.renderItem(icon, 18, 42);
        }
        line(g, t("energy"), 48, 35, 42, DIM, false);
        line(g, amount(energy) + " / " + amount(menu.kind.capacity) + " FE", 212, 35, 120, TEXT, true);
        gauge(g, 48, 52, 164, energy, menu.kind.capacity, MINT);
        metric(g, menu.kind.storage() ? "inbound" : "generation", menu.kind.storage() ? RECEIVED : PRODUCED, 76, TEXT);
        metric(g, "outbound", SENT, 90, MINT);
        boolean needsAction = issue != 0 || status == 1 || status == 3 || status == 4 || status == 6;
        line(g, machineDetail(status, issue), 12, 109, 200, needsAction ? COPPER : DIM, false);
    }

    private void metric(GuiGraphics g, String label, int data, int y, int color) {
        String name = t(label);
        int width = Math.min(48, font.width(name));
        line(g, name, 12, y, 48, DIM, false);
        line(g, amount(menu.get(data)) + " FE/t", 120, y, 104 - width, color, true);
    }

    private void connectionCount(GuiGraphics g, int y) {
        line(g, t("net_size", menu.get(SIZE)), 12, y, 96, DIM, false);
        line(g, t("leads", menu.get(LINKS), menu.kind.maxLinks()), 212, y, 100, DIM, true);
    }

    private String connectionAdvice(int status, int issue) {
        if (issue != 0) return Wiring.text("fix." + issue).getString();
        return switch (status) {
            case 0 -> t("wire.connect");
            case 1 -> t("wire.wait");
            case 4 -> t("wire.enable");
            case 5 -> Wiring.text("fix.7").getString();
            case 6 -> t("wire.claim");
            default -> "";
        };
    }

    private static boolean hasLocation(int issue) {
        // Low supply and bus saturation describe the whole grid.
        return switch (issue) {
            case 1, 2, 3, 4, 5, 8, 9, 10, 11 -> true;
            default -> false;
        };
    }

    private void network(GuiGraphics g, int status, int issue) {
        String notice = connectionAdvice(status, issue);
        int y = 44;
        if (hasLocation(issue)) {
            // Separate the position so even signed world-border coordinates stay readable.
            line(g, notice, 12, 27, 200, COPPER, false);
            line(g, menu.get(ISSUE_X) + ", " + menu.get(ISSUE_Y) + ", " + menu.get(ISSUE_Z), 12, 39, 200, TEXT, false);
            y = 52;
        } else if (!notice.isEmpty()) {
            line(g, notice, 12, 30, 200, COPPER, false);
        } else if (menu.kind.terminal()) {
            connectionCount(g, 30);
        } else {
            y = 36;
        }
        line(g, t("bus"), 12, y, 56, MINT, false);
        line(g, amount(menu.get(FLOW)) + " / " + amount(menu.get(LIMIT)) + " FE/t", 212, y, 140, TEXT, true);
        gauge(g, 12, y + 14, 200, menu.get(FLOW), menu.get(LIMIT), status == 5 || issue == 7 ? WARN : MINT);
        metric(g, "supply", OFFER, 76, TEXT);
        metric(g, "demand", DEMAND, 90, COPPER);
        if (menu.kind.terminal()) {
            line(g, t("role." + menu.get(FUNCTION)), 212, 109, 101, DIM, true);
        } else {
            connectionCount(g, 109);
        }
    }

    @Override protected void renderBg(GuiGraphics g, float partial, int mouseX, int mouseY) {
        g.pose().pushPose();
        g.pose().translate(leftPos, topPos, 0);
        FrontierUi.panel(g, 0, 0, imageWidth, imageHeight);
        FrontierUi.header(g, 3, 3, imageWidth - 6, 20);
        FrontierUi.divider(g, 9, 104, imageWidth - 18);
        FrontierUi.divider(g, 10, 122, imageWidth - 20);
        line(g, title.getString(), 12, 9, 103, TEXT, false);
        int status = menu.get(STATUS);
        int issue = menu.get(ISSUE);
        boolean node = menu.kind.node();
        if (status == 7 && menu.kind.storage() && (menu.get(RECEIVED) > 0 || menu.get(SENT) > 0)) status = 0;
        boolean ok = node ? status == 3 || status == 2 : status == 0 || status == 7;
        boolean caution = node ? status == 5 || status == 6 : status == 1 || status == 4;
        int color = issue != 0 || caution ? WARN : ok ? MINT : COPPER;
        String label = issue != 0 ? Wiring.text("issue." + issue).getString()
            : t((node ? "line_status." : "status.") + status);
        line(g, label, 204, 9, 86, color, true);
        g.fill(209, 11, 214, 16, color);
        if (node) network(g, status, issue);
        else machine(g, status, issue);
        chart(g, MeterHistory.columnAt(mouseX - leftPos, mouseY - topPos));
        for (int row = 0; row < 4; row++) {
            for (int col = 0; col < 9; col++) {
                slot(g, INV_X + col * 18, INV_Y + row * 18 + (row == 3 ? 4 : 0), row == 3 ? EDGE : BAR);
            }
        }
        for (int side = 16; side <= 206; side += 190) {
            g.fill(side, 129, side + 2, 202, BAR);
            for (int n = 0; n < 4; n++) g.fill(side - 1, 135 + 19 * n, side + 3, 138 + 19 * n, EDGE);
        }
        g.pose().popPose();
    }

    @Override protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {}

    @Override public void render(GuiGraphics g, int mx, int my, float partialTick) {
        super.render(g, mx, my, partialTick);
        renderTooltip(g, mx, my);
        int x = mx - leftPos, y = my - topPos;
        if (!menu.getCarried().isEmpty() || x < 10 || x > 215) return;
        if (y >= 73 && y <= 100 && x >= 128 && x <= 211) {
            chartTooltip(g, mx, my);
            return;
        }
        String help = null;
        if (direction != null && direction.isMouseOver(mx, my)) help = t("change_mode");
        else if (menu.kind.node() && y >= (hasLocation(menu.get(ISSUE)) ? 52 : 36) && y <= 71) help = t("net_detail");
        else if (menu.kind.node() && y >= 73 && y <= 101) help = t("balance");
        else if (menu.kind.terminal() && y >= 105 && y <= 120) {
            help = t("local_detail", amount(menu.get(RECEIVED)), amount(menu.get(SENT)));
        } else if (menu.kind.relay() && y >= 105 && y <= 120) {
            help = t("hint." + menu.kind.id);
        } else if (!menu.kind.node() && y >= 31 && y <= 70) {
            if (!menu.kind.fueled() || x <= 41 && !menu.getSlot(0).hasItem()) help = t("hint." + menu.kind.id);
        }
        if (help != null) g.renderTooltip(font, Component.literal(help), mx, my);
    }
}
