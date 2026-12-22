package com.bloodstream.client;

import com.bloodstream.core.BloodKnobs;
import com.bloodstream.core.BloodState;
import com.bloodstream.core.FrameBenchRecorder;
import com.bloodstream.core.PackEntry;
import com.bloodstream.neoforge.BloodstreamNeoForge;
import com.bloodstream.v2.BloodstreamProfiler;
import com.bloodstream.v2.BloodstreamV2State;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Sleek, unpaused, translucent floating 'B' drawer.
 * Right-anchored 308px glass panel with 4 tabs: Packs / Knobs / FX / Bench.
 * The live 3D world keeps animating behind it (renderBackground is a no-op and isPauseScreen()=false).
 */
public final class BloodstreamDrawerScreen extends Screen {
    private static final int PANEL_W = 308;
    private static final int BG_COLOR = 0xEA161616;
    private static final int ACCENT = 0xFFFAFAFA;
    private static final int TXT = 0xFFFAFAFA;
    private static final int TXT_DIM = 0xFFAEAEAE;
    private static final int TXT_MUTE = 0xFF808080;
    private static final int PILL_BG = 0xFF242424;
    private static final int PILL_ON = 0xFF2E2E2E;
    private static final String[] TAB_NAMES = {"Packs", "Knobs", "FX", "Bench"};
    private static final String[] DEMO_CURSOR_BITMAP = {
            "#..........",
            "##.........",
            "#W#........",
            "#WW#.......",
            "#WWW#......",
            "#WWWW#.....",
            "#WWWWW#....",
            "#WWWWWW#...",
            "#WWWWWWW#..",
            "#WWWWWWWW#.",
            "#WWWWWW####",
            "#WWW#WW#...",
            "#WW#.#WW#..",
            "#W#..#WW#..",
            "##....#WW#.",
            "#......##.."
    };

    public static volatile boolean demoCursorActive = false;
    public static volatile float demoMx = 0f;
    public static volatile float demoMy = 0f;
    public static volatile boolean demoPressed = false;
    public static volatile float demoClickRipple = 0f; // 0..1 expanding fade

    public static void setDemoCursor(boolean active, float x, float y, boolean pressed, float ripple) {
        demoMx = x;
        demoMy = y;
        demoPressed = pressed;
        demoClickRipple = ripple;
        demoCursorActive = active;
    }

    public static void clearDemoCursor() {
        demoCursorActive = false;
        demoPressed = false;
        demoClickRipple = 0f;
    }

    private static final class Hot {
        int x, y, w, h;
        int kind; // 0 button, 1 slider
        float min, max;
        Consumer<Float> setter;
        Runnable click;
        boolean contains(int mx, int my) {
            return mx >= x && my >= y && mx < x + w && my < y + h;
        }
    }

    private final List<Hot> hots = new ArrayList<>();
    private final Map<String, float[]> targetRects = new HashMap<>();
    private Hot dragHot = null;

    private int tab = 0;
    private final float[] scroll = new float[4];
    private String search = "";
    private boolean hoverPreview = true;
    private int lastHoverRank = -1;

    private int px, py, pw, ph;
    private int contentTop, contentBottom;
    private int navIndex = -1; // keyboard nav optional

    public BloodstreamDrawerScreen() {
        super(Component.literal("Bloodstream"));
    }

    public void openTab(int t) {
        this.tab = Math.max(0, Math.min(3, t));
    }

    public int currentTab() { return tab; }

    public void setHoverPreview(boolean on) { this.hoverPreview = on; }

    public void setScroll(int tabIdx, float val) {
        if (tabIdx >= 0 && tabIdx < 4) this.scroll[tabIdx] = Math.max(0f, val);
    }

    public float[] findTargetCenter(String kind, String key, int index) {
        if (kind == null) return null;
        String mapKey = switch (kind) {
            case "tab" -> "tab:" + index;
            case "pack" -> "pack:" + index;
            case "off" -> "off";
            case "profile" -> "profile:" + index;
            case "fx" -> "fx:" + index;
            case "fxTest" -> "fxTest";
            case "splitToggle" -> "splitToggle";
            case "slider" -> key == null ? null : "slider:" + key;
            default -> null;
        };
        if (mapKey == null) return null;
        float[] r = targetRects.get(mapKey);
        return r == null ? null : new float[]{r[0] + r[2] * 0.5f, r[1] + r[3] * 0.5f};
    }

    public float[] findSliderRect(String label) {
        if (label == null) return null;
        float[] r = targetRects.get("slider:" + label);
        return r == null ? null : new float[]{r[0], r[1], r[2], r[3]};
    }

    public int panelX() { return px; }
    public int panelWidth() { return pw; }
    public int screenWidth() { return this.width; }
    public int screenHeight() { return this.height; }

    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    protected void init() {
        super.init();
        BloodstreamProfiler.get().setDrawerOpen(true);
    }

    @Override
    public void removed() {
        BloodstreamProfiler.get().setDrawerOpen(false);
        if (!com.bloodstream.neoforge.BloodstreamBenchDriver.isEnabled() && BloodState.get().isInitialized()) {
            BloodState.get().saveConfig();
        }
        super.removed();
    }

    @Override
    public void renderBackground(GuiGraphics gui, int mouseX, int mouseY, float partialTick) {
        // Intentionally empty: keep the live 3D world sharp and animating behind the glass panel.
    }

    @Override
    protected void renderBlurredBackground(float partialTick) {
        // Intentionally empty: no menu blur.
    }

    // ------------------------------------------------------------------
    // Input
    // ------------------------------------------------------------------

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (button != 0) return super.mouseClicked(mx, my, button);
        for (int i = hots.size() - 1; i >= 0; i--) {
            Hot h = hots.get(i);
            if (h.contains((int) mx, (int) my)) {
                if (h.kind == 1 && h.setter != null) {
                    dragHot = h;
                    applySlider(h, mx);
                } else if (h.click != null) {
                    h.click.run();
                }
                return true;
            }
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (dragHot != null && button == 0) {
            applySlider(dragHot, mx);
            return true;
        }
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        if (button == 0) dragHot = null;
        return super.mouseReleased(mx, my, button);
    }

