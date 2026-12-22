package com.marrow.host;

import com.marrow.bridge.MarrowBridge;
import java.lang.classfile.ClassFile;
import java.lang.constant.*;
import java.lang.reflect.*;
import static com.marrow.host.HostAbi.*;
import static java.lang.constant.ConstantDescs.*;

public final class AdapterRegistry implements MarrowBridge.Dispatcher {
    private static final int GLFW_CURSOR = 0x00033001, GLFW_CURSOR_NORMAL = 0x00034001, GLFW_CURSOR_DISABLED = 0x00034003;
    private final NativeRuntime rt;
    private final HostServer server;
    private final float[] matBuf = new float[16];
    private final double[] mxBuf = new double[1], myBuf = new double[1];
    private final long[] prevKeys = new long[8];
    private int prevButtons, mcVer;
    private Object mc, cursorScreen;
    private ClassLoader loader;
    private boolean vanilla121, sodium, handlesReady, glfwReady, lwjglxReady;
    private long winHandle, frameIdx, lastFrameNs;

    private Method mGetRt, mGetWin, mWinHandle, mWinW, mWinH, mWinSW, mWinSH, mWinScale;
    private Method mRtColor, mRtDepth, mGlId, mWorldTime, mRain, mThunder, mSetScreen, mStop;
    private Method mMatGet, mCamPos, mCamYaw, mCamPitch, mGetCam;
    private Method mGlfwPos, mGlfwBtn, mGlfwKey, mGlfwGetMode, mGlfwSetMode;
    private Method mMxCreated, mMxX, mMxY, mMxWheel, mMxBtn, mMxGrab, mKbCreated, mKbDown;
    private Field fRtFbo, fRtW, fRtH, fLevel, fPlayer, fOptions, fPause, fScreen, fGameRenderer;
    private Field fDispW, fDispH, fFbColor, fFbDepth, fPx, fPy, fPz, fYaw, fPitch, fVecX, fVecY, fVecZ;

    public AdapterRegistry(NativeRuntime rt) { this.rt = rt; this.server = new HostServer(rt); }

    @Override public int onHook(long hookBit) { return applyOut(rt.dispatch(hookBit)); }
    @Override public void onServerTick(Object srv) { server.onServerTick(srv); }
    @Override public void onPlayerJoin(Object p) { server.onPlayerJoin(p); }
    @Override public void onPlayerLeave(Object p) { server.onPlayerLeave(p); }
    @Override public void onNetC2S(Object pkt) { server.onNetC2S(pkt); }
    @Override public void onShutdown(Object mcInst) { server.shutdown(); rt.shutdown(); }
    @Override public void onFrameEnd(Object mcInst) { applyOut(rt.dispatchIfActive(HOOK_FRAME_END)); }

    @Override
    public void onInit(Object mcInst, int tag) {
        if (mcInst == null) return;
        this.mc = mcInst; this.loader = mcInst.getClass().getClassLoader();
        detectVersion(tag);
        resolveHandles();
        int flags = rt.frame.get(INT_LE, OFF_HOST_FLAGS)
            | (rt.headless ? HOST_HEADLESS : 0) | (rt.agent ? HOST_AGENT : 0) | (sodium ? HOST_SODIUM : 0)
            | (System.getProperty("os.name", "").toLowerCase().contains("mac") ? HOST_MACOS : 0)
            | (mcVer == MC_26_1_2 ? HOST_CORE_GL : 0);
        rt.frame.set(INT_LE, OFF_MC_VERSION_ID, mcVer);
        rt.frame.set(INT_LE, OFF_HOST_FLAGS, flags);
        rt.frame.set(INT_LE, OFF_DEPTH_IS_RBO, mcVer == MC_1_7_10 ? 1 : 0);
        if (rt.agent) disablePauseOnLostFocus();
        extractTarget();
        rt.init(mcVer == MC_1_7_10 ? 0L : lookupGlfwProcLoader());
        lastFrameNs = System.nanoTime();
    }

