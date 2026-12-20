package com.bloodstream.forge;

import com.bloodstream.core.BloodKnobs;
import com.bloodstream.core.BloodState;
import com.bloodstream.core.FrameBenchRecorder;
import com.bloodstream.core.PackEntry;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Unpaused floating Bloodstream drawer opened with {@code B}. Four tabs:
 * Packs (32-slot atlas), Knobs (zero-reload lighting/world sliders), FX (profiles,
 * transitions, rim, post FX, quick toggles) and Bench (live frame pacing + JSON export).
 * Drawn entirely with GuiGraphics fills/text; all interaction is custom hit-tested so the
 * drawer stays lightweight and never pauses or rebuilds widgets mid-drag.
 */
public final class BloodstreamDrawerScreen extends Screen {
    private static final String[] TABS = {"Packs", "Knobs", "FX", "Bench"};
    private static final int TAB_COUNT = 4;

    private static final int KIND_TAB = 0;
    private static final int KIND_BUTTON = 1;
    private static final int KIND_SLIDER = 2;
    private static final int KIND_TOGGLE = 3;
    private static final int KIND_PACK = 4;
    private static final int KIND_CYCLE = 5;
    private static final int KIND_LABEL = 6;
    private static final int KIND_BAR = 7;

    private static final int C_BG = 0xF20E0A11;
    private static final int C_BG2 = 0xFF17111A;
    private static final int C_BORDER = 0x3DFFFFFF;
    private static final int C_HAIRLINE = 0x22FFFFFF;
    private static final int C_ACCENT = 0xFFE2263A;
    private static final int C_ACCENT_SOFT = 0x33E2263A;
    private static final int C_ACCENT_TEXT = 0xFFFF7B88;
    private static final int C_TEXT = 0xFFF3EEF2;
    private static final int C_MUTED = 0xFFA095A0;
    private static final int C_DIM = 0xFF6E646F;
    private static final int C_GOOD = 0xFF4CE3A6;
    private static final int C_WARN = 0xFFFFC65C;

    private static final class El {
        int x, y, w, h;
        int kind;
        int extra;
        String id = "";
        String label = "";
        float min, max, val;
        boolean on;
        boolean active;
    }

    private final List<El> els = new ArrayList<>(96);
    private final int[] scroll = new int[TAB_COUNT];
    private final int[] maxScroll = new int[TAB_COUNT];

    private int tab = 0;
    private int panelX, panelY, panelW, panelH;
    private int contentX, contentY, contentW, contentH;
    private int hoverX = -1;
    private int hoverY = -1;
    private String dragId;
    private Minecraft mc;
    private BloodState state;
    private BloodKnobs knobs;
    private int cursor;
    private int scrollStartY;

    public BloodstreamDrawerScreen() {
        super(Component.literal("Bloodstream"));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        mc = minecraft;
        state = BloodState.get();
        knobs = state.knobs();
        rebuild();
    }

    @Override
    public void onClose() {
        try {
            BloodState s = BloodState.get();
            if (s != null && s.isInitialized()) s.saveConfig();
        } catch (Throwable ignored) {
            // best effort
        }
        super.onClose();
    }

    private void geometry() {
        panelW = Math.max(320, Math.min(468, width - 16));
        panelH = Math.max(220, Math.min(304, height - 16));
        panelX = (width - panelW) / 2;
        panelY = (height - panelH) / 2;
        int headerH = 60;
        int footerH = 22;
        contentX = panelX + 12;
        contentY = panelY + headerH;
        contentW = panelW - 24;
        contentH = panelH - headerH - footerH;
    }

    private El add(El e) {
        els.add(e);
        return e;
    }

    private void addLabel(String text) {
        El e = new El();
        e.kind = KIND_LABEL;
        e.label = text;
        e.x = contentX + 6;
        e.y = cursor;
        e.w = contentW - 12;
        e.h = 15;
        cursor += 15;
        add(e);
    }

    private void addSlider(String id, String label, float min, float max, float val) {
        El e = new El();
        e.kind = KIND_SLIDER;
        e.id = id;
        e.label = label;
        e.min = min;
        e.max = max;
        e.val = val;
        e.x = contentX + 4;
        e.y = cursor;
        e.w = contentW - 8;
        e.h = 25;
        cursor += 26;
        add(e);
    }

    private void addCycle(String id, String label, String valueText) {
        El e = new El();
        e.kind = KIND_CYCLE;
        e.id = id;
        e.label = label;
        e.active = false;
        e.h = 21;
        e.x = contentX + 4;
        e.y = cursor;
        e.w = contentW - 8;
        e.extra = valueText == null ? 0 : 1;
        cursor += 24;
        add(e);
    }

    private void addButton(String id, String label, int x, int y, int w, int h, boolean active) {
        El e = new El();
        e.kind = KIND_BUTTON;
        e.id = id;
        e.label = label;
        e.x = x;
        e.y = y;
        e.w = w;
        e.h = h;
        e.active = active;
        add(e);
    }

    private void addToggle(String id, String label, boolean on, int x, int y, int w, int h) {
        El e = new El();
        e.kind = KIND_TOGGLE;
        e.id = id;
        e.label = label;
        e.on = on;
        e.x = x;
        e.y = y;
        e.w = w;
        e.h = h;
        add(e);
    }

