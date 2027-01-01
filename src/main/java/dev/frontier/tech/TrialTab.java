package dev.frontier.tech;

import dev.frontier.client.FrontierUi;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/** The tab lives in Dashboard's coordinate space and shares its modal input guards. */
public final class TrialTab {
    private TrialTab() {}

    private static int x(int left) { return Math.max(1-left,-39); }

    public static boolean hit(int left, double mx, double my) {
        int x=x(left);
        return mx>=x && mx<x+37 && my>=4 && my<23;
    }

    public static void draw(GuiGraphics g, Font font, int left, int mx, int my) {
        int x=x(left);
        FrontierUi.button(g,x,4,37,19,hit(left,mx,my)?1:0);
        var title=Component.translatable("tech.frontier.settings");
        g.drawCenteredString(font,font.width(title)>30?Component.literal("改良"):title,x+18,9,0xfffff7e8);
    }
}
