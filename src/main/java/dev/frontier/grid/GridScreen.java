package dev.frontier.grid;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.ArrayList;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import static dev.frontier.grid.GridMenu.*;

/** Small bilingual meter. Scaled text never spills into the chart or JEI panel. */
final class GridScreen extends AbstractContainerScreen<GridMenu> {
    private static final int BG = 0xff10202a, BAR = 0xff1c3542, COPPER = 0xfff1a252, MINT = 0xff5ae0c3,
        TEXT = 0xffedf6f7, DIM = 0xff93b2bd, EDGE = 0xff456675, SLOT = 0xff0a161e,
        WARN = 0xffff9271, SHADOW = 0xc0000000;
    private final MeterHistory history = new MeterHistory();
    private int elapsed;
    private final ItemStack icon;

    GridScreen(GridMenu menu, Inventory inv, Component title) {
        super(menu, inv, title);
        imageWidth = WIDTH;
        imageHeight = HEIGHT;
        icon = new ItemStack(menu.kind.block());
    }

    @Override protected void containerTick() {
        super.containerTick();
        if (++elapsed % MeterHistory.PERIOD == 0) history.sample(menu.get(menu.kind.node() ? FLOW : SENT));
    }

    private static String t(String key, Object... args) {
        return Component.translatable("grid.frontier." + key, args).getString();
    }

    private static String unit(int n) {
        if (n < 10_000) return Integer.toString(n);
        int scale = n < 1_000_000 ? 1000 : 1_000_000;
        int digits = n % scale * 10 / scale;
        return n / scale + (digits == 0 ? "" : "." + digits) + (scale == 1000 ? "k" : "M");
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
        g.fill(x - 1, y - 1, x + 17, y + 17, BAR);
        g.fill(x, y, x + 16, y + 16, SLOT);
        g.fill(x, y + 16, x + 16, y + 17, accent);
    }