    private void rebuild() {
        geometry();
        els.clear();
        if (state == null) state = BloodState.get();
        knobs = state.knobs();

        // Header tabs.
        int tabX = panelX + 14;
        int tabY = panelY + 37;
        int tabW = 72;
        for (int i = 0; i < TAB_COUNT; i++) {
            El e = new El();
            e.kind = KIND_TAB;
            e.extra = i;
            e.label = TABS[i];
            e.x = tabX + i * (tabW + 4);
            e.y = tabY;
            e.w = tabW;
            e.h = 18;
            e.active = (i == tab);
            add(e);
        }

        cursor = contentY - scroll[tab];
        scrollStartY = cursor;

        switch (tab) {
            case 0 -> buildPacks();
            case 1 -> buildKnobs();
            case 2 -> buildFx();
            default -> buildBench();
        }

        int total = cursor - scrollStartY;
        maxScroll[tab] = Math.max(0, total - contentH);
        if (scroll[tab] > maxScroll[tab]) {
            scroll[tab] = maxScroll[tab];
        }
    }

    // ------------------------------------------------------------------
    // Tab content builders
    // ------------------------------------------------------------------

    private void buildPacks() {
        PackEntry[] packs = state.packsSnapshot();
        int activeIdx = state.activePackIndex();
        int splitIdx = state.splitPackIndex();
        int rowH = 31;
        int gap = 3;
        for (int i = 0; i < packs.length; i++) {
            PackEntry pe = packs[i];
            if (pe == null) continue;
            El e = new El();
            e.kind = KIND_PACK;
            e.id = "pack:" + i;
            e.extra = i;
            e.x = contentX + 4;
            e.y = cursor;
            e.w = contentW - 8;
            e.h = rowH;
            e.label = pe.name == null ? ("Slot " + i) : pe.name;
            e.on = i == activeIdx;
            e.active = i == splitIdx && state.splitX() >= 0f && i != activeIdx;
            add(e);
            cursor += rowH + gap;
        }
        cursor += 2;
        addLabel("Click a pack to crossfade  |  Shift-click = instant  |  " + packs.length + " slots");
    }

    private void buildKnobs() {
        int colGap = 4;
        addLabel("LIGHTING");
        addSlider("k.exposureMul", "Exposure", 0.4f, 2.0f, knobs.exposureMul);
        addSlider("k.contrastMul", "Contrast", 0.6f, 1.6f, knobs.contrastMul);
        addSlider("k.saturationMul", "Saturation", 0.4f, 1.8f, knobs.saturationMul);
        addSlider("k.vibranceMul", "Vibrance", 0.0f, 1.5f, knobs.vibranceMul);
        addSlider("k.sunIntensityMul", "Sun intensity", 0.0f, 2.5f, knobs.sunIntensityMul);
        addSlider("k.moonIntensityMul", "Moon intensity", 0.0f, 2.5f, knobs.moonIntensityMul);
        addSlider("k.ambientBoostMul", "Ambient boost", 0.0f, 2.0f, knobs.ambientBoostMul);
        addSlider("k.shadowStrengthMul", "Shadow strength", 0.0f, 2.0f, knobs.shadowStrengthMul);
        addSlider("k.torchWarmth", "Torch warmth", -1.0f, 1.0f, knobs.torchWarmth);
        addSlider("k.emissiveGlowMul", "Emissive glow", 0.0f, 2.5f, knobs.emissiveGlowMul);
        addSlider("k.temperature", "Temperature", -1.0f, 1.0f, knobs.temperature);
        addCycle("c.tonemap", "Tonemap override", BloodKnobs.TONEMAP_NAMES[clampIndex(knobs.tonemapOverride, BloodKnobs.TONEMAP_NAMES.length)]);

        cursor += 4;
        addLabel("WORLD");
        addSlider("k.fogMul", "Fog density", 0.1f, 2.5f, knobs.fogMul);
        addSlider("k.fogStartAdd", "Fog start offset", -0.3f, 0.5f, knobs.fogStartAdd);
        addSlider("k.cloudCoverageMul", "Cloud coverage", 0.2f, 1.8f, knobs.cloudCoverageMul);
        addCycle("c.cloud", "Cloud style override", BloodKnobs.CLOUD_NAMES[clampIndex(knobs.cloudStyleOverride, BloodKnobs.CLOUD_NAMES.length)]);
        addSlider("k.waterClarityMul", "Water clarity", 0.2f, 2.0f, knobs.waterClarityMul);
        addSlider("k.waterReflectMul", "Water reflectivity", 0.0f, 2.0f, knobs.waterReflectMul);
        addSlider("k.waterWaveAmpMul", "Water wave amplitude", 0.0f, 2.0f, knobs.waterWaveAmpMul);
        addSlider("k.foliageWaveAmpMul", "Foliage wave amplitude", 0.0f, 2.0f, knobs.foliageWaveAmpMul);
        addSlider("k.auroraIntensityMul", "Aurora intensity", 0.0f, 2.0f, knobs.auroraIntensityMul);
        addSlider("k.starBrightnessMul", "Star brightness", 0.0f, 2.0f, knobs.starBrightnessMul);
        cursor += 2;
    }