    private static void applySlider(Hot h, double mx) {
        float frac = (float) ((mx - h.x) / Math.max(1, h.w));
        frac = Math.max(0f, Math.min(1f, frac));
        float v = h.min + frac * (h.max - h.min);
        h.setter.accept(v);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double scrollX, double scrollY) {
        if (mx >= px && mx <= px + pw && my >= contentTop && my <= contentBottom) {
            scroll[tab] = Math.max(0f, scroll[tab] - (float) scrollY * 18f);
            return true;
        }
        return super.mouseScrolled(mx, my, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE || keyCode == GLFW.GLFW_KEY_B) {
            onClose();
            return true;
        }
        if (tab == 0 && keyCode == GLFW.GLFW_KEY_BACKSPACE) {
            if (!search.isEmpty()) search = search.substring(0, search.length() - 1);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_TAB) {
            tab = (tab + 1) % 4;
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char c, int modifiers) {
        if (tab == 0 && c >= 32 && c < 127) {
            if (search.length() < 24) search += c;
            return true;
        }
        return super.charTyped(c, modifiers);
    }

    // ------------------------------------------------------------------
    // Drawing helpers
    // ------------------------------------------------------------------

    private void text(GuiGraphics g, String s, int x, int y, int color) {
        g.drawString(this.font, s, x, y, color, false);
    }

    private void textShadow(GuiGraphics g, String s, int x, int y, int color) {
        g.drawString(this.font, s, x, y, color, true);
    }

    private String fit(String s, int maxW) {
        if (s == null) return "";
        if (font.width(s) <= maxW) return s;
        String t = s;
        while (t.length() > 1 && font.width(t + "..") > maxW) t = t.substring(0, t.length() - 1);
        return t + "..";
    }

    private void addButton(int x, int y, int w, int h, Runnable action) {
        Hot hot = new Hot();
        hot.x = x; hot.y = y; hot.w = w; hot.h = h; hot.kind = 0; hot.click = action;
        hots.add(hot);
    }

    private void addSlider(int x, int y, int w, int h, float min, float max, Consumer<Float> setter) {
        Hot hot = new Hot();
        hot.x = x; hot.y = y; hot.w = w; hot.h = h; hot.kind = 1; hot.min = min; hot.max = max; hot.setter = setter;
        hots.add(hot);
    }

    private void drawButton(GuiGraphics g, String label, int x, int y, int w, int h, boolean active, int mx, int my, Runnable action) {
        boolean hover = mx >= x && my >= y && mx < x + w && my < y + h;
        int bg = active ? PILL_ON : (hover ? 0xAA252C3D : PILL_BG);
        g.fill(x, y, x + w, y + h, bg);
        if (active) g.fill(x, y + h - 1, x + w, y + h, 0xFFAEAEAE);
        int tw = font.width(label);
        text(g, label, x + (w - tw) / 2, y + (h - 9) / 2 + 1, active ? 0xFFFFFFFF : (hover ? TXT : TXT_DIM));
        addButton(x, y, w, h, action);
    }

    private void drawPill(GuiGraphics g, String label, int x, int y, int w, int h, boolean active, int mx, int my, Runnable action) {
        boolean hover = mx >= x && my >= y && mx < x + w && my < y + h;
        g.fill(x, y, x + w, y + h, active ? PILL_ON : (hover ? 0xAA252C3D : PILL_BG));
        int tw = font.width(label);
        text(g, fit(label, w - 4), x + Math.max(1, (w - tw) / 2), y + (h - 9) / 2 + 1, active ? 0xFFFFFFFF : TXT_DIM);
        addButton(x, y, w, h, action);
    }

    private void drawSliderRow(GuiGraphics g, String label, float value, float min, float max, int x, int y, int w, int mx, int my, String fmt, Consumer<Float> setter) {
        String valStr = String.format(Locale.ROOT, fmt, value);
        text(g, label, x, y, TXT_DIM);
        int vw = font.width(valStr);
        text(g, valStr, x + w - vw, y, TXT);
        int tx = x, ty = y + 11, tw = w, th = 4;
        boolean hover = my >= y && my < y + 16 && mx >= x && mx < x + w;
        g.fill(tx, ty, tx + tw, ty + th, 0x66070A10);
        float frac = Math.max(0f, Math.min(1f, (value - min) / Math.max(1e-5f, max - min)));
        int fillW = Math.round(tw * frac);
        g.fill(tx, ty, tx + fillW, ty + th, hover ? ACCENT : 0xFFB6253E);
        int knobX = tx + fillW;
        g.fill(knobX - 2, ty - 2, knobX + 2, ty + th + 2, 0xFFF5F7FB);
        addSlider(tx, y, tw, 16, min, max, setter);
        targetRects.put("slider:" + label, new float[]{tx, y, tw, 16});
    }

    private void drawCycleRow(GuiGraphics g, String label, String value, int x, int y, int w, int mx, int my, Runnable onNext) {
        text(g, label, x, y + 3, TXT_DIM);
        int bw = Math.min(118, Math.max(70, font.width(value) + 22));
        int bx = x + w - bw;
        boolean hover = mx >= bx && my >= y && mx < bx + bw && my < y + 15;
        g.fill(bx, y, bx + bw, y + 15, hover ? 0xAA252C3D : PILL_BG);
        String s = "< " + value + " >";
        text(g, fit(s, bw - 4), bx + 4, y + 3, TXT);
        addButton(bx, y, bw, 15, onNext);
    }

    // ------------------------------------------------------------------
    // Main render
    // ------------------------------------------------------------------

    @Override
    public void render(GuiGraphics g, int mx, int my, float partialTick) {
        boolean cursorActive = demoCursorActive;
        float cursorX = demoMx;
        float cursorY = demoMy;
        boolean cursorPressed = demoPressed;
        float cursorRipple = demoClickRipple;
        if (cursorActive) {
            mx = Math.round(cursorX);
            my = Math.round(cursorY);
        }
        hots.clear();
        targetRects.clear();
        BloodState state = BloodState.get();
        BloodKnobs k = state.knobs();
        FrameBenchRecorder rec = BloodstreamNeoForge.recorder();

        int sw = this.width, sh = this.height;
        pw = PANEL_W;
        ph = Math.max(180, sh - 16);
        px = Math.max(4, sw - pw - 8);
        py = 8;
        contentTop = py + 48;
        contentBottom = py + ph - 16;

        // Glass panel + crimson left accent strip
        g.fill(px, py, px + pw, py + ph, BG_COLOR);
        g.fill(px, py, px + 1, py + ph, 0x33FFFFFF);
        g.fill(px + 1, py, px + pw, py + 1, 0x29FFFFFF);
        g.fill(px + pw - 1, py + 1, px + pw, py + ph - 1, 0x1FFFFFFF);
        g.fill(px + 1, py + ph - 1, px + pw, py + ph, 0x22FFFFFF);

        // ---- Header ----
        g.fill(px + 10, py + 7, px + 15, py + 12, state.activePackIndex() > 0 ? 0xFF6BD586 : 0xFF808080);
        textShadow(g, "Bloodstream", px + 19, py + 6, TXT);

        // Profile badge
        String profName = BloodKnobs.PROFILE_NAMES[Math.max(0, Math.min(4, state.profile()))].toUpperCase(Locale.ROOT);
        int badgeW = font.width(profName) + 8;
        int badgeX = px + 19 + font.width("Bloodstream") + 7;
        g.fill(badgeX, py + 5, badgeX + badgeW, py + 16, 0xFF242424);
        text(g, profName, badgeX + 4, py + 7, 0xFFAEAEAE);

        // [OFF] toggle button (top right)
        boolean isOff = state.activePackIndex() == 0 && state.transitionProgress() >= 0.999f && !state.splitScreen();
        int offW = 36, offX = px + pw - offW - 8;
        drawButton(g, isOff ? "OFF" : "ON", offX, py + 4, offW, 14, !isOff, mx, my, () -> state.toggleOff());
        targetRects.put("off", new float[]{offX, py + 4, offW, 14});

        // Live telemetry row
        double fps = rec != null ? rec.liveFps() : 0;
        double ms = rec != null ? rec.liveAvgMs() : 0;
        String tele = String.format(Locale.ROOT, "%.0f FPS · %.1f ms · %s swap", fps, ms, formatSwapMs(state.lastSwapMs()));
        text(g, tele, px + 10, py + 18, TXT_DIM);

        // ---- Tabs ----
        int tabY = py + 31, tabH = 15;
        int tabW = (pw - 12) / 4;
        for (int i = 0; i < 4; i++) {
            int tx = px + 6 + i * tabW;
            boolean active = i == tab;
            boolean hover = mx >= tx && my >= tabY && mx < tx + tabW && my < tabY + tabH;
            if (active) {
                g.fill(tx + 1, tabY, tx + tabW - 1, tabY + tabH, 0xFF242424);
                g.fill(tx + 1, tabY + tabH - 2, tx + tabW - 1, tabY + tabH, ACCENT);
            } else if (hover) {
                g.fill(tx + 1, tabY, tx + tabW - 1, tabY + tabH, 0x18FFFFFF);
            }
            int tw = font.width(TAB_NAMES[i]);
            text(g, TAB_NAMES[i], tx + (tabW - tw) / 2, tabY + 3, active ? TXT : TXT_DIM);
            final int idx = i;
            addButton(tx, tabY, tabW, tabH, () -> tab = idx);
            targetRects.put("tab:" + i, new float[]{tx, tabY, tabW, tabH});
        }
        g.fill(px + 6, py + 47, px + pw - 6, py + 48, 0x33FFFFFF);

        // ---- Content ----
        switch (tab) {
            case 0 -> renderPacksTab(g, state, k, mx, my);
            case 1 -> renderKnobsTab(g, state, k, mx, my);
            case 2 -> renderFxTab(g, state, k, mx, my);
            default -> renderBenchTab(g, state, k, rec, mx, my);
        }

        // ---- Footer status ----
        String status = state.statusMsg();
        if (status == null || status.isEmpty()) status = "Ready";
        text(g, fit(status, pw - 16), px + 10, py + ph - 12, TXT_MUTE);
        if (mx >= px && mx <= px + pw && my >= contentTop && my < contentBottom) {
            // could draw a scroll hint; intentionally minimal
        }

        if (cursorActive) {
            g.pose().pushPose();
            g.pose().translate(0, 0, 500);
            drawDemoCursor(g, cursorX, cursorY, cursorPressed, cursorRipple);
            g.pose().popPose();
        }
    }

    private static void drawDemoCursor(GuiGraphics g, float cx, float cy, boolean pressed, float ripple) {
        g.pose().pushPose();
        g.pose().translate(cx, cy, 0f);

        if (ripple > 0.001f) {
            float t = Math.max(0f, Math.min(1f, ripple));
            float r = 4f + 14f * t;
            int alpha = Math.max(0, Math.min(255, Math.round((1f - t) * 0.85f * 255f)));
            if (alpha > 0) {
                int coreCol = (alpha << 24) | 0xFFE4EA;
                int haloCol = ((alpha * 2 / 3) << 24) | 0xFAFAFA;
                int ir = Math.round(r) + 2;
                for (int dy = -ir; dy <= ir; dy++) {
                    for (int dx = -ir; dx <= ir; dx++) {
                        float diff = Math.abs((float) Math.sqrt(dx * dx + dy * dy) - r);
                        if (diff <= 0.65f) {
                            g.fill(dx, dy, dx + 1, dy + 1, coreCol);
                        } else if (diff <= 1.35f) {
                            g.fill(dx, dy, dx + 1, dy + 1, haloCol);
                        }
                    }
                }
            }
        }

        if (pressed) {
            g.pose().scale(0.92f, 0.92f, 1f);
        }
        drawCursorLayer(g, 1, 1, '.', true, 0x55000000);
        drawCursorLayer(g, 0, 0, '#', false, 0xFF0A0D13);
        drawCursorLayer(g, 0, 0, 'W', false, 0xFFFFFFFF);
        g.pose().popPose();
    }

    private static void drawCursorLayer(GuiGraphics g, int ox, int oy, char token, boolean invert, int color) {
        for (int y = 0; y < DEMO_CURSOR_BITMAP.length; y++) {
            String row = DEMO_CURSOR_BITMAP[y];
            int len = row.length();
            int x = 0;
            while (x < len) {
                boolean match = invert ? row.charAt(x) != token : row.charAt(x) == token;
                if (!match) {
                    x++;
                    continue;
                }
                int start = x;
                x++;
                while (x < len && (invert ? row.charAt(x) != token : row.charAt(x) == token)) {
                    x++;
                }
                g.fill(ox + start, oy + y, ox + x, oy + y + 1, color);
            }
        }
    }

    private static String formatSwapMs(float swapMs) {
        if (swapMs > 0f && swapMs < 0.01f) {
            return String.format(Locale.ROOT, "%.3f ms", swapMs);
        }
        return String.format(Locale.ROOT, "%.2f ms", swapMs);
    }

    // ------------------------------------------------------------------
    // Packs tab
    // ------------------------------------------------------------------

    private void renderPacksTab(GuiGraphics g, BloodState state, BloodKnobs k, int mx, int my) {
        PackEntry[] packs = state.packsSnapshot();
        int x0 = px + 6, w0 = pw - 12;

        // Search box
        int sy = contentTop + 1;
        int searchW = w0 - 66;
        g.fill(x0, sy, x0 + searchW, sy + 13, 0xCC14161F);
        g.fill(x0, sy + 12, x0 + searchW, sy + 13, 0x33FFFFFF);
        String shown = search.isEmpty() ? "Search packs..." : search + "_";
        text(g, fit(shown, searchW - 6), x0 + 4, sy + 3, search.isEmpty() ? TXT_MUTE : TXT);

        // Hover preview toggle
        int hoverW = 62;
        drawButton(g, hoverPreview ? "Hover: ON" : "Hover: OFF", x0 + w0 - hoverW, sy, hoverW, 13, hoverPreview, mx, my,
                () -> hoverPreview = !hoverPreview);

        // Fixed bottom row: 5 profile pills
        int pillY = contentBottom - 15;
        int pillH = 14;
        int gap = 3;
        int pillW = (w0 - gap * 4) / 5;
        for (int i = 0; i < 5; i++) {
            int pxx = x0 + i * (pillW + gap);
            final int pi = i;
            boolean active = state.profile() == i;
            boolean hover = mx >= pxx && my >= pillY && mx < pxx + pillW && my < pillY + pillH;
            g.fill(pxx, pillY, pxx + pillW, pillY + pillH, active ? PILL_ON : (hover ? 0xAA252C3D : PILL_BG));
            String pn = BloodKnobs.PROFILE_NAMES[i];
            int tw = font.width(pn);
            text(g, pn, pxx + (pillW - tw) / 2, pillY + 3, active ? 0xFFFFFFFF : TXT_DIM);
            addButton(pxx, pillY, pillW, pillH, () -> {
                state.setProfile(pi);
                if (state.hotReloader() != null) state.hotReloader().setProfile(pi);
            });
            targetRects.put("profile:" + i, new float[]{pxx, pillY, pillW, pillH});
        }

        // Scrollable pack list
        int listTop = contentTop + 18;
        int listBottom = pillY - 4;
        float viewH = Math.max(10, listBottom - listTop);
        int rowH = 21;
        String q = search.trim().toLowerCase(Locale.ROOT);
        List<PackEntry> filtered = new ArrayList<>();
        for (PackEntry e : packs) {
            if (e == null || e.rank > 30 || (e.rank > 0 && e.isVanilla)) continue;
            if (q.isEmpty()
                    || (e.name != null && e.name.toLowerCase(Locale.ROOT).contains(q))
                    || (e.id != null && e.id.toLowerCase(Locale.ROOT).contains(q))
                    || (e.category != null && e.category.toLowerCase(Locale.ROOT).contains(q))) {
                filtered.add(e);
            }
        }
        float maxScroll = Math.max(0f, filtered.size() * rowH - viewH);
        scroll[0] = Math.max(0f, Math.min(maxScroll, scroll[0]));

        int hoveredRank = -1;
        g.enableScissor(px, listTop, px + pw, listBottom);
        int startRow = Math.max(0, (int) (scroll[0] / rowH));
        for (int idx = startRow; idx < filtered.size(); idx++) {
            PackEntry e = filtered.get(idx);
            int ry = listTop + idx * rowH - Math.round(scroll[0]);
            if (ry > listBottom) break;
            if (ry + rowH < listTop) continue;
            boolean isActive = state.activePackIndex() == e.rank;
            boolean isSplitA = state.splitScreen() && state.splitPackIndex() == e.rank;
            boolean hover = mx >= x0 && mx < x0 + w0 && my >= Math.max(listTop, ry) && my < Math.min(listBottom, ry + rowH - 1);
            if (hover) hoveredRank = e.rank;

            int rowW = w0;
            int rRight = x0 + rowW;
            if (isActive) {
                g.fill(x0, ry, rRight, ry + rowH - 1, 0xFF242424);
                g.fill(x0, ry, x0 + 2, ry + rowH - 1, ACCENT);
            } else if (hover) {
                g.fill(x0, ry, rRight, ry + rowH - 1, 0x1AFFFFFF);
            } else if ((idx & 1) == 1) {
                g.fill(x0, ry, rRight, ry + rowH - 1, 0x0DFFFFFF);
            }
            if (isSplitA) {
                g.fill(rRight - 1, ry, rRight, ry + rowH - 1, 0xFF6FD3FF);
            }

            // Rank
            String rk = e.rank == 0 ? "--" : String.format(Locale.ROOT, "%02d", e.rank);
            text(g, rk, x0 + 5, ry + 6, e.rank == 0 ? TXT_MUTE : 0xFF808080);

            // Name
            String nm = fit(displayName(e), 136);
            text(g, nm, x0 + 22, ry + 6, isActive ? 0xFFFFFFFF : (hover ? TXT : 0xFFD5DBE6));

            // Category pill
            String cat = shortCategory(e.category);
            int catX = x0 + 164, catW = 44;
            if (!cat.isEmpty()) {
                String catFit = fit(cat, catW - 2);
                g.fill(catX, ry + 5, catX + catW, ry + 14, 0x553A4256);
                text(g, catFit, catX + Math.max(1, (catW - font.width(catFit)) / 2), ry + 6, 0xFFB7C2D6);
            }

            // KB badge
            String kb = e.rank == 0 ? "0K" : (e.sourceBytes >= 10240 ? String.format(Locale.ROOT, "%.0fK", e.sourceBytes / 1024.0) : String.format(Locale.ROOT, "%.1fK", e.sourceBytes / 1024.0));
            int kbW = font.width(kb);
            text(g, kb, rRight - 54 - kbW, ry + 6, TXT_MUTE);

            // 3-dot swatch: noon sky / sun / water
            float[] skyC = e.paletteColor(PackEntry.PAL_ZENITH_NOON, null);
            float[] sunC = e.paletteColor(PackEntry.PAL_SUN_NOON, null);
            float[] watC = e.paletteColor(PackEntry.PAL_WATER_SHALLOW, null);
            int dotX = rRight - 38;
            int dotY = ry + 8;
            g.fill(dotX, dotY, dotX + 4, dotY + 4, rgb(skyC));
            g.fill(dotX + 5, dotY, dotX + 9, dotY + 4, rgb(sunC));
            g.fill(dotX + 10, dotY, dotX + 14, dotY + 4, rgb(watC));

            // [A] pin split button
            int aX = rRight - 18, aY = ry + 4, aW = 14, aH = 13;
            boolean aHover = mx >= aX && my >= aY && mx < aX + aW && my < aY + aH;
            g.fill(aX, aY, aX + aW, aY + aH, isSplitA ? 0xFF2E7FA8 : (aHover ? 0xAA3A4256 : 0x441E2432));
            text(g, "A", aX + 4, aY + 2, isSplitA ? 0xFFFFFFFF : TXT_DIM);

            if (ry >= listTop && ry + rowH <= listBottom) {
                final int rank = e.rank;
                addButton(aX, aY, aW, aH, () -> {
                    if (state.activePackIndex() != rank) state.selectPack(rank, true);
                    state.pinSplitA();
                });
                int clickY = ry, clickH = rowH - 1;
                Hot rowHot = new Hot();
                rowHot.x = x0; rowHot.y = clickY; rowHot.w = rowW - 18; rowHot.h = clickH; rowHot.kind = 0;
                rowHot.click = () -> {
                    state.selectPack(rank, false);
                    if (!com.bloodstream.neoforge.BloodstreamBenchDriver.isEnabled()) state.saveConfig();
                };
                hots.add(rowHot);
                targetRects.put("pack:" + e.rank, new float[]{x0, ry, Math.min(180, rowW - 18), rowH - 1});
            }
        }
        g.disableScissor();

        // Hover live preview (if enabled) — plays the configured hairline sweep animation
        if (hoveredRank >= 0) {
            if (hoverPreview && hoveredRank != lastHoverRank && hoveredRank != state.activePackIndex()) {
                state.selectPack(hoveredRank, false);
            }
            lastHoverRank = hoveredRank;
        } else if (my < listTop || my >= listBottom) {
            lastHoverRank = -1;
        }

        // Scrollbar
        if (maxScroll > 0.5f) {
            int barH = Math.max(12, Math.round(viewH * viewH / (filtered.size() * rowH)));
            int barY = listTop + Math.round((viewH - barH) * (scroll[0] / maxScroll));
            int barX = px + pw - 4;
            g.fill(barX, listTop, barX + 2, listBottom, 0x33000000);
            g.fill(barX, barY, barX + 2, barY + barH, 0xFF5C5C5C);
        }
    }

    private static String displayName(PackEntry e) {
        if (e == null || e.name == null) return "Pack";
        String raw = e.name.trim();
        if (raw.isEmpty()) return "Pack";
        return switch (raw) {
            case "Complementary Shaders - Reimagined" -> "Comp. Reimagined";
            case "Complementary Shaders - Unbound" -> "Comp. Unbound";
            case "BSL Shaders - Classic" -> "BSL Classic";
            case "E-LITE shaders (MakeUp edit)" -> "E-LITE Shaders";
            case "MakeUp - Ultra Fast" -> "MakeUp Ultra Fast";
            default -> raw;
        };
    }

    private static String shortCategory(String category) {
        if (category == null) return "";
        String c = category.trim().toLowerCase(Locale.ROOT);
        if (c.isEmpty()) return "";
        if (c.startsWith("fantasy")) return "FANTASY";
        if (c.contains("semi-real") || c.contains("semi real")) return "SEMI-RL";
        if (c.startsWith("styliz")) return "STYLIZE";
        if (c.contains("vanilla")) return "VANILLA";
        if (c.contains("horror")) return "HORROR";
        if (c.contains("paint")) return "PAINT";
        if (c.contains("pastel")) return "PASTEL";
        if (c.contains("atmos")) return "ATMOS";
        if (c.contains("realis")) return "REALISM";
        if (c.contains("perf")) return "PERF";
        if (c.contains("color") || c.contains("colour")) return "COLORED";
        String up = c.toUpperCase(Locale.ROOT);
        int sp = up.indexOf(' ');
        if (sp > 0) up = up.substring(0, sp);
        return up.length() > 7 ? up.substring(0, 7) : up;
    }

    private static int rgb(float[] c) {
        int r = Math.max(0, Math.min(255, Math.round(c[0] * 255)));
        int gr = Math.max(0, Math.min(255, Math.round(c[1] * 255)));
        int b = Math.max(0, Math.min(255, Math.round(c[2] * 255)));
        return 0xFF000000 | (r << 16) | (gr << 8) | b;
    }

    // ------------------------------------------------------------------
    // Knobs tab
    // ------------------------------------------------------------------

    private void renderKnobsTab(GuiGraphics g, BloodState state, BloodKnobs k, int mx, int my) {
        int x0 = px + 8, w0 = pw - 16;

        // Fixed action row: Reset / Save
        int ay = contentTop + 1;
        drawButton(g, "Reset", x0, ay, 52, 13, false, mx, my, () -> k.reset());
        drawButton(g, "Save", x0 + 56, ay, 52, 13, false, mx, my, () -> {
            state.saveConfig();
            state.setStatus("Saved knobs to config/bloodstream.json");
        });
        text(g, "24 live controls · 0 ms", x0 + 116, ay + 2, TXT_MUTE);

        int listTop = contentTop + 18;
        int listBottom = contentBottom - 2;
        float viewH = Math.max(10, listBottom - listTop);
        int rowH = 21;
        int sectionH = 14;
        // Total virtual height: reset row already fixed; sections + 24 rows
        int totalRows = 2 * sectionH + 24 * rowH + 6 * 14 + 20;
        float maxScroll = Math.max(0f, 24 * rowH + 2 * sectionH + 16 - viewH);
        scroll[1] = Math.max(0f, Math.min(maxScroll, scroll[1]));

        g.enableScissor(px, listTop, px + pw, listBottom);
        int y = listTop - Math.round(scroll[1]);
        y = sectionHeader(g, "LIGHTING", x0, y, w0);

        y = sliderRow(g, "Exposure", k.exposureMul, 0.25f, 2.0f, x0, y, w0, mx, my, "%.2f", v -> k.exposureMul = v);
        y = sliderRow(g, "Contrast", k.contrastMul, 0.5f, 1.8f, x0, y, w0, mx, my, "%.2f", v -> k.contrastMul = v);
        y = sliderRow(g, "Saturation", k.saturationMul, 0.0f, 2.0f, x0, y, w0, mx, my, "%.2f", v -> k.saturationMul = v);
        y = sliderRow(g, "Vibrance", k.vibranceMul, 0.0f, 2.0f, x0, y, w0, mx, my, "%.2f", v -> k.vibranceMul = v);
        y = sliderRow(g, "Sun Intensity", k.sunIntensityMul, 0.0f, 2.5f, x0, y, w0, mx, my, "%.2f", v -> k.sunIntensityMul = v);
        y = sliderRow(g, "Moon Intensity", k.moonIntensityMul, 0.0f, 2.5f, x0, y, w0, mx, my, "%.2f", v -> k.moonIntensityMul = v);
        y = sliderRow(g, "Ambient Boost", k.ambientBoostMul, 0.0f, 2.5f, x0, y, w0, mx, my, "%.2f", v -> k.ambientBoostMul = v);
        y = sliderRow(g, "Shadow Strength", k.shadowStrengthMul, 0.0f, 2.0f, x0, y, w0, mx, my, "%.2f", v -> k.shadowStrengthMul = v);
        y = sliderRow(g, "Torch Warmth", k.torchWarmth, -1.0f, 1.0f, x0, y, w0, mx, my, "%.2f", v -> k.torchWarmth = v);
        y = sliderRow(g, "Emissive Glow", k.emissiveGlowMul, 0.0f, 2.5f, x0, y, w0, mx, my, "%.2f", v -> k.emissiveGlowMul = v);
        y = sliderRow(g, "Temperature", k.temperature, -1.0f, 1.0f, x0, y, w0, mx, my, "%.2f", v -> k.temperature = v);
        y = cycleRow(g, "Tonemap", BloodKnobs.TONEMAP_NAMES[Math.max(0, Math.min(6, k.tonemapOverride))], x0, y, w0, mx, my,
                () -> k.tonemapOverride = (k.tonemapOverride + 1) % BloodKnobs.TONEMAP_NAMES.length);

        y += 4;
        y = sectionHeader(g, "WORLD · ATMOSPHERE · WATER", x0, y, w0);

        y = sliderRow(g, "Fog Density", k.fogMul, 0.0f, 3.0f, x0, y, w0, mx, my, "%.2f", v -> k.fogMul = v);
        y = sliderRow(g, "Fog Start", k.fogStartAdd, -0.3f, 0.5f, x0, y, w0, mx, my, "%.2f", v -> k.fogStartAdd = v);
        y = sliderRow(g, "Cloud Coverage", k.cloudCoverageMul, 0.0f, 2.0f, x0, y, w0, mx, my, "%.2f", v -> k.cloudCoverageMul = v);
        y = cycleRow(g, "Cloud Style", BloodKnobs.CLOUD_NAMES[Math.max(0, Math.min(5, k.cloudStyleOverride))], x0, y, w0, mx, my,
                () -> k.cloudStyleOverride = (k.cloudStyleOverride + 1) % BloodKnobs.CLOUD_NAMES.length);
        y = sliderRow(g, "Water Clarity", k.waterClarityMul, 0.0f, 2.0f, x0, y, w0, mx, my, "%.2f", v -> k.waterClarityMul = v);
        y = sliderRow(g, "Water Reflect", k.waterReflectMul, 0.0f, 2.0f, x0, y, w0, mx, my, "%.2f", v -> k.waterReflectMul = v);
        y = sliderRow(g, "Water Wave Amp", k.waterWaveAmpMul, 0.0f, 2.0f, x0, y, w0, mx, my, "%.2f", v -> k.waterWaveAmpMul = v);
        y = sliderRow(g, "Foliage Wave", k.foliageWaveAmpMul, 0.0f, 2.0f, x0, y, w0, mx, my, "%.2f", v -> k.foliageWaveAmpMul = v);
        y = cycleRow(g, "Shadow Cache", BloodKnobs.SHADOW_CACHE_NAMES[Math.max(0, Math.min(2, k.shadowCacheMode))], x0, y, w0, mx, my, () -> {
            k.shadowCacheMode = (k.shadowCacheMode + 1) % BloodKnobs.SHADOW_CACHE_NAMES.length;
            BloodstreamV2State.markShadowDirty();
        });
        y = cycleRow(g, "Waving", k.wavingEnabled ? "ON" : "OFF", x0, y, w0, mx, my, () -> k.wavingEnabled = !k.wavingEnabled);
        y = sliderRow(g, "Aurora Intensity", k.auroraIntensityMul, 0.0f, 2.5f, x0, y, w0, mx, my, "%.2f", v -> k.auroraIntensityMul = v);
        y = sliderRow(g, "Star Brightness", k.starBrightnessMul, 0.0f, 2.5f, x0, y, w0, mx, my, "%.2f", v -> k.starBrightnessMul = v);
        g.disableScissor();

        drawScrollbar(g, listTop, listBottom, viewH, maxScroll, scroll[1]);
    }

    private int sectionHeader(GuiGraphics g, String label, int x, int y, int w) {
        g.fill(x, y + 5, x + 3, y + 11, ACCENT);
        text(g, label, x + 7, y + 4, 0xFFAEAEAE);
        g.fill(x + 7 + font.width(label) + 5, y + 8, x + w, y + 9, 0x33FFFFFF);
        return y + 14;
    }

    private int sliderRow(GuiGraphics g, String label, float value, float min, float max, int x, int y, int w, int mx, int my, String fmt, Consumer<Float> setter) {
        if (y + 20 >= contentTop && y <= contentBottom) {
            drawSliderRow(g, label, value, min, max, x, y, w, mx, my, fmt, setter);
        }
        return y + 21;
    }

    private int cycleRow(GuiGraphics g, String label, String value, int x, int y, int w, int mx, int my, Runnable onNext) {
        if (y + 18 >= contentTop && y <= contentBottom) {
            drawCycleRow(g, label, value, x, y, w, mx, my, onNext);
        }
        return y + 21;
    }

    private void drawScrollbar(GuiGraphics g, int top, int bottom, float viewH, float maxScroll, float cur) {
        if (maxScroll <= 0.5f) return;
        int barH = Math.max(14, Math.round(viewH * viewH / (viewH + maxScroll)));
        int barY = top + Math.round((viewH - barH) * (cur / maxScroll));
        int barX = px + pw - 4;
        g.fill(barX, top, barX + 2, bottom, 0x33000000);
        g.fill(barX, barY, barX + 2, barY + barH, 0xFF5C5C5C);
    }

    // ------------------------------------------------------------------
    // FX tab
    // ------------------------------------------------------------------

    private void renderFxTab(GuiGraphics g, BloodState state, BloodKnobs k, int mx, int my) {
        int x0 = px + 8, w0 = pw - 16;
        int listTop = contentTop + 2;
        int listBottom = contentBottom - 2;
        float viewH = Math.max(10, listBottom - listTop);
        float maxScroll = Math.max(0f, 300f - viewH);
        scroll[2] = Math.max(0f, Math.min(maxScroll, scroll[2]));

        g.enableScissor(px, listTop, px + pw, listBottom);
        int y = listTop - Math.round(scroll[2]);

        // Transition header + Test
        int hy = y;
        g.fill(x0, y + 5, x0 + 3, y + 11, ACCENT);
        text(g, "TRANSITION", x0 + 7, y + 4, 0xFFAEAEAE);
        if (hy >= listTop - 14 && hy <= listBottom) {
            drawButton(g, "Test", x0 + w0 - 46, y, 46, 13, false, mx, my, () -> state.triggerTransition(k.transitionMode));
            targetRects.put("fxTest", new float[]{x0 + w0 - 46, y, 46, 13});
        }
        y += 16;

        // 6 transition mode pills (2 rows x 3)
        int gap = 3;
        int cow = (w0 - gap * 2) / 3;
        for (int i = 0; i < 6; i++) {
            int row = i / 3, col = i % 3;
            int bx = x0 + col * (cow + gap), by = y + row * 18;
            if (by + 16 >= listTop && by <= listBottom) {
                final int mode = i;
                drawPill(g, BloodKnobs.TRANSITION_NAMES[i], bx, by, cow, 15, k.transitionMode == i, mx, my,
                        () -> k.transitionMode = mode);
                targetRects.put("fx:" + i, new float[]{bx, by, cow, 15});
            }
        }
        y += 40;

        y = sliderRow(g, "Duration (s)", k.transitionDuration, 0.05f, 1.5f, x0, y, w0, mx, my, "%.2f", v -> k.transitionDuration = v);
        y = sliderRow(g, "Wave Radius", k.waveRadius, 60f, 500f, x0, y, w0, mx, my, "%.0f", v -> k.waveRadius = v);
        y = sliderRow(g, "Rim Glow", k.rimGlow, 0f, 2.0f, x0, y, w0, mx, my, "%.2f", v -> k.rimGlow = v);
        y = sliderRow(g, "Chromatic Ripple", k.chromaticRipple, 0f, 1.0f, x0, y, w0, mx, my, "%.2f", v -> k.chromaticRipple = v);

        // Rim color swatches
        if (y + 16 >= listTop && y <= listBottom) {
            text(g, "Rim Color", x0, y + 2, TXT_DIM);
            int swW = 26, swH = 12, sx = x0 + w0 - 6 * (swW + 3) + 3;
            for (int i = 0; i < 6; i++) {
                float[] c = BloodKnobs.RIM_COLORS[i];
                int bx = sx + i * (swW + 3);
                int col = 0xFF000000 | (Math.round(c[0] * 255) << 16) | (Math.round(c[1] * 255) << 8) | Math.round(c[2] * 255);
                g.fill(bx, y, bx + swW, y + swH, col);
                if (k.rimColor == i) {
                    g.fill(bx - 1, y - 1, bx + swW + 1, y, 0xFFFFFFFF);
                    g.fill(bx - 1, y + swH, bx + swW + 1, y + swH + 1, 0xFFFFFFFF);
                    g.fill(bx - 1, y - 1, bx, y + swH + 1, 0xFFFFFFFF);
                    g.fill(bx + swW, y - 1, bx + swW + 1, y + swH + 1, 0xFFFFFFFF);
                }
                final int ri = i;
                addButton(bx, y, swW, swH, () -> k.rimColor = ri);
            }
        }
        y += 20;

        y += 2;
        y = sectionHeader(g, "POST · BLOOM · RAYS", x0, y, w0);
        y = sliderRow(g, "Bloom Intensity", k.bloomMul, 0f, 2.5f, x0, y, w0, mx, my, "%.2f", v -> k.bloomMul = v);
        y = sliderRow(g, "Bloom Threshold", k.bloomThresholdMul, 0.4f, 1.6f, x0, y, w0, mx, my, "%.2f", v -> k.bloomThresholdMul = v);
        y = sliderRow(g, "Godrays", k.godrayMul, 0f, 2.0f, x0, y, w0, mx, my, "%.2f", v -> k.godrayMul = v);
        y = sliderRow(g, "Vignette", k.vignetteMul, 0f, 2.0f, x0, y, w0, mx, my, "%.2f", v -> k.vignetteMul = v);
        y = sliderRow(g, "Cel Bands", k.celOverride, 0f, 8f, x0, y, w0, mx, my, "%.1f", v -> k.celOverride = v < 2.5f ? 0f : Math.round(v));
        y = sliderRow(g, "Tilt-Shift", k.tiltOverride, 0f, 1f, x0, y, w0, mx, my, "%.2f", v -> k.tiltOverride = v < 0.04f ? 0f : v);

        y += 2;
        y = sectionHeader(g, "SPLIT-SCREEN", x0, y, w0);
        if (y + 16 >= listTop && y <= listBottom) {
            drawButton(g, state.splitScreen() ? "Split V: ON" : "Split V: OFF", x0, y, 96, 14, state.splitScreen(), mx, my,
                    () -> state.toggleSplitScreen());
            targetRects.put("splitToggle", new float[]{x0, y, 96, 14});
            text(g, "Divider " + Math.round((state.splitScreen() ? state.splitX() : k.splitX) * 100f) + "%", x0 + 104, y + 3, TXT_DIM);
        }
        y += 20;
        float divVal = state.splitScreen() ? state.splitX() : k.splitX;
        if (y + 20 >= listTop && y <= listBottom) {
            drawSliderRow(g, "Divider", divVal, 0.05f, 0.95f, x0, y, w0, mx, my, "%.2f", v -> {
                if (state.splitScreen()) state.setSplitX(v);
                else { k.splitX = v; if (state.knobs() != null) state.knobs().splitX = v; }
            });
        }
        g.disableScissor();

        drawScrollbar(g, listTop, listBottom, viewH, maxScroll, scroll[2]);
    }

    // ------------------------------------------------------------------
    // Bench tab
    // ------------------------------------------------------------------

    private void renderBenchTab(GuiGraphics g, BloodState state, BloodKnobs k, FrameBenchRecorder rec, int mx, int my) {
        int x0 = px + 8, w0 = pw - 16;
        double fps = rec != null ? rec.liveFps() : 0;
        double avg = rec != null ? rec.liveAvgMs() : 0;
        double p95 = rec != null ? rec.liveP95Ms() : 0;
        FrameBenchRecorder.BenchResult last = BloodstreamNeoForge.lastBenchResult();
        String oneLow = last != null ? String.format(Locale.ROOT, "%.1f FPS", last.p1LowFps) : "--";

        int y = contentTop + 4;
        // Hero FPS
        String fpsStr = String.format(Locale.ROOT, "%.0f", fps);
        textShadow(g, fpsStr, x0, y, 0xFFFF6B84);
        textShadow(g, "FPS", x0 + font.width(fpsStr) + 6, y + 8, TXT_DIM);
        String prof = BloodKnobs.PROFILE_NAMES[Math.max(0, Math.min(4, state.profile()))];
        text(g, prof.toUpperCase(Locale.ROOT), x0 + w0 - font.width(prof.toUpperCase(Locale.ROOT)), y + 8, 0xFFAEAEAE);
        y += 24;

        y = statLine(g, "Frame avg", String.format(Locale.ROOT, "%.2f ms", avg), x0, y, w0);
        y = statLine(g, "Frame p95", String.format(Locale.ROOT, "%.2f ms", p95), x0, y, w0);
        y = statLine(g, "1% low", oneLow, x0, y, w0);
        y = statLine(g, "Swap latency", String.format(Locale.ROOT, "%.2f ms", state.lastSwapMs()), x0, y, w0);
        y = statLine(g, "Shader compile", String.format(Locale.ROOT, "%.1f ms", state.lastCompileMs()), x0, y, w0);
        y = statLine(g, "CPU eval", String.format(Locale.ROOT, "%.1f us", state.lastEvalUs()), x0, y, w0);
        y = statLine(g, "Active pack", state.getActiveEntry().name + " (" + Math.round(state.getActiveEntry().sourceBytes / 1024f) + " KB)", x0, y, w0);

        // Native / Java badge
        boolean nat = state.nativeActive();
        String badge = nat ? "Native Blood" : "Java CPU";
        int bw = font.width(badge) + 14;
        g.fill(x0, y + 2, x0 + bw, y + 17, nat ? 0x5522C58A : 0x55F0A020);
        g.fill(x0, y + 2, x0 + 2, y + 17, nat ? 0xFF22C58A : 0xFFF0A020);
        text(g, badge, x0 + 7, y + 6, nat ? 0xFF9AF5D2 : 0xFFFFD58A);

        // v2 full-pipeline badge (right side of the same row)
        boolean v2 = BloodstreamV2State.v2Installed;
        String v2Badge = v2 ? "v2 G-Buffer" : "v1 Post";
        int v2w = font.width(v2Badge) + 14;
        int v2x = x0 + w0 - v2w;
        g.fill(v2x, y + 2, v2x + v2w, y + 17, v2 ? 0x5533A6FF : 0x558A8F9E);
        g.fill(v2x, y + 2, v2x + 2, y + 17, v2 ? 0xFF4DB2FF : 0xFF9AA3B5);
        text(g, v2Badge, v2x + 7, y + 6, v2 ? 0xFFBFE3FF : TXT_DIM);
        y += 24;

        // Live v2 per-phase GPU profiler (non-blocking GL_TIMESTAMP ring)
        BloodstreamProfiler v2prof = BloodstreamProfiler.get();
        y = statPair(g, "Shadow", ms(v2prof.gpuMs(BloodstreamProfiler.SHADOW)), "G-buf", ms(v2prof.gpuMs(BloodstreamProfiler.GBUFFER)), x0, y, w0);
        y = statPair(g, "Deferred", ms(v2prof.gpuMs(BloodstreamProfiler.DEFERRED)), "Water", ms(v2prof.gpuMs(BloodstreamProfiler.WATER)), x0, y, w0);
        y = statPair(g, "Composite", ms(v2prof.gpuMs(BloodstreamProfiler.COMPOSITE)), "Bloom", ms(v2prof.gpuMs(BloodstreamProfiler.BLOOM)), x0, y, w0);
        y = statPair(g, "Final", ms(v2prof.gpuMs(BloodstreamProfiler.FINAL)), "Cache hit", String.format(Locale.ROOT, "%.0f%%", v2prof.shadowCacheHitPct()), x0, y, w0);

        g.fill(x0, y, x0 + w0, y + 1, 0x33FFFFFF);
        y += 8;

        int bw2 = (w0 - 6) / 2;
        drawButton(g, k.showHud ? "Mini HUD: ON" : "Mini HUD: OFF", x0, y, bw2, 16, k.showHud, mx, my, () -> k.showHud = !k.showHud);
        drawButton(g, "Reload .blood", x0 + bw2 + 6, y, bw2, 16, false, mx, my, BloodstreamNeoForge::reloadBlood);
        y += 22;
        drawButton(g, "Dump JSON", x0, y, bw2, 16, false, mx, my, BloodstreamNeoForge::dumpBenchJson);
        drawButton(g, "Reset Anim", x0 + bw2 + 6, y, bw2, 16, false, mx, my, () -> state.triggerTransition(k.transitionMode));
        y += 22;

        String hint = state.isAtlasDirty() ? "Atlas dirty - reloads next frame" : state.statusMsg();
        text(g, fit(hint, w0), x0, y, TXT_MUTE);
    }

    private static String ms(float v) {
        return String.format(Locale.ROOT, "%.2f ms", v);
    }

    private int statPair(GuiGraphics g, String l1, String v1, String l2, String v2, int x, int y, int w) {
        int half = w / 2;
        text(g, l1, x, y, TXT_DIM);
        text(g, v1, x + half - 6 - font.width(v1), y, TXT);
        text(g, l2, x + half + 4, y, TXT_DIM);
        text(g, v2, x + w - font.width(v2), y, TXT);
        g.fill(x, y + 11, x + w, y + 12, 0x18FFFFFF);
        return y + 13;
    }

    private int statLine(GuiGraphics g, String label, String value, int x, int y, int w) {
        text(g, label, x, y, TXT_DIM);
        text(g, value, x + w - font.width(value), y, TXT);
        g.fill(x, y + 11, x + w, y + 12, 0x18FFFFFF);
        return y + 15;
    }
}
