package com.marrow.host;

import com.marrow.bridge.MarrowBridge;
import java.lang.classfile.ClassFile;
import java.lang.constant.*;
import java.lang.foreign.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.marrow.host.HostAbi.*;
import static java.lang.constant.ConstantDescs.*;

public final class AdapterRegistry implements MarrowBridge.Dispatcher {
    private static final int GLFW_CURSOR = 0x00033001, GLFW_CURSOR_NORMAL = 0x00034001, GLFW_CURSOR_DISABLED = 0x00034003;
    private static final long INV_SYNC_HOOKS = HOOK_HUD_2D | HOOK_BLOCK_INTERACT;
    private final NativeRuntime rt;
    private final HostServer server;
    public final ContentBridge content;
    public final VirtualPack vpack;
    private final float[] matBuf = new float[16];
    private final double[] mxBuf = new double[1], myBuf = new double[1];
    private final long[] prevKeys = new long[8];
    private int prevButtons, mcVer, readyFrames, lastFrameFog;
    public int lastMoveFlags, lastBotKeys; public float lastBotYaw, lastBotPitch;
    private Object mc, cursorScreen, resConsume, resFail, resSuccess, resItemSuccess, invMat;
    private ClassLoader loader;
    private boolean is121, handlesReady, glfwReady, splashDone, fboGlChecked, virtualInputActive, prevBotAtk, prevBotUse;
    private volatile boolean mcAssetsSent;
    private long winHandle, frameIdx, lastFrameNs, lastWorldFrame;

    private Method mGetRt, mGetWin, mWinHandle, mWinW, mWinH, mWinSW, mWinSH, mWinScale;
    private Method mRtColor, mRtDepth, mGlId, mWorldTime, mRain, mThunder, mSetScreen, mStop, mStartAttack, mStartUse;
    private Method mSetYRot, mSetXRot, mSetYHeadRot, mSetDelta, mGetAb, mAbFlySpd, mKeyDown;
    private Method mMatGet, mMatInv, mCamPos, mCamYaw, mCamPitch, mGetCam, mGetGameState, mTryGetDev, mDirectState, mGlFbo, mGlGetInt, mGlBindFbo;
    private Method mGlfwPos, mGlfwBtn, mGlfwKey, mGlfwGetMode, mGlfwSetMode;
    private Field fRtFbo, fRtW, fRtH, fLevel, fPlayer, fOptions, fPause, fScreen, fOverlay, fGameRenderer, fAbMayfly, fAbFlying;
    private Field fVecX, fVecY, fVecZ, fLevelState, fCamState, fViewRot, fProjMat, fDepthFar;
    private Field[] fBotKeys;

    public AdapterRegistry(NativeRuntime rt) {
        this.rt = rt; this.server = new HostServer(rt);
        this.content = new ContentBridge(rt);
        this.vpack = new VirtualPack(rt, () -> content.pack().namespaces()); this.vpack.onReload = () -> mcAssetsSent = false;
    }

    @Override public int onHook(long hookBit) { return applyOut(rt.dispatch(hookBit)); }
    @Override public void onServerTick(Object srv) {
        server.ensureInit(srv);
        if (rt.isInitialized() && (MarrowBridge.activeHooksMask & INV_SYNC_HOOKS) != 0L)
            content.syncServerPlayerInv(srv, rt.frame.get(INT_LE, OFF_MC_VERSION_ID) == MC_1_21_1);
        server.onServerTick(srv); server.drainIfOwned(content);
    }
    @Override public void onPlayerJoin(Object p) { server.onPlayerJoin(p); }
    @Override public void onPlayerLeave(Object p) { server.onPlayerLeave(p); }
    @Override public void onNetC2S(Object pkt) { server.onNetC2S(pkt); }
    @Override public void onShutdown(Object mcInst) { content.stopAllVoices(); server.shutdown(); rt.shutdown(); }
    @Override public void onRegisterContent(int tag) { content.registerContent(tag == MC_1_21_1, loader); }
    @Override public int getBlockRenderLayer(Object block) { return content.blockRenderLayer(block); }
    @Override public void initBlockState(Object b, int tag) { content.initBlockState(b, tag == MC_1_21_1); }
    @Override public byte[] queryAsset(long h) { return rt.queryBytes(QUERY_ASSET_BYTES, h); }
    @Override public byte[] queryClotSection(long s) { return rt.queryBytes(QUERY_CLOT_SECTION, s); }
    @Override public Object[] wrapPackSources(Object[] src, int tag) { return rt.hasClot() ? vpack.wrapSources(src, tag == MC_1_21_1) : src; }
    @Override public void onFrameEnd(Object mcInst) { if (content.needsIconBake()) content.flushIconBakes(loader, mc, is121); applyOut(rt.dispatchIfActive(HOOK_FRAME_END)); }

    @Override
    public void onInit(Object mcInst, int tag) {
        if (mcInst == null) return;
        this.mc = mcInst; this.loader = mcInst.getClass().getClassLoader();
        this.is121 = (tag == MC_1_21_1); content.applyClientRenderLayers(is121, loader);
        this.mcVer = is121 ? MC_1_21_1 : MC_26_1_2;
        resolveHandles();
        int flags = rt.frame.get(INT_LE, OFF_HOST_FLAGS)
            | (rt.headless ? HOST_HEADLESS : 0) | (rt.agent ? HOST_AGENT : 0)
            | (System.getProperty("os.name", "").toLowerCase().contains("mac") ? HOST_MACOS : 0)
            | (!is121 ? HOST_CORE_GL : 0);
        rt.frame.set(INT_LE, OFF_MC_VERSION_ID, mcVer);
        rt.frame.set(INT_LE, OFF_HOST_FLAGS, flags);
        rt.frame.set(INT_LE, OFF_DEPTH_IS_RBO, 0);
        if (rt.agent) disablePauseOnLostFocus();
        extractTarget();
        if (!mcAssetsSent) sendMcAssets(); rt.init(lookupGlfwProcLoader());
        lastFrameNs = System.nanoTime();
    }

    @Override
    public void onTick(Object mcInst, int tag) {
        if (mc == null) onInit(mcInst, tag); else if (!mcAssetsSent) sendMcAssets();
        if (rt.agent) disablePauseOnLostFocus();
        if (!rt.isInitialized()) return;
        rt.frame.set(LONG_LE, OFF_WALL_TIME_NS, System.nanoTime() - rt.startNs);
        pollInput();
        rt.drainCommands((op, fl, p) -> {
            if (op == CMD_CURSOR) setCursorGrab(fl == 0);
            else { content.handleCommand(op, fl, p, mc, server.getServer(), is121, winHandle); if (op == CMD_OPEN_SCREEN) setCursorGrab(content.activeScreenId == 0); }
        });
        if ((MarrowBridge.activeHooksMask & INV_SYNC_HOOKS) != 0L && ContentBridge.singleplayerServer(mc, is121) == null)
            try { content.syncPlayerInv(getObj(fPlayer, mc), is121); } catch (Throwable ignored) {}
        int out = consumeFrameOut() | rt.dispatchIfActive(HOOK_CLIENT_TICK) | consumeFrameOut();
        applyOut(out);
        if (virtualInputActive && (out & OUT_MOVEMENT_OVERRIDE) == 0) releaseVirtualInput();
    }