    private void buildFx() {
        addLabel("PROFILE");
        int count = BloodKnobs.PROFILE_NAMES.length;
        int gap = 4;
        int bw = (contentW - 8 - gap * (count - 1)) / count;
        int by = cursor;
        for (int i = 0; i < count; i++) {
            addButton("profile:" + i, BloodKnobs.PROFILE_NAMES[i], contentX + 4 + i * (bw + gap), by, bw, 20, state.profile() == i);
        }
        cursor += 26;

        addLabel("TRANSITION");
        addCycle("c.transition", "Transition mode", BloodKnobs.TRANSITION_NAMES[clampIndex(knobs.transitionMode, BloodKnobs.TRANSITION_NAMES.length)]);
        addSlider("k.transitionDuration", "Transition duration (s)", 0.05f, 1.5f, knobs.transitionDuration);
        addSlider("k.waveRadius", "Wave radius (blocks)", 60f, 500f, knobs.waveRadius);
        addSlider("k.rimGlow", "Rim glow", 0.0f, 2.0f, knobs.rimGlow);
        addCycle("c.rim", "Rim colour", BloodKnobs.RIM_NAMES[clampIndex(knobs.rimColor, BloodKnobs.RIM_NAMES.length)]);

        cursor += 4;
        addLabel("POST FX");
        addSlider("k.chromaticRipple", "Chromatic ripple", 0.0f, 1.0f, knobs.chromaticRipple);
        addSlider("k.celOverride", "Cel bands (0 = off)", 0.0f, 8.0f, knobs.celOverride);
        addSlider("k.tiltOverride", "Tilt-shift DOF", 0.0f, 1.0f, knobs.tiltOverride);
        addSlider("k.bloomMul", "Bloom intensity", 0.0f, 3.0f, knobs.bloomMul);
        addSlider("k.bloomThresholdMul", "Bloom threshold", 0.4f, 1.6f, knobs.bloomThresholdMul);
        addSlider("k.godrayMul", "Godrays", 0.0f, 3.0f, knobs.godrayMul);
        addSlider("k.vignetteMul", "Vignette", 0.0f, 2.0f, knobs.vignetteMul);

        cursor += 4;
        addLabel("QUICK TOGGLES");
        int tw = (contentW - 8 - 2 * gap) / 3;
        int ty = cursor;
        addToggle("t.split", "Split screen", state.splitX() >= 0f, contentX + 4, ty, tw, 21);
        addToggle("t.peek", "Vanilla peek", state.vanillaPeek(), contentX + 4 + (tw + gap), ty, tw, 21);
        addToggle("t.hud", "Telemetry HUD", knobs.showHud, contentX + 4 + 2 * (tw + gap), ty, tw, 21);
        cursor += 27;

        int bw2 = (contentW - 8 - 3 * gap) / 4;
        int ry = cursor;
        addButton("b.pin", "Pin A (left)", contentX + 4, ry, bw2, 21, false);
        addButton("b.reset", "Reset knobs", contentX + 4 + (bw2 + gap), ry, bw2, 21, false);
        addButton("b.save", "Save config", contentX + 4 + 2 * (bw2 + gap), ry, bw2, 21, false);
        addButton("b.reload", "Reload atlas", contentX + 4 + 3 * (bw2 + gap), ry, bw2, 21, true);
        cursor += 28;
    }

    private void buildBench() {
        FrameBenchRecorder bench = BloodstreamForge.benchRecorder();
        FrameBenchRecorder.BenchResult last = BloodstreamForge.lastBenchResult();
        int gap = 4;

        int bw = (contentW - 8 - 2 * gap) / 3;
        int by = cursor;
        boolean recording = bench != null && bench.isRecording();
        addButton("bench.start", "Start bench (240f)", contentX + 4, by, bw, 22, !recording);
        addButton("bench.stop", "Stop", contentX + 4 + (bw + gap), by, bw, 22, false);
        addButton("bench.save", "Save JSON", contentX + 4 + 2 * (bw + gap), by, bw, 22, false);
        cursor += 28;

        addLabel("LIVE FRAME PACING");
        if (bench != null) {
            addLabel(String.format(Locale.ROOT, "Live %.1f fps   avg %.2f ms   p95 %.2f ms",
                    bench.liveFps(), bench.liveAvgMs(), bench.liveP95Ms()));
            if (bench.isRecording() || bench.isDone()) {
                int req = Math.max(1, bench.requestedFrames());
                int done = bench.sampleCount();
                addLabel(String.format(Locale.ROOT, "%s  %d / %d samples  (warmup %d / %d)",
                        bench.isDone() ? "Done" : "Recording", done, req, bench.warmupCount(), bench.warmupFrames()));
                El bar = new El();
                bar.kind = KIND_BAR;
                bar.x = contentX + 6;
                bar.y = cursor + 1;
                bar.w = contentW - 12;
                bar.h = 4;
                bar.val = Math.max(0f, Math.min(1f, (done + bench.warmupCount()) / (float) Math.max(1, req + bench.warmupFrames())));
                cursor += 8;
                add(bar);
            } else {
                addLabel("Idle  -  Start bench records 240 frames after 60 warmup frames.");
                cursor += 4;
            }
        } else {
            addLabel("Bench recorder unavailable.");
        }

        cursor += 6;
        addLabel("LAST RESULT");
        if (last != null) {
            addLabel(String.format(Locale.ROOT, "avg %.1f fps   median %.1f   p1-low %.1f fps",
                    last.avgFps, last.medianFps, last.p1LowFps));
            addLabel(String.format(Locale.ROOT, "avg %.2f ms   p95 %.2f   p99 %.2f   max %.2f ms",
                    last.avgMs, last.p95Ms, last.p99Ms, last.maxMs));
            addLabel(String.format(Locale.ROOT, "samples %d   swap %.2f ms   eval %.1f us   %s",
                    last.sampleCount, last.swapMs, last.evalUs, last.nativeActive ? "NATIVE" : "CPU"));
            El saved = new El();
            saved.kind = KIND_LABEL;
            saved.label = "JSON: " + BloodstreamForge.benchOutLabel();
            saved.x = contentX + 6;
            saved.y = cursor;
            saved.w = contentW - 12;
            saved.h = 15;
            cursor += 15;
            add(saved);
        } else {
            addLabel("No benchmark recorded yet. Click Start bench and keep the drawer open or closed.");
        }
        cursor += 4;
    }