    private static void gauge(GuiGraphics g, int x, int y, int width, int value, int limit, int color) {
        int amount = (int)Math.clamp((long)value * width / Math.max(1, limit), 0, width);
        g.fill(x, y, x + width, y + 6, SLOT);
        if (amount > 0) g.fill(x, y, x + amount, y + 6, color);
        for (int i = 1; i <= 15; i++) {
            int tick = x + i * width / 16;
            g.fill(tick, y, tick + 1, y + 6, 0x9a10202a);
        }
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

    private void machine(GuiGraphics g) {
        int energy = menu.get(ENERGY);
        if (menu.kind.fueled()) {
            g.fill(11, 31, 41, 70, BAR);
            slot(g, FUEL_X, FUEL_Y, COPPER);
            gauge(g, 15, 64, 22, menu.get(BURN), menu.get(TOTAL), COPPER);
        } else {
            g.fill(11, 31, 41, 70, BAR);
            g.renderItem(icon, 18, 42);
        }
        line(g, t("energy"), 48, 32, 52, DIM, false);
        line(g, unit(energy) + " / " + unit(menu.kind.capacity) + " FE", 212, 32, 109, TEXT, true);
        gauge(g, 48, 45, 164, energy, menu.kind.capacity, MINT);
        String detail;
        if (menu.kind.fueled()) detail = t("fuel_time", (menu.get(BURN) + 19L) / 20L);
        else if (menu.kind.renewable()) detail = t("peak", menu.kind.production);
        else detail = t("rate", unit(menu.kind.rate));
        line(g, detail, 48, 56, 164, COPPER, false);
        line(g, t(menu.kind.storage() ? "inbound" : "generation"), 12, 76, 50, DIM, false);
        line(g, unit(menu.get(menu.kind.storage() ? RECEIVED : PRODUCED)) + " FE/t", 120, 76, 60, TEXT, true);
        line(g, t("outbound"), 12, 90, 50, DIM, false);
        line(g, unit(menu.get(SENT)) + " FE/t", 120, 90, 60, MINT, true);
        line(g, t("hint." + menu.kind.id), 12, 109, 200, DIM, false);
    }

    private void network(GuiGraphics g) {
        line(g, t("net_size", menu.get(SIZE)), 12, 30, 93, DIM, false);
        line(g, t("leads", menu.get(ACTIVE_LINKS), menu.get(LINKS), menu.kind.maxLinks()), 212, 30, 104, DIM, true);
        line(g, t("bus"), 12, 44, 65, MINT, false);
        line(g, unit(menu.get(FLOW)) + " / " + unit(menu.get(LIMIT)) + " FE/t", 212, 44, 132, TEXT, true);
        gauge(g, 12, 58, 200, menu.get(FLOW), menu.get(LIMIT), menu.get(STATUS) == 5 ? WARN : MINT);
        line(g, t("supply"), 12, 76, 45, DIM, false);
        line(g, unit(menu.get(OFFER)) + " FE/t", 120, 76, 60, TEXT, true);
        line(g, t("demand"), 12, 90, 45, DIM, false);
        line(g, unit(menu.get(DEMAND)) + " FE/t", 120, 90, 60, COPPER, true);
        if (menu.kind.terminal()) {
            line(g, t("mode." + menu.get(MODE)), 14, 109, 78, COPPER, false);
            line(g, ">", 103, 109, 9, COPPER, true);
            line(g, t("role." + menu.get(FUNCTION)), 212, 109, 101, DIM, true);
        } else {
            line(g, t("hint.pylon"), 12, 109, 200, DIM, false);
        }
    }

    @Override protected void renderBg(GuiGraphics g, float partial, int mouseX, int mouseY) {
        g.pose().pushPose();
        g.pose().translate(leftPos, topPos, 0);
        g.fill(1, 2, imageWidth + 2, imageHeight + 3, SHADOW);
        g.fill(0, 0, imageWidth, imageHeight, EDGE);
        g.fill(1, 1, imageWidth - 1, imageHeight - 1, BG);
        g.fill(3, 3, imageWidth - 3, 23, BAR);
        g.fill(3, 3, 6, 23, COPPER);
        g.fill(9, 104, imageWidth - 9, 105, BAR);
        g.fill(10, 122, imageWidth - 10, 123, EDGE);
        line(g, title.getString(), 12, 9, 106, TEXT, false);
        int status = menu.get(STATUS);
        boolean ok = menu.kind.node() ? status == 3 : status == 0 || status == 7;
        boolean caution = menu.kind.node() ? status == 5 || status == 1 || status == 6 : status == 1 || status == 4;
        int color = ok ? MINT : caution ? WARN : COPPER;
        line(g, t((menu.kind.node() ? "line_status." : "status.") + status), 204, 9, 82, color, true);
        g.fill(209, 11, 214, 16, color);
        if (menu.kind.terminal()) {
            g.fill(10, 106, 106, 120, onMode(mouseX, mouseY) ? EDGE : BAR);
            g.fill(10, 119, 106, 120, COPPER);
        }
        if (menu.kind.node()) network(g);
        else machine(g);
        chart(g, MeterHistory.columnAt(mouseX - leftPos, mouseY - topPos));
        for (int row = 0; row < 4; row++) {
            for (int col = 0; col < 9; col++) {
                slot(g, INV_X + col * 18, INV_Y + row * 18 + (row == 3 ? 4 : 0), row == 3 ? EDGE : BAR);
            }
        }
        // Short bus bars flank the inventory grid, leaving clear margins for tooltips.
        for (int side = 16; side <= 206; side += 190) {
            g.fill(side, 129, side + 2, 202, BAR);
            for (int n = 0; n < 4; n++) g.fill(side - 1, 135 + 19 * n, side + 3, 138 + 19 * n, EDGE);
        }
        g.pose().popPose();
    }

    @Override protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {}

    private boolean onMode(double mx, double my) {
        return menu.kind.terminal() && mx >= leftPos + 10 && mx < leftPos + 106
            && my >= topPos + 106 && my < topPos + 120;
    }

    @Override public boolean mouseClicked(double mx, double my, int button) {
        if (button == 0 && onMode(mx, my) && menu.getCarried().isEmpty()
                && minecraft != null && minecraft.gameMode != null) {
            minecraft.gameMode.handleInventoryButtonClick(menu.containerId, 0);
            return true;
        }
        return super.mouseClicked(mx, my, button);
    }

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
        if (menu.kind.node() && menu.get(STATUS) == 6 && y >= 3 && y <= 39) help = t("wire.claim");
        else if (y >= 28 && y <= 67 && menu.kind.node()) help = t("net_detail", menu.get(FLOW), menu.get(LIMIT));
        else if (y >= 28 && y <= 67 && x > 44) help = t("charge_detail", menu.get(ENERGY), menu.kind.capacity);
        else if (onMode(mx, my)) help = t("change_mode");
        else if (y >= 105 && y <= 120 && menu.kind.terminal()) {
            help = t("local_detail", menu.get(RECEIVED), menu.get(SENT));
        } else if (y >= 73 && y <= 101 && menu.kind.node()) help = t("balance");
        else if (menu.kind.fueled() && x <= 41 && y >= 31 && y <= 70 && !menu.getSlot(0).hasItem()) {
            help = t("hint." + menu.kind.id);
        }
        if (help != null) g.renderTooltip(font, Component.literal(help), mx, my);
    }
}