    @Override
    public void onResize(Object target, int w, int h) {
        extractTarget();
        int fw = w > 0 ? w : rt.frame.get(INT_LE, OFF_FB_WIDTH), fh = h > 0 ? h : rt.frame.get(INT_LE, OFF_FB_HEIGHT);
        if (fw > 0 && fh > 0) {
            rt.frame.set(INT_LE, OFF_FB_WIDTH, fw); rt.frame.set(INT_LE, OFF_FB_HEIGHT, fh);
            rt.onResize(fw, fh);
            applyOut(rt.dispatchIfActive(HOOK_RESIZE));
        }
    }

    @Override
    public void onFrameBegin(Object mcInst) {
        long now = System.nanoTime();
        float dt = lastFrameNs == 0L ? 0f : (float) ((now - lastFrameNs) * 1e-9);
        lastFrameNs = now;
        rt.frame.set(LONG_LE, OFF_FRAME_INDEX, ++frameIdx);
        rt.frame.set(LONG_LE, OFF_WALL_TIME_NS, now - rt.startNs);
        rt.frame.set(FLOAT_LE, OFF_DT_SEC, dt);
        applyOut(rt.dispatchIfActive(HOOK_FRAME_BEGIN));
    }

    @Override
    public void onWorldPost(Object target, Object mv, Object proj, int tag) {
        if (!rt.isInitialized()) return;
        extractTarget(); extractWorld(target, 0f); writeWorldMatrices(target, mv, proj);
        applyOut(rt.dispatch(HOOK_WORLD_POST));
    }

    @Override public void onWorldRenderInstanced(Object t, Object mv, Object p, int tag) {
        if (!rt.isInitialized()) return;
        extractTarget(); extractWorld(t, 0f); writeWorldMatrices(t, mv, p);
        int[] prev = bindWorldFbo(rt.frame.get(INT_LE, OFF_MAIN_FBO_ID));
        try { applyOut(rt.dispatch(HOOK_WORLD_RENDER_INSTANCED)); } finally { restoreWorldFbo(prev); }
    }
    @Override public void onScreenOverlay(Object s, Object g, int mx, int my, float pt, int tag) {
        if (!rt.isInitialized()) return;
        rt.frame.set(FLOAT_LE, OFF_PARTIAL_TICK, pt); rt.frame.set(INT_LE, OFF_MC_SCREEN_OPEN, (s != null && s != cursorScreen) ? 1 : 0);
    }

    @Override
    public void onHud(Object target, float pt, int tag) {
        if (!rt.isInitialized()) return;
        rt.frame.set(FLOAT_LE, OFF_PARTIAL_TICK, pt);
        extractTarget(); if (lastWorldFrame != frameIdx) extractWorld(target, pt); pollInput();
        checkSplashDone();
        if (content.needsIconBake() || (rt.frame.get(INT_LE, OFF_OUT_FLAGS) & OUT_BAKE_ICONS) != 0)
            content.flushIconBakes(loader, mc, is121);
        applyOut(rt.dispatch(HOOK_HUD_2D));
    }