    // ------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float partialTick) {
        if (state == null) state = BloodState.get();
        knobs = state.knobs();
        hoverX = mouseX;
        hoverY = mouseY;
        geometry();
        rebuild();
        Minecraft mc = this.minecraft != null ? this.minecraft : Minecraft.getInstance();

        // Subtle scrim keeps the world visible while the floating drawer stays legible.
        gg.fillGradient(0, 0, width, height / 2, 0x55000000, 0x22000000);
        gg.fillGradient(0, height / 2, width, height, 0x22000000, 0x55000000);

        // Shadow + rounded glass panel.
        BloodstreamHud.rounded(gg, panelX + 3, panelY + 5, panelW, panelH, 0x66000000);
        BloodstreamHud.rounded(gg, panelX, panelY, panelW, panelH, C_BG);
        gg.fillGradient(panelX + 4, panelY + 2, panelX + panelW - 4, panelY + 30, 0x14FFFFFF, 0x00FFFFFF);
        BloodstreamHud.roundedOutline(gg, panelX, panelY, panelW, panelH, C_BORDER);
        gg.fillGradient(panelX + 12, panelY + 1, panelX + panelW - 12, panelY + 3, 0xCCE2263A, 0x00E2263A);

        // Header logo mark.
        int logoX = panelX + 14;
        int logoY = panelY + 10;
        BloodstreamHud.rounded(gg, logoX, logoY, 21, 21, C_ACCENT);
        gg.drawCenteredString(mc.font, "B", logoX + 11, logoY + 6, 0xFFFFFFFF);
        gg.drawString(mc.font, "BLOODSTREAM", logoX + 28, panelY + 10, C_TEXT, true);
        gg.drawString(mc.font, "Standalone GL 4.1 Core  -  zero Iris required", logoX + 28, panelY + 21, C_MUTED, false);

        boolean active = BloodstreamPipeline.shouldRender(state);
        PackEntry cur = state.getActiveEntry();
        String packName = cur != null && cur.name != null ? cur.name : "Vanilla";
        String profileName = BloodKnobs.PROFILE_NAMES[clampIndex(state.profile(), BloodKnobs.PROFILE_NAMES.length)];
        String right = (active ? packName : "Vanilla pass-through") + "  |  " + (active ? profileName : "Off");
        right = mc.font.plainSubstrByWidth(right, panelW / 2 - 20);
        int rw = mc.font.width(right);
        int chipW = rw + 14;
        int chipX = panelX + panelW - 14 - chipW;
        BloodstreamHud.rounded(gg, chipX, panelY + 10, chipW, 16, active ? C_ACCENT_SOFT : 0x1AFFFFFF);
        gg.drawString(mc.font, right, chipX + 7, panelY + 14, active ? C_ACCENT_TEXT : C_MUTED, false);
        String hint = "ESC";
        int hw = mc.font.width(hint);
        gg.drawString(mc.font, hint, panelX + panelW - 14 - hw, panelY + 29, C_DIM, false);

        // Header/content divider.
        gg.fill(panelX + 12, panelY + 57, panelX + panelW - 12, panelY + 58, C_HAIRLINE);

        // Elements clipped to content region.
        gg.enableScissor(contentX, contentY, contentX + contentW, contentY + contentH);
        for (int i = 0; i < els.size(); i++) {
            El e = els.get(i);
            if (e.kind == KIND_TAB) continue;
            renderContentEl(gg, mc, e);
        }
        gg.disableScissor();

        // Header tabs drawn on top of divider.
        for (int i = 0; i < els.size(); i++) {
            El e = els.get(i);
            if (e.kind == KIND_TAB) renderTab(gg, mc, e);
        }

