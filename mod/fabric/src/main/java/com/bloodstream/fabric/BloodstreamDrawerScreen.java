package com.bloodstream.fabric;

import com.bloodstream.core.BloodKnobs;
import com.bloodstream.core.BloodState;
import com.bloodstream.core.FrameBenchRecorder;
import com.bloodstream.core.PackEntry;
import net.minecraft.client.Minecraft;
import static com.bloodstream.fabric.BloodstreamFabricClient.LIVE;
import static com.bloodstream.fabric.BloodstreamFabricClient.BENCH;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Sleek, unpaused, floating Bloodstream drawer:
 * Packs (instant 0 ms swap + hover preview) / Knobs (35+ live knobs) /
 * FX (5 profiles, 6 transitions, split-screen, rim, toggles) / Bench (live + 300-frame run).
 */
public final class BloodstreamDrawerScreen extends Screen {
    private static final int PANEL_BG = 0xF210131C;
    private static final int PANEL_ALT = 0xFF151A24;
    private static final int PANEL_HI = 0xFF1B2230;
    private static final int BORDER = 0xFF283042;
    private static final int ACCENT = 0xFFFF3B4E;
    private static final int ACCENT_SOFT = 0xFF4A1620;
    private static final int TEXT = 0xFFF3F5F8;
    private static final int MUTED = 0xFF8B95A7;
    private static final int TRACK = 0xFF202634;
    private static final int GOOD = 0xFF4ADE80;
    private static final int WARN = 0xFFFBBF24;

    private static final String[] TABS = {"Packs", "Knobs", "FX", "Bench"};
    private static final int TAB_PACKS = 0, TAB_KNOBS = 1, TAB_FX = 2, TAB_BENCH = 3;
    private static final int ROW_H = 22;
    private static final int PACK_ROW_H = 24;
    private static final int LABEL_W = 158;

    private final BloodState state;
    private int tab = TAB_PACKS;
    private int packsScroll = 0;
    private int knobsScroll = 0;
    private int packsContentH = 0;
    private int knobsContentH = 0;
    private int hoveredPack = -1;
    private int dragKnob = -1;
    private int dragX1 = 0, dragX2 = 1;
    private int glWidthX1 = 0;
    private String toast = "";
    private long toastUntilMs = 0L;
    private FrameBenchRecorder.BenchResult benchResult;
    private String glRenderer;
    private boolean glQueried;

    // Layout cached per render pass.
    private int px, py, pw, ph, cx, cy, cw, ch;
    private int mouseX, mouseY;

    private final List<Clickable> clicks = new ArrayList<>();
    private final List<SliderHit> sliderHits = new ArrayList<>();