    @Override public int onBlockEvent(int kind, Object a, Object b, Object c, Object d, int tag) {
        boolean v121 = (tag == MC_1_21_1); Object pos = null, pl = null, lvl = null, dir = null;
        try {
            if (kind == EV_BLOCK_BREAK) { pos = b; if (a != null) { pl = getObj(findField(a.getClass(), v121 ? "d" : "player"), a); lvl = getObj(findField(a.getClass(), v121 ? "c" : "level"), a); } }
            else if (kind == EV_BLOCK_PLACE && b != null) { pos = call0(b, v121 ? "a" : "getClickedPos"); pl = call0(b, v121 ? "o" : "getPlayer"); d = call0(b, v121 ? "p" : "getHand"); lvl = call0(b, v121 ? "q" : "getLevel"); }
            else if (kind == EV_BLOCK_INTERACT) { lvl = a; pl = c; if (b != null) { pos = call0(b, v121 ? "a" : "getBlockPos"); dir = call0(b, v121 ? "b" : "getDirection"); } }
        } catch (Throwable ignored) {}
        return emitBlockHook(kind, kind == EV_BLOCK_PLACE ? HOOK_BLOCK_PLACE : kind == EV_BLOCK_BREAK ? HOOK_BLOCK_BREAK : HOOK_BLOCK_INTERACT, 0, lvl, pos, pl, dir, d, null, tag);
    }
    @Override public int onBlockUse(int defId, Object s, Object lvl, Object pos, Object pl, Object hit, int tag) {
        return onBlockInteract(defId, null, s, lvl, pos, pl, null, hit, tag);
    }
    @Override public int onBlockInteract(int defId, Object stk, Object s, Object lvl, Object pos, Object pl, Object hand, Object hit, int tag) {
        Object dir = null; try { if (hit != null) dir = call0(hit, tag == MC_1_21_1 ? "b" : "getDirection"); } catch (Throwable ignored) {}
        return emitBlockHook(EV_BLOCK_INTERACT, HOOK_BLOCK_INTERACT, defId, lvl, pos, pl, dir, hand, stk, tag);
    }
    @Override public void onBlockPlace(int defId, Object s, Object lvl, Object pos, Object pl, Object stk, int tag) { emitBlockHook(EV_BLOCK_PLACE, HOOK_BLOCK_PLACE, defId, lvl, pos, pl, null, null, null, tag); }
    @Override public void onBlockBreak(int defId, Object s, Object lvl, Object pos, boolean moved, int tag) { emitBlockHook(EV_BLOCK_BREAK, HOOK_BLOCK_BREAK, defId, lvl, pos, null, null, null, null, tag); }
    private int emitBlockHook(int kind, long hookBit, int defId, Object lvl, Object pos, Object pl, Object dir, Object handObj, Object stk, int tag) {
        boolean v121 = (tag == MC_1_21_1); long pos64 = 0L; int pid = 0, face = 0, clickedFace = -1, hand = 0, sneak = 0, dim = 0;
        if (loader == null) { Object src = lvl != null ? lvl : pl != null ? pl : stk; if (src != null) loader = src.getClass().getClassLoader(); }
        try {
            if (pos != null) pos64 = ((Number) call0(pos, v121 ? "a" : "asLong")).longValue();
            if (pl != null) {
                if (call0(pl, v121 ? "an" : "getId") instanceof Number n) pid = n.intValue() & 0xFF;
                if (Boolean.TRUE.equals(call0(pl, v121 ? "bW" : "isShiftKeyDown"))) sneak = 1;
            }
            if (dir != null) {
                Object dv = call0(dir, v121 ? "d" : "get3DDataValue");
                int f = dv instanceof Number n ? n.intValue() : (dir instanceof Enum<?> e ? e.ordinal() : -1);
                if (f >= 0 && f <= 5) { face = f; clickedFace = f; }
            }
            if (handObj instanceof Enum<?> e) hand = e.ordinal() & 1;
            dim = dimId(lvl, v121);
        } catch (Throwable ignored) {}
        if (kind == EV_BLOCK_INTERACT) content.writeInteractSnapshot(stk, pl, hand, clickedFace, sneak, v121);
        rt.pushEvent(kind, pid | (face << 8) | (hand << 11) | (sneak << 12) | ((dim & 7) << 13), (int) pos64, (int) (pos64 >>> 32), defId);
        return applyOut(rt.dispatchIfActive(hookBit));
    }
    @Override public void onChunkEvent(int kind, Object level, Object cp, int tag) {
        boolean v121 = (tag == MC_1_21_1); int cx = 0, cz = 0;
        try { if (cp != null) {
            Method gp = findMethod(cp.getClass(), v121 ? "f" : "getPos"); if (gp != null && !gp.getReturnType().isPrimitive()) cp = gp.invoke(cp);
            Method mx = findMethod(cp.getClass(), "x"), mz = findMethod(cp.getClass(), "z");
            if (mx != null && mz != null) { cx = callInt(mx, cp); cz = callInt(mz, cp); } else { cx = getInt(findField(cp.getClass(), "e"), cp); cz = getInt(findField(cp.getClass(), "f"), cp); }
        } } catch (Throwable ignored) {}
        rt.pushEvent(kind, 0, cx, cz, dimId(level, v121));
        applyOut(rt.dispatchIfActive(kind == EV_CHUNK_LOAD ? HOOK_CHUNK_LOAD : HOOK_CHUNK_UNLOAD));
    }
    @Override public void onWorldEvent(int bit, Object srv, int tag) { if (bit == 25) server.ensureInit(srv); applyOut(rt.dispatchIfActive(1L << (bit & 63))); }
    @Override public void onCommandExec(Object src, String cmd, int tag) {
        byte[] b = cmd != null ? cmd.getBytes(StandardCharsets.UTF_8) : new byte[0]; int n = Math.min(b.length, 764);
        rt.frame.set(INT_LE, OFF_STATUS_LEN, n); if (n > 0) MemorySegment.copy(b, 0, rt.frame, ValueLayout.JAVA_BYTE, OFF_STATUS_BUF, n);
        rt.pushEvent(EV_COMMAND_EXEC, 0, 0, (int) xxh64(cmd != null ? cmd : ""), (int) OFF_STATUS_BUF);
        applyOut(rt.dispatchIfActive(HOOK_COMMAND_EXEC));
    }
    @Override public Object interactionResult(int code, int tag) {
        try {
            boolean v121 = (tag == MC_1_21_1); ClassLoader cl = loader != null ? loader : Thread.currentThread().getContextClassLoader();
            if (v121 && code == 3) return resItemSuccess != null ? resItemSuccess : (resItemSuccess = Class.forName("bqt", true, cl).getField("a").get(null));
            if (resConsume == null) {
                Class<?> c = Class.forName(v121 ? "bqr" : "net.minecraft.world.InteractionResult", true, cl);
                resConsume = c.getField(v121 ? "c" : "CONSUME").get(null); resFail = c.getField(v121 ? "f" : "FAIL").get(null);
                try { resSuccess = c.getField(v121 ? "a" : "SUCCESS").get(null); } catch (Throwable ignored) {}
            }
            return code == 0 ? resConsume : (code == 2 || code == 3) ? resSuccess : resFail;
        } catch (Throwable ignored) { return null; }
    }
    void sendMcAssets() {
        if (mc == null || !rt.isBound()) return; mcAssetsSent = true;
        try { byte[] a = readMcFont("ascii.png"); if (a != null) rt.setConfig(0L, "ui.mc_font_ascii_hex", HexFormat.of().formatHex(a)); } catch (Throwable ignored) {}
        try { byte[] n = readMcFont("nonlatin_european.png"); if (n != null) rt.setConfig(0L, "ui.mc_font_nonlatin_hex", HexFormat.of().formatHex(n)); } catch (Throwable ignored) {}
        try {
            var cs = mc.getClass().getProtectionDomain().getCodeSource(); var u = cs != null ? cs.getLocation() : null;
            if (u != null) { var p = java.nio.file.Path.of(u.toURI()).toAbsolutePath(); if (p.toString().endsWith(".jar") && java.nio.file.Files.isRegularFile(p)) rt.setConfig(0L, "ui.mc_jar_path", p.toString()); }
        } catch (Throwable ignored) {}
    }
    byte[] readMcFont(String name) {
        try {
            Object rm = call0(mc, is121 ? "ab" : "getResourceManager");
            Class<?> idC = rm == null ? null : Class.forName(is121 ? "akr" : "net.minecraft.resources.Identifier", false, loader != null ? loader : ClassLoader.getSystemClassLoader());
            Method gr = idC == null ? null : rm.getClass().getMethod("getResource", idC);
            Object id = gr == null ? null : idC.getMethod(is121 ? "a" : "fromNamespaceAndPath", String.class, String.class).invoke(null, "minecraft", "textures/font/" + name);
            if (id != null) { gr.setAccessible(true); if (gr.invoke(rm, id) instanceof Optional<?> o && o.isPresent()) { byte[] b = readCapped(call0(o.get(), is121 ? "d" : "open")); if (b != null) return b; } }
        } catch (Throwable ignored) {}
        try { return readCapped(mc.getClass().getResourceAsStream("/assets/minecraft/textures/font/" + name)); } catch (Throwable ignored) { return null; }
    }
    private static byte[] readCapped(Object o) throws Exception { if (!(o instanceof java.io.InputStream in)) return null; try (in) { byte[] b = in.readNBytes(262145); return b.length > 0 && b.length <= 262144 ? b : null; } }
    private static Object call0(Object o, String n) throws Throwable { Method m = o != null ? findMethod(o.getClass(), n) : null; return m != null ? m.invoke(o) : null; }
    private static int dimId(Object lvl, boolean v121) { if (lvl == null) return 0; try { Object rk = call0(lvl, v121 ? "af" : "dimension"); Object id = rk != null ? call0(rk, v121 ? "a" : "identifier") : null; return encodeDimId(id != null ? id.toString() : null); } catch (Throwable ignored) { return 0; } }