        // Scrollbar.
        if (maxScroll[tab] > 0) {
            int trackX = panelX + panelW - 6;
            int trackY = contentY + 2;
            int trackH = contentH - 4;
            BloodstreamHud.rounded(gg, trackX, trackY, 2, trackH, 0x1AFFFFFF);
            float visible = contentH / (float) (contentH + maxScroll[tab]);
            int thumbH = Math.max(14, Math.round(trackH * visible));
            int thumbY = trackY + Math.round((trackH - thumbH) * (scroll[tab] / (float) Math.max(1, maxScroll[tab])));
            BloodstreamHud.rounded(gg, trackX, thumbY, 2, thumbH, C_ACCENT);
        }

        // Footer status + key hints.
        int footY = panelY + panelH - 16;
        gg.fill(panelX + 12, footY - 4, panelX + panelW - 12, footY - 3, C_HAIRLINE);
        String status = state.statusMsg() == null ? "" : state.statusMsg();
        status = mc.font.plainSubstrByWidth(status, panelW - 150);
        gg.drawString(mc.font, status, panelX + 14, footY, C_MUTED, false);
        String keys = "B close  N next  V peek  [ ] profile  R reload";
        int kw = mc.font.width(keys);
        gg.drawString(mc.font, keys, panelX + panelW - 14 - kw, footY, C_DIM, false);
    }

    private boolean hovered(El e) {
        return hoverX >= e.x && hoverX < e.x + e.w && hoverY >= e.y && hoverY < e.y + e.h;
    }

    private void renderTab(GuiGraphics gg, Minecraft mc, El e) {
        boolean hov = hovered(e);
        if (e.active) {
            BloodstreamHud.rounded(gg, e.x, e.y, e.w, e.h, C_ACCENT_SOFT);
            gg.fill(e.x + 8, e.y + e.h - 2, e.x + e.w - 8, e.y + e.h, C_ACCENT);
        } else if (hov) {
            BloodstreamHud.rounded(gg, e.x, e.y, e.w, e.h, 0x14FFFFFF);
        }
        int col = e.active ? C_ACCENT_TEXT : (hov ? C_TEXT : C_MUTED);
        int tw = mc.font.width(e.label);
        gg.drawString(mc.font, e.label, e.x + (e.w - tw) / 2, e.y + 5, col, false);
    }

    private void renderContentEl(GuiGraphics gg, Minecraft mc, El e) {
        boolean hov = hovered(e);
        switch (e.kind) {
            case KIND_LABEL -> {
                gg.drawString(mc.font, e.label, e.x, e.y + 3, C_MUTED, false);
            }
            case KIND_BAR -> {
                BloodstreamHud.rounded(gg, e.x, e.y, e.w, e.h, 0x26FFFFFF);
                int fw = Math.max(1, Math.round(e.w * Math.max(0f, Math.min(1f, e.val))));
                BloodstreamHud.rounded(gg, e.x, e.y, fw, e.h, C_ACCENT);
            }
            case KIND_BUTTON -> {
                int bg = e.active ? C_ACCENT_SOFT : (hov ? 0x26FFFFFF : 0x12FFFFFF);
                BloodstreamHud.rounded(gg, e.x, e.y, e.w, e.h, bg);
                if (e.active) BloodstreamHud.roundedOutline(gg, e.x, e.y, e.w, e.h, 0x66E2263A);
                int tw = mc.font.width(e.label);
                int col = e.active ? C_ACCENT_TEXT : (hov ? C_TEXT : 0xFFDAD2DA);
                gg.drawString(mc.font, e.label, e.x + (e.w - tw) / 2, e.y + (e.h - 8) / 2, col, false);
            }
            case KIND_TOGGLE -> {
                int bg = e.on ? C_ACCENT_SOFT : (hov ? 0x1FFFFFFF : 0x12FFFFFF);
                BloodstreamHud.rounded(gg, e.x, e.y, e.w, e.h, bg);
                gg.drawString(mc.font, e.label, e.x + 6, e.y + (e.h - 8) / 2, e.on ? C_TEXT : C_MUTED, false);
                int dx = e.x + e.w - 13;
                int dy = e.y + (e.h - 7) / 2;
                BloodstreamHud.rounded(gg, dx, dy, 7, 7, e.on ? C_ACCENT : 0x44FFFFFF);
            }
            case KIND_CYCLE -> {
                int bg = hov ? 0x26FFFFFF : 0x12FFFFFF;
                BloodstreamHud.rounded(gg, e.x, e.y, e.w, e.h, bg);
                int value = e.label.indexOf(':');
                String head = value >= 0 ? e.label : e.label;
                gg.drawString(mc.font, head, e.x + 8, e.y + (e.h - 8) / 2, C_TEXT, false);
                // Value text lives in extra lookup: label already contains full text when id cycle.
                String full = cycleText(e.id);
                String val = full;
                if (full.startsWith(e.label)) val = full.substring(e.label.length()).trim();
                if (val.startsWith(":")) val = val.substring(1).trim();
                int vw = mc.font.width(val);
                gg.drawString(mc.font, val, e.x + e.w - 8 - vw, e.y + (e.h - 8) / 2, C_ACCENT_TEXT, false);
            }
            case KIND_SLIDER -> renderSlider(gg, mc, e, hov);
            case KIND_PACK -> renderPack(gg, mc, e, hov);
            default -> {
            }
        }
    }

    private String cycleText(String id) {
        return switch (id) {
            case "c.tonemap" -> "Tonemap override: " + BloodKnobs.TONEMAP_NAMES[clampIndex(knobs.tonemapOverride, BloodKnobs.TONEMAP_NAMES.length)];
            case "c.cloud" -> "Cloud style override: " + BloodKnobs.CLOUD_NAMES[clampIndex(knobs.cloudStyleOverride, BloodKnobs.CLOUD_NAMES.length)];
            case "c.transition" -> "Transition mode: " + BloodKnobs.TRANSITION_NAMES[clampIndex(knobs.transitionMode, BloodKnobs.TRANSITION_NAMES.length)];
            case "c.rim" -> "Rim colour: " + BloodKnobs.RIM_NAMES[clampIndex(knobs.rimColor, BloodKnobs.RIM_NAMES.length)];
            default -> "";
        };
    }

    private void renderSlider(GuiGraphics gg, Minecraft mc, El e, boolean hov) {
        boolean dragging = e.id.equals(dragId);
        gg.drawString(mc.font, e.label, e.x + 4, e.y + 1, hov || dragging ? C_TEXT : 0xFFCFC6CF, false);
        float v = getSlider(e.id);
        String vt = formatValue(e.id, v);
        int vw = mc.font.width(vt);
        gg.drawString(mc.font, vt, e.x + e.w - 4 - vw, e.y + 1, dragging ? C_ACCENT_TEXT : C_MUTED, false);
        int trackX = e.x + 4;
        int trackY = e.y + 15;
        int trackW = e.w - 8;
        int trackH = 4;
        BloodstreamHud.rounded(gg, trackX, trackY, trackW, trackH, 0x2AFFFFFF);
        float t = e.max > e.min ? Math.max(0f, Math.min(1f, (v - e.min) / (e.max - e.min))) : 0f;
        int fillW = Math.max(2, Math.round(trackW * t));
        BloodstreamHud.rounded(gg, trackX, trackY, fillW, trackH, dragging ? C_ACCENT : 0xCCE2263A);
        int knobX = trackX + Math.round((trackW - 4) * t);
        BloodstreamHud.rounded(gg, knobX, trackY - 2, 4, trackH + 4, dragging || hov ? 0xFFFFFFFF : 0xFFE8DDE2);
    }

    private void renderPack(GuiGraphics gg, Minecraft mc, El e, boolean hov) {
        boolean active = e.on;
        int bg = active ? C_ACCENT_SOFT : (e.active ? 0x3340B8FF : (hov ? 0x1EFFFFFF : 0x0EFFFFFF));
        BloodstreamHud.rounded(gg, e.x, e.y, e.w, e.h, bg);
        if (active) {
            BloodstreamHud.roundedOutline(gg, e.x, e.y, e.w, e.h, 0x66E2263A);
            BloodstreamHud.rounded(gg, e.x + 2, e.y + 5, 2, e.h - 10, C_ACCENT);
        } else if (e.active) {
            BloodstreamHud.roundedOutline(gg, e.x, e.y, e.w, e.h, 0x6640B8FF);
            BloodstreamHud.rounded(gg, e.x + 2, e.y + 5, 2, e.h - 10, 0xFF40B8FF);
        }
        String rank = String.format(Locale.ROOT, "%02d", e.extra);
        gg.drawString(mc.font, rank, e.x + 9, e.y + 6, active ? C_ACCENT_TEXT : C_DIM, false);
        String name = mc.font.plainSubstrByWidth(e.label, e.w - 84);
        gg.drawString(mc.font, name, e.x + 27, e.y + 5, active ? C_TEXT : 0xFFDAD2DA, active);
        PackEntry pe = state.getEntry(e.extra);
        String sub = pe == null ? "" : (pe.tagline != null && !pe.tagline.isBlank() ? pe.tagline : (pe.id == null ? "" : pe.id));
        if (pe != null && pe.isVanilla) sub = "Raw Minecraft passthrough";
        sub = mc.font.plainSubstrByWidth(sub, e.w - 100);
        gg.drawString(mc.font, sub, e.x + 27, e.y + 17, C_MUTED, false);
        String badge = active ? "ACTIVE" : (e.active ? "SPLIT A" : (e.extra == 0 ? "RAW" : (pe != null && pe.id != null ? pe.category : "")));
        if (badge == null) badge = "";
        badge = badge.toUpperCase(Locale.ROOT);
        int bw = mc.font.width(badge);
        int bcol = active ? C_ACCENT_TEXT : (e.active ? 0xFF6CC9FF : C_DIM);
        gg.drawString(mc.font, badge, e.x + e.w - 8 - bw, e.y + 11, bcol, false);
    }

    // ------------------------------------------------------------------
    // Input
    // ------------------------------------------------------------------

    private El hit(double mx, double my) {
        for (int i = els.size() - 1; i >= 0; i--) {
            El e = els.get(i);
            if (e.kind == KIND_LABEL || e.kind == KIND_BAR) continue;
            if (mx < e.x || mx >= e.x + e.w || my < e.y || my >= e.y + e.h) continue;
            if (e.kind != KIND_TAB) {
                if (mx < contentX || mx >= contentX + contentW || my < contentY || my >= contentY + contentH) continue;
            }
            return e;
        }
        return null;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (button != 0) return super.mouseClicked(mx, my, button);
        El e = hit(mx, my);
        if (e == null) {
            boolean insidePanel = mx >= panelX && mx < panelX + panelW && my >= panelY && my < panelY + panelH;
            return insidePanel;
        }
        switch (e.kind) {
            case KIND_TAB -> {
                tab = e.extra;
                dragId = null;
                rebuild();
            }
            case KIND_SLIDER -> {
                dragId = e.id;
                updateSliderFromMouse(e, mx);
            }
            case KIND_TOGGLE -> {
                applyToggle(e.id);
                rebuild();
            }
            case KIND_PACK -> {
                state.selectPack(e.extra, hasShiftDown());
                rebuild();
            }
            default -> {
                onAction(e.id);
                rebuild();
            }
        }
        return true;
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (dragId != null) {
            for (int i = 0; i < els.size(); i++) {
                El e = els.get(i);
                if (e.kind == KIND_SLIDER && dragId.equals(e.id)) {
                    updateSliderFromMouse(e, mx);
                    break;
                }
            }
            return true;
        }
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        if (dragId != null) {
            dragId = null;
            return true;
        }
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double scrollX, double scrollY) {
        if (mx >= contentX && mx < contentX + contentW && my >= contentY && my < contentY + contentH) {
            int next = scroll[tab] - (int) Math.round(scrollY * 24.0);
            scroll[tab] = Math.max(0, Math.min(maxScroll[tab], next));
            rebuild();
            return true;
        }
        return super.mouseScrolled(mx, my, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE || keyCode == InputConstants.KEY_B) {
            onClose();
            return true;
        }
        if (keyCode >= GLFW.GLFW_KEY_1 && keyCode <= GLFW.GLFW_KEY_4) {
            tab = keyCode - GLFW.GLFW_KEY_1;
            dragId = null;
            rebuild();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private void updateSliderFromMouse(El e, double mx) {
        int trackX = e.x + 4;
        int trackW = e.w - 8;
        float t = (float) ((mx - trackX) / Math.max(1, trackW));
        t = Math.max(0f, Math.min(1f, t));
        float v = e.min + t * (e.max - e.min);
        setSlider(e.id, v);
        e.val = getSlider(e.id);
    }

    // ------------------------------------------------------------------
    // Actions: sliders, toggles, buttons, cycles
    // ------------------------------------------------------------------

    private static int clampIndex(int v, int len) {
        return Math.max(0, Math.min(len - 1, v));
    }

    private static String formatValue(String id, float v) {
        if (id.equals("k.waveRadius")) return String.format(Locale.ROOT, "%.0f", v);
        if (id.equals("k.celOverride")) return v < 0.05f ? "Off" : String.format(Locale.ROOT, "%.1f", v);
        return String.format(Locale.ROOT, "%.2f", v);
    }

    private float getSlider(String id) {
        return switch (id) {
            case "k.exposureMul" -> knobs.exposureMul;
            case "k.contrastMul" -> knobs.contrastMul;
            case "k.saturationMul" -> knobs.saturationMul;
            case "k.vibranceMul" -> knobs.vibranceMul;
            case "k.sunIntensityMul" -> knobs.sunIntensityMul;
            case "k.moonIntensityMul" -> knobs.moonIntensityMul;
            case "k.ambientBoostMul" -> knobs.ambientBoostMul;
            case "k.shadowStrengthMul" -> knobs.shadowStrengthMul;
            case "k.torchWarmth" -> knobs.torchWarmth;
            case "k.emissiveGlowMul" -> knobs.emissiveGlowMul;
            case "k.temperature" -> knobs.temperature;
            case "k.fogMul" -> knobs.fogMul;
            case "k.fogStartAdd" -> knobs.fogStartAdd;
            case "k.cloudCoverageMul" -> knobs.cloudCoverageMul;
            case "k.waterClarityMul" -> knobs.waterClarityMul;
            case "k.waterReflectMul" -> knobs.waterReflectMul;
            case "k.waterWaveAmpMul" -> knobs.waterWaveAmpMul;
            case "k.foliageWaveAmpMul" -> knobs.foliageWaveAmpMul;
            case "k.auroraIntensityMul" -> knobs.auroraIntensityMul;
            case "k.starBrightnessMul" -> knobs.starBrightnessMul;
            case "k.transitionDuration" -> knobs.transitionDuration;
            case "k.waveRadius" -> knobs.waveRadius;
            case "k.rimGlow" -> knobs.rimGlow;
            case "k.chromaticRipple" -> knobs.chromaticRipple;
            case "k.celOverride" -> knobs.celOverride;
            case "k.tiltOverride" -> knobs.tiltOverride;
            case "k.bloomMul" -> knobs.bloomMul;
            case "k.bloomThresholdMul" -> knobs.bloomThresholdMul;
            case "k.godrayMul" -> knobs.godrayMul;
            case "k.vignetteMul" -> knobs.vignetteMul;
            default -> 0f;
        };
    }

    private void setSlider(String id, float v) {
        float c = Math.max(0f, Math.min(1f, v));
        switch (id) {
            case "k.exposureMul" -> knobs.exposureMul = v;
            case "k.contrastMul" -> knobs.contrastMul = v;
            case "k.saturationMul" -> knobs.saturationMul = v;
            case "k.vibranceMul" -> knobs.vibranceMul = v;
            case "k.sunIntensityMul" -> knobs.sunIntensityMul = v;
            case "k.moonIntensityMul" -> knobs.moonIntensityMul = v;
            case "k.ambientBoostMul" -> knobs.ambientBoostMul = v;
            case "k.shadowStrengthMul" -> knobs.shadowStrengthMul = v;
            case "k.torchWarmth" -> knobs.torchWarmth = v;
            case "k.emissiveGlowMul" -> knobs.emissiveGlowMul = v;
            case "k.temperature" -> knobs.temperature = v;
            case "k.fogMul" -> knobs.fogMul = v;
            case "k.fogStartAdd" -> knobs.fogStartAdd = v;
            case "k.cloudCoverageMul" -> knobs.cloudCoverageMul = v;
            case "k.waterClarityMul" -> knobs.waterClarityMul = v;
            case "k.waterReflectMul" -> knobs.waterReflectMul = v;
            case "k.waterWaveAmpMul" -> knobs.waterWaveAmpMul = v;
            case "k.foliageWaveAmpMul" -> knobs.foliageWaveAmpMul = v;
            case "k.auroraIntensityMul" -> knobs.auroraIntensityMul = v;
            case "k.starBrightnessMul" -> knobs.starBrightnessMul = v;
            case "k.transitionDuration" -> knobs.transitionDuration = c;
            case "k.waveRadius" -> knobs.waveRadius = v;
            case "k.rimGlow" -> knobs.rimGlow = c;
            case "k.chromaticRipple" -> knobs.chromaticRipple = c;
            case "k.celOverride" -> knobs.celOverride = c;
            case "k.tiltOverride" -> knobs.tiltOverride = c;
            case "k.bloomMul" -> knobs.bloomMul = v;
            case "k.bloomThresholdMul" -> knobs.bloomThresholdMul = v;
            case "k.godrayMul" -> knobs.godrayMul = v;
            case "k.vignetteMul" -> knobs.vignetteMul = v;
            default -> {
            }
        }
    }

    private void applyToggle(String id) {
        switch (id) {
            case "t.split" -> state.toggleSplitScreen();
            case "t.peek" -> state.setVanillaPeek(!state.vanillaPeek());
            case "t.hud" -> knobs.showHud = !knobs.showHud;
            default -> {
            }
        }
    }

    private void onAction(String id) {
        if (id.startsWith("profile:")) {
            try {
                state.setProfile(Integer.parseInt(id.substring(8)));
            } catch (NumberFormatException ignored) {
                // ignore
            }
            return;
        }
        switch (id) {
            case "c.tonemap" -> knobs.tonemapOverride = (knobs.tonemapOverride + 1) % BloodKnobs.TONEMAP_NAMES.length;
            case "c.cloud" -> knobs.cloudStyleOverride = (knobs.cloudStyleOverride + 1) % BloodKnobs.CLOUD_NAMES.length;
            case "c.transition" -> knobs.transitionMode = (knobs.transitionMode + 1) % BloodKnobs.TRANSITION_NAMES.length;
            case "c.rim" -> knobs.rimColor = (knobs.rimColor + 1) % BloodKnobs.RIM_NAMES.length;
            case "b.pin" -> state.pinSplitA();
            case "b.reset" -> {
                knobs.reset();
                state.snapTransition();
                state.setStatus("Knobs reset to defaults");
            }
            case "b.save" -> {
                boolean ok = state.saveConfig();
                state.setStatus(ok ? "Config saved" : "Config save failed");
            }
            case "b.reload" -> {
                BloodstreamForge.reloadRuntime();
                state.setStatus("Atlas + textures reloaded");
            }
            case "bench.start" -> {
                FrameBenchRecorder bench = BloodstreamForge.benchRecorder();
                if (bench != null) {
                    PackEntry pe = state.getActiveEntry();
                    String lbl = "forge-" + (pe != null && pe.id != null ? pe.id : "pack");
                    bench.start(lbl, 60, 240);
                    BloodstreamForge.clearLastBenchResult();
                    state.setStatus("Benchmark started: 240 frames after 60 warmup");
                }
            }
            case "bench.stop" -> {
                FrameBenchRecorder bench = BloodstreamForge.benchRecorder();
                if (bench != null) {
                    if (bench.isRecording() && bench.sampleCount() > 0) {
                        BloodstreamForge.finishBenchNow();
                        state.setStatus("Benchmark stopped early");
                    } else {
                        bench.reset();
                        state.setStatus("Benchmark reset");
                    }
                }
            }
            case "bench.save" -> state.setStatus(BloodstreamForge.saveBenchJson());
            default -> {
            }
        }
    }
}