    @Override
    public void onTick(Object mcInst, int tag) {
        if (mc == null) onInit(mcInst, tag);
        if (rt.agent) disablePauseOnLostFocus();
        if (!rt.isInitialized()) return;
        rt.frame.set(LONG_LE, OFF_WALL_TIME_NS, System.nanoTime() - rt.startNs);
        if (rt.agent) applyOut(rt.pollControl());
        pollInput();
        rt.drainCommands((op, fl, p) -> { if (op == CMD_CURSOR) setCursorGrab(fl == 0); });
        applyOut(rt.dispatchIfActive(HOOK_CLIENT_TICK));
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
        extractTarget(); extractWorld(target, 0f);
        writeMatrix(mv, OFF_GBUFFER_MV); writeMatrix(proj, OFF_GBUFFER_PROJ);
        applyOut(rt.dispatch(HOOK_WORLD_POST));
    }

    @Override
    public void onHud(Object target, float pt, int tag) {
        if (!rt.isInitialized()) return;
        rt.frame.set(FLOAT_LE, OFF_PARTIAL_TICK, pt);
        extractTarget(); pollInput();
        applyOut(rt.dispatch(HOOK_HUD_2D));
    }

    private void detectVersion(int tag) {
        if (tag == MC_1_7_10) { mcVer = MC_1_7_10; return; }
        if (tag == TAG_1_21_1_VANILLA) { mcVer = MC_1_21_1; vanilla121 = true; return; }
        try {
            Object w = mc.getClass().getMethod("getWindow").invoke(mc);
            mcVer = (w != null && findMethod(w.getClass(), "handle") != null) ? MC_26_1_2 : MC_1_21_1;
        } catch (Throwable ignored) { mcVer = MC_26_1_2; }
        if (mcVer == MC_1_21_1) {
            try { Class.forName("net.caffeinemc.mods.sodium.client.SodiumClientMod", false, loader); sodium = true; } catch (Throwable ignored) {}
        }
    }

    private void resolveHandles() {
        if (handlesReady || mc == null) return;
        handlesReady = true; Class<?> c = mc.getClass();
        if (mcVer == MC_1_7_10) {
            mGetRt = findMethod(c, "func_147110_a"); fDispW = findField(c, "field_71443_c"); fDispH = findField(c, "field_71440_d");
            fLevel = findField(c, "field_71441_e"); fPlayer = findField(c, "field_71439_g"); fOptions = findField(c, "field_71474_y");
            fScreen = findField(c, "field_71462_r"); mSetScreen = findMethod1(c, "func_147108_a", null); mStop = findMethod(c, "func_71400_g");
            initLwjglx();
        } else if (vanilla121) {
            mGetRt = findMethod(c, "h"); mGetWin = findMethod(c, "aM"); fLevel = findField(c, "r"); fPlayer = findField(c, "s");
            fOptions = findField(c, "m"); fScreen = findField(c, "y"); mSetScreen = findMethod1(c, "a", "fod"); mStop = findMethod(c, "close");
            initGlfw();
        } else {
            mGetRt = findMethod(c, "getMainRenderTarget"); mGetWin = findMethod(c, "getWindow"); fLevel = findField(c, "level");
            fPlayer = findField(c, "player"); fOptions = findField(c, "options"); fScreen = findField(c, "screen");
            fGameRenderer = findField(c, "gameRenderer"); mSetScreen = findMethod1(c, "setScreen", "net.minecraft.client.gui.screens.Screen");
            mStop = findMethod(c, "stop");
            initGlfw();
        }
    }

