package com.bloodstream.forge;

import com.bloodstream.core.BloodKnobs;
import com.bloodstream.core.BloodState;
import com.bloodstream.core.FrameBenchRecorder;
import com.bloodstream.core.PackEntry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;

import java.util.Locale;

/**
 * Mini corner telemetry pill: active pack, pipeline profile, live FPS / frame time,
 * CPU frame-eval latency, native/CPU badge and a rolling frame-time sparkline.
 */
public final class BloodstreamHud {
    private static final int SPARK_CAP = 48;
    private static final int[] SPARK = new int[SPARK_CAP];
    private static int sparkHead;
    private static int sparkCount;
    private static long lastFrameNs;

    private static final int COL_BG = 0xDC0E0A11;
    private static final int COL_BORDER = 0x38FFFFFF;
    private static final int COL_ACCENT = 0xFFE2263A;
    private static final int COL_ACCENT_DIM = 0xFF8E1C2A;
    private static final int COL_TEXT = 0xFFF3EEF2;
    private static final int COL_MUTED = 0xFFA095A0;
    private static final int COL_GOOD = 0xFF4CE3A6;
    private static final int COL_WARN = 0xFFFFC65C;

    private static FrameBenchRecorder bench;
    private static BloodState state;

    private BloodstreamHud() {}

    public static void bind(FrameBenchRecorder recorder, BloodState bloodState) {
        bench = recorder;
        state = bloodState;
        lastFrameNs = 0L;
        sparkHead = 0;
        sparkCount = 0;
    }

    /** Records one presented frame delta for the sparkline. */
    public static void recordFrame(long nowNs) {
        if (lastFrameNs != 0L) {
            long delta = nowNs - lastFrameNs;
            if (delta > 0L) {
                int us = (int) Math.min(99999L, delta / 1000L);
                SPARK[sparkHead] = us;
                sparkHead = (sparkHead + 1) % SPARK_CAP;
                if (sparkCount < SPARK_CAP) sparkCount++;
            }
        }
        lastFrameNs = nowNs;
    }

    public static void render(GuiGraphics gg, DeltaTracker delta) {
        BloodState s = state != null ? state : BloodState.get();
        if (s == null || !s.isInitialized()) return;
        BloodKnobs knobs = s.knobs();
        if (knobs == null || !knobs.showHud) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.level == null) return;
        if (mc.options != null && mc.options.hideGui) return;
        Screen screen = mc.screen;
        if (screen instanceof BloodstreamDrawerScreen) return;

        boolean active = BloodstreamPipeline.shouldRender(s);
        PackEntry entry = s.getActiveEntry();
        String packName = entry != null && entry.name != null ? entry.name : "Vanilla";

        double fps = bench != null ? bench.liveFps() : 0.0;
        double ms = bench != null ? bench.liveAvgMs() : 0.0;
        float evalUs = s.lastEvalUs();
        String profileName = BloodKnobs.PROFILE_NAMES[Math.max(0, Math.min(4, s.profile()))];
        if (!active) profileName = "Off";

        String title = "BLOODSTREAM";
        String fpsText = fps > 0.5 ? String.format(Locale.ROOT, "%.0f fps", fps) : "-- fps";
        String packText = mc.font.plainSubstrByWidth(packName, 132);
        String telemetry = String.format(Locale.ROOT, "%.1fms  ev %.1fus  %s", ms, evalUs, s.nativeActive() ? "NATIVE" : "CPU");

        int padX = 8;
        int w = 196;
        int h = 42;
        int x = 6;
        int y = 6;

        // Soft shadow + panel shell
        rounded(gg, x + 2, y + 2, w, h, 0x55000000);
        rounded(gg, x, y, w, h, COL_BG);
        roundedOutline(gg, x, y, w, h, COL_BORDER);
        // Accent spine
        rounded(gg, x + 3, y + 6, 2, h - 12, active ? COL_ACCENT : COL_ACCENT_DIM);
        // Top hairline gradient
        gg.fillGradient(x + 8, y + 1, x + w - 8, y + 2, active ? 0x99E2263A : 0x338E1C2A, 0x00E2263A);