    public BloodstreamDrawerScreen() {
        super(Component.literal("Bloodstream"));
        this.state = BloodstreamFabricClient.state();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // =========================================================================
    // Knob + cycle registry (35 live knobs)
    // =========================================================================

    private static final class Knob {
        final String label;
        final int group; // 0 lighting, 1 world, 2 post/fx
        final float min, max, def;
        final String[] options;
        final Function<BloodKnobs, Float> get;
        final BiConsumer<BloodKnobs, Float> set;
        final boolean integerDisplay;

        Knob(String label, int group, float min, float max, float def, String[] options,
             Function<BloodKnobs, Float> get, BiConsumer<BloodKnobs, Float> set, boolean integerDisplay) {
            this.label = label;
            this.group = group;
            this.min = min;
            this.max = max;
            this.def = def;
            this.options = options;
            this.get = get;
            this.set = set;
            this.integerDisplay = integerDisplay;
        }

        boolean isCycle() {
            return options != null;
        }

        String display(float v) {
            if (isCycle()) {
                int i = Math.max(0, Math.min(options.length - 1, Math.round(v)));
                return options[i];
            }
            if (integerDisplay) return String.format(Locale.ROOT, "%.0f", v);
            return String.format(Locale.ROOT, "%.2f", v);
        }
    }

    private static final List<Knob> KNOBS = new ArrayList<>();

    private static void addSlider(String label, int group, float min, float max,
                                  Function<BloodKnobs, Float> get, BiConsumer<BloodKnobs, Float> set) {
        KNOBS.add(new Knob(label, group, min, max, 0f, null, get, set, false));
    }

    private static void addIntSlider(String label, int group, float min, float max,
                                     Function<BloodKnobs, Float> get, BiConsumer<BloodKnobs, Float> set) {
        KNOBS.add(new Knob(label, group, min, max, 0f, null, get, set, true));
    }

    private static void addCycle(String label, int group, String[] options,
                                 Function<BloodKnobs, Float> get, BiConsumer<BloodKnobs, Float> set) {
        KNOBS.add(new Knob(label, group, 0, options.length - 1, 0f, options, get, set, true));
    }

    static {
        // ---- Lighting (0) ----
        addSlider("Exposure", 0, 0f, 2.5f, k -> k.exposureMul, (k, v) -> k.exposureMul = v);
        addSlider("Contrast", 0, 0f, 2.5f, k -> k.contrastMul, (k, v) -> k.contrastMul = v);
        addSlider("Saturation", 0, 0f, 2.5f, k -> k.saturationMul, (k, v) -> k.saturationMul = v);
        addSlider("Vibrance", 0, 0f, 2.5f, k -> k.vibranceMul, (k, v) -> k.vibranceMul = v);
        addSlider("Sun Intensity", 0, 0f, 3f, k -> k.sunIntensityMul, (k, v) -> k.sunIntensityMul = v);
        addSlider("Moon Intensity", 0, 0f, 3f, k -> k.moonIntensityMul, (k, v) -> k.moonIntensityMul = v);
        addSlider("Ambient Boost", 0, 0f, 3f, k -> k.ambientBoostMul, (k, v) -> k.ambientBoostMul = v);
        addSlider("Shadow Strength", 0, 0f, 2f, k -> k.shadowStrengthMul, (k, v) -> k.shadowStrengthMul = v);
        addSlider("Torch Warmth", 0, 0f, 1f, k -> k.torchWarmth, (k, v) -> k.torchWarmth = v);
        addSlider("Emissive Glow", 0, 0f, 3f, k -> k.emissiveGlowMul, (k, v) -> k.emissiveGlowMul = v);
        addSlider("Temperature", 0, -1f, 1f, k -> k.temperature, (k, v) -> k.temperature = v);
        addCycle("Tonemap", 0, BloodKnobs.TONEMAP_NAMES, k -> (float) k.tonemapOverride, (k, v) -> k.tonemapOverride = Math.round(v));

        // ---- World (1) ----
        addSlider("Fog Density", 1, 0f, 3f, k -> k.fogMul, (k, v) -> k.fogMul = v);
        addSlider("Fog Start", 1, -0.3f, 1f, k -> k.fogStartAdd, (k, v) -> k.fogStartAdd = v);
        addSlider("Cloud Coverage", 1, 0f, 2f, k -> k.cloudCoverageMul, (k, v) -> k.cloudCoverageMul = v);
        addCycle("Cloud Style", 1, BloodKnobs.CLOUD_NAMES, k -> (float) k.cloudStyleOverride, (k, v) -> k.cloudStyleOverride = Math.round(v));
        addSlider("Water Clarity", 1, 0f, 2f, k -> k.waterClarityMul, (k, v) -> k.waterClarityMul = v);
        addSlider("Water Reflect", 1, 0f, 2f, k -> k.waterReflectMul, (k, v) -> k.waterReflectMul = v);
        addSlider("Water Wave Amp", 1, 0f, 2f, k -> k.waterWaveAmpMul, (k, v) -> k.waterWaveAmpMul = v);
        addSlider("Foliage Wave", 1, 0f, 2f, k -> k.foliageWaveAmpMul, (k, v) -> k.foliageWaveAmpMul = v);
        addSlider("Aurora Intensity", 1, 0f, 3f, k -> k.auroraIntensityMul, (k, v) -> k.auroraIntensityMul = v);
        addSlider("Star Brightness", 1, 0f, 3f, k -> k.starBrightnessMul, (k, v) -> k.starBrightnessMul = v);

        // ---- Post / FX (2) ----
        addSlider("Bloom Amount", 2, 0f, 3f, k -> k.bloomMul, (k, v) -> k.bloomMul = v);
        addSlider("Bloom Threshold", 2, 0f, 2f, k -> k.bloomThresholdMul, (k, v) -> k.bloomThresholdMul = v);
        addSlider("Godrays", 2, 0f, 3f, k -> k.godrayMul, (k, v) -> k.godrayMul = v);
        addSlider("Vignette", 2, 0f, 3f, k -> k.vignetteMul, (k, v) -> k.vignetteMul = v);
        addSlider("Chromatic Ripple", 2, 0f, 1f, k -> k.chromaticRipple, (k, v) -> k.chromaticRipple = v);
        addIntSlider("Wave Radius (blocks)", 2, 60f, 500f, k -> k.waveRadius, (k, v) -> k.waveRadius = v);
        addSlider("Rim Glow", 2, 0f, 2f, k -> k.rimGlow, (k, v) -> k.rimGlow = v);
        addSlider("Transition Time (s)", 2, 0.05f, 1.5f, k -> k.transitionDuration, (k, v) -> k.transitionDuration = v);
        addSlider("Cel Bands (override)", 2, 0f, 8f, k -> k.celOverride, (k, v) -> k.celOverride = v);
        addSlider("Tilt Shift (override)", 2, 0f, 1f, k -> k.tiltOverride, (k, v) -> k.tiltOverride = v);
        addSlider("Time Tint", 2, -1f, 1f, k -> k.timeTint, (k, v) -> k.timeTint = v);
        addCycle("Rim Color", 2, BloodKnobs.RIM_NAMES, k -> (float) k.rimColor, (k, v) -> k.rimColor = Math.round(v));
        addCycle("Transition Mode", 2, BloodKnobs.TRANSITION_NAMES, k -> (float) k.transitionMode, (k, v) -> k.transitionMode = Math.round(v));
    }

    private static final int KNOB_SPLIT_X = KNOBS.size();
    static {
        addSlider("Split Position", 2, 0f, 1f, k -> k.splitX, (k, v) -> k.splitX = v);
    }

    private record Clickable(int x1, int y1, int x2, int y2, Runnable action) {
        boolean hit(double mx, double my) {
            return mx >= x1 && mx < x2 && my >= y1 && my < y2;
        }
    }

    private record SliderHit(int knobIndex, int x1, int x2, int y1, int y2) {
        boolean hit(double mx, double my) {
            return mx >= x1 - 4 && mx <= x2 + 4 && my >= y1 && my < y2;
        }
    }

    // =========================================================================
    // Rendering
    // =========================================================================

    @Override
    public void render(GuiGraphics g, int mx, int my, float partialTick) {
        this.mouseX = mx;
        this.mouseY = my;
        clicks.clear();
        sliderHits.clear();
        hoveredPack = -1;

        // Floating backdrop: light veil, world stays fully visible behind the drawer.
        g.fill(0, 0, this.width, this.height, 0x4A05070C);

        pw = Math.min(620, this.width - 32);
        ph = Math.min(420, this.height - 32);
        px = (this.width - pw) / 2;
        py = (this.height - ph) / 2;
        cx = px + 14;
        cy = py + 84;
        cw = pw - 28;
        ch = ph - 84 - 26;

        // Panel chrome
        g.fill(px + 4, py + 4, px + pw - 4, py + ph - 4, 0xB0000000);
        g.fill(px + 2, py, px + pw - 2, py + ph, PANEL_BG);
        g.fill(px, py + 2, px + pw, py + ph - 2, PANEL_BG);
        g.fill(px + 2, py, px + pw - 2, py + 1, BORDER);
        g.fill(px + 2, py + ph - 1, px + pw - 2, py + ph, BORDER);
        g.fill(px, py + 2, px + 1, py + ph - 2, BORDER);
        g.fill(px + pw - 1, py + 2, px + pw, py + ph - 2, BORDER);
        g.fill(px + 2, py + 2, px + 4, py + ph - 2, ACCENT);

        drawHeader(g);
        drawTabs(g);
        switch (tab) {
            case TAB_PACKS -> drawPacks(g);
            case TAB_KNOBS -> drawKnobs(g);
            case TAB_FX -> drawFx(g);
            case TAB_BENCH -> drawBench(g);
        }
        drawFooter(g);
    }

    private void drawHeader(GuiGraphics g) {
        int hx = px + 16;
        int hy = py + 12;
        // Faux-bold wordmark + crimson dot.
        txt(g, "BLOOD", hx, hy, TEXT);
        txt(g, "BLOOD", hx + 1, hy, TEXT);
        int bw = this.font.width("BLOOD");
        txt(g, "STREAM", hx + bw + 3, hy, ACCENT);
        txt(g, "STREAM", hx + bw + 4, hy, ACCENT);
        txt(g, "Standalone GL 4.1 pipeline  -  zero Iris", hx, hy + 12, MUTED);

        BloodState s = state;
        PackEntry e = s.getActiveEntry();
        String pack = e == null ? "Vanilla" : e.name;
        String profile = BloodKnobs.PROFILE_NAMES[Math.max(0, Math.min(4, s.profile()))];
        String right = fit(pack, 190) + "  |  " + profile;
        txt(g, right, px + pw - 16 - this.font.width(right), hy + 2, TEXT);
        String sub = String.format(Locale.ROOT, "swap %.2f ms  |  eval %.0f us  |  %s",
                s.lastSwapMs(), s.lastEvalUs(), s.nativeActive() ? "NATIVE" : "CPU");
        txt(g, sub, px + pw - 16 - this.font.width(sub), hy + 14, MUTED);
        g.fill(px + 14, py + 44, px + pw - 14, py + 45, BORDER);
    }

    private void drawTabs(GuiGraphics g) {
        int tabY = py + 52;
        int tabW = (pw - 28) / TABS.length;
        for (int i = 0; i < TABS.length; i++) {
            int tx1 = px + 14 + i * tabW;
            int tx2 = tx1 + tabW - 4;
            boolean active = i == tab;
            boolean hover = mouseX >= tx1 && mouseX < tx2 && mouseY >= tabY && mouseY < tabY + 24;
            int bg = active ? PANEL_HI : (hover ? PANEL_ALT : PANEL_BG);
            g.fill(tx1, tabY, tx2, tabY + 24, bg);
            if (active) g.fill(tx1, tabY + 22, tx2, tabY + 24, ACCENT);
            txt(g, TABS[i], tx1 + (tabW - 4 - this.font.width(TABS[i])) / 2, tabY + 8, active ? TEXT : (hover ? TEXT : MUTED));
            final int tabIdx = i;
            clicks.add(new Clickable(tx1, tabY, tx2, tabY + 24, () -> tab = tabIdx));
        }
    }

    private void drawFooter(GuiGraphics g) {
        int fy = py + ph - 18;
        String hint = "B / ESC close   Click: instant 0 ms apply   Drag: live knobs   Scroll: lists";
        txt(g, hint, px + 16, fy, MUTED);
        if (!toast.isEmpty() && System.currentTimeMillis() < toastUntilMs) {
            int tw = this.font.width(toast);
            txt(g, toast, px + pw - 16 - tw, fy, GOOD);
        }
    }

    private void drawPacks(GuiGraphics g) {
        PackEntry[] packs = state.packsSnapshot();
        int listW = (int) (cw * 0.56);
        int contentH = packs.length * PACK_ROW_H;
        packsContentH = contentH;
        packsScroll = clampInt(packsScroll, 0, Math.max(0, contentH - ch));

        // List panel
        g.fill(cx, cy, cx + listW, cy + ch, PANEL_ALT);
        for (int i = 0; i < packs.length; i++) {
            PackEntry e = packs[i];
            if (e == null) continue;
            int rowY = cy + i * PACK_ROW_H - packsScroll;
            if (rowY + PACK_ROW_H <= cy || rowY >= cy + ch) continue;
            boolean hover = mouseX >= cx && mouseX < cx + listW && mouseY >= rowY && mouseY < rowY + PACK_ROW_H
                    && mouseY >= cy && mouseY < cy + ch;
            boolean active = i == state.activePackIndex();
            if (hover) hoveredPack = i;
            if (active) g.fill(cx, rowY, cx + 3, rowY + PACK_ROW_H, ACCENT);
            if (hover && !active) g.fill(cx, rowY, cx + listW, rowY + PACK_ROW_H, PANEL_HI);
            int textColor = active ? TEXT : (e.isVanilla ? MUTED : 0xFFD5DBE6);
            String num = String.format(Locale.ROOT, "%02d", i);
            txt(g, num, cx + 8, rowY + 8, active ? ACCENT : MUTED);
            txt(g, fit(e.name, listW - 76), cx + 28, rowY + 8, textColor);
            if (i == 0 && !active) txt(g, "OFF", cx + listW - 28, rowY + 8, MUTED);
            else if (active) txt(g, "ON", cx + listW - 22, rowY + 8, GOOD);
            final int slot = i;
            clicks.add(new Clickable(cx, rowY, cx + listW, rowY + PACK_ROW_H, () -> applyPack(slot)));
        }
        // Scrollbar
        if (contentH > ch) {
            int barH = Math.max(18, ch * ch / contentH);
            int barY = cy + (int) ((long) packsScroll * (ch - barH) / Math.max(1, contentH - ch));
            g.fill(cx + listW - 3, cy, cx + listW, cy + ch, TRACK);
            g.fill(cx + listW - 3, barY, cx + listW, barY + barH, ACCENT);
        }

        // Hover preview card (right side)
        int pvx = cx + listW + 10;
        int pvw = cw - listW - 10;
        g.fill(pvx, cy, pvx + pvw, cy + ch, PANEL_ALT);
        int idx = hoveredPack >= 0 ? hoveredPack : state.activePackIndex();
        PackEntry e = packs[Math.max(0, Math.min(packs.length - 1, idx))];
        if (e == null) return;
        int y = cy + 10;
        txt(g, "PREVIEW", pvx + 10, y, ACCENT);
        y += 14;
        txt(g, fit(e.name, pvw - 20), pvx + 10, y, TEXT);
        y += 12;
        txt(g, "id: " + fit(e.id, pvw - 40), pvx + 10, y, MUTED);
        y += 12;
        txt(g, "by " + fit(e.inspiredBy == null || e.inspiredBy.isBlank() ? "-" : e.inspiredBy, pvw - 44), pvx + 10, y, MUTED);
        y += 12;
        txt(g, "cat: " + fit(e.category == null ? "-" : e.category, pvw - 46), pvx + 10, y, MUTED);
        y += 12;
        txt(g, "size: " + (e.sourceBytes / 1024) + " KB", pvx + 10, y, MUTED);
        y += 16;
        // Tagline (up to 3 wrapped lines, naive word-wrap)
        String tag = e.tagline == null ? "" : e.tagline;
        for (String line : wrap(tag, pvw - 20, 3)) {
            txt(g, line, pvx + 10, y, 0xFFB9C2D0);
            y += 10;
        }
        y += 8;
        // Palette swatches from pack palette (34 colours, sample 12)
        txt(g, "PALETTE", pvx + 10, y, ACCENT);
        y += 12;
        int sw = Math.max(10, (pvw - 20) / 12);
        for (int c = 0; c < 12; c++) {
            int ci = c * 34 / 12;
            int p = ci * 3;
            int r = (int) (clamp01(e.palette[p]) * 255);
            int gg = (int) (clamp01(e.palette[p + 1]) * 255);
            int b = (int) (clamp01(e.palette[p + 2]) * 255);
            int col = 0xFF000000 | (r << 16) | (gg << 8) | b;
            int sx = pvx + 10 + c * sw;
            g.fill(sx, y, sx + sw - 2, y + 10, col);
        }
        y += 20;
        txt(g, "OPTICS", pvx + 10, y, ACCENT);
        y += 12;
        txt(g, String.format(Locale.ROOT, "sun %.2f  moon %.2f  exposure %.2f",
                e.optic(PackEntry.OPT_SUN_INTENSITY), e.optic(PackEntry.OPT_MOON_INTENSITY), e.optic(PackEntry.OPT_EXPOSURE)),
                pvx + 10, y, 0xFFB9C2D0);
        y += 10;
        txt(g, String.format(Locale.ROOT, "fog %.2f  stars %.2f  aurora %.2f",
                e.optic(PackEntry.OPT_FOG_DENSITY), e.optic(PackEntry.OPT_STAR_INTENSITY), e.optic(PackEntry.OPT_AURORA_INTENSITY)),
                pvx + 10, y, 0xFFB9C2D0);
        y += 10;
        String cs = PackEntry.CLOUD_STYLE_OPTIC_NAMES[Math.max(0, Math.min(4, e.cloudStyleValue()))];
        String tm = PackEntry.TONEMAP_OPTIC_NAMES[Math.max(0, Math.min(5, e.tonemapValue()))];
        txt(g, "clouds " + cs + "  tonemap " + tm, pvx + 10, y, 0xFFB9C2D0);
        y += 16;
        if (hoveredPack >= 0 && hoveredPack != state.activePackIndex()) {
            txt(g, "Click to swap instantly (0 ms)", pvx + 10, cy + ch - 16, WARN);
        } else if (hoveredPack == state.activePackIndex()) {
            txt(g, "Active pack", pvx + 10, cy + ch - 16, GOOD);
        } else {
            txt(g, "Hover a pack to preview", pvx + 10, cy + ch - 16, MUTED);
        }
    }

    private void applyPack(int slot) {
        long t0 = System.nanoTime();
        state.selectPack(slot, true);
        PackEntry e = state.getActiveEntry();
        setToast("Applied " + e.name + " in " + String.format(Locale.ROOT, "%.2f", (System.nanoTime() - t0) / 1_000_000.0) + " ms (0 reload)");
    }

    private void drawKnobs(GuiGraphics g) {
        BloodKnobs k = state.knobs();
        int contentH = 0;
        for (int i = 0; i < KNOBS.size(); i++) {
            Knob kn = KNOBS.get(i);
            if (i == 0 || KNOBS.get(i - 1).group != kn.group) contentH += 16;
            contentH += ROW_H;
        }
        knobsContentH = contentH;
        knobsScroll = clampInt(knobsScroll, 0, Math.max(0, contentH - ch));
        g.fill(cx, cy, cx + cw, cy + ch, PANEL_ALT);

        int y = cy - knobsScroll;
        for (int i = 0; i < KNOBS.size(); i++) {
            Knob kn = KNOBS.get(i);
            if (i == 0 || KNOBS.get(i - 1).group != kn.group) {
                if (y + 12 > cy && y < cy + ch) {
                    String title = kn.group == 0 ? "LIGHTING" : (kn.group == 1 ? "WORLD" : "POST / FX");
                    txt(g, title, cx + 10, y + 3, ACCENT);
                }
                y += 16;
            }
            if (y + ROW_H > cy && y < cy + ch) {
                if (kn.isCycle()) {
                    drawCycleRow(g, i, kn, cx + 10, y, cw - 20);
                } else {
                    drawSliderRow(g, i, kn, cx + 10, y, cw - 20);
                }
            }
            y += ROW_H;
        }
        if (contentH > ch) {
            int barH = Math.max(18, ch * ch / contentH);
            int barY = cy + (int) ((long) knobsScroll * (ch - barH) / Math.max(1, contentH - ch));
            g.fill(cx + cw - 3, cy, cx + cw, cy + ch, TRACK);
            g.fill(cx + cw - 3, barY, cx + cw, barY + barH, ACCENT);
        }
        txt(g, KNOBS.size() + " live knobs  -  every change is instant, zero shader reload", cx + 12, cy + ch - 14, MUTED);
    }

    private void drawSliderRow(GuiGraphics g, int knobIdx, Knob kn, int x, int y, int w) {
        BloodKnobs bk = state.knobs();
        float v = kn.get.apply(bk);
        txt(g, fit(kn.label, LABEL_W - 6), x, y + 6, (mouseY >= y && mouseY < y + ROW_H && mouseX >= x && mouseX < x + w) ? TEXT : 0xFFD5DBE6);
        int tx = x + LABEL_W;
        int tw = w - LABEL_W - 56;
        int ty = y + 8;
        g.fill(tx, ty, tx + tw, ty + 6, TRACK);
        float t = clamp01((v - kn.min) / Math.max(1e-6f, kn.max - kn.min));
        int fillW = Math.round(tw * t);
        g.fill(tx, ty, tx + fillW, ty + 6, ACCENT);
        int hx = tx + Math.max(0, Math.min(tw - 3, fillW - 1));
        g.fill(hx, ty - 2, hx + 3, ty + 8, 0xFFFFFFFF);
        txt(g, kn.display(v), x + w - 50, y + 6, MUTED);
        sliderHits.add(new SliderHit(knobIdx, tx, tx + tw, y, y + ROW_H));
    }

    private void drawCycleRow(GuiGraphics g, int knobIdx, Knob kn, int x, int y, int w) {
        BloodKnobs bk = state.knobs();
        float v = kn.get.apply(bk);
        txt(g, fit(kn.label, LABEL_W - 6), x, y + 6, 0xFFD5DBE6);
        int bx = x + LABEL_W;
        int bw = Math.min(w - LABEL_W, 200);
        boolean hover = mouseX >= bx && mouseX < bx + bw && mouseY >= y + 1 && mouseY < y + ROW_H - 1;
        g.fill(bx, y + 2, bx + bw, y + ROW_H - 2, hover ? PANEL_HI : TRACK);
        String val = "<  " + kn.display(v) + "  >";
        txt(g, val, bx + (bw - this.font.width(val)) / 2, y + 6, TEXT);
        final int idx = knobIdx;
        clicks.add(new Clickable(bx, y + 2, bx + bw, y + ROW_H - 2, () -> cycleKnob(idx)));
    }

    private void cycleKnob(int knobIdx) {
        Knob kn = KNOBS.get(knobIdx);
        BloodKnobs bk = state.knobs();
        float v = kn.get.apply(bk);
        int n = kn.options.length;
        int next = (Math.round(v) + 1) % n;
        kn.set.accept(bk, (float) next);
        if (kn.label.equals("Transition Mode")) {
            state.triggerTransition(next);
        }
        setToast(kn.label + ": " + kn.options[next]);
    }

    private void drawFx(GuiGraphics g) {
        BloodKnobs k = state.knobs();
        g.fill(cx, cy, cx + cw, cy + ch, PANEL_ALT);
        int x = cx + 12;
        int w = cw - 24;
        int y = cy + 10;

        txt(g, "PROFILES", x, y, ACCENT);
        y += 14;
        int gap = 5;
        int bw = (w - gap * 4) / 5;
        for (int i = 0; i < BloodKnobs.PROFILE_NAMES.length; i++) {
            final int p = i;
            drawButton(g, BloodKnobs.PROFILE_NAMES[i], x + i * (bw + gap), y, x + i * (bw + gap) + bw, y + 22,
                    state.profile() == i, () -> {
                        state.setProfile(p);
                        setToast("Profile: " + BloodKnobs.PROFILE_NAMES[p]);
                    });
        }
        y += 30;
        txt(g, "TRANSITIONS (6)  -  click to preview", x, y, ACCENT);
        y += 14;
        int tw = (w - gap * 5) / 6;
        for (int i = 0; i < BloodKnobs.TRANSITION_NAMES.length; i++) {
            final int m = i;
            drawButton(g, BloodKnobs.TRANSITION_NAMES[i], x + i * (tw + gap), y, x + i * (tw + gap) + tw, y + 20,
                    k.transitionMode == i, () -> {
                        k.transitionMode = m;
                        state.triggerTransition(m);
                        setToast("Transition: " + BloodKnobs.TRANSITION_NAMES[m]);
                    });
        }
        y += 30;
        txt(g, "SPLIT-SCREEN", x, y, ACCENT);
        y += 14;
        int bw2 = 122;
        drawButton(g, state.splitScreen() ? "Split: ON" : "Split: OFF", x, y, x + bw2, y + 20,
                state.splitScreen(), () -> {
                    boolean on = state.toggleSplitScreen();
                    setToast("Split-screen " + (on ? "ON" : "OFF"));
                });
        drawButton(g, "Pin A = current", x + bw2 + 6, y, x + bw2 * 2 + 6, y + 20, false, () -> {
            int slot = state.pinSplitA();
            state.setSplitX(k.splitX);
            setToast("Pinned slot " + slot + " as compare A");
        });
        drawButton(g, "Vanilla peek: " + (state.vanillaPeek() ? "ON" : "OFF"), x + bw2 * 2 + 24, y, x + bw2 * 3 + 24, y + 20,
                state.vanillaPeek(), () -> {
                    state.setVanillaPeek(!state.vanillaPeek());
                    setToast("Vanilla peek " + (state.vanillaPeek() ? "ON" : "OFF"));
                });
        drawButton(g, "HUD: " + (k.showHud ? "ON" : "OFF"), x + bw2 * 3 + 30, y, x + bw2 * 4 + 30, y + 20,
                k.showHud, () -> k.showHud = !k.showHud);
        y += 26;
        drawSliderRow(g, KNOB_SPLIT_X, KNOBS.get(KNOB_SPLIT_X), x, y, w);
        y += ROW_H;
        txt(g, "RIM & TIMING", x, y, ACCENT);
        y += 14;
        drawCycleRow(g, findKnob("Rim Color"), KNOBS.get(findKnob("Rim Color")), x, y, w);
        y += ROW_H;
        drawSliderRow(g, findKnob("Rim Glow"), KNOBS.get(findKnob("Rim Glow")), x, y, w);
        y += ROW_H;
        drawSliderRow(g, findKnob("Transition Time (s)"), KNOBS.get(findKnob("Transition Time (s)")), x, y, w);
        y += ROW_H + 6;

        drawButton(g, "Reset knobs", x, y, x + 108, y + 20, false, () -> {
            state.knobs().reset();
            state.setSplitX(k.splitX);
            setToast("All knobs reset");
        });
        drawButton(g, "Save config", x + 114, y, x + 222, y + 20, false, () -> {
            boolean ok = state.saveConfig();
            setToast(ok ? "Config saved" : "Save failed");
        });
        drawButton(g, "Replay transition", x + 228, y, x + 356, y + 20, false, () -> {
            state.triggerTransition(k.transitionMode);
            setToast("Replaying " + BloodKnobs.TRANSITION_NAMES[Math.max(0, Math.min(5, k.transitionMode))]);
        });
        txt(g, String.format(Locale.ROOT, "profile %d/4  trans %.0f%%  splitX %.2f  rim %s",
                state.profile(), state.transitionProgress() * 100f, state.splitX(),
                BloodKnobs.RIM_NAMES[Math.max(0, Math.min(BloodKnobs.RIM_NAMES.length - 1, k.rimColor))]),
                x, cy + ch - 16, MUTED);
    }

    private static int findKnob(String label) {
        for (int i = 0; i < KNOBS.size(); i++) {
            if (KNOBS.get(i).label.equals(label)) return i;
        }
        return 0;
    }

    private void drawBench(GuiGraphics g) {
        g.fill(cx, cy, cx + cw, cy + ch, PANEL_ALT);
        if (BENCH.isDone() && benchResult == null) {
            try {
                benchResult = BENCH.finish();
            } catch (Throwable ignored) {
                benchResult = null;
            }
        }
        if (!glQueried) {
            glQueried = true;
            try {
                glRenderer = GL11.glGetString(GL11.GL_RENDERER) + "  |  " + GL11.glGetString(GL11.GL_VERSION);
            } catch (Throwable t) {
                glRenderer = "OpenGL 4.1 Core";
            }
        }
        int x = cx + 14;
        int y = cy + 12;
        double fps = LIVE.liveFps();
        double avg = LIVE.liveAvgMs();
        double p95 = LIVE.liveP95Ms();

        txt(g, "LIVE PERFORMANCE", x, y, ACCENT);
        y += 16;
        String big = String.format(Locale.ROOT, "%.0f", fps);
        txt(g, big, x, y, fps >= 50 ? GOOD : (fps >= 30 ? WARN : ACCENT));
        txt(g, big, x + 1, y, fps >= 50 ? GOOD : (fps >= 30 ? WARN : ACCENT));
        int bw = this.font.width(big);
        txt(g, "FPS", x + bw + 8, y + 8, MUTED);
        txt(g, String.format(Locale.ROOT, "avg %.2f ms   p95 %.2f ms", avg, p95), x + bw + 48, y + 4, TEXT);

        int bx = cx + cw / 2 + 10;
        txt(g, "PIPELINE", bx, cy + 12, ACCENT);
        int by = cy + 28;
        PackEntry e = state.getActiveEntry();
        txt(g, "Pack: " + (e == null ? "-" : fit(e.name, cw / 2 - 70)), bx, by, TEXT);
        by += 11;
        txt(g, "Profile: " + BloodKnobs.PROFILE_NAMES[Math.max(0, Math.min(4, state.profile()))]
                + "   Transition: " + String.format(Locale.ROOT, "%.0f%%", state.transitionProgress() * 100f), bx, by, TEXT);
        by += 11;
        txt(g, String.format(Locale.ROOT, "Swap: %.2f ms   Eval: %.0f us   %s",
                state.lastSwapMs(), state.lastEvalUs(), state.nativeActive() ? "NATIVE bridge" : "CPU evaluator"), bx, by, TEXT);
        by += 11;
        txt(g, "Pipeline: " + (BloodstreamFabricClient.pipeline() != null && BloodstreamFabricClient.pipeline().isBroken()
                ? "ERROR" : (state.profile() == 0 ? "Flash 1-pass" : "HDR 3-pass")) + "   Slot bypass: " + (!state.vanillaPeek() && state.activePackIndex() == 0 && state.transitionProgress() >= 0.999f && !state.splitScreen() ? "ACTIVE" : "off"), bx, by, TEXT);
        by += 11;
        txt(g, fit("GL: " + (glRenderer == null ? "-" : glRenderer), cw / 2 - 20), bx, by, MUTED);

        y += 24;
        g.fill(x, y, x + cw - 28, y + 1, BORDER);
        y += 10;
        txt(g, "300-FRAME BENCHMARK", x, y, ACCENT);
        y += 14;
        drawButton(g, "Run 300-frame bench", x, y, x + 150, y + 22, BENCH.isRecording(), () -> {
            benchResult = null;
            BENCH.start("bloodstream-fabric", 30, 300);
            setToast("Benchmark running: 30 warmup + 300 samples");
        });
        drawButton(g, "Reset", x + 156, y, x + 216, y + 22, false, () -> {
            BENCH.reset();
            LIVE.reset();
            benchResult = null;
            setToast("Benchmark reset");
        });
        drawButton(g, "Save JSON", x + 222, y, x + 312, y + 22, false, () -> {
            boolean ok = false;
            try {
                FrameBenchRecorder.BenchResult r = benchResult != null ? benchResult : LIVE.finish();
                java.nio.file.Path out = BloodstreamFabricClient.configPath().resolveSibling("bloodstream-bench.json");
                ok = FrameBenchRecorder.writeJson(out, r);
                if (ok) setToast("Saved " + out.getFileName());
            } catch (Throwable ignored) {
                ok = false;
            }
            if (!ok) setToast("No bench result yet");
        });
        y += 30;

        if (BENCH.isRecording()) {
            int total = 30 + 300;
            int done = BENCH.warmupCount() + BENCH.sampleCount();
            float frac = clamp01((float) done / total);
            g.fill(x, y, x + cw - 28, y + 10, TRACK);
            g.fill(x, y, x + (int) ((cw - 28) * frac), y + 10, ACCENT);
            txt(g, String.format(Locale.ROOT, "%d / %d frames", done, total), x + 4, y + 16, MUTED);
            y += 32;
        } else if (benchResult != null) {
            FrameBenchRecorder.BenchResult r = benchResult;
            txt(g, String.format(Locale.ROOT, "Avg %.1f fps   Median %.1f fps   1%% low %.1f fps", r.avgFps, r.medianFps, r.p1LowFps), x, y, GOOD);
            y += 12;
            txt(g, String.format(Locale.ROOT, "avg %.2f ms  p50 %.2f  p95 %.2f  p99 %.2f  min %.2f  max %.2f",
                    r.avgMs, r.p50Ms, r.p95Ms, r.p99Ms, r.minMs, r.maxMs), x, y, TEXT);
            y += 12;
            txt(g, String.format(Locale.ROOT, "samples %d  (warmup %d)   swap %.2f ms   eval %.0f us   mem %.0f MB   cpu %.0f%%",
                    r.sampleCount, r.warmupFrames, r.swapMs, r.evalUs, r.usedMemMb, r.processCpuPct), x, y, MUTED);
            y += 16;
        } else {
            txt(g, "No benchmark run yet. Live FPS is measured every rendered frame.", x, y, MUTED);
            y += 16;
        }

        txt(g, "Swap cost is measured around selectPack/triggerTransition (0 shader reloads, 0 ms floor).", x, cy + ch - 16, MUTED);
    }

    private void drawButton(GuiGraphics g, String label, int x1, int y1, int x2, int y2, boolean active, Runnable action) {
        boolean hover = mouseX >= x1 && mouseX < x2 && mouseY >= y1 && mouseY < y2;
        int bg = active ? ACCENT_SOFT : (hover ? PANEL_HI : TRACK);
        g.fill(x1, y1, x2, y2, bg);
        if (active) {
            g.fill(x1, y2 - 2, x2, y2, ACCENT);
        } else if (hover) {
            g.fill(x1, y1, x1 + 1, y2, ACCENT);
        }
        String t = fit(label, x2 - x1 - 8);
        int color = active ? TEXT : (hover ? TEXT : 0xFFD5DBE6);
        txt(g, t, x1 + (x2 - x1 - this.font.width(t)) / 2, y1 + (y2 - y1 - 8) / 2, color);
        clicks.add(new Clickable(x1, y1, x2, y2, action));
    }

    // =========================================================================
    // Input
    // =========================================================================

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (button != 0) return super.mouseClicked(mx, my, button);
        for (int i = clicks.size() - 1; i >= 0; i--) {
            Clickable c = clicks.get(i);
            if (c.hit(mx, my)) {
                c.action.run();
                return true;
            }
        }
        for (SliderHit h : sliderHits) {
            if (h.hit(mx, my)) {
                dragKnob = h.knobIndex;
                dragX1 = h.x1;
                dragX2 = h.x2;
                applySliderFromMouse(dragKnob, mx, dragX1, dragX2);
                return true;
            }
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dragX, double dragY) {
        if (dragKnob >= 0 && button == 0) {
            applySliderFromMouse(dragKnob, mx, dragX1, dragX2);
            return true;
        }
        return super.mouseDragged(mx, my, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        if (button == 0) dragKnob = -1;
        return super.mouseReleased(mx, my, button);
    }

    private void applySliderFromMouse(int knobIdx, double mx, int x1, int x2) {
        if (knobIdx < 0 || knobIdx >= KNOBS.size()) return;
        Knob kn = KNOBS.get(knobIdx);
        float t = clamp01((float) ((mx - x1) / Math.max(1, x2 - x1)));
        float v = kn.min + t * (kn.max - kn.min);
        if (kn.label.startsWith("Cel Bands")) {
            v = Math.round(v * 2f) / 2f;
        }
        kn.set.accept(state.knobs(), v);
        if (knobIdx == KNOB_SPLIT_X) {
            state.setSplitX(v);
        }
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double scrollX, double scrollY) {
        if (mx >= cx && mx < cx + cw && my >= cy && my < cy + ch) {
            int delta = (int) Math.round(-scrollY * 26);
            if (tab == TAB_PACKS) {
                packsScroll = clampInt(packsScroll + delta, 0, Math.max(0, packsContentH - ch));
            } else if (tab == TAB_KNOBS) {
                knobsScroll = clampInt(knobsScroll + delta, 0, Math.max(0, knobsContentH - ch));
            }
            return true;
        }
        return super.mouseScrolled(mx, my, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_B || keyCode == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_TAB) {
            tab = (tab + 1) % TABS.length;
            return true;
        }
        if (keyCode >= GLFW.GLFW_KEY_1 && keyCode <= GLFW.GLFW_KEY_4) {
            tab = keyCode - GLFW.GLFW_KEY_1;
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    // =========================================================================
    // Small helpers
    // =========================================================================

    private void txt(GuiGraphics g, String s, int x, int y, int color) {
        g.drawString(this.font, s, x, y, color, false);
    }

    private void setToast(String msg) {
        this.toast = msg == null ? "" : msg;
        this.toastUntilMs = System.currentTimeMillis() + 2600L;
    }

    private String fit(String s, int maxW) {
        if (s == null) return "";
        if (this.font.width(s) <= maxW) return s;
        int n = s.length();
        while (n > 1 && this.font.width(s.substring(0, n) + "...") > maxW) n--;
        return s.substring(0, n) + "...";
    }

    private List<String> wrap(String s, int maxW, int maxLines) {
        List<String> out = new ArrayList<>();
        if (s == null || s.isBlank()) return out;
        String[] words = s.trim().split(" ");
        StringBuilder line = new StringBuilder();
        for (String w : words) {
            String tryLine = line.length() == 0 ? w : line + " " + w;
            if (this.font.width(tryLine) <= maxW) {
                line.setLength(0);
                line.append(tryLine);
            } else {
                if (line.length() > 0) out.add(line.toString());
                line.setLength(0);
                line.append(w);
                if (out.size() >= maxLines) break;
            }
        }
        if (out.size() < maxLines && line.length() > 0) out.add(line.toString());
        if (out.size() == maxLines) {
            int lastIdx = maxLines - 1;
            String last = out.get(lastIdx);
            if (this.font.width(last) > maxW - 8) out.set(lastIdx, fit(last, maxW));
        }
        return out;
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : (Float.isFinite(v) ? v : 0f));
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : Math.min(v, hi);
    }
}