    private void checkSplashDone() {
        if (splashDone || mc == null) return;
        try {
            Object scr = getObj(fScreen, mc);
            if (scr != null && scr != cursorScreen && getObj(fOverlay, mc) == null && ++readyFrames >= 5) {
                splashDone = true;
                rt.frame.set(INT_LE, OFF_HOST_FLAGS, rt.frame.get(INT_LE, OFF_HOST_FLAGS) | HOST_FLAG_SPLASH_DONE);
                System.out.println("[Marrow] splash_done screen=" + scr.getClass().getName() + " frame=" + frameIdx);
                System.out.flush();
            }
        } catch (Throwable ignored) {}
    }

    private void resolveHandles() {
        if (handlesReady || mc == null) return;
        handlesReady = true; Class<?> c = mc.getClass();
        if (is121) {
            mGetRt = findMethod(c, "h"); mGetWin = findMethod(c, "aM"); fLevel = findField(c, "r"); fPlayer = findField(c, "s");
            fOptions = findField(c, "m"); fScreen = findField(c, "y"); fOverlay = findField(c, "aW");
            fGameRenderer = findField(c, "j"); mSetScreen = findMethod1(c, "a", "fod"); mStop = findMethod(c, "q");
            mStartAttack = findDeclaredMethod(c, "bl"); mStartUse = findDeclaredMethod(c, "bm");
        } else {
            mGetRt = findMethod(c, "getMainRenderTarget"); mGetWin = findMethod(c, "getWindow"); fLevel = findField(c, "level"); fPlayer = findField(c, "player");
            fOptions = findField(c, "options"); fScreen = findField(c, "screen"); fOverlay = findField(c, "overlay");
            fGameRenderer = findField(c, "gameRenderer"); mSetScreen = findMethod1(c, "setScreen", "net.minecraft.client.gui.screens.Screen");
            mStop = findMethod(c, "stop"); mStartAttack = findDeclaredMethod(c, "startAttack"); mStartUse = findDeclaredMethod(c, "startUseItem");
        }
        initGlfw();
    }

    private void extractTarget() {
        if (mc == null) return;
        try {
            Object win = mGetWin != null ? mGetWin.invoke(mc) : null;
            if (win != null) {
                if (mWinHandle == null) bindWindow(win.getClass());
                winHandle = mWinHandle != null ? (long) mWinHandle.invoke(win) : 0L;
                rt.frame.set(INT_LE, OFF_FB_WIDTH, callInt(mWinW, win)); rt.frame.set(INT_LE, OFF_FB_HEIGHT, callInt(mWinH, win));
                rt.frame.set(INT_LE, OFF_WIN_WIDTH, callInt(mWinSW, win)); rt.frame.set(INT_LE, OFF_WIN_HEIGHT, callInt(mWinSH, win));
                if (mWinScale != null) rt.frame.set(FLOAT_LE, OFF_GUI_SCALE, ((Number) mWinScale.invoke(win)).floatValue());
            }
            Object t = mGetRt != null ? mGetRt.invoke(mc) : null;
            if (t != null && !is121) {
                if (mRtColor == null) { mRtColor = findMethod(t.getClass(), "getColorTexture"); mRtDepth = findMethod(t.getClass(), "getDepthTexture"); fRtW = findField(t.getClass(), "width"); fRtH = findField(t.getClass(), "height"); }
                Object col = mRtColor != null ? mRtColor.invoke(t) : null, dep = mRtDepth != null ? mRtDepth.invoke(t) : null;
                rt.frame.set(INT_LE, OFF_MAIN_FBO_ID, glFboId(col, dep));
                rt.frame.set(INT_LE, OFF_MAIN_COLOR_TEX, glTexId(col));
                rt.frame.set(INT_LE, OFF_MAIN_DEPTH_TEX, glTexId(dep));
                if (rt.frame.get(INT_LE, OFF_FB_WIDTH) <= 0) { rt.frame.set(INT_LE, OFF_FB_WIDTH, getInt(fRtW, t)); rt.frame.set(INT_LE, OFF_FB_HEIGHT, getInt(fRtH, t)); }
            } else if (t != null) {
                if (fRtFbo == null) {
                    fRtFbo = findField(t.getClass(), "h"); fRtW = findField(t.getClass(), "c"); fRtH = findField(t.getClass(), "d");
                    mRtColor = findMethod(t.getClass(), "f"); mRtDepth = findMethod(t.getClass(), "g");
                }
                rt.frame.set(INT_LE, OFF_MAIN_FBO_ID, getInt(fRtFbo, t));
                rt.frame.set(INT_LE, OFF_MAIN_COLOR_TEX, callInt(mRtColor, t));
                rt.frame.set(INT_LE, OFF_MAIN_DEPTH_TEX, callInt(mRtDepth, t));
                if (rt.frame.get(INT_LE, OFF_FB_WIDTH) <= 0) {
                    rt.frame.set(INT_LE, OFF_FB_WIDTH, getInt(fRtW, t)); rt.frame.set(INT_LE, OFF_FB_HEIGHT, getInt(fRtH, t));
                }
            }
            Object scr = getObj(fScreen, mc);
            rt.frame.set(INT_LE, OFF_MC_SCREEN_OPEN, (scr != null && scr != cursorScreen) ? 1 : 0);
        } catch (Throwable ignored) {}
    }

    private void bindWindow(Class<?> wc) {
        if (is121) {
            mWinHandle = findMethod(wc, "j"); mWinW = findMethod(wc, "l"); mWinH = findMethod(wc, "m");
            mWinSW = findMethod(wc, "n"); mWinSH = findMethod(wc, "o"); mWinScale = findMethod(wc, "t");
        } else {
            mWinHandle = findMethod(wc, "handle"); mWinW = findMethod(wc, "getWidth"); mWinH = findMethod(wc, "getHeight");
            mWinSW = findMethod(wc, "getScreenWidth"); mWinSH = findMethod(wc, "getScreenHeight"); mWinScale = findMethod(wc, "getGuiScale");
        }
    }

    private int glTexId(Object gpuTex) throws Throwable {
        if (gpuTex == null) return 0;
        if (mGlId == null) mGlId = findMethod(gpuTex.getClass(), "glId");
        return mGlId != null ? (int) mGlId.invoke(gpuTex) : 0;
    }

    private void extractWorld(Object hookTarget, float pt) {
        if (frameIdx != 0L && lastWorldFrame == frameIdx) return;
        try {
            Object lvl = getObj(fLevel, mc);
            if (lvl == null) return;
            lastWorldFrame = frameIdx;
            if (mWorldTime == null) {
                mWorldTime = findMethod(lvl.getClass(), is121 ? "aa" : "getDefaultClockTime");
                mRain = findMethodF(lvl.getClass(), is121 ? "d" : "getRainLevel");
                mThunder = findMethodF(lvl.getClass(), is121 ? "b" : "getThunderLevel");
            }
            if (mWorldTime != null) rt.frame.set(LONG_LE, OFF_WORLD_TIME_TICKS, (long) mWorldTime.invoke(lvl));
            if (mRain != null) rt.frame.set(FLOAT_LE, OFF_RAIN_STRENGTH, (float) mRain.invoke(lvl, pt));
            if (mThunder != null) rt.frame.set(FLOAT_LE, OFF_THUNDER_STRENGTH, (float) mThunder.invoke(lvl, pt));
            rt.frame.set(INT_LE, OFF_DIMENSION_ID, dimId(lvl, is121));
            Object gr = fGameRenderer != null ? getObj(fGameRenderer, mc) : hookTarget;
            if (gr != null && mGetCam == null) mGetCam = findMethod(gr.getClass(), is121 ? "l" : "getMainCamera");
            Object cam = (gr != null && mGetCam != null) ? mGetCam.invoke(gr) : null;
            if (cam != null) {
                if (mCamPos == null) { mCamPos = findMethod(cam.getClass(), is121 ? "b" : "position"); mCamYaw = findMethod(cam.getClass(), is121 ? "e" : "yRot"); mCamPitch = findMethod(cam.getClass(), is121 ? "d" : "xRot"); }
                Object v = mCamPos != null ? mCamPos.invoke(cam) : null;
                if (v != null) {
                    if (fVecX == null) { fVecX = findField(v.getClass(), is121 ? "c" : "x"); fVecY = findField(v.getClass(), is121 ? "d" : "y"); fVecZ = findField(v.getClass(), is121 ? "e" : "z"); }
                    if (fVecX != null && fVecY != null && fVecZ != null)
                        writeCam(fVecX.getDouble(v), fVecY.getDouble(v), fVecZ.getDouble(v), mCamYaw != null ? (float) mCamYaw.invoke(cam) : 0f, mCamPitch != null ? (float) mCamPitch.invoke(cam) : 0f);
                }
            }
        } catch (Throwable ignored) {}
    }

    private void writeCam(double x, double y, double z, float yaw, float pitch) {
        rt.frame.set(DOUBLE_LE, OFF_PREV_CAM_POS, rt.frame.get(DOUBLE_LE, OFF_CAM_POS));
        rt.frame.set(DOUBLE_LE, OFF_PREV_CAM_POS + 8, rt.frame.get(DOUBLE_LE, OFF_CAM_POS + 8));
        rt.frame.set(DOUBLE_LE, OFF_PREV_CAM_POS + 16, rt.frame.get(DOUBLE_LE, OFF_CAM_POS + 16));
        rt.frame.set(DOUBLE_LE, OFF_CAM_POS, x); rt.frame.set(DOUBLE_LE, OFF_CAM_POS + 8, y); rt.frame.set(DOUBLE_LE, OFF_CAM_POS + 16, z);
        rt.frame.set(FLOAT_LE, OFF_CAM_YAW, yaw); rt.frame.set(FLOAT_LE, OFF_CAM_PITCH, pitch);
        rt.frame.set(INT_LE, OFF_PLAYER_BLOCK_POS, (int) Math.floor(x));
        rt.frame.set(INT_LE, OFF_PLAYER_BLOCK_POS + 4, (int) Math.floor(y));
        rt.frame.set(INT_LE, OFF_PLAYER_BLOCK_POS + 8, (int) Math.floor(z));
    }

    private void writeWorldMatrices(Object target, Object mv, Object proj) {
        float depthFar = 256f;
        if (!is121 && (mv == null || proj == null)) try {
            Object gr = (fGameRenderer != null && mc != null) ? getObj(fGameRenderer, mc) : target;
            if (gr != null && mGetGameState == null) mGetGameState = findMethod(gr.getClass(), "getGameRenderState");
            Object gs = (gr != null && mGetGameState != null) ? mGetGameState.invoke(gr) : null;
            if (gs != null && fLevelState == null) fLevelState = findField(gs.getClass(), "levelRenderState");
            Object ls = getObj(fLevelState, gs);
            if (ls != null && fCamState == null) fCamState = findField(ls.getClass(), "cameraRenderState");
            Object cs = getObj(fCamState, ls);
            if (cs != null) {
                if (fViewRot == null) { fViewRot = findField(cs.getClass(), "viewRotationMatrix"); fProjMat = findField(cs.getClass(), "projectionMatrix"); fDepthFar = findField(cs.getClass(), "depthFar"); }
                if (mv == null) mv = getObj(fViewRot, cs);
                if (proj == null) proj = getObj(fProjMat, cs);
                if (fDepthFar != null) { float df = fDepthFar.getFloat(cs); if (df > 0.05f) depthFar = df; }
            }
        } catch (Throwable ignored) {}
        writeMatrixPair(mv, OFF_GBUFFER_MV, OFF_GBUFFER_MV_INV, OFF_BLOOD_UBO, OFF_BLOOD_UBO + 64L);
        writeMatrixPair(proj, OFF_GBUFFER_PROJ, OFF_GBUFFER_PROJ_INV, OFF_BLOOD_UBO + 128L, OFF_BLOOD_UBO + 192L);
        int w = Math.max(1, rt.frame.get(INT_LE, OFF_FB_WIDTH)), h = Math.max(1, rt.frame.get(INT_LE, OFF_FB_HEIGHT));
        rt.frame.set(FLOAT_LE, OFF_BLOOD_UBO + 512L, (float) rt.frame.get(DOUBLE_LE, OFF_CAM_POS));
        rt.frame.set(FLOAT_LE, OFF_BLOOD_UBO + 516L, (float) rt.frame.get(DOUBLE_LE, OFF_CAM_POS + 8L));
        rt.frame.set(FLOAT_LE, OFF_BLOOD_UBO + 520L, (float) rt.frame.get(DOUBLE_LE, OFF_CAM_POS + 16L));
        rt.frame.set(FLOAT_LE, OFF_BLOOD_UBO + 524L, 0f);
        rt.frame.set(FLOAT_LE, OFF_BLOOD_UBO + 544L, (float) w); rt.frame.set(FLOAT_LE, OFF_BLOOD_UBO + 548L, (float) h);
        rt.frame.set(FLOAT_LE, OFF_BLOOD_UBO + 552L, 1f / w); rt.frame.set(FLOAT_LE, OFF_BLOOD_UBO + 556L, 1f / h);
        rt.frame.set(FLOAT_LE, OFF_BLOOD_UBO + 560L, 0.05f); rt.frame.set(FLOAT_LE, OFF_BLOOD_UBO + 564L, depthFar);
        rt.frame.set(FLOAT_LE, OFF_BLOOD_UBO + 568L, 0f); rt.frame.set(FLOAT_LE, OFF_BLOOD_UBO + 572L, 0f);
    }

    private void writeMatrixPair(Object mat, long hfOff, long hfInvOff, long uboOff, long uboInvOff) {
        if (mat == null) return;
        writeMatrix(mat, hfOff, uboOff);
        try {
            Class<?> mc0 = mat.getClass();
            if (mMatInv == null || !mMatInv.getDeclaringClass().isInstance(mat)) mMatInv = mc0.getMethod("invert", mc0);
            if (invMat == null || invMat.getClass() != mc0) invMat = mc0.getConstructor().newInstance();
            Object inv = mMatInv.invoke(mat, invMat);
            if (inv != null) writeMatrix(inv, hfInvOff, uboInvOff);
        } catch (Throwable ignored) {}
    }

    private void writeMatrix(Object mat, long off, long uboOff) {
        if (mat == null) return;
        try {
            if (mMatGet == null || !mMatGet.getDeclaringClass().isInstance(mat)) mMatGet = mat.getClass().getMethod("get", float[].class);
            mMatGet.invoke(mat, (Object) matBuf);
            for (int i = 0; i < 16; i++) { float v = matBuf[i]; rt.frame.set(FLOAT_LE, off + i * 4L, v); rt.frame.set(FLOAT_LE, uboOff + i * 4L, v); }
        } catch (Throwable ignored) {}
    }

    private int glFboId(Object col, Object dep) {
        if (col == null) return 0;
        try {
            if (mTryGetDev == null && loader != null) mTryGetDev = Class.forName("com.mojang.blaze3d.systems.RenderSystem", false, loader).getMethod("tryGetDevice");
            Object dev = mTryGetDev != null ? mTryGetDev.invoke(null) : null;
            if (dev == null) return 0;
            if (mDirectState == null) mDirectState = findMethod(dev.getClass(), "directStateAccess");
            Object dsa = mDirectState != null ? mDirectState.invoke(dev) : null;
            if (dsa == null) return 0;
            if (mGlFbo == null) for (Method m : col.getClass().getMethods()) if ("getFbo".equals(m.getName()) && m.getParameterCount() == 2) { mGlFbo = m; break; }
            return mGlFbo != null ? Math.max(0, (int) mGlFbo.invoke(col, dsa, dep)) : 0;
        } catch (Throwable ignored) { return 0; }
    }

    private int[] bindWorldFbo(int fbo) {
        if (fbo <= 0 || loader == null || (fboGlChecked && mGlBindFbo == null)) return null;
        try {
            if (!fboGlChecked) { fboGlChecked = true; mGlGetInt = Class.forName("org.lwjgl.opengl.GL11", false, loader).getMethod("glGetInteger", int.class); mGlBindFbo = Class.forName("org.lwjgl.opengl.GL30", false, loader).getMethod("glBindFramebuffer", int.class, int.class); }
            int draw = (int) mGlGetInt.invoke(null, 0x8CA6), read = (int) mGlGetInt.invoke(null, 0x8CAA);
            if (draw == fbo && read == fbo) return null;
            mGlBindFbo.invoke(null, 0x8D40, fbo); return new int[] { draw, read };
        } catch (Throwable ignored) { mGlBindFbo = null; return null; }
    }
    private void restoreWorldFbo(int[] prev) { if (prev != null && mGlBindFbo != null) try { mGlBindFbo.invoke(null, 0x8CA9, prev[0]); mGlBindFbo.invoke(null, 0x8CA8, prev[1]); } catch (Throwable ignored) {} }

    private void initGlfw() {
        try {
            Class<?> g = Class.forName("org.lwjgl.glfw.GLFW", false, loader);
            mGlfwPos = g.getMethod("glfwGetCursorPos", long.class, double[].class, double[].class);
            mGlfwBtn = g.getMethod("glfwGetMouseButton", long.class, int.class);
            mGlfwKey = g.getMethod("glfwGetKey", long.class, int.class);
            mGlfwGetMode = g.getMethod("glfwGetInputMode", long.class, int.class);
            mGlfwSetMode = g.getMethod("glfwSetInputMode", long.class, int.class, int.class);
            glfwReady = true;
        } catch (Throwable ignored) {}
    }

    private long lookupGlfwProcLoader() {
        try { return Class.forName("org.lwjgl.glfw.GLFW$Functions", true, loader).getField("GetProcAddress").getLong(null); } catch (Throwable ignored) { return 0L; }
    }

    private void pollInput() {
        if (!glfwReady || winHandle == 0L) return;
        try {
            mGlfwPos.invoke(null, winHandle, mxBuf, myBuf);
            rt.frame.set(FLOAT_LE, OFF_MOUSE_X, (float) mxBuf[0]); rt.frame.set(FLOAT_LE, OFF_MOUSE_Y, (float) myBuf[0]);
            rt.frame.set(INT_LE, OFF_CURSOR_GRABBED, (int) mGlfwGetMode.invoke(null, winHandle, GLFW_CURSOR) == GLFW_CURSOR_DISABLED ? 1 : 0);
            int btns = 0;
            for (int b = 0; b < 5; b++) if ((int) mGlfwBtn.invoke(null, winHandle, b) == 1) btns |= (1 << b);
            for (int i = 0; i < 8; i++) {
                long word = 0L; int base = i << 6, lim = Math.min(64, 349 - base);
                for (int bit = 0; bit < lim; bit++) if (base + bit >= 32 && (int) mGlfwKey.invoke(null, winHandle, base + bit) == 1) word |= (1L << bit);
                long diff = word ^ prevKeys[i];
                if (diff != 0L) {
                    prevKeys[i] = word; rt.frame.set(LONG_LE, OFF_KEY_BITMAP + i * 8L, word);
                    for (int bit = 0; bit < lim; bit++) if ((diff & (1L << bit)) != 0L) rt.pushEvent(EV_KEY, 0, base + bit, (int) ((word >>> bit) & 1L), 0);
                }
            }
            rt.frame.set(INT_LE, OFF_MOUSE_BUTTONS, btns);
            int diff = btns ^ prevButtons;
            for (int b = 0; b < 5; b++) if ((diff & (1 << b)) != 0) rt.pushEvent(EV_MOUSE_BTN, 0, b, (btns >> b) & 1, 0);
            prevButtons = btns;
        } catch (Throwable ignored) {}
    }

    private void disablePauseOnLostFocus() {
        try {
            Object opt = getObj(fOptions, mc); if (opt == null) return;
            if (fPause == null) fPause = findField(opt.getClass(), is121 ? "n" : "pauseOnLostFocus");
            if (fPause != null) fPause.setBoolean(opt, false);
        } catch (Throwable ignored) {}
    }

