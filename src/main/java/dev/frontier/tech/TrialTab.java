package dev.frontier.tech;

import dev.frontier.client.FrontierUi;
import java.util.Locale;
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

    public static void draw(GuiGraphics g, Font font, int left, int mx, int my, int gate) {
        int x=x(left);
        FrontierUi.button(g,x,4,37,19,hit(left,mx,my)?1:gate==0?2:3);
        g.drawCenteredString(font,Component.translatable("tech.frontier.settings"),x+18,9,0xfffff7e8);
        if(gate!=0){
            FrontierUi.well(g,x,24,37,17);
            String label=gate>0?String.format(Locale.ROOT,"D%02d",gate):"!";
            g.drawCenteredString(font,label,x+18,28,0xffffae70);
        }
    }
}