        int tx = x + padX + 2;
        // Row 1: brand + profile chip
        gg.fill(tx, y + 7, tx + 3, y + 10, active ? COL_ACCENT : COL_ACCENT_DIM);
        gg.drawString(mc.font, title, tx + 6, y + 5, COL_MUTED, false);
        int chipW = mc.font.width(profileName) + 10;
        int chipX = x + w - padX - chipW;
        rounded(gg, chipX, y + 4, chipW, 11, active ? 0x33E2263A : 0x228E1C2A);
        gg.drawString(mc.font, profileName, chipX + 5, y + 5, active ? 0xFFFF6B7A : COL_MUTED, false);

        // Row 2: active pack + live FPS
        gg.drawString(mc.font, packText, tx, y + 17, COL_TEXT, true);
        int fpsW = mc.font.width(fpsText);
        int fpsColor = fps >= 55.0 ? COL_GOOD : (fps >= 30.0 ? COL_WARN : COL_MUTED);
        gg.drawString(mc.font, fpsText, x + w - padX - fpsW, y + 17, fpsColor, true);

        // Row 3: frame telemetry + native badge + sparkline
        gg.drawString(mc.font, telemetry, tx, y + 29, COL_MUTED, false);
        drawSparkline(gg, x + w - padX - 34, y + 29, 34, 8);

        // Bottom progress hairline for bench recording
        if (bench != null && bench.isRecording()) {
            int req = Math.max(1, bench.requestedFrames());
            int done = bench.sampleCount() + bench.warmupCount();
            float p = Math.max(0f, Math.min(1f, done / (float) req));
            int fw = (int) (p * (w - 16));
            gg.fill(x + 8, y + h - 2, x + w - 8, y + h - 1, 0x22FFFFFF);
            gg.fill(x + 8, y + h - 2, x + 8 + fw, y + h - 1, COL_ACCENT);
        }
    }

    private static void drawSparkline(GuiGraphics gg, int x, int y, int w, int h) {
        if (sparkCount <= 0) return;
        int bars = Math.min(sparkCount, 17);
        int step = 2;
        int maxUs = 1;
        for (int i = 0; i < bars; i++) {
            int idx = (sparkHead - 1 - i * 2 + SPARK_CAP * 4) % SPARK_CAP;
            int v = SPARK[idx];
            if (v > maxUs) maxUs = v;
        }
        for (int i = 0; i < bars; i++) {
            int idx = (sparkHead - 1 - (bars - 1 - i) * 2 + SPARK_CAP * 4) % SPARK_CAP;
            int v = SPARK[idx];
            int bh = Math.max(1, Math.round(v / (float) maxUs * h));
            int alpha = 0x60 + (int) (0x90 * (i / (float) Math.max(1, bars - 1)));
            int col = (alpha << 24) | 0x00E2263A;
            int bx = x + i * step;
            gg.fill(bx, y + h - bh, bx + 1, y + h, col);
        }
    }

    public static void rounded(GuiGraphics gg, int x, int y, int w, int h, int color) {
        if (w <= 0 || h <= 0) return;
        if (h >= 4 && w >= 4) {
            gg.fill(x + 1, y, x + w - 1, y + h, color);
            gg.fill(x, y + 1, x + 1, y + h - 1, color);
            gg.fill(x + w - 1, y + 1, x + w, y + h - 1, color);
        } else {
            gg.fill(x, y, x + w, y + h, color);
        }
    }

    public static void roundedOutline(GuiGraphics gg, int x, int y, int w, int h, int color) {
        if (w <= 2 || h <= 2) return;
        gg.fill(x + 1, y, x + w - 1, y + 1, color);
        gg.fill(x + 1, y + h - 1, x + w - 1, y + h, color);
        gg.fill(x, y + 1, x + 1, y + h - 1, color);
        gg.fill(x + w - 1, y + 1, x + w, y + h - 1, color);
    }
}
