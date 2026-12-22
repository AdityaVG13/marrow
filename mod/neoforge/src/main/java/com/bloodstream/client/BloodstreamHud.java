package com.bloodstream.client;

import com.bloodstream.core.BloodKnobs;
import com.bloodstream.core.BloodState;
import com.bloodstream.core.FrameBenchRecorder;
import com.bloodstream.core.PackEntry;
import com.bloodstream.neoforge.BloodstreamNeoForge;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

import java.util.Locale;

/**
 * Minimal crisp translucent corner pill:
 *   [dot] BLOODSTREAM  <Pack>  <FPS> FPS · 0.0 ms · <Profile>
 * plus a [SPLIT A|B] or [VANILLA PEEK] badge when active.
 */
public final class BloodstreamHud {
    private static final int BG = 0xB80A0D13;
    private static final int ACCENT = 0xFFFF2E55;
    private static final int TXT = 0xFFF2F4F8;
    private static final int TXT_DIM = 0xFFAEB7C8;

    private BloodstreamHud() {}

    public static void render(GuiGraphics g) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null || mc.player == null) return;
        BloodState state = BloodState.get();
        if (!state.isInitialized()) return;
        BloodKnobs k = state.knobs();
        if (k == null || !k.showHud) return;

        var font = mc.font;
        FrameBenchRecorder rec = BloodstreamNeoForge.recorder();
        double fps = rec != null ? rec.liveFps() : 0;
        double ms = rec != null ? rec.liveAvgMs() : 0;

        String pack = state.vanillaPeek() ? "Vanilla Peek" : miniName(state.getActiveEntry().name);
        if (pack == null) pack = "Pack";
        String prof = BloodKnobs.PROFILE_NAMES[Math.max(0, Math.min(4, state.profile()))];
        double swapMs = state.lastSwapMs();
        String t0 = "BLOODSTREAM";
        String t1 = pack;
        String t2 = String.format(Locale.ROOT, "%.0f FPS · %.1fms · %.1fms swap · %s", fps, ms, swapMs, prof);
        if (state.transitionProgress() < 0.999f) {
            t2 = String.format(Locale.ROOT, "%.0f FPS · %.1fms · %.1fms swap · %s %d%%", fps, ms, swapMs,
                    BloodKnobs.TRANSITION_NAMES[Math.max(0, Math.min(5, k.transitionMode))],
                    Math.round(state.transitionProgress() * 100f));
        }

        int padX = 7;
        int dotW = 6;
        int gap = 6;
        int maxPackW = 230; // ~38 characters of the Minecraft font
        int w0 = font.width(t0);
        int w1 = Math.min(font.width(t1), maxPackW);
        int w2 = font.width(t2);
        int total = padX + dotW + 5 + w0 + gap + w1 + gap + w2 + padX;

        int x = 6, y = 6, h = 16;
        g.fill(x, y, x + total, y + h, BG);
        g.fill(x, y, x + 2, y + h, ACCENT);
        g.fill(x + padX, y + 5, x + padX + dotW, y + 5 + dotW, ACCENT);

        int cx = x + padX + dotW + 5;
        g.drawString(font, t0, cx, y + 4, TXT, false);
        cx += w0 + gap;
        g.drawString(font, fit(font, t1, maxPackW), cx, y + 4, 0xFFFFB3C2, false);
        cx += w1 + gap;
        g.drawString(font, t2, cx, y + 4, TXT_DIM, false);
        cx += w2 + gap;

        int bx = x + total + 5;
        if (state.splitScreen()) {
            PackEntry a = state.getEntry(state.splitPackIndex());
            PackEntry b = state.getActiveEntry();
            String sA = a == null ? "Vanilla" : a.name;
            String sB = b == null ? "Vanilla" : b.name;
            String txt = "SPLIT " + shortName(sA) + " | " + shortName(sB);
            int bw = font.width(txt) + 12;
            g.fill(bx, y, bx + bw, y + h, BG);
            g.fill(bx, y, bx + 2, y + h, 0xFF6FD3FF);
            g.drawString(font, txt, bx + 7, y + 4, 0xFFBFE8FF, false);
            bx += bw + 5;
        }
        if (state.vanillaPeek()) {
            String txt = "VANILLA PEEK";
            int bw = font.width(txt) + 14;
            g.fill(bx, y, bx + bw, y + h, BG);
            g.fill(bx, y, bx + 2, y + h, 0xFFFFC24A);
            g.drawString(font, txt, bx + 7, y + 4, 0xFFFFE2A8, false);
            bx += bw + 5;
        }
        if (state.activePackIndex() == 0 && state.transitionProgress() >= 0.999f && !state.splitScreen() && !state.vanillaPeek()) {
            String txt = "OFF";
            int bw = font.width(txt) + 14;
            g.fill(bx, y, bx + bw, y + h, BG);
            g.fill(bx, y, bx + 2, y + h, 0xFF7A8399);
            g.drawString(font, txt, bx + 7, y + 4, TXT_DIM, false);
        }
    }

    private static String fit(net.minecraft.client.gui.Font font, String s, int maxW) {
        if (font.width(s) <= maxW) return s;
        String t = s;
        while (t.length() > 1 && font.width(t + "..") > maxW) t = t.substring(0, t.length() - 1);
        return t + "..";
    }

    /** Returns a compact, distinct pack label for the HUD pill and split badge. */
    private static String miniName(String s) {
        if (s == null) return "Pack";
        String raw = s.trim();
        switch (raw) {
            case "Complementary Shaders - Reimagined" -> { return "Comp. Reimagined"; }
            case "Complementary Shaders - Unbound" -> { return "Comp. Unbound"; }
            case "BSL Shaders - Classic" -> { return "BSL Classic"; }
            case "E-LITE shaders (MakeUp edit)" -> { return "E-LITE Shaders"; }
            case "MakeUp - Ultra Fast" -> { return "MakeUp Ultra Fast"; }
            default -> {}
        }
        String t = raw.replace(" Shaders - ", " - ").replace(" Shader - ", " - ")
                .replace(" Shaders", "").replace(" Shader", "").trim();
        if (t.equalsIgnoreCase("Vanilla") || t.isEmpty()) return raw;
        return t;
    }

    private static String shortName(String s) {
        if (s == null) return "";
        String t = miniName(s);
        if (t.length() <= 14) return t;
        return t.substring(0, 12) + "..";
    }
}
