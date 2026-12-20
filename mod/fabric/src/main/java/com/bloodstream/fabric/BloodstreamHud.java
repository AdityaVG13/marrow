package com.bloodstream.fabric;

import com.bloodstream.core.BloodKnobs;
import com.bloodstream.core.BloodState;
import com.bloodstream.core.PackEntry;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

import java.util.Locale;

/**
 * Mini corner telemetry pill drawn through {@link HudRenderCallback}.
 * Shows the active pack, profile, live FPS / frame time and last instant-swap cost.
 */
public final class BloodstreamHud {
    private static final int BG = 0xD20B0D12;
    private static final int BORDER = 0xFF2A2F3A;
    private static final int ACCENT = 0xFFFF3B4E;
    private static final int TEXT = 0xFFFFFFFF;
    private static final int MUTED = 0xFF9AA4B2;
    private static final int GOOD = 0xFF4ADE80;
    private static final int WARN = 0xFFFBBF24;

    private BloodstreamHud() {}

    public static void register() {
        HudRenderCallback.EVENT.register(BloodstreamHud::onHud);
    }

    private static void onHud(GuiGraphics g, DeltaTracker delta) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null || mc.level == null) return;
            if (mc.options.hideGui) return;
            BloodState state = BloodState.get();
            BloodKnobs k = state.knobs();
            if (!k.showHud) return;

            double fps = BloodstreamFabricClient.LIVE.liveFps();
            double ms = BloodstreamFabricClient.LIVE.liveAvgMs();

            int active = state.activePackIndex();
            PackEntry entry = state.getActiveEntry();
            boolean off = active == 0 && state.transitionProgress() >= 0.999f && !state.splitScreen();
            String packName = entry == null ? "Vanilla" : entry.name;
            if (packName.length() > 24) packName = packName.substring(0, 23) + "\u2026";
            String statusTag;
            int statusColor;
            if (state.vanillaPeek()) {
                statusTag = "PEEK";
                statusColor = WARN;
            } else if (off) {
                statusTag = "OFF";
                statusColor = MUTED;
            } else {
                statusTag = BloodKnobs.PROFILE_NAMES[Math.max(0, Math.min(4, state.profile()))].toUpperCase(Locale.ROOT);
                statusColor = ACCENT;
            }
            String line1 = "BLOODSTREAM  " + statusTag + "  " + packName;
            String line2 = String.format(Locale.ROOT, "%.0f fps  %.1f ms  swap %.2f ms  eval %.0fus%s",
                    fps, ms, state.lastSwapMs(), state.lastEvalUs(),
                    state.nativeActive() ? "  NATIVE" : "");
            if (state.splitScreen()) line2 += "  SPLIT";

            int w1 = mc.font.width(line1);
            int w2 = mc.font.width(line2);
            int innerW = Math.max(w1, w2);
            int pw = innerW + 22;
            int ph = 28;
            int x = mc.getWindow().getGuiScaledWidth() - pw - 10;
            int y = 8;

            // Floating pill with crisp 1px border and crimson accent bar.
            g.fill(x + 2, y, x + pw - 2, y + ph, BG);
            g.fill(x, y + 2, x + pw, y + ph - 2, BG);
            g.fill(x + 2, y, x + pw - 2, y + 1, BORDER);
            g.fill(x + 2, y + ph - 1, x + pw - 2, y + ph, BORDER);
            g.fill(x, y + 2, x + 1, y + ph - 2, BORDER);
            g.fill(x + pw - 1, y + 2, x + pw, y + ph - 2, BORDER);
            g.fill(x + 4, y + 4, x + 7, y + ph - 4, ACCENT);

            g.drawString(mc.font, line1, x + 12, y + 4, TEXT, true);
            // Status tag colored overlay: redraw only the status word (simple: color the whole second line muted).
            g.drawString(mc.font, line2, x + 12, y + 15, state.nativeActive() ? GOOD : MUTED, true);
            // Tiny status dot top-right of pill.
            g.fill(x + pw - 9, y + 6, x + pw - 5, y + 10, statusColor);
        } catch (Throwable ignored) {
            // never break HUD rendering
        }
    }
}