    private void extractTarget() {
        if (mc == null) return;
        try {
            Object t = mGetRt != null ? mGetRt.invoke(mc) : null;
            if (mcVer == MC_1_7_10) {
                int w = getInt(fDispW, mc), h = getInt(fDispH, mc);
                rt.frame.set(INT_LE, OFF_FB_WIDTH, w); rt.frame.set(INT_LE, OFF_FB_HEIGHT, h);
                rt.frame.set(INT_LE, OFF_WIN_WIDTH, w); rt.frame.set(INT_LE, OFF_WIN_HEIGHT, h);
                rt.frame.set(INT_LE, OFF_DEPTH_IS_RBO, 1);
                if (t != null) {
                    if (fRtFbo == null) { fRtFbo = findField(t.getClass(), "field_147616_f"); fFbColor = findField(t.getClass(), "field_147617_g"); fFbDepth = findField(t.getClass(), "field_147624_h"); }
                    rt.frame.set(INT_LE, OFF_MAIN_FBO_ID, getInt(fRtFbo, t)); rt.frame.set(INT_LE, OFF_MAIN_COLOR_TEX, getInt(fFbColor, t)); rt.frame.set(INT_LE, OFF_MAIN_DEPTH_TEX, getInt(fFbDepth, t));
                }
            } else {
                Object win = mGetWin != null ? mGetWin.invoke(mc) : null;
                if (win != null) {
                    if (mWinHandle == null) bindWindow(win.getClass());
                    winHandle = mWinHandle != null ? (long) mWinHandle.invoke(win) : 0L;
                    rt.frame.set(INT_LE, OFF_FB_WIDTH, callInt(mWinW, win)); rt.frame.set(INT_LE, OFF_FB_HEIGHT, callInt(mWinH, win));
                    rt.frame.set(INT_LE, OFF_WIN_WIDTH, callInt(mWinSW, win)); rt.frame.set(INT_LE, OFF_WIN_HEIGHT, callInt(mWinSH, win));
                    if (mWinScale != null) rt.frame.set(FLOAT_LE, OFF_GUI_SCALE, ((Number) mWinScale.invoke(win)).floatValue());
                }
                rt.frame.set(INT_LE, OFF_DEPTH_IS_RBO, 0);
                if (t != null && mcVer == MC_26_1_2) {
                    if (mRtColor == null) { mRtColor = findMethod(t.getClass(), "getColorTexture"); mRtDepth = findMethod(t.getClass(), "getDepthTexture"); }
                    rt.frame.set(INT_LE, OFF_MAIN_FBO_ID, 0); rt.frame.set(INT_LE, OFF_MAIN_COLOR_TEX, glTexId(mRtColor.invoke(t))); rt.frame.set(INT_LE, OFF_MAIN_DEPTH_TEX, glTexId(mRtDepth.invoke(t)));
                } else if (t != null) {
                    if (fRtFbo == null) {
                        fRtFbo = findField(t.getClass(), vanilla121 ? "h" : "frameBufferId");
                        fRtW = findField(t.getClass(), vanilla121 ? "c" : "viewWidth"); fRtH = findField(t.getClass(), vanilla121 ? "d" : "viewHeight");
                        mRtColor = findMethod(t.getClass(), vanilla121 ? "f" : "getColorTextureId"); mRtDepth = findMethod(t.getClass(), vanilla121 ? "g" : "getDepthTextureId");
                    }
                    rt.frame.set(INT_LE, OFF_MAIN_FBO_ID, getInt(fRtFbo, t)); rt.frame.set(INT_LE, OFF_MAIN_COLOR_TEX, callInt(mRtColor, t)); rt.frame.set(INT_LE, OFF_MAIN_DEPTH_TEX, callInt(mRtDepth, t));
                    if (rt.frame.get(INT_LE, OFF_FB_WIDTH) <= 0) { rt.frame.set(INT_LE, OFF_FB_WIDTH, getInt(fRtW, t)); rt.frame.set(INT_LE, OFF_FB_HEIGHT, getInt(fRtH, t)); }
                }
            }
            Object scr = getObj(fScreen, mc);
            rt.frame.set(INT_LE, OFF_MC_SCREEN_OPEN, (scr != null && scr != cursorScreen) ? 1 : 0);
        } catch (Throwable ignored) {}
    }

    private void bindWindow(Class<?> wc) {
        if (vanilla121) { mWinHandle = findMethod(wc, "j"); mWinW = findMethod(wc, "l"); mWinH = findMethod(wc, "m"); mWinSW = findMethod(wc, "n"); mWinSH = findMethod(wc, "o"); mWinScale = findMethod(wc, "t"); }
        else { mWinHandle = findMethod(wc, mcVer == MC_26_1_2 ? "handle" : "getWindow"); mWinW = findMethod(wc, "getWidth"); mWinH = findMethod(wc, "getHeight"); mWinSW = findMethod(wc, "getScreenWidth"); mWinSH = findMethod(wc, "getScreenHeight"); mWinScale = findMethod(wc, "getGuiScale"); }
    }

