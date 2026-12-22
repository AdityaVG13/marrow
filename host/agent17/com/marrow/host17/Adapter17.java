package com.marrow.host17;

import com.marrow.bridge.MarrowBridge;
import com.marrow.bridge.MarrowBridge17;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static com.marrow.host17.Host17Abi.*;

/**
 * Pure Java 8 {@link MarrowBridge.Dispatcher} and {@link MarrowBridge17.Hooks17}
 * targeting unmodified vanilla Minecraft 1.7.10 (LWJGL 2.9.4, compatibility GL).
 */
public final class Adapter17 implements MarrowBridge.Dispatcher, MarrowBridge17.Hooks17 {
    private static final int GL_MODELVIEW_MATRIX = 0x0BA6;
    private static final int GL_PROJECTION_MATRIX = 0x0BA7;

    private static final int[] LWJGL2_TO_GLFW = buildLwjgl2ToGlfw();

    private final Host17Runtime rt;
    public final ContentBridge17 content;
    public final VirtualPack17 vpack;

    private final long[] prevKeys = new long[8];
    private final FloatBuffer mvGlBuf = ByteBuffer.allocateDirect(64).order(ORDER).asFloatBuffer();
    private final FloatBuffer projGlBuf = ByteBuffer.allocateDirect(64).order(ORDER).asFloatBuffer();
    private final float[] mvArr = new float[16];
    private final float[] projArr = new float[16];
    private final float[] invArr = new float[16];

    private volatile Object mc;
    private volatile Object serverRef;
    private volatile ClassLoader loader;
    private volatile Path mcJarPath;
    private Object cursorScreen;
    private boolean handlesReady, lwjglReady, glReady, splashDone, ownsServerInit, serverFlagSet;
    private boolean virtualInputActive, prevBotAtk, prevBotUse;
    private int prevButtons, readyFrames, lastFrameFog;
    private long frameIdx, serverTick, lastFrameNs, lastWorldFrame;

    /** Pluggable item-to-registry-ID resolver (defaults to 1.7.10 {@code adb.e} / {@code cw.c}). */
    public interface ItemIdLookup {
        String idOf(Object item);
    }

    // Telemetry exposed for self-tests.
    public int lastMoveFlags, lastBotKeys;
    public float lastBotYaw, lastBotPitch;
    public boolean quitRequested;
    public long lastHeldItemHash;
    public int lastHeldItemCount;
    public int lastClickedFace = -1;
    public int lastInteractFlags;
    public boolean lastInteractCancelled;

    private volatile ItemIdLookup itemIdLookup;
    private volatile Object itemRegistry;
    private volatile Method mItemRegName;
    private volatile boolean itemRegResolved;

    // Cached 1.7.10 reflection handles.
    private Field fWidth, fHeight, fWorld, fPlayer, fViewEntity, fScreen, fOptions, fTimer, fFbo, fInGameFocus, fResMgr;
    private Field fTimerPartial, fFboId, fFboColor, fFboDepth, fFboUseDepth, fFboW, fFboH;
    private Field fOptPause, fOptFov, fKbPressed, fFogR, fFogG, fFogB;
    private Field[] fBotKeys;
    private Method mDisplayScreen, mShutdown, mSetFocus, mSetNoFocus, mClickMouse, mRightClick, mSrvShutdown;
    private Method mKbCreated, mKbDown, mMouseCreated, mMouseDown, mMouseX, mMouseY, mMouseWheel, mMouseGrabbed, mMouseSetGrab;
    private Method mGlGetFloat, mGlClearColor, mDisplaySetLoc;
    private Constructor<?> cScaledRes;
    private Method mScaledW, mScaledH, mScaledFactor;

    public Adapter17(Host17Runtime rt) {
        this.rt = rt;
        this.content = new ContentBridge17(rt);
        this.vpack = new VirtualPack17(rt, new VirtualPack17.NamespaceSupplier() {
            @Override public java.util.Set<String> get() { return content.pack().namespaces(); }
        });
    }

    @Override
    public int onHook(long hookBit) {
        return applyOut(rt.dispatch(hookBit));
    }

    @Override
    public void onInit(Object mcInst, int versionTag) {
        if (mcInst == null) {
            return;
        }
        this.mc = mcInst;
        this.loader = mcInst.getClass().getClassLoader();
        this.mcJarPath = Host17Runtime.locateMinecraftJar(mcInst.getClass());
        resolveHandles(mcInst.getClass());

        int flags = rt.frame.getInt(OFF_HOST_FLAGS)
            | (rt.headless ? HOST_FLAG_HEADLESS : 0)
            | (rt.agent ? HOST_FLAG_AGENT : 0)
            | (System.getProperty("os.name", "").toLowerCase().contains("mac") ? HOST_FLAG_MACOS : 0);
        rt.frame.putInt(OFF_MC_VERSION_ID, MC_1_7_10);
        rt.frame.putInt(OFF_HOST_FLAGS, flags);
        if (rt.agent) {
            disablePauseOnLostFocus();
        }
        extractTarget();
        rt.streamMinecraftFonts(loader, getObj(fResMgr, mcInst), mcJarPath);
        // Pass glLoader=0: gl_dispatch.c resolves wglGetProcAddress / glXGetProcAddress / dlsym directly.
        rt.init(0L);
        lastFrameNs = System.nanoTime();
    }

    @Override
    public void onTick(Object mcInst, int tag) {
        if (mc == null && mcInst != null) {
            onInit(mcInst, tag);
        }
        if (rt.agent) {
            disablePauseOnLostFocus();
        }
        if (!rt.isInitialized()) {
            return;
        }
        rt.frame.putLong(OFF_WALL_TIME_NS, System.nanoTime() - rt.startNs);
        pollInput();
        rt.drainCommands(new Host17Runtime.CmdHandler() {
            @Override
            public void accept(int op, int fl, byte[] p) {
                if (op == CMD_CURSOR) {
                    setCursorGrab(fl == 0);
                } else {
                    content.handleCommand(op, fl, p, mc, serverRef);
                    if (op == CMD_OPEN_SCREEN) {
                        setCursorGrab(content.activeScreenId == 0);
                    }
                }
            }
        });
        int out = consumeFrameOut() | rt.dispatchIfActive(HOOK_CLIENT_TICK) | consumeFrameOut();
        applyOut(out);
        if (virtualInputActive && (out & OUT_MOVEMENT_OVERRIDE) == 0) {
            releaseVirtualInput();
        }
    }

    @Override
    public void onShutdown(Object mcInst) {
        rt.shutdown();
    }

    @Override
    public void onResize(Object target, int w, int h) {
        extractTarget();
        int fw = w > 0 ? w : rt.frame.getInt(OFF_FB_WIDTH);
        int fh = h > 0 ? h : rt.frame.getInt(OFF_FB_HEIGHT);
        if (fw > 0 && fh > 0) {
            rt.frame.putInt(OFF_FB_WIDTH, fw);
            rt.frame.putInt(OFF_FB_HEIGHT, fh);
            rt.onResize(fw, fh);
            applyOut(rt.dispatchIfActive(HOOK_RESIZE));
        }
    }

    @Override
    public void onFrameBegin(Object mcInst) {
        long now = System.nanoTime();
        float dt = lastFrameNs == 0L ? 0f : (float) ((now - lastFrameNs) * 1e-9);
        lastFrameNs = now;
        rt.frame.putLong(OFF_FRAME_INDEX, ++frameIdx);
        rt.frame.putLong(OFF_WALL_TIME_NS, now - rt.startNs);
        rt.frame.putFloat(OFF_DT_SEC, dt);
        float pt = readPartialTick();
        if (pt >= 0f) {
            rt.frame.putFloat(OFF_PARTIAL_TICK, pt);
        }
        if (rt.agent && rt.isInitialized()) {
            rt.pollControl();
        }
        applyOut(rt.dispatchIfActive(HOOK_FRAME_BEGIN));
    }

    @Override
    public void onFrameEnd(Object mcInst) {
        applyOut(rt.dispatchIfActive(HOOK_FRAME_END));
    }

    @Override
    public void onWorldPre(Object entityRenderer, float partialTick) {
        if (!rt.isInitialized()) {
            return;
        }
        rt.frame.putFloat(OFF_PARTIAL_TICK, partialTick);
        extractTarget();
        extractWorld(partialTick);
        captureGlMatrices();
        applyOut(rt.dispatchIfActive(HOOK_WORLD_GBUFFER));
    }

    @Override
    public void onWorldPost(Object target, Object mv, Object proj, int tag) {
        if (!rt.isInitialized()) {
            return;
        }
        float pt = readPartialTick();
        if (pt >= 0f) {
            rt.frame.putFloat(OFF_PARTIAL_TICK, pt);
        }
        extractTarget();
        extractWorld(pt >= 0f ? pt : 0f);
        captureGlMatrices();
        applyOut(rt.dispatchIfActive(HOOK_WORLD_RENDER_INSTANCED));
        applyOut(rt.dispatch(HOOK_WORLD_POST));
    }

    @Override
    public void onFogColor(Object entityRenderer, int rgba) {
        if (entityRenderer == null || (rgba & 0xFF) == 0) {
            return;
        }
        try {
            if (fFogR == null) {
                Class<?> c = entityRenderer.getClass();
                fFogR = findField(c, "m");
                fFogG = findField(c, "n");
                fFogB = findField(c, "o");
            }
            if (fFogR == null || fFogG == null || fFogB == null) {
                return;
            }
            float r = MarrowBridge.blendFog(fFogR.getFloat(entityRenderer), rgba, 24);
            float g = MarrowBridge.blendFog(fFogG.getFloat(entityRenderer), rgba, 16);
            float b = MarrowBridge.blendFog(fFogB.getFloat(entityRenderer), rgba, 8);
            fFogR.setFloat(entityRenderer, r);
            fFogG.setFloat(entityRenderer, g);
            fFogB.setFloat(entityRenderer, b);
            ensureGl();
            if (mGlClearColor != null) {
                mGlClearColor.invoke(null, Float.valueOf(r), Float.valueOf(g), Float.valueOf(b), Float.valueOf(0f));
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onScreenOverlay(Object screen, Object gfx, int mx, int my, float pt, int tag) {
        if (!rt.isInitialized()) {
            return;
        }
        rt.frame.putFloat(OFF_PARTIAL_TICK, pt);
        Object scr = getObj(fScreen, mc);
        rt.frame.putInt(OFF_MC_SCREEN_OPEN, (scr != null && scr != cursorScreen) ? 1 : 0);
    }

    @Override
    public void onHud(Object target, float pt, int tag) {
        if (!rt.isInitialized()) {
            return;
        }
        float actualPt = pt > 0f ? pt : readPartialTick();
        if (actualPt >= 0f) {
            rt.frame.putFloat(OFF_PARTIAL_TICK, actualPt);
        }
        extractTarget();
        if (lastWorldFrame != frameIdx) {
            extractWorld(actualPt >= 0f ? actualPt : 0f);
        }
        pollInput();
        checkSplashDone();
        applyOut(rt.dispatch(HOOK_HUD_2D));
    }

    @Override
    public void onReloadResources(Object resourceManager, Object packList) {
        ClassLoader cl = loader;
        if (cl == null && resourceManager != null) {
            cl = resourceManager.getClass().getClassLoader();
            loader = cl;
        }
        if (rt.hasClot()) {
            vpack.injectInto(packList, cl);
        }
        if (rt.isBound()) {
            rt.streamMinecraftFonts(cl, resourceManager, mcJarPath);
        }
    }

    @Override
    public void onRegisterBlocks(ClassLoader cl) {
        ClassLoader use = loader != null ? loader : cl;
        if (use == null) {
            use = Adapter17.class.getClassLoader();
        }
        content.registerBlocks(use);
    }

    @Override
    public void onRegisterItems(ClassLoader cl) {
        ClassLoader use = loader != null ? loader : cl;
        if (use == null) {
            use = Adapter17.class.getClassLoader();
        }
        content.registerItems(use);
        applyOut(rt.dispatchIfActive(HOOK_REGISTER_CONTENT));
    }

    @Override
    public void onBeforeDisplayCreate() {
        if (!rt.headless) {
            return;
        }
        try {
            ClassLoader cl = loader != null ? loader : Thread.currentThread().getContextClassLoader();
            if (mDisplaySetLoc == null && cl != null) {
                mDisplaySetLoc = Class.forName("org.lwjgl.opengl.Display", false, cl)
                    .getMethod("setLocation", int.class, int.class);
            }
            if (mDisplaySetLoc != null) {
                mDisplaySetLoc.invoke(null, Integer.valueOf(-10000), Integer.valueOf(-10000));
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onChunkLoad(Object chunk) {
        emitChunk(EV_CHUNK_LOAD, HOOK_CHUNK_LOAD, chunk);
    }

    @Override
    public void onChunkUnload(Object chunk) {
        emitChunk(EV_CHUNK_UNLOAD, HOOK_CHUNK_UNLOAD, chunk);
    }

    private void emitChunk(int kind, long hookBit, Object chunk) {
        int cx = 0;
        int cz = 0;
        int dim = 0;
        if (chunk != null) {
            try {
                Class<?> c = chunk.getClass();
                cx = c.getField("g").getInt(chunk);
                cz = c.getField("h").getInt(chunk);
                dim = readWorldDimId(c.getField("e").get(chunk));
            } catch (Throwable ignored) {
            }
        }
        rt.pushEvent(kind, 0, cx, cz, dim);
        applyOut(rt.dispatchIfActive(hookBit));
    }

    @Override
    public void onServerTick(final Object server) {
        if (server != null) {
            serverRef = server;
        }
        if (!serverFlagSet && server != null) {
            serverFlagSet = true;
            if (loader == null) {
                loader = server.getClass().getClassLoader();
            }
            int flags = rt.frame.getInt(OFF_HOST_FLAGS) | HOST_FLAG_SERVER
                | (rt.headless ? HOST_FLAG_HEADLESS : 0)
                | (rt.agent ? HOST_FLAG_AGENT : 0);
            rt.frame.putInt(OFF_HOST_FLAGS, flags);
            if (rt.frame.getInt(OFF_MC_VERSION_ID) == 0) {
                rt.frame.putInt(OFF_MC_VERSION_ID, MC_1_7_10);
            }
        }
        if (!rt.isInitialized() && rt.isBound() && mc == null) {
            ownsServerInit = rt.init(0L);
        }
        rt.frame.putLong(OFF_SERVER_TICK, ++serverTick);
        rt.frame.putLong(OFF_WALL_TIME_NS, System.nanoTime() - rt.startNs);
        if (ownsServerInit && rt.isInitialized()) {
            if (rt.agent) {
                rt.pollControl();
            }
            rt.drainCommands(new Host17Runtime.CmdHandler() {
                @Override
                public void accept(int op, int fl, byte[] p) {
                    content.handleCommand(op, fl, p, null, server);
                }
            });
        }
        content.drainServerTasks(server);
        applyOut(rt.dispatchIfActive(HOOK_SERVER_TICK));
    }

    @Override
    public void onPlayerJoin(Object player) {
        rt.pushEvent(EV_PLAYER_JOIN, 0, entityId(player), 0, 0);
        applyOut(rt.dispatchIfActive(HOOK_PLAYER_JOIN));
    }

    @Override
    public void onPlayerLeave(Object player) {
        rt.pushEvent(EV_PLAYER_LEAVE, 0, entityId(player), 0, 0);
        applyOut(rt.dispatchIfActive(HOOK_PLAYER_LEAVE));
    }

    @Override
    public void onNetC2S(Object packet) {
        applyOut(rt.dispatchIfActive(HOOK_NET_C2S));
    }

    @Override
    public void onWorldEvent(int hookBitIdx, Object server, int tag) {
        if (server != null) {
            serverRef = server;
        }
        applyOut(rt.dispatchIfActive(1L << (hookBitIdx & 63)));
    }

    @Override
    public void onCommandExec(Object source, String cmd, int tag) {
        byte[] b = cmd != null ? cmd.getBytes(StandardCharsets.UTF_8) : new byte[0];
        int n = Math.min(b.length, 764);
        rt.frame.putInt(OFF_STATUS_LEN, n);
        if (n > 0) {
            ByteBuffer dup = rt.frame.duplicate();
            dup.position(OFF_STATUS_BUF);
            dup.put(b, 0, n);
        }
        rt.pushEvent(EV_COMMAND_EXEC, 0, 0, (int) xxh64(cmd != null ? cmd : ""), OFF_STATUS_BUF);
        applyOut(rt.dispatchIfActive(HOOK_COMMAND_EXEC));
    }

    public void setItemIdLookupForTest(ItemIdLookup lookup) {
        this.itemIdLookup = lookup;
    }

    public static boolean isInteractCancelled(int flags) {
        return (flags & (OUT_CANCEL_EVENT | OUT_CANCEL_INTERACT)) != 0;
    }

    public static String normalizeResourceId(String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        return id.indexOf(':') < 0 ? ("minecraft:" + id) : id;
    }

    @Override
    public int onBlockInteract(Object player, Object world, Object stack, int x, int y, int z, int face) {
        int defId = readProxyBlockDefId(world, x, y, z);
        return onBlockInteract(defId, world, new int[] { x, y, z }, player, stack, face);
    }

    public int onBlockInteract(int defId, Object level, Object pos, Object player, Object stack, int face) {
        int validFace = (face >= 0 && face <= 5) ? face : -1;
        int faceBits = validFace >= 0 ? validFace : 0;
        boolean sneaking = isSneaking(player);
        int interactFlags = sneaking ? INTERACT_FLAG_SNEAKING : 0;

        syncHeldItem(player, stack);
        rt.frame.putInt(HF_CLICKED_FACE, validFace);
        rt.frame.put(HF_TARGET_BLOCK_FACE, (byte) (validFace >= 0 ? validFace : FACE_NONE));
        rt.frame.putInt(HF_INTERACT_FLAGS, interactFlags);
        lastClickedFace = validFace;
        lastInteractFlags = interactFlags;

        long pos64 = packPosArray(pos);
        int pid = entityId(player) & 0xFF;
        int dim = readWorldDimId(level) & 7;
        int mods = pid | (faceBits << 8) | (sneaking ? (1 << 12) : 0) | (dim << 13);
        rt.pushEvent(EV_BLOCK_INTERACT, mods, (int) pos64, (int) (pos64 >>> 32), defId);

        if ((rt.frame.getLong(OFF_ACTIVE_HOOKS_MASK) & HOOK_BLOCK_INTERACT) == 0L) {
            lastInteractCancelled = false;
            return 0;
        }
        int cancelMask = OUT_CANCEL_EVENT | OUT_CANCEL_INTERACT;
        int prevOut = rt.frame.getInt(OFF_OUT_FLAGS);
        if ((prevOut & cancelMask) != 0) {
            rt.frame.putInt(OFF_OUT_FLAGS, prevOut & ~cancelMask);
        }
        int out = rt.dispatch(HOOK_BLOCK_INTERACT);
        int postOut = rt.frame.getInt(OFF_OUT_FLAGS);
        int frameCancel = postOut & cancelMask;
        if (frameCancel != 0) {
            rt.frame.putInt(OFF_OUT_FLAGS, postOut & ~frameCancel);
            out |= frameCancel;
        }
        out = applyOut(out);
        lastInteractCancelled = isInteractCancelled(out);
        return out;
    }

    @Override
    public int onBlockUse(int defId, Object state, Object level, Object pos, Object player, Object hit, int tag) {
        int face = (hit instanceof Integer) ? ((Integer) hit).intValue() : -1;
        return onBlockInteract(defId, level, pos, player, null, face);
    }

    @Override
    public void onBlockPlace(int defId, Object state, Object level, Object pos, Object placer, Object stack, int tag) {
        emitBlock(EV_BLOCK_PLACE, HOOK_BLOCK_PLACE, defId, level, pos, placer, 0);
    }

    @Override
    public void onBlockBreak(int defId, Object state, Object level, Object pos, boolean moved, int tag) {
        emitBlock(EV_BLOCK_BREAK, HOOK_BLOCK_BREAK, defId, level, pos, null, 0);
    }

    private int emitBlock(int kind, long hookBit, int defId, Object level, Object pos, Object player, int face) {
        long pos64 = packPosArray(pos);
        int pid = entityId(player) & 0xFF;
        int dim = readWorldDimId(level) & 7;
        rt.pushEvent(kind, pid | ((face & 7) << 8) | (dim << 13), (int) pos64, (int) (pos64 >>> 32), defId);
        return applyOut(rt.dispatchIfActive(hookBit));
    }

    private static long packPosArray(Object pos) {
        if (pos instanceof int[]) {
            int[] p = (int[]) pos;
            if (p.length >= 3) {
                return packBlockPos(p[0], p[1], p[2]);
            }
        }
        return 0L;
    }

    private void syncHeldItem(Object player, Object explicitStack) {
        int slot = 0;
        Object stack = explicitStack;
        if (player != null) {
            try {
                Field fInv = findField(player.getClass(), "bm");
                Object inv = fInv != null ? fInv.get(player) : null;
                if (inv != null) {
                    Field fSlot = findField(inv.getClass(), "c");
                    if (fSlot != null) {
                        int s = fSlot.getInt(inv);
                        if (s >= 0 && s <= 8) {
                            slot = s;
                        }
                    }
                    if (stack == null) {
                        Method mCur = findMethod0(inv.getClass(), "h");
                        if (mCur != null) {
                            stack = mCur.invoke(inv);
                        }
                    }
                }
                if (stack == null) {
                    Method mHeld = findMethod0(player.getClass(), "bF");
                    if (mHeld == null) {
                        mHeld = findMethod0(player.getClass(), "be");
                    }
                    if (mHeld != null) {
                        stack = mHeld.invoke(player);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        long hash = 0L;
        int count = 0;
        if (stack != null) {
            try {
                Field fCount = findField(stack.getClass(), "b");
                int rawCount = fCount != null ? fCount.getInt(stack) : 0;
                if (rawCount > 0) {
                    Method mItem = findMethod0(stack.getClass(), "b");
                    Object item = mItem != null ? mItem.invoke(stack) : null;
                    if (item != null) {
                        count = rawCount;
                        String id = resolveItemId(item);
                        if (id != null && !id.isEmpty()) {
                            hash = xxh64(id);
                        }
                    }
                }
            } catch (Throwable ignored) {
                hash = 0L;
                count = 0;
            }
        }
        rt.frame.putLong(HF_HELD_ITEM_HASH, hash);
        rt.frame.putInt(HF_HELD_ITEM_COUNT, count);
        rt.frame.putInt(HF_HELD_SLOT_FLAGS, slot);
        lastHeldItemHash = hash;
        lastHeldItemCount = count;
    }

    private String resolveItemId(Object item) {
        if (item == null) {
            return null;
        }
        ItemIdLookup custom = this.itemIdLookup;
        if (custom != null) {
            return normalizeResourceId(custom.idOf(item));
        }
        try {
            if (!itemRegResolved) {
                ClassLoader cl = loader != null ? loader : item.getClass().getClassLoader();
                if (cl != null) {
                    Class<?> itemCls = Class.forName("adb", false, cl);
                    Object reg = itemCls.getField("e").get(null);
                    if (reg != null) {
                        this.mItemRegName = reg.getClass().getMethod("c", Object.class);
                        this.itemRegistry = reg;
                        this.itemRegResolved = true;
                    }
                }
            }
            Object reg = this.itemRegistry;
            Method mName = this.mItemRegName;
            if (reg != null && mName != null) {
                Object raw = mName.invoke(reg, item);
                if (raw instanceof String) {
                    return normalizeResourceId((String) raw);
                }
            }
        } catch (ClassNotFoundException e) {
            this.itemRegResolved = true;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static int readProxyBlockDefId(Object world, int x, int y, int z) {
        if (world == null) {
            return 0;
        }
        try {
            Object blk = world.getClass().getMethod("a", int.class, int.class, int.class)
                .invoke(world, Integer.valueOf(x), Integer.valueOf(y), Integer.valueOf(z));
            if (blk == null) {
                return 0;
            }
            Field f = findField(blk.getClass(), "marrowDefId");
            return f != null ? f.getInt(blk) : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static boolean isSneaking(Object player) {
        if (player == null) {
            return false;
        }
        try {
            Method m = findMethod0(player.getClass(), "an");
            return m != null && Boolean.TRUE.equals(m.invoke(player));
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public byte[] queryAsset(long pathHash) {
        return rt.queryBytes(QUERY_ASSET_BYTES, pathHash);
    }

    @Override
    public byte[] queryClotSection(long sectionId) {
        return rt.queryBytes(QUERY_CLOT_SECTION, sectionId);
    }

    private void resolveHandles(Class<?> c) {
        if (handlesReady) {
            return;
        }
        handlesReady = true;
        fWidth = findField(c, "d");
        fHeight = findField(c, "e");
        fWorld = findField(c, "f");
        fPlayer = findField(c, "h");
        fViewEntity = findField(c, "i");
        fScreen = findField(c, "n");
        fOptions = findField(c, "u");
        fTimer = findField(c, "Q");
        fFbo = findField(c, "au");
        fInGameFocus = findField(c, "x");
        fResMgr = findField(c, "an");

        mShutdown = findMethod0(c, "k");
        mSetFocus = findMethod0(c, "l");
        mSetNoFocus = findMethod0(c, "m");
        mClickMouse = findMethod0(c, "al");
        mRightClick = findMethod0(c, "am");
        try {
            Class<?> scrCls = Class.forName("bdw", false, loader);
            mDisplayScreen = c.getMethod("a", scrCls);
        } catch (Throwable ignored) {
        }
        try {
            Class<?> sr = Class.forName("bca", false, loader);
            cScaledRes = sr.getConstructor(c, int.class, int.class);
            mScaledW = sr.getMethod("a");
            mScaledH = sr.getMethod("b");
            mScaledFactor = sr.getMethod("e");
        } catch (Throwable ignored) {
        }
        initLwjgl2();
    }

    private void initLwjgl2() {
        if (lwjglReady || loader == null) {
            return;
        }
        try {
            Class<?> kb = Class.forName("org.lwjgl.input.Keyboard", false, loader);
            Class<?> ms = Class.forName("org.lwjgl.input.Mouse", false, loader);
            mKbCreated = kb.getMethod("isCreated");
            mKbDown = kb.getMethod("isKeyDown", int.class);
            mMouseCreated = ms.getMethod("isCreated");
            mMouseDown = ms.getMethod("isButtonDown", int.class);
            mMouseX = ms.getMethod("getX");
            mMouseY = ms.getMethod("getY");
            mMouseWheel = ms.getMethod("getDWheel");
            mMouseGrabbed = ms.getMethod("isGrabbed");
            mMouseSetGrab = ms.getMethod("setGrabbed", boolean.class);
            lwjglReady = true;
        } catch (Throwable ignored) {
        }
    }

    private void ensureGl() {
        if (glReady || loader == null) {
            return;
        }
        glReady = true;
        try {
            Class<?> gl11 = Class.forName("org.lwjgl.opengl.GL11", false, loader);
            mGlGetFloat = gl11.getMethod("glGetFloat", int.class, FloatBuffer.class);
            mGlClearColor = gl11.getMethod("glClearColor", float.class, float.class, float.class, float.class);
        } catch (Throwable ignored) {
        }
    }

    private float readPartialTick() {
        try {
            Object t = getObj(fTimer, mc);
            if (t == null) {
                return -1f;
            }
            if (fTimerPartial == null) {
                fTimerPartial = findField(t.getClass(), "c");
            }
            return fTimerPartial != null ? fTimerPartial.getFloat(t) : -1f;
        } catch (Throwable ignored) {
            return -1f;
        }
    }

    private void extractTarget() {
        if (mc == null) {
            return;
        }
        try {
            int w = getInt(fWidth, mc);
            int h = getInt(fHeight, mc);
            if (w > 0 && h > 0) {
                rt.frame.putInt(OFF_FB_WIDTH, w);
                rt.frame.putInt(OFF_FB_HEIGHT, h);
                if (cScaledRes != null) {
                    Object sr = cScaledRes.newInstance(mc, Integer.valueOf(w), Integer.valueOf(h));
                    rt.frame.putInt(OFF_WIN_WIDTH, ((Integer) mScaledW.invoke(sr)).intValue());
                    rt.frame.putInt(OFF_WIN_HEIGHT, ((Integer) mScaledH.invoke(sr)).intValue());
                    rt.frame.putFloat(OFF_GUI_SCALE, ((Integer) mScaledFactor.invoke(sr)).floatValue());
                } else {
                    rt.frame.putInt(OFF_WIN_WIDTH, w);
                    rt.frame.putInt(OFF_WIN_HEIGHT, h);
                    rt.frame.putFloat(OFF_GUI_SCALE, 1f);
                }
            }
            Object fbo = getObj(fFbo, mc);
            if (fbo != null) {
                if (fFboId == null) {
                    Class<?> fc = fbo.getClass();
                    fFboW = findField(fc, "c");
                    fFboH = findField(fc, "d");
                    fFboUseDepth = findField(fc, "e");
                    fFboId = findField(fc, "f");
                    fFboColor = findField(fc, "g");
                    fFboDepth = findField(fc, "h");
                }
                int fboId = Math.max(0, getInt(fFboId, fbo));
                int col = Math.max(0, getInt(fFboColor, fbo));
                int dep = Math.max(0, getInt(fFboDepth, fbo));
                boolean useDep = fFboUseDepth != null && fFboUseDepth.getBoolean(fbo);
                rt.frame.putInt(OFF_MAIN_FBO_ID, fboId);
                rt.frame.putInt(OFF_MAIN_COLOR_TEX, col);
                rt.frame.putInt(OFF_MAIN_DEPTH_TEX, dep);
                rt.frame.putInt(OFF_DEPTH_IS_RBO, (useDep && dep > 0) ? 1 : 0);
                if (w <= 0) {
                    rt.frame.putInt(OFF_FB_WIDTH, getInt(fFboW, fbo));
                    rt.frame.putInt(OFF_FB_HEIGHT, getInt(fFboH, fbo));
                }
            }
            Object opt = getObj(fOptions, mc);
            if (opt != null) {
                if (fOptFov == null) {
                    fOptFov = findField(opt.getClass(), "aF");
                }
                if (fOptFov != null) {
                    float fov = fOptFov.getFloat(opt);
                    if (Float.isFinite(fov) && fov > 0f) {
                        rt.frame.putFloat(OFF_FOV_DEG, fov);
                    }
                }
            }
            Object scr = getObj(fScreen, mc);
            rt.frame.putInt(OFF_MC_SCREEN_OPEN, (scr != null && scr != cursorScreen) ? 1 : 0);
        } catch (Throwable ignored) {
        }
    }

    private void extractWorld(float pt) {
        if (frameIdx != 0L && lastWorldFrame == frameIdx) {
            return;
        }
        try {
            Object world = getObj(fWorld, mc);
            if (world == null) {
                return;
            }
            lastWorldFrame = frameIdx;
            Class<?> wc = world.getClass();
            Object wt = wc.getMethod("J").invoke(world);
            if (wt instanceof Long) {
                rt.frame.putLong(OFF_WORLD_TIME_TICKS, ((Long) wt).longValue());
            }
            Object rain = wc.getMethod("j", float.class).invoke(world, Float.valueOf(pt));
            if (rain instanceof Float) {
                rt.frame.putFloat(OFF_RAIN_STRENGTH, ((Float) rain).floatValue());
            }
            Object thun = wc.getMethod("h", float.class).invoke(world, Float.valueOf(pt));
            if (thun instanceof Float) {
                rt.frame.putFloat(OFF_THUNDER_STRENGTH, ((Float) thun).floatValue());
            }
            rt.frame.putInt(OFF_DIMENSION_ID, readWorldDimId(world));

            Object view = getObj(fViewEntity, mc);
            Object player = getObj(fPlayer, mc);
            Object cam = view != null ? view : player;
            if (cam != null) {
                Class<?> ec = cam.getClass();
                double px = lerp(ec.getField("p").getDouble(cam), ec.getField("s").getDouble(cam), pt);
                double py = lerp(ec.getField("q").getDouble(cam), ec.getField("t").getDouble(cam), pt);
                double pz = lerp(ec.getField("r").getDouble(cam), ec.getField("u").getDouble(cam), pt);
                float yaw = lerpF(ec.getField("A").getFloat(cam), ec.getField("y").getFloat(cam), pt);
                float pitch = lerpF(ec.getField("B").getFloat(cam), ec.getField("z").getFloat(cam), pt);
                rt.frame.putDouble(OFF_PREV_CAM_POS, rt.frame.getDouble(OFF_CAM_POS));
                rt.frame.putDouble(OFF_PREV_CAM_POS + 8, rt.frame.getDouble(OFF_CAM_POS + 8));
                rt.frame.putDouble(OFF_PREV_CAM_POS + 16, rt.frame.getDouble(OFF_CAM_POS + 16));
                rt.frame.putDouble(OFF_CAM_POS, px);
                rt.frame.putDouble(OFF_CAM_POS + 8, py);
                rt.frame.putDouble(OFF_CAM_POS + 16, pz);
                rt.frame.putFloat(OFF_CAM_YAW, yaw);
                rt.frame.putFloat(OFF_CAM_PITCH, pitch);
                rt.frame.putInt(OFF_PLAYER_BLOCK_POS, (int) Math.floor(px));
                rt.frame.putInt(OFF_PLAYER_BLOCK_POS + 4, (int) Math.floor(py));
                rt.frame.putInt(OFF_PLAYER_BLOCK_POS + 8, (int) Math.floor(pz));
            }
            if (player != null) {
                rt.frame.putLong(HF_LOCAL_PLAYER_ENTITY, entityId(player));
                Object hp = player.getClass().getMethod("aS").invoke(player);
                if (hp instanceof Float) {
                    rt.frame.putFloat(OFF_PLAYER_HEALTH, ((Float) hp).floatValue());
                }
                Object fs = player.getClass().getMethod("bQ").invoke(player);
                if (fs != null) {
                    Object food = fs.getClass().getMethod("a").invoke(fs);
                    if (food instanceof Integer) {
                        rt.frame.putFloat(OFF_PLAYER_FOOD, ((Integer) food).floatValue());
                    }
                }
                syncHeldItem(player, null);
            }
        } catch (Throwable ignored) {
        }
    }

    private void captureGlMatrices() {
        ensureGl();
        if (mGlGetFloat == null) {
            return;
        }
        try {
            mvGlBuf.clear();
            projGlBuf.clear();
            mGlGetFloat.invoke(null, Integer.valueOf(GL_MODELVIEW_MATRIX), mvGlBuf);
            mGlGetFloat.invoke(null, Integer.valueOf(GL_PROJECTION_MATRIX), projGlBuf);
            mvGlBuf.position(0);
            mvGlBuf.get(mvArr);
            projGlBuf.position(0);
            projGlBuf.get(projArr);
            writeMat(mvArr, OFF_GBUFFER_MV, OFF_BLOOD_UBO);
            if (invert4x4(mvArr, invArr)) {
                writeMat(invArr, OFF_GBUFFER_MV_INV, OFF_BLOOD_UBO + 64);
            }
            writeMat(projArr, OFF_GBUFFER_PROJ, OFF_BLOOD_UBO + 128);
            if (invert4x4(projArr, invArr)) {
                writeMat(invArr, OFF_GBUFFER_PROJ_INV, OFF_BLOOD_UBO + 192);
            }
            int w = Math.max(1, rt.frame.getInt(OFF_FB_WIDTH));
            int h = Math.max(1, rt.frame.getInt(OFF_FB_HEIGHT));
            rt.frame.putFloat(OFF_BLOOD_UBO + 512, (float) rt.frame.getDouble(OFF_CAM_POS));
            rt.frame.putFloat(OFF_BLOOD_UBO + 516, (float) rt.frame.getDouble(OFF_CAM_POS + 8));
            rt.frame.putFloat(OFF_BLOOD_UBO + 520, (float) rt.frame.getDouble(OFF_CAM_POS + 16));
            rt.frame.putFloat(OFF_BLOOD_UBO + 524, 0f);
            rt.frame.putFloat(OFF_BLOOD_UBO + 544, (float) w);
            rt.frame.putFloat(OFF_BLOOD_UBO + 548, (float) h);
            rt.frame.putFloat(OFF_BLOOD_UBO + 552, 1f / w);
            rt.frame.putFloat(OFF_BLOOD_UBO + 556, 1f / h);
            rt.frame.putFloat(OFF_BLOOD_UBO + 560, 0.05f);
            rt.frame.putFloat(OFF_BLOOD_UBO + 564, 256f);
        } catch (Throwable ignored) {
        }
    }

    private void writeMat(float[] m, int hfOff, int uboOff) {
        for (int i = 0; i < 16; i++) {
            float v = m[i];
            rt.frame.putFloat(hfOff + i * 4, v);
            rt.frame.putFloat(uboOff + i * 4, v);
        }
    }

    /** Standard cofactor inversion for a 4x4 column-major matrix (pure Java 8, no JOML). */
    public static boolean invert4x4(float[] m, float[] out) {
        float[] inv = new float[16];
        inv[0] = m[5] * m[10] * m[15] - m[5] * m[11] * m[14] - m[9] * m[6] * m[15]
            + m[9] * m[7] * m[14] + m[13] * m[6] * m[11] - m[13] * m[7] * m[10];
        inv[4] = -m[4] * m[10] * m[15] + m[4] * m[11] * m[14] + m[8] * m[6] * m[15]
            - m[8] * m[7] * m[14] - m[12] * m[6] * m[11] + m[12] * m[7] * m[10];
        inv[8] = m[4] * m[9] * m[15] - m[4] * m[11] * m[13] - m[8] * m[5] * m[15]
            + m[8] * m[7] * m[13] + m[12] * m[5] * m[11] - m[12] * m[7] * m[9];
        inv[12] = -m[4] * m[9] * m[14] + m[4] * m[10] * m[13] + m[8] * m[5] * m[14]
            - m[8] * m[6] * m[13] - m[12] * m[5] * m[10] + m[12] * m[6] * m[9];
        inv[1] = -m[1] * m[10] * m[15] + m[1] * m[11] * m[14] + m[9] * m[2] * m[15]
            - m[9] * m[3] * m[14] - m[13] * m[2] * m[11] + m[13] * m[3] * m[10];
        inv[5] = m[0] * m[10] * m[15] - m[0] * m[11] * m[14] - m[8] * m[2] * m[15]
            + m[8] * m[3] * m[14] + m[12] * m[2] * m[11] - m[12] * m[3] * m[10];
        inv[9] = -m[0] * m[9] * m[15] + m[0] * m[11] * m[13] + m[8] * m[1] * m[15]
            - m[8] * m[3] * m[13] - m[12] * m[1] * m[11] + m[12] * m[3] * m[9];
        inv[13] = m[0] * m[9] * m[14] - m[0] * m[10] * m[13] - m[8] * m[1] * m[14]
            + m[8] * m[2] * m[13] + m[12] * m[1] * m[10] - m[12] * m[2] * m[9];
        inv[2] = m[1] * m[6] * m[15] - m[1] * m[7] * m[14] - m[5] * m[2] * m[15]
            + m[5] * m[3] * m[14] + m[13] * m[2] * m[7] - m[13] * m[3] * m[6];
        inv[6] = -m[0] * m[6] * m[15] + m[0] * m[7] * m[14] + m[4] * m[2] * m[15]
            - m[4] * m[3] * m[14] - m[12] * m[2] * m[7] + m[12] * m[3] * m[6];
        inv[10] = m[0] * m[5] * m[15] - m[0] * m[7] * m[13] - m[4] * m[1] * m[15]
            + m[4] * m[3] * m[13] + m[12] * m[1] * m[7] - m[12] * m[3] * m[5];
        inv[14] = -m[0] * m[5] * m[14] + m[0] * m[6] * m[13] + m[4] * m[1] * m[14]
            - m[4] * m[2] * m[13] - m[12] * m[1] * m[6] + m[12] * m[2] * m[5];
        inv[3] = -m[1] * m[6] * m[11] + m[1] * m[7] * m[10] + m[5] * m[2] * m[11]
            - m[5] * m[3] * m[10] - m[9] * m[2] * m[7] + m[9] * m[3] * m[6];
        inv[7] = m[0] * m[6] * m[11] - m[0] * m[7] * m[10] - m[4] * m[2] * m[11]
            + m[4] * m[3] * m[10] + m[8] * m[2] * m[7] - m[8] * m[3] * m[6];
        inv[11] = -m[0] * m[5] * m[11] + m[0] * m[7] * m[9] + m[4] * m[1] * m[11]
            - m[4] * m[3] * m[9] - m[8] * m[1] * m[7] + m[8] * m[3] * m[5];
        inv[15] = m[0] * m[5] * m[10] - m[0] * m[6] * m[9] - m[4] * m[1] * m[10]
            + m[4] * m[2] * m[9] + m[8] * m[1] * m[6] - m[8] * m[2] * m[5];

        float det = m[0] * inv[0] + m[1] * inv[4] + m[2] * inv[8] + m[3] * inv[12];
        if (Math.abs(det) < 1e-12f || !Float.isFinite(det)) {
            return false;
        }
        float invDet = 1.0f / det;
        for (int i = 0; i < 16; i++) {
            out[i] = inv[i] * invDet;
        }
        return true;
    }

    private void pollInput() {
        if (!lwjglReady) {
            return;
        }
        try {
            if (Boolean.TRUE.equals(mMouseCreated.invoke(null))) {
                int mx = ((Integer) mMouseX.invoke(null)).intValue();
                int myRaw = ((Integer) mMouseY.invoke(null)).intValue();
                int fbH = Math.max(1, rt.frame.getInt(OFF_FB_HEIGHT));
                // LWJGL 2 Mouse.getY() is bottom-up; Marrow/GLFW expects top-down.
                rt.frame.putFloat(OFF_MOUSE_X, (float) mx);
                rt.frame.putFloat(OFF_MOUSE_Y, (float) (fbH - myRaw));
                boolean grabbed = Boolean.TRUE.equals(mMouseGrabbed.invoke(null));
                rt.frame.putInt(OFF_CURSOR_GRABBED, grabbed ? 1 : 0);
                int wheel = ((Integer) mMouseWheel.invoke(null)).intValue();
                if (wheel != 0) {
                    float dy = wheel / 120f;
                    rt.frame.putFloat(OFF_SCROLL_DY, dy);
                    rt.pushEvent(EV_SCROLL, 0, 0, wheel, 0);
                } else {
                    rt.frame.putFloat(OFF_SCROLL_DY, 0f);
                }
                int btns = 0;
                for (int b = 0; b < 5; b++) {
                    if (Boolean.TRUE.equals(mMouseDown.invoke(null, Integer.valueOf(b)))) {
                        btns |= (1 << b);
                    }
                }
                rt.frame.putInt(OFF_MOUSE_BUTTONS, btns);
                int diff = btns ^ prevButtons;
                for (int b = 0; b < 5; b++) {
                    if ((diff & (1 << b)) != 0) {
                        rt.pushEvent(EV_MOUSE_BTN, 0, b, (btns >> b) & 1, 0);
                    }
                }
                prevButtons = btns;
            }
            if (Boolean.TRUE.equals(mKbCreated.invoke(null))) {
                long[] cur = new long[8];
                for (int dik = 1; dik < LWJGL2_TO_GLFW.length; dik++) {
                    int glfw = LWJGL2_TO_GLFW[dik];
                    if (glfw <= 0 || glfw >= 512) {
                        continue;
                    }
                    if (Boolean.TRUE.equals(mKbDown.invoke(null, Integer.valueOf(dik)))) {
                        cur[glfw >>> 6] |= (1L << (glfw & 63));
                    }
                }
                for (int i = 0; i < 8; i++) {
                    long diff = cur[i] ^ prevKeys[i];
                    if (diff != 0L) {
                        prevKeys[i] = cur[i];
                        rt.frame.putLong(OFF_KEY_BITMAP + i * 8, cur[i]);
                        int base = i << 6;
                        for (int bit = 0; bit < 64; bit++) {
                            if ((diff & (1L << bit)) != 0L) {
                                rt.pushEvent(EV_KEY, 0, base + bit, (int) ((cur[i] >>> bit) & 1L), 0);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void checkSplashDone() {
        if (splashDone || mc == null) {
            return;
        }
        try {
            Object scr = getObj(fScreen, mc);
            if (scr != null && scr != cursorScreen && ++readyFrames >= 5) {
                splashDone = true;
                rt.frame.putInt(OFF_HOST_FLAGS, rt.frame.getInt(OFF_HOST_FLAGS) | HOST_FLAG_SPLASH_DONE);
                System.out.println("[Marrow17] splash_done screen=" + scr.getClass().getName() + " frame=" + frameIdx);
                System.out.flush();
            }
        } catch (Throwable ignored) {
        }
    }

    private void disablePauseOnLostFocus() {
        try {
            Object opt = getObj(fOptions, mc);
            if (opt == null) {
                return;
            }
            if (fOptPause == null) {
                fOptPause = findField(opt.getClass(), "w");
            }
            if (fOptPause != null) {
                fOptPause.setBoolean(opt, false);
            }
        } catch (Throwable ignored) {
        }
    }

    public int applyOut(int flags) {
        int fog = rt.frame.getInt(HF_OUT_FOG_RGBA);
        if (fog != lastFrameFog) {
            lastFrameFog = fog;
            MarrowBridge.fogOverrideRgba = fog;
        }
        if ((flags & OUT_UNGRAB_CURSOR) != 0) {
            setCursorGrab(false);
        } else if ((flags & OUT_GRAB_CURSOR) != 0) {
            setCursorGrab(true);
        }
        boolean moveOvr = (flags & OUT_MOVEMENT_OVERRIDE) != 0;
        int mf = moveOvr ? rt.frame.getInt(HF_OUT_MOVE_FLAGS) : 0;
        if (moveOvr) {
            applyVirtualMovement(mf);
        }
        if ((flags & OUT_SET_ANGLES) != 0 || (mf & MOVE_SET_ANGLES) != 0) {
            applyPlayerAngles(
                rt.frame.getFloat(OFF_OUT_FREECAM_YAW_PITCH),
                rt.frame.getFloat(OFF_OUT_FREECAM_YAW_PITCH + 4));
        }
        if ((flags & OUT_QUIT) != 0) {
            quitRequested = true;
            try {
                if (mShutdown != null && mc != null) {
                    mShutdown.invoke(mc);
                } else if (serverRef != null) {
                    if (mSrvShutdown == null) {
                        mSrvShutdown = findMethod0(serverRef.getClass(), "r");
                    }
                    if (mSrvShutdown != null) {
                        mSrvShutdown.invoke(serverRef);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return flags;
    }

    private int consumeFrameOut() {
        int cur = rt.frame.getInt(OFF_OUT_FLAGS);
        int bits = cur & (OUT_MOVEMENT_OVERRIDE | OUT_SET_ANGLES);
        if (bits != 0) {
            rt.frame.putInt(OFF_OUT_FLAGS, cur & ~bits);
        }
        return bits;
    }

    private boolean synthKey(int glfw) {
        int w = glfw >>> 6;
        return ((rt.frame.getLong(OFF_KEY_BITMAP + w * 8) & ~prevKeys[w]) & (1L << (glfw & 63))) != 0L;
    }

    private void applyVirtualMovement(int mf) {
        lastMoveFlags = mf;
        try {
            Object pl = getObj(fPlayer, mc);
            if (pl != null) {
                float fs = rt.frame.getFloat(HF_OUT_MOVE_FLY_SPEED);
                if ((mf & (MOVE_ALLOW_FLIGHT | MOVE_FLYING)) != 0 || fs > 0f) {
                    Object cap = pl.getClass().getField("bE").get(pl);
                    if (cap != null) {
                        if ((mf & MOVE_ALLOW_FLIGHT) != 0) {
                            cap.getClass().getField("c").setBoolean(cap, true);
                        }
                        if ((mf & MOVE_FLYING) != 0) {
                            cap.getClass().getField("b").setBoolean(cap, true);
                        }
                        if (fs > 0f && Float.isFinite(fs)) {
                            cap.getClass().getMethod("a", float.class).invoke(cap, Float.valueOf(fs));
                        }
                    }
                }
                if ((mf & MOVE_SET_THRUST) != 0) {
                    float tx = rt.frame.getFloat(HF_OUT_MOVE_THRUST);
                    float ty = rt.frame.getFloat(HF_OUT_MOVE_THRUST + 4);
                    float tz = rt.frame.getFloat(HF_OUT_MOVE_THRUST + 8);
                    if (Float.isFinite(tx) && Float.isFinite(ty) && Float.isFinite(tz)) {
                        pl.getClass().getField("v").setDouble(pl, tx);
                        pl.getClass().getField("w").setDouble(pl, ty);
                        pl.getClass().getField("x").setDouble(pl, tz);
                    }
                }
            }
            int mb = rt.frame.getInt(OFF_MOUSE_BUTTONS) & ~prevButtons;
            int mask = (((mf & MOVE_FORWARD) != 0 || synthKey(87)) ? 1 : 0)
                | (((mf & MOVE_BACK) != 0 || synthKey(83)) ? 2 : 0)
                | (((mf & MOVE_LEFT) != 0 || synthKey(65)) ? 4 : 0)
                | (((mf & MOVE_RIGHT) != 0 || synthKey(68)) ? 8 : 0)
                | (((mf & MOVE_JUMP) != 0 || synthKey(32)) ? 16 : 0)
                | (((mf & MOVE_SNEAK) != 0 || synthKey(340)) ? 32 : 0)
                | (((mf & MOVE_SPRINT) != 0 || synthKey(341)) ? 64 : 0)
                | (((mf & MOVE_ATTACK) != 0 || (mb & 1) != 0) ? 128 : 0)
                | (((mf & MOVE_USE) != 0 || (mb & 2) != 0) ? 256 : 0);
            if (mask != 0 || virtualInputActive) {
                setBotKeys(mask, pl);
                virtualInputActive = (mask != 0);
            }
            for (int s = 0; s < 9; s++) {
                if (synthKey(49 + s)) {
                    ContentBridge17.selectHotbar(mc, s);
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void setBotKeys(int mask, Object pl) throws Throwable {
        lastBotKeys = mask;
        Object opt = getObj(fOptions, mc);
        if (opt != null) {
            if (fBotKeys == null) {
                // Verified 1.7.10 GameSettings (bbj) KeyBinding (bal) fields.
                String[] names = { "U", "W", "V", "X", "Y", "Z", "af", "ad", "ab" };
                fBotKeys = new Field[9];
                for (int i = 0; i < 9; i++) {
                    fBotKeys[i] = findField(opt.getClass(), names[i]);
                }
            }
            for (int i = 0; i < 9; i++) {
                if (fBotKeys[i] == null) {
                    continue;
                }
                Object kb = fBotKeys[i].get(opt);
                if (kb == null) {
                    continue;
                }
                if (fKbPressed == null) {
                    fKbPressed = findField(kb.getClass(), "h");
                }
                if (fKbPressed != null) {
                    fKbPressed.setBoolean(kb, (mask & (1 << i)) != 0);
                }
            }
        }
        boolean atk = (mask & 128) != 0;
        boolean use = (mask & 256) != 0;
        if (pl != null && getObj(fScreen, mc) == null) {
            if (atk && !prevBotAtk && mClickMouse != null) {
                mClickMouse.invoke(mc);
            }
            if (use && !prevBotUse && mRightClick != null) {
                mRightClick.invoke(mc);
            }
        }
        prevBotAtk = atk;
        prevBotUse = use;
    }

    private void releaseVirtualInput() {
        virtualInputActive = false;
        try {
            setBotKeys(0, null);
        } catch (Throwable ignored) {
        }
        for (int i = 0; i < 8; i++) {
            rt.frame.putLong(OFF_KEY_BITMAP + i * 8, prevKeys[i]);
        }
        rt.frame.putInt(OFF_MOUSE_BUTTONS, prevButtons);
    }

    private void applyPlayerAngles(float yaw, float pitch) {
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            return;
        }
        float p = Math.max(-90f, Math.min(90f, pitch));
        lastBotYaw = yaw;
        lastBotPitch = p;
        try {
            Object pl = getObj(fPlayer, mc);
            if (pl == null) {
                return;
            }
            Class<?> pc = pl.getClass();
            pc.getField("y").setFloat(pl, yaw);
            pc.getField("z").setFloat(pl, p);
            pc.getMethod("e", float.class).invoke(pl, Float.valueOf(yaw));
        } catch (Throwable ignored) {
        }
    }

    private void setCursorGrab(boolean grab) {
        if (mc == null) {
            return;
        }
        try {
            Object cur = getObj(fScreen, mc);
            if (!grab) {
                if (cur == null && getObj(fWorld, mc) != null) {
                    if (cursorScreen == null && loader != null) {
                        Class<?> cls = ContentBridge17.defineClass(loader,
                            "com.marrow.host17.MarrowCursorScreen17",
                            ClassFilePatcher.generateCursorScreen17());
                        cursorScreen = cls.getConstructor().newInstance();
                    }
                    if (cursorScreen != null && mDisplayScreen != null) {
                        mDisplayScreen.invoke(mc, cursorScreen);
                        return;
                    }
                }
                if (mSetNoFocus != null && fInGameFocus != null && fInGameFocus.getBoolean(mc)) {
                    mSetNoFocus.invoke(mc);
                } else if (lwjglReady && Boolean.TRUE.equals(mMouseCreated.invoke(null))) {
                    mMouseSetGrab.invoke(null, Boolean.FALSE);
                }
            } else if (cursorScreen != null && cur == cursorScreen && mDisplayScreen != null) {
                mDisplayScreen.invoke(mc, new Object[] { null });
            } else if (cur == null) {
                if (mSetFocus != null && getObj(fWorld, mc) != null) {
                    mSetFocus.invoke(mc);
                } else if (lwjglReady && Boolean.TRUE.equals(mMouseCreated.invoke(null))) {
                    mMouseSetGrab.invoke(null, Boolean.TRUE);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static int lwjgl2ToGlfw(int dik) {
        return (dik >= 0 && dik < LWJGL2_TO_GLFW.length) ? LWJGL2_TO_GLFW[dik] : 0;
    }

    private static int[] buildLwjgl2ToGlfw() {
        int[] t = new int[256];
        t[0x01] = 256; // ESCAPE
        t[0x02] = 49; t[0x03] = 50; t[0x04] = 51; t[0x05] = 52; t[0x06] = 53;
        t[0x07] = 54; t[0x08] = 55; t[0x09] = 56; t[0x0A] = 57; t[0x0B] = 48; // 1..0
        t[0x0C] = 45; t[0x0D] = 61; t[0x0E] = 259; t[0x0F] = 258; // -, =, BACKSPACE, TAB
        t[0x10] = 81; t[0x11] = 87; t[0x12] = 69; t[0x13] = 82; t[0x14] = 84;
        t[0x15] = 89; t[0x16] = 85; t[0x17] = 73; t[0x18] = 79; t[0x19] = 80; // Q..P
        t[0x1A] = 91; t[0x1B] = 93; t[0x1C] = 257; t[0x1D] = 341; // [, ], ENTER, LCTRL
        t[0x1E] = 65; t[0x1F] = 83; t[0x20] = 68; t[0x21] = 70; t[0x22] = 71;
        t[0x23] = 72; t[0x24] = 74; t[0x25] = 75; t[0x26] = 76; // A..L
        t[0x27] = 59; t[0x28] = 39; t[0x29] = 96; t[0x2A] = 340; t[0x2B] = 92; // ;, ', `, LSHIFT, \
        t[0x2C] = 90; t[0x2D] = 88; t[0x2E] = 67; t[0x2F] = 86; t[0x30] = 66;
        t[0x31] = 78; t[0x32] = 77; // Z..M
        t[0x33] = 44; t[0x34] = 46; t[0x35] = 47; t[0x36] = 344; // ,, ., /, RSHIFT
        t[0x38] = 342; t[0x39] = 32; t[0x3A] = 280; // LALT, SPACE, CAPS_LOCK
        t[0x3B] = 290; t[0x3C] = 291; t[0x3D] = 292; t[0x3E] = 293; t[0x3F] = 294;
        t[0x40] = 295; t[0x41] = 296; t[0x42] = 297; t[0x43] = 298; t[0x44] = 299; // F1..F10
        t[0x57] = 300; t[0x58] = 301; // F11..F12
        t[0x9D] = 345; t[0xB8] = 346; // RCTRL, RALT
        t[0xC7] = 268; t[0xC8] = 265; t[0xC9] = 266; // HOME, UP, PAGE_UP
        t[0xCB] = 263; t[0xCD] = 262; // LEFT, RIGHT
        t[0xCF] = 269; t[0xD0] = 264; t[0xD1] = 267; // END, DOWN, PAGE_DOWN
        t[0xD2] = 260; t[0xD3] = 261; // INSERT, DELETE
        return t;
    }

    static int readWorldDimId(Object world) {
        if (world == null) {
            return 0;
        }
        try {
            Object prov = world.getClass().getField("t").get(world);
            return prov != null ? prov.getClass().getField("i").getInt(prov) : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static int entityId(Object ent) {
        if (ent == null) {
            return 0;
        }
        try {
            Object id = ent.getClass().getMethod("y").invoke(ent);
            return id instanceof Number ? ((Number) id).intValue() : System.identityHashCode(ent);
        } catch (Throwable ignored) {
            return System.identityHashCode(ent);
        }
    }

    private static double lerp(double a, double b, float t) { return a + (b - a) * t; }
    private static float lerpF(float a, float b, float t) { return a + (b - a) * t; }

    private static Method findMethod0(Class<?> c, String name) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Method m = k.getDeclaredMethod(name);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    private static Field findField(Class<?> c, String name) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static Object getObj(Field f, Object o) {
        if (f == null || o == null) {
            return null;
        }
        try {
            return f.get(o);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int getInt(Field f, Object o) {
        if (f == null || o == null) {
            return 0;
        }
        try {
            return f.getInt(o);
        } catch (Throwable ignored) {
            return 0;
        }
    }
}