    public boolean isVirtualInputActive() { return virtualInputActive; }
    public int applyOut(int flags) {
        int fog = rt.frame.get(INT_LE, HF_OUT_FOG_RGBA); if (fog != lastFrameFog) { lastFrameFog = fog; MarrowBridge.fogOverrideRgba = fog; }
        if ((flags & OUT_BAKE_ICONS) != 0) content.flushIconBakes(loader, mc, is121);
        if ((flags & OUT_UNGRAB_CURSOR) != 0) setCursorGrab(false); else if ((flags & OUT_GRAB_CURSOR) != 0) setCursorGrab(true);
        boolean moveOvr = (flags & OUT_MOVEMENT_OVERRIDE) != 0; int mf = moveOvr ? rt.frame.get(INT_LE, HF_OUT_MOVE_FLAGS) : 0;
        if (moveOvr) applyVirtualMovement(mf);
        if ((flags & OUT_SET_ANGLES) != 0 || (mf & MOVE_SET_ANGLES) != 0) applyPlayerAngles(rt.frame.get(FLOAT_LE, OFF_OUT_FREECAM_YAW_PITCH), rt.frame.get(FLOAT_LE, OFF_OUT_FREECAM_YAW_PITCH + 4L));
        if ((flags & OUT_QUIT) != 0 && mStop != null && mc != null) try { mStop.invoke(mc); } catch (Throwable ignored) {}
        return flags;
    }
    private int consumeFrameOut() { int c = rt.frame.get(INT_LE, OFF_OUT_FLAGS), b = c & (OUT_MOVEMENT_OVERRIDE | OUT_SET_ANGLES); if (b != 0) rt.frame.set(INT_LE, OFF_OUT_FLAGS, c & ~b); return b; }
    private boolean synthKey(int code) { int w = code >>> 6; return ((rt.frame.get(LONG_LE, OFF_KEY_BITMAP + w * 8L) & ~prevKeys[w]) & (1L << (code & 63))) != 0L; }
    private void applyVirtualMovement(int mf) {
        lastMoveFlags = mf;
        try {
            Object pl = getObj(fPlayer, mc);
            if (pl != null) {
                if (mSetYRot == null) bindPlayer(pl.getClass());
                float fs = rt.frame.get(FLOAT_LE, HF_OUT_MOVE_FLY_SPEED);
                if (((mf & (MOVE_ALLOW_FLIGHT | MOVE_FLYING)) != 0 || fs > 0f) && mGetAb != null) {
                    Object ab = mGetAb.invoke(pl);
                    if (ab != null) {
                        if (fAbMayfly == null) { fAbMayfly = findField(ab.getClass(), is121 ? "c" : "mayfly"); fAbFlying = findField(ab.getClass(), is121 ? "b" : "flying"); mAbFlySpd = findMethodF(ab.getClass(), is121 ? "a" : "setFlyingSpeed"); }
                        if ((mf & MOVE_ALLOW_FLIGHT) != 0 && fAbMayfly != null) fAbMayfly.setBoolean(ab, true);
                        if ((mf & MOVE_FLYING) != 0 && fAbFlying != null) fAbFlying.setBoolean(ab, true);
                        if (fs > 0f && Float.isFinite(fs) && mAbFlySpd != null) mAbFlySpd.invoke(ab, fs);
                    }
                }
                if ((mf & MOVE_SET_THRUST) != 0 && mSetDelta != null) {
                    float tx = rt.frame.get(FLOAT_LE, HF_OUT_MOVE_THRUST), ty = rt.frame.get(FLOAT_LE, HF_OUT_MOVE_THRUST + 4L), tz = rt.frame.get(FLOAT_LE, HF_OUT_MOVE_THRUST + 8L);
                    if (Float.isFinite(tx) && Float.isFinite(ty) && Float.isFinite(tz)) mSetDelta.invoke(pl, (double) tx, (double) ty, (double) tz);
                }
            }
            int mb = rt.frame.get(INT_LE, OFF_MOUSE_BUTTONS) & ~prevButtons;
            int mask = (((mf & MOVE_FORWARD) != 0 || synthKey(87)) ? 1 : 0) | (((mf & MOVE_BACK) != 0 || synthKey(83)) ? 2 : 0) | (((mf & MOVE_LEFT) != 0 || synthKey(65)) ? 4 : 0) | (((mf & MOVE_RIGHT) != 0 || synthKey(68)) ? 8 : 0)
                | (((mf & MOVE_JUMP) != 0 || synthKey(32)) ? 16 : 0) | (((mf & MOVE_SNEAK) != 0 || synthKey(340)) ? 32 : 0) | (((mf & MOVE_SPRINT) != 0 || synthKey(341)) ? 64 : 0) | (((mf & MOVE_ATTACK) != 0 || (mb & 1) != 0) ? 128 : 0) | (((mf & MOVE_USE) != 0 || (mb & 2) != 0) ? 256 : 0);
            if (mask != 0 || virtualInputActive) { setBotKeys(mask, pl); virtualInputActive = (mask != 0); }
            for (int s = 0; s < 9; s++) if (synthKey(49 + s)) { ContentBridge.selectHotbar(mc, s, is121); break; }
        } catch (Throwable ignored) {}
    }
    private void setBotKeys(int mask, Object pl) throws Throwable {
        lastBotKeys = mask; Object opt = getObj(fOptions, mc);
        if (opt != null) {
            if (fBotKeys == null) {
                String[] ns = is121 ? new String[] { "w", "y", "x", "z", "A", "B", "C", "H", "G" } : new String[] { "keyUp", "keyDown", "keyLeft", "keyRight", "keyJump", "keyShift", "keySprint", "keyAttack", "keyUse" };
                fBotKeys = new Field[9]; for (int i = 0; i < 9; i++) fBotKeys[i] = findField(opt.getClass(), ns[i]);
            }
            for (int i = 0; i < 9; i++) {
                if (fBotKeys[i] == null) continue; Object km = fBotKeys[i].get(opt); if (km == null) continue;
                if (mKeyDown == null) { mKeyDown = fBotKeys[i].getType().getMethod(is121 ? "a" : "setDown", boolean.class); mKeyDown.setAccessible(true); }
                mKeyDown.invoke(km, (mask & (1 << i)) != 0);
            }
        }
        boolean atk = (mask & 128) != 0, use = (mask & 256) != 0;
        if (pl != null && getObj(fScreen, mc) == null) { if (atk && !prevBotAtk && mStartAttack != null) mStartAttack.invoke(mc); if (use && !prevBotUse && mStartUse != null) mStartUse.invoke(mc); }
        prevBotAtk = atk; prevBotUse = use;
    }
    private void releaseVirtualInput() {
        virtualInputActive = false; try { setBotKeys(0, null); } catch (Throwable ignored) {}
        for (int i = 0; i < 8; i++) rt.frame.set(LONG_LE, OFF_KEY_BITMAP + i * 8L, prevKeys[i]);
        rt.frame.set(INT_LE, OFF_MOUSE_BUTTONS, prevButtons);
    }
    private void applyPlayerAngles(float yaw, float pitch) {
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) return;
        float p = Math.max(-90f, Math.min(90f, pitch)); lastBotYaw = yaw; lastBotPitch = p;
        try {
            Object pl = getObj(fPlayer, mc); if (pl == null) return; if (mSetYRot == null) bindPlayer(pl.getClass());
            if (mSetYRot != null) mSetYRot.invoke(pl, yaw); if (mSetXRot != null) mSetXRot.invoke(pl, p); if (mSetYHeadRot != null) mSetYHeadRot.invoke(pl, yaw);
        } catch (Throwable ignored) {}
    }
    private void bindPlayer(Class<?> pc) {
        mSetYRot = findMethodF(pc, is121 ? "t" : "setYRot"); mSetXRot = findMethodF(pc, is121 ? "u" : "setXRot"); mSetYHeadRot = findMethodF(pc, is121 ? "o" : "setYHeadRot"); mGetAb = findMethod(pc, is121 ? "fZ" : "getAbilities");
        try { mSetDelta = pc.getMethod(is121 ? "n" : "setDeltaMovement", double.class, double.class, double.class); mSetDelta.setAccessible(true); } catch (Throwable ignored) {}
    }

    private void setCursorGrab(boolean grab) {
        if (mc == null) return;
        try {
            Object cur = getObj(fScreen, mc);
            if (!grab) {
                if (cur == null && (fLevel == null || getObj(fLevel, mc) != null)) {
                    if (cursorScreen == null) cursorScreen = buildCursorScreen();
                    if (cursorScreen != null && mSetScreen != null) { mSetScreen.invoke(mc, cursorScreen); return; }
                }
                if (glfwReady && winHandle != 0L) mGlfwSetMode.invoke(null, winHandle, GLFW_CURSOR, GLFW_CURSOR_NORMAL);
            } else if (cursorScreen != null && cur == cursorScreen && mSetScreen != null) mSetScreen.invoke(mc, (Object) null);
            else if (cur == null && glfwReady && winHandle != 0L) mGlfwSetMode.invoke(null, winHandle, GLFW_CURSOR, GLFW_CURSOR_DISABLED);
        } catch (Throwable ignored) {}
    }

    public static byte[] generateCursorScreen(boolean v121) {
        ClassDesc cdSup = ClassDesc.ofInternalName(v121 ? "fod" : "net/minecraft/client/gui/screens/Screen"), cdSelf = ClassDesc.of("com.marrow.host.MarrowCursorScreen");
        ClassDesc cdMc = ClassDesc.ofInternalName(v121 ? "fgo" : "net/minecraft/client/Minecraft"), cdGfx = ClassDesc.ofInternalName(v121 ? "fhz" : "net/minecraft/client/gui/GuiGraphicsExtractor");
        MethodTypeDesc ctorD = MethodTypeDesc.of(CD_void, ClassDesc.ofInternalName(v121 ? "wz" : "net/minecraft/network/chat/Component"));
        MethodTypeDesc bgD = MethodTypeDesc.of(CD_void, cdGfx, CD_int, CD_int, CD_float), blurD = v121 ? MethodTypeDesc.of(CD_void, CD_float) : MethodTypeDesc.of(CD_void, cdGfx);
        String closeN = v121 ? "d" : "onClose";
        return ClassFile.of().build(cdSelf, cb -> {
            cb.withSuperclass(cdSup).withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
            cb.withMethodBody("<init>", ctorD, ClassFile.ACC_PUBLIC, b -> b.aload(0).aload(1).invokespecial(cdSup, "<init>", ctorD).return_());
            cb.withMethodBody(v121 ? "k" : "isPauseScreen", MethodTypeDesc.of(CD_boolean), ClassFile.ACC_PUBLIC, b -> b.iconst_0().ireturn());
            cb.withMethodBody(v121 ? "b" : "extractBackground", bgD, ClassFile.ACC_PUBLIC, b -> b.return_());
            cb.withMethodBody(v121 ? "a" : "extractBlurredBackground", blurD, ClassFile.ACC_PROTECTED, b -> b.return_());
            cb.withMethodBody(v121 ? "c" : "repositionElements", MTD_void, ClassFile.ACC_PROTECTED, b -> b.return_());
            cb.withMethodBody(v121 ? "aI_" : "setInitialFocus", MTD_void, ClassFile.ACC_PROTECTED, b -> b.return_());
            cb.withMethodBody(closeN, MTD_void, ClassFile.ACC_PUBLIC, b -> {
                var end = b.newLabel();
                b.aload(0).getfield(cdSelf, v121 ? "l" : "minecraft", cdMc).ifnull(end).aload(0).invokespecial(cdSup, closeN, MTD_void).labelBinding(end).return_();
            });
        });
    }

    private Object buildCursorScreen() {
        try {
            byte[] bytes = generateCursorScreen(is121);
            Class<?> cls = new ClassLoader(loader) { Class<?> def(byte[] b) { return defineClass("com.marrow.host.MarrowCursorScreen", b, 0, b.length); } }.def(bytes);
            Class<?> cc = Class.forName(is121 ? "wz" : "net.minecraft.network.chat.Component", true, loader);
            return cls.getConstructor(cc).newInstance(cc.getMethod(is121 ? "i" : "empty").invoke(null));
        } catch (Throwable ignored) { return null; }
    }

    private static Method findMethod(Class<?> c, String n) { try { Method m = c.getMethod(n); m.setAccessible(true); return m; } catch (Throwable ignored) { return null; } }
    private static Method findDeclaredMethod(Class<?> c, String n) { for (Class<?> k = c; k != null; k = k.getSuperclass()) { try { Method m = k.getDeclaredMethod(n); m.setAccessible(true); return m; } catch (NoSuchMethodException ignored) {} } return null; }
    private static Method findMethodF(Class<?> c, String n) { try { Method m = c.getMethod(n, float.class); m.setAccessible(true); return m; } catch (Throwable ignored) { return null; } }
    private static Method findMethod1(Class<?> c, String n, String p) { for (Method m : c.getMethods()) if (m.getName().equals(n) && m.getParameterCount() == 1 && m.getParameterTypes()[0].getName().equals(p)) { m.setAccessible(true); return m; } return null; }
    private static Field findField(Class<?> c, String n) { for (Class<?> k = c; k != null; k = k.getSuperclass()) { try { Field f = k.getDeclaredField(n); f.setAccessible(true); return f; } catch (NoSuchFieldException ignored) {} } return null; }
    private static int getInt(Field f, Object o) throws Throwable { return f != null ? f.getInt(o) : 0; }
    private static Object getObj(Field f, Object o) throws Throwable { return (f != null && o != null) ? f.get(o) : null; }
    private static int callInt(Method m, Object o) throws Throwable { return m != null ? (int) m.invoke(o) : 0; }
}