    private int glTexId(Object gpuTex) throws Throwable {
        if (gpuTex == null) return 0;
        if (mGlId == null) mGlId = findMethod(gpuTex.getClass(), "glId");
        return mGlId != null ? (int) mGlId.invoke(gpuTex) : 0;
    }

    private void extractWorld(Object hookTarget, float pt) {
        try {
            Object lvl = getObj(fLevel, mc);
            if (lvl != null) {
                if (mWorldTime == null) {
                    mWorldTime = findMethod(lvl.getClass(), mcVer == MC_26_1_2 ? "getDefaultClockTime" : mcVer == MC_1_7_10 ? "func_72820_D" : vanilla121 ? "aa" : "getDayTime");
                    mRain = findMethodF(lvl.getClass(), mcVer == MC_1_7_10 ? "func_72867_j" : vanilla121 ? "d" : "getRainLevel");
                    mThunder = findMethodF(lvl.getClass(), mcVer == MC_1_7_10 ? "func_72819_i" : vanilla121 ? "b" : "getThunderLevel");
                }
                if (mWorldTime != null) rt.frame.set(LONG_LE, OFF_WORLD_TIME_TICKS, (long) mWorldTime.invoke(lvl));
                if (mRain != null) rt.frame.set(FLOAT_LE, OFF_RAIN_STRENGTH, (float) mRain.invoke(lvl, pt));
                if (mThunder != null) rt.frame.set(FLOAT_LE, OFF_THUNDER_STRENGTH, (float) mThunder.invoke(lvl, pt));
            }
            if (mcVer == MC_1_7_10) {
                Object p = getObj(fPlayer, mc);
                if (p != null) {
                    if (fPx == null) { Class<?> pc = p.getClass(); fPx = findField(pc, "field_70165_t"); fPy = findField(pc, "field_70163_u"); fPz = findField(pc, "field_70161_v"); fYaw = findField(pc, "field_70177_z"); fPitch = findField(pc, "field_70125_A"); }
                    writeCam(fPx.getDouble(p), fPy.getDouble(p), fPz.getDouble(p), fYaw.getFloat(p), fPitch.getFloat(p));
                }
            } else if (!vanilla121) {
                Object gr = fGameRenderer != null ? getObj(fGameRenderer, mc) : hookTarget;
                Object cam = gr != null ? ((mGetCam != null ? mGetCam : (mGetCam = findMethod(gr.getClass(), "getMainCamera"))) != null ? mGetCam.invoke(gr) : null) : null;
                if (cam != null) {
                    if (mCamPos == null) { mCamPos = findMethod(cam.getClass(), "position"); mCamYaw = findMethod(cam.getClass(), "yRot"); mCamPitch = findMethod(cam.getClass(), "xRot"); }
                    Object v = mCamPos != null ? mCamPos.invoke(cam) : null;
                    if (v != null) {
                        if (fVecX == null) { fVecX = findField(v.getClass(), "x"); fVecY = findField(v.getClass(), "y"); fVecZ = findField(v.getClass(), "z"); }
                        writeCam(fVecX.getDouble(v), fVecY.getDouble(v), fVecZ.getDouble(v), mCamYaw != null ? (float) mCamYaw.invoke(cam) : 0f, mCamPitch != null ? (float) mCamPitch.invoke(cam) : 0f);
                    }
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
    }

    private void writeMatrix(Object mat, long off) {
        if (mat == null) return;
        try {
            if (mMatGet == null) mMatGet = mat.getClass().getMethod("get", float[].class);
            mMatGet.invoke(mat, (Object) matBuf);
            for (int i = 0; i < 16; i++) rt.frame.set(FLOAT_LE, off + i * 4L, matBuf[i]);
        } catch (Throwable ignored) {}
    }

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

    private void initLwjglx() {
        try {
            Class<?> m = Class.forName("org.lwjglx.input.Mouse", false, loader), k = Class.forName("org.lwjglx.input.Keyboard", false, loader);
            mMxCreated = m.getMethod("isCreated"); mMxX = m.getMethod("getX"); mMxY = m.getMethod("getY");
            mMxWheel = m.getMethod("getDWheel"); mMxBtn = m.getMethod("isButtonDown", int.class); mMxGrab = m.getMethod("isGrabbed");
            mKbCreated = k.getMethod("isCreated"); mKbDown = k.getMethod("isKeyDown", int.class);
            lwjglxReady = true;
        } catch (Throwable ignored) {}
    }

    private long lookupGlfwProcLoader() {
        try { return Class.forName("org.lwjgl.glfw.GLFW$Functions", false, loader).getField("GetProcAddress").getLong(null); } catch (Throwable ignored) { return 0L; }
    }

    private void pollInput() {
        try {
            int btns = 0;
            if (mcVer == MC_1_7_10) {
                if (!lwjglxReady || !(boolean) mMxCreated.invoke(null)) return;
                rt.frame.set(FLOAT_LE, OFF_MOUSE_X, ((Number) mMxX.invoke(null)).floatValue());
                rt.frame.set(FLOAT_LE, OFF_MOUSE_Y, rt.frame.get(INT_LE, OFF_FB_HEIGHT) - ((Number) mMxY.invoke(null)).floatValue());
                int dw = ((Number) mMxWheel.invoke(null)).intValue();
                if (dw != 0) rt.frame.set(FLOAT_LE, OFF_SCROLL_DY, dw / 120.0f);
                rt.frame.set(INT_LE, OFF_CURSOR_GRABBED, (boolean) mMxGrab.invoke(null) ? 1 : 0);
                for (int b = 0; b < 5; b++) if ((boolean) mMxBtn.invoke(null, b)) btns |= (1 << b);
                if ((boolean) mKbCreated.invoke(null)) syncKeys(256, code -> (boolean) mKbDown.invoke(null, code));
            } else if (glfwReady && winHandle != 0L) {
                mGlfwPos.invoke(null, winHandle, mxBuf, myBuf);
                rt.frame.set(FLOAT_LE, OFF_MOUSE_X, (float) mxBuf[0]); rt.frame.set(FLOAT_LE, OFF_MOUSE_Y, (float) myBuf[0]);
                rt.frame.set(INT_LE, OFF_CURSOR_GRABBED, (int) mGlfwGetMode.invoke(null, winHandle, GLFW_CURSOR) == GLFW_CURSOR_DISABLED ? 1 : 0);
                for (int b = 0; b < 5; b++) if ((int) mGlfwBtn.invoke(null, winHandle, b) == 1) btns |= (1 << b);
                syncKeys(349, code -> code >= 32 && (int) mGlfwKey.invoke(null, winHandle, code) == 1);
            } else return;
            rt.frame.set(INT_LE, OFF_MOUSE_BUTTONS, btns);
            int diff = btns ^ prevButtons;
            for (int b = 0; b < 5; b++) if ((diff & (1 << b)) != 0) rt.pushEvent(EV_MOUSE_BTN, 0, b, (btns >> b) & 1, 0);
            prevButtons = btns;
        } catch (Throwable ignored) {}
    }

    private interface KeyProbe { boolean down(int code) throws Throwable; }
    private void syncKeys(int max, KeyProbe probe) throws Throwable {
        for (int i = 0; i < 8; i++) {
            long word = 0L; int base = i << 6, lim = Math.min(64, max - base);
            for (int bit = 0; bit < lim; bit++) if (probe.down(base + bit)) word |= (1L << bit);
            long diff = word ^ prevKeys[i];
            if (diff != 0L) {
                prevKeys[i] = word; rt.frame.set(LONG_LE, OFF_KEY_BITMAP + i * 8L, word);
                for (int bit = 0; bit < lim; bit++) if ((diff & (1L << bit)) != 0L) rt.pushEvent(EV_KEY, 0, base + bit, (int) ((word >>> bit) & 1L), 0);
            }
        }
    }

    private void disablePauseOnLostFocus() {
        try {
            Object opt = getObj(fOptions, mc); if (opt == null) return;
            if (fPause == null) fPause = findField(opt.getClass(), mcVer == MC_1_7_10 ? "field_82881_y" : vanilla121 ? "n" : "pauseOnLostFocus");
            if (fPause != null) fPause.setBoolean(opt, false);
        } catch (Throwable ignored) {}
    }

    private int applyOut(int flags) {
        if ((flags & OUT_UNGRAB_CURSOR) != 0) setCursorGrab(false);
        else if ((flags & OUT_GRAB_CURSOR) != 0) setCursorGrab(true);
        if ((flags & OUT_QUIT) != 0 && mStop != null && mc != null) try { mStop.invoke(mc); } catch (Throwable ignored) {}
        return flags;
    }

    private void setCursorGrab(boolean grab) {
        try {
            if (!grab) {
                if (cursorScreen == null) cursorScreen = buildCursorScreen();
                if (cursorScreen != null && mSetScreen != null) { mSetScreen.invoke(mc, cursorScreen); return; }
                if (glfwReady && winHandle != 0L) mGlfwSetMode.invoke(null, winHandle, GLFW_CURSOR, GLFW_CURSOR_NORMAL);
            } else if (cursorScreen != null && getObj(fScreen, mc) == cursorScreen && mSetScreen != null) {
                mSetScreen.invoke(mc, (Object) null);
            } else if (glfwReady && winHandle != 0L) {
                mGlfwSetMode.invoke(null, winHandle, GLFW_CURSOR, GLFW_CURSOR_DISABLED);
            }
        } catch (Throwable ignored) {}
    }

    private Object buildCursorScreen() {
        try {
            String sup = mcVer == MC_1_7_10 ? "net/minecraft/client/gui/GuiScreen" : vanilla121 ? "fod" : "net/minecraft/client/gui/screens/Screen";
            String pauseM = mcVer == MC_1_7_10 ? "func_73868_f" : vanilla121 ? "k" : "isPauseScreen";
            String compCls = vanilla121 ? "wz" : "net/minecraft/network/chat/Component";
            ClassDesc cdSup = ClassDesc.ofInternalName(sup), cdSelf = ClassDesc.of("com.marrow.host.MarrowCursorScreen");
            MethodTypeDesc ctorD = mcVer == MC_1_7_10 ? MTD_void : MethodTypeDesc.of(CD_void, ClassDesc.ofInternalName(compCls));
            byte[] bytes = ClassFile.of().build(cdSelf, cb -> {
                cb.withSuperclass(cdSup).withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
                cb.withMethodBody("<init>", ctorD, ClassFile.ACC_PUBLIC, b -> { b.aload(0); if (mcVer != MC_1_7_10) b.aload(1); b.invokespecial(cdSup, "<init>", ctorD).return_(); });
                cb.withMethodBody(pauseM, MethodTypeDesc.of(CD_boolean), ClassFile.ACC_PUBLIC, b -> b.iconst_0().ireturn());
            });
            Class<?> cls = new ClassLoader(loader) { Class<?> def(byte[] b) { return defineClass("com.marrow.host.MarrowCursorScreen", b, 0, b.length); } }.def(bytes);
            if (mcVer == MC_1_7_10) return cls.getConstructor().newInstance();
            Class<?> cc = Class.forName(compCls.replace('/', '.'), true, loader);
            return cls.getConstructor(cc).newInstance(cc.getMethod(vanilla121 ? "i" : "empty").invoke(null));
        } catch (Throwable ignored) { return null; }
    }

    private static Method findMethod(Class<?> c, String n) { try { Method m = c.getMethod(n); m.setAccessible(true); return m; } catch (Throwable ignored) { return null; } }
    private static Method findMethodF(Class<?> c, String n) { try { Method m = c.getMethod(n, float.class); m.setAccessible(true); return m; } catch (Throwable ignored) { return null; } }
    private static Method findMethod1(Class<?> c, String n, String p) {
        for (Method m : c.getMethods()) if (m.getName().equals(n) && m.getParameterCount() == 1 && (p == null || m.getParameterTypes()[0].getName().equals(p))) { m.setAccessible(true); return m; }
        return null;
    }
    private static Field findField(Class<?> c, String n) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) { try { Field f = k.getDeclaredField(n); f.setAccessible(true); return f; } catch (NoSuchFieldException ignored) {} }
        return null;
    }
    private static int getInt(Field f, Object o) throws Throwable { return f != null ? f.getInt(o) : 0; }
    private static Object getObj(Field f, Object o) throws Throwable { return (f != null && o != null) ? f.get(o) : null; }
    private static int callInt(Method m, Object o) throws Throwable { return m != null ? (int) m.invoke(o) : 0; }
}