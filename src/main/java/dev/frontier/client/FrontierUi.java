package dev.frontier.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

/** Crisp pixel-art industrial 9-slice UI primitives backed by textures/gui/frontier_ui.png. */
public final class FrontierUi {
    public static final ResourceLocation ATLAS = ResourceLocation.fromNamespaceAndPath("frontier", "textures/gui/frontier_ui.png");
    private static final int TEX = 256;

    private FrontierUi() {}

    /** Draw a 9-slice region from (u, v, sw, sh) with uniform edge border into (x, y, w, h). */
    public static void slice(GuiGraphics g, int x, int y, int w, int h, int u, int v, int sw, int sh, int b) {
        if (w <= 0 || h <= 0) return;
        if (w < b * 2) b = Math.max(1, w / 2);
        if (h < b * 2) b = Math.max(1, h / 2);
        int cw = sw - b * 2, ch = sh - b * 2;
        int dw = w - b * 2, dh = h - b * 2;
        // Corners
        g.blit(ATLAS, x, y, u, v, b, b, TEX, TEX);
        g.blit(ATLAS, x + w - b, y, u + sw - b, v, b, b, TEX, TEX);
        g.blit(ATLAS, x, y + h - b, u, v + sh - b, b, b, TEX, TEX);
        g.blit(ATLAS, x + w - b, y + h - b, u + sw - b, v + sh - b, b, b, TEX, TEX);
        // Edges
        if (dw > 0) {
            g.blit(ATLAS, x + b, y, dw, b, u + b, v, cw, b, TEX, TEX);
            g.blit(ATLAS, x + b, y + h - b, dw, b, u + b, v + sh - b, cw, b, TEX, TEX);
        }
        if (dh > 0) {
            g.blit(ATLAS, x, y + b, b, dh, u, v + b, b, ch, TEX, TEX);
            g.blit(ATLAS, x + w - b, y + b, b, dh, u + sw - b, v + b, b, ch, TEX, TEX);
        }
        // Center
        if (dw > 0 && dh > 0) {
            g.blit(ATLAS, x + b, y + b, dw, dh, u + b, v + b, cw, ch, TEX, TEX);
        }
    }

    /** Main chassis panel with riveted steel frame. */
    public static void panel(GuiGraphics g, int x, int y, int w, int h) {
        slice(g, x, y, w, h, 0, 0, 32, 32, 6);
    }

    /** Subtle recessed card section inside a panel. */
    public static void card(GuiGraphics g, int x, int y, int w, int h) {
        slice(g, x, y, w, h, 32, 0, 32, 32, 4);
    }

    /** Deep recessed viewport or dark modal well. */
    public static void well(GuiGraphics g, int x, int y, int w, int h) {
        slice(g, x, y, w, h, 64, 0, 32, 32, 4);
    }

    /** Translucent industrial HUD badge. */
    public static void hud(GuiGraphics g, int x, int y, int w, int h) {
        slice(g, x, y, w, h, 96, 0, 32, 32, 4);
    }

    /** Beveled steel header strip with orange left accent bar. */
    public static void header(GuiGraphics g, int x, int y, int w, int h) {
        slice(g, x, y, w, h, 0, 60, 32, 10, 3);
        g.fill(x + 2, y + 2, x + 5, y + h - 2, 0xffe88530);
    }

    /** Crisp 18x18 recessed MC-style item slot: 0=normal, 1=mint output, 2=amber module. */
    public static void slot(GuiGraphics g, int x, int y, int kind) {
        int u = kind == 1 ? 148 : kind == 2 ? 168 : 128;
        g.blit(ATLAS, x, y, u, 0, 18, 18, TEX, TEX);
    }

    /** Beveled button: 0=normal, 1=hover, 2=active teal, 3=accent gold, 4=danger red. */
    public static void button(GuiGraphics g, int x, int y, int w, int h, int style) {
        int u = Math.max(0, Math.min(4, style)) * 36;
        slice(g, x, y, w, h, u, 36, 32, 18, 4);
    }

    /** Segmented pixel bar: color 0=mint, 1=gold, 2=violet, 3=danger. */
    public static void bar(GuiGraphics g, int x, int y, int w, int h, float frac, int color) {
        slice(g, x, y, w, h, 36, 60, 32, 10, 2);
        int fill = Math.round(Math.max(0f, Math.min(1f, frac)) * (w - 2));
        if (fill > 0) {
            int u = 72 + Math.max(0, Math.min(3, color)) * 20;
            g.blit(ATLAS, x + 1, y + 1, fill, Math.max(1, h - 2), u, 60, 16, 8, TEX, TEX);
        }
    }

    /** Horizontal beveled divider rule. */
    public static void divider(GuiGraphics g, int x, int y, int w) {
        g.fill(x, y, x + w, y + 1, 0xff0c141b);
        g.fill(x, y + 1, x + w, y + 2, 0xff3b5262);
    }
}
