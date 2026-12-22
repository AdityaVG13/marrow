package com.marrow.bridge;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Unified bootstrap-classloader hook trampoline for Marrow across Minecraft 1.7.10, 1.21.1, and 26.1.2.
 *
 * <p>Compiled with {@code --release 8} against {@code java.base} only so transformed vanilla classes
 * can invoke it regardless of classloader or module boundaries. Combines the modern bridge surface
 * with the legacy 1.7.10 callbacks and publishes all five v2 dual-domain ring base addresses.
 */
public final class MarrowBridge {
    public static final int OUT_CANCEL_EVENT = 1 << 0;
    public static final int OUT_CANCEL_INTERACT = 1 << 11;

    private static final long MAX_LOGGED_ERRORS = 16L;
    private static final double[] FULL_CUBE = { 0d, 0d, 0d, 16d, 16d, 16d };

    public static volatile long activeHooksMask;
    public static volatile long frameAddr;
    public static volatile long eventRingAddr;
    public static volatile long cmdRingAddr;
    public static volatile long packetArenaAddr;

    // Dual-domain v2 SPSC ring addresses (mirroring HostFrame 0x3D0..0x3F0).
    public static volatile long clientEventRingAddr;
    public static volatile long serverEventRingAddr;
    public static volatile long clientCmdRingAddr;
    public static volatile long serverCmdRingAddr;
    public static volatile long diagRingAddr;

    public static volatile ByteBuffer frameView;
    public static volatile Dispatcher dispatcher;
    public static volatile ExtraDispatcher extraDispatcher;
    public static volatile Hooks17 hooks17;
    public static volatile ErrorSink errorSink;

    private static final AtomicLong ERROR_COUNT = new AtomicLong();
    private static volatile Throwable lastError;

    private static volatile double[][] shapeBoxes = new double[0][];
    public static volatile int shapeGeneration;
    public static volatile int fogOverrideRgba;
    public static volatile boolean hasRenderLayers;

    private static final ThreadLocal<int[]> ACTIVE_RENDER_LAYER = new ThreadLocal<int[]>() {
        @Override
        protected int[] initialValue() {
            return new int[1];
        }
    };

    /** Optional hook-error observer (for example, forwarding exceptions into the diag ring). */
    public interface ErrorSink {
        void onHookError(String hook, Throwable error);
    }

    /** Primary version-neutral dispatcher registered by the Marrow host agent. */
    public interface Dispatcher {
        int onHook(long hookBit);
        void onInit(Object mc, int versionTag);
        void onTick(Object mc, int versionTag);
        void onShutdown(Object mc);
        void onResize(Object target, int w, int h);
        void onFrameBegin(Object mc);
        void onFrameEnd(Object mc);
        void onWorldPost(Object target, Object mv, Object proj, int versionTag);
        void onHud(Object target, float partialTick, int versionTag);
        void onServerTick(Object server);
        void onPlayerJoin(Object player);
        void onPlayerLeave(Object player);
        void onNetC2S(Object packet);

        default int onBlockEvent(int kind, Object a, Object b, Object c, Object d, int tag) {
            return 0;
        }

        default void onChunkEvent(int kind, Object level, Object chunkOrPos, int tag) {}
        default void onWorldEvent(int hookBitIdx, Object server, int tag) {}
        default void onWorldRenderInstanced(Object target, Object mv, Object proj, int tag) {}
        default void onScreenOverlay(Object screen, Object gfx, int mx, int my, float pt, int tag) {}
        default void onRegisterContent(int tag) {}
        default void onCommandExec(Object source, String cmd, int tag) {}

        default byte[] queryAsset(long pathHash) {
            return null;
        }

        default byte[] queryClotSection(long sectionId) {
            return null;
        }

        default Object[] wrapPackSources(Object[] sources, int tag) {
            return sources;
        }

        default Object getProxyContainer(int defId, Object state, Object level, Object pos) {
            return null;
        }

        default void initBlockState(Object builder, int tag) {}

        default Object interactionResult(int code, int tag) {
            return null;
        }

        default int onBlockUse(int defId, Object state, Object level, Object pos, Object player, Object hit, int tag) {
            return 0;
        }

        default int onBlockInteract(
            int defId, Object stack, Object state, Object level, Object pos,
            Object player, Object hand, Object hit, int tag
        ) {
            return 0;
        }

        default void onBlockPlace(int defId, Object state, Object level, Object pos, Object placer, Object stack, int tag) {}
        default void onBlockBreak(int defId, Object state, Object level, Object pos, boolean moved, int tag) {}

        default double[] getBlockShapeBox(int defId) {
            return null;
        }

        default int getBlockRenderLayer(Object block) {
            return 0;
        }
    }

    /**
     * Optional callback interface for Minecraft 1.21.1 section-dirty, GUI render, and raw input
     * hooks, kept separate from {@link Dispatcher} for full Java 8 binary and source compatibility.
     */
    public interface ExtraDispatcher {
        default void onSectionDirty(Object levelRenderer, int sx, int sy, int sz, int versionTag) {}

        default void onGuiRender(Object gui, Object guiGraphics, Object deltaTracker, int versionTag) {}

        default boolean onKey(long window, int key, int scancode, int action, int mods) {
            return false;
        }

        default boolean onChar(long window, int codepoint, int mods) {
            return false;
        }

        default void onMouseMove(long window, double xpos, double ypos) {}

        default boolean onMouseButton(long window, int button, int action, int mods) {
            return false;
        }

        default boolean onScroll(long window, double dx, double dy) {
            return false;
        }
    }

    /** Legacy Minecraft 1.7.10 callback interface folded directly into {@link MarrowBridge}. */
    public interface Hooks17 {
        void onReloadResources(Object resourceManager, Object packList);
        void onRegisterBlocks(ClassLoader loader);
        void onRegisterItems(ClassLoader loader);
        void onWorldPre(Object entityRenderer, float partialTick);
        void onFogColor(Object entityRenderer, int rgba);
        void onBeforeDisplayCreate();
        void onChunkLoad(Object chunk);
        void onChunkUnload(Object chunk);

        default int onBlockInteract(Object player, Object world, Object stack, int x, int y, int z, int face) {
            return 0;
        }
    }

    private MarrowBridge() {}

    public static boolean isInteractCancelled(int outFlags) {
        return (outFlags & (OUT_CANCEL_EVENT | OUT_CANCEL_INTERACT)) != 0;
    }

    public static long errorCount() {
        return ERROR_COUNT.get();
    }

    public static Throwable lastError() {
        return lastError;
    }

    public static void resetErrorsForTest() {
        ERROR_COUNT.set(0L);
        lastError = null;
    }

    /** Installs or clears the optional {@link ExtraDispatcher} for render and input callbacks. */
    public static void setExtraDispatcher(ExtraDispatcher listener) {
        extraDispatcher = listener;
    }

    /** Bootstrap delegate for {@code LevelRenderer.setSectionDirty(int, int, int)}. */
    public static void onSectionDirty(Object levelRenderer, int sx, int sy, int sz, int versionTag) {
        ExtraDispatcher d = extraDispatcher;
        if (d == null) {
            return;
        }
        try {
            d.onSectionDirty(levelRenderer, sx, sy, sz, versionTag);
        } catch (Throwable t) {
            reportError("onSectionDirty", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    /** Bootstrap delegate for {@code Gui.render(GuiGraphics, DeltaTracker)}. */
    public static void onGuiRender(Object gui, Object guiGraphics, Object deltaTracker, int versionTag) {
        ExtraDispatcher d = extraDispatcher;
        if (d == null) {
            return;
        }
        try {
            d.onGuiRender(gui, guiGraphics, deltaTracker, versionTag);
        } catch (Throwable t) {
            reportError("onGuiRender", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    /** Bootstrap head-veto delegate for {@code KeyboardHandler.keyPress(long, int, int, int, int)}. */
    public static boolean onKey(long window, int key, int scancode, int action, int mods) {
        ExtraDispatcher d = extraDispatcher;
        if (d == null) {
            return false;
        }
        try {
            return d.onKey(window, key, scancode, action, mods);
        } catch (Throwable t) {
            reportError("onKey", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            return false;
        }
    }

    /** Bootstrap head-veto delegate for {@code KeyboardHandler.charTyped(long, int, int)}. */
    public static boolean onChar(long window, int codepoint, int mods) {
        ExtraDispatcher d = extraDispatcher;
        if (d == null) {
            return false;
        }
        try {
            return d.onChar(window, codepoint, mods);
        } catch (Throwable t) {
            reportError("onChar", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            return false;
        }
    }

    /** Bootstrap delegate for {@code MouseHandler.onMove(long, double, double)}. */
    public static void onMouseMove(long window, double xpos, double ypos) {
        ExtraDispatcher d = extraDispatcher;
        if (d == null) {
            return;
        }
        try {
            d.onMouseMove(window, xpos, ypos);
        } catch (Throwable t) {
            reportError("onMouseMove", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    /** Bootstrap head-veto delegate for {@code MouseHandler.onPress(long, int, int, int)}. */
    public static boolean onMouseButton(long window, int button, int action, int mods) {
        ExtraDispatcher d = extraDispatcher;
        if (d == null) {
            return false;
        }
        try {
            return d.onMouseButton(window, button, action, mods);
        } catch (Throwable t) {
            reportError("onMouseButton", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            return false;
        }
    }

    /** Bootstrap head-veto delegate for {@code MouseHandler.onScroll(long, double, double)}. */
    public static boolean onScroll(long window, double dx, double dy) {
        ExtraDispatcher d = extraDispatcher;
        if (d == null) {
            return false;
        }
        try {
            return d.onScroll(window, dx, dy);
        } catch (Throwable t) {
            reportError("onScroll", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            return false;
        }
    }

    public static int onHook(long hookBit) {
        if ((activeHooksMask & hookBit) == 0L) {
            return 0;
        }
        Dispatcher d = dispatcher;
        if (d == null) {
            return 0;
        }
        try {
            return d.onHook(hookBit);
        } catch (Throwable t) {
            reportError("onHook", t);
            return 0;
        }
    }

    public static void onInit(Object mc, int tag) {
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onInit(mc, tag);
            } catch (Throwable t) {
                reportError("onInit", t);
            }
        }
    }

    public static void onTick(Object mc, int tag) {
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onTick(mc, tag);
            } catch (Throwable t) {
                reportError("onTick", t);
            }
        }
    }

    public static void onShutdown(Object mc) {
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onShutdown(mc);
            } catch (Throwable t) {
                reportError("onShutdown", t);
            }
        }
    }

    public static void onResize(Object target, int w, int h) {
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onResize(target, w, h);
            } catch (Throwable t) {
                reportError("onResize", t);
            }
        }
    }

    public static void onServerTick(Object srv) {
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onServerTick(srv);
            } catch (Throwable t) {
                reportError("onServerTick", t);
            }
        }
    }

    public static void onRegisterContent(int tag) {
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onRegisterContent(tag);
            } catch (Throwable t) {
                reportError("onRegisterContent", t);
            }
        }
    }

    public static void onFrameBegin(Object mc) {
        if ((activeHooksMask & (1L << 4)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onFrameBegin(mc);
            } catch (Throwable t) {
                reportError("onFrameBegin", t);
            }
        }
    }

    public static void onWorldPost(Object target, Object mv, Object proj, int tag) {
        if ((activeHooksMask & (1L << 5)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onWorldPost(target, mv, proj, tag);
            } catch (Throwable t) {
                reportError("onWorldPost", t);
            }
        }
    }

    public static void onHud(Object target, float pt, int tag) {
        if ((activeHooksMask & (1L << 6)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onHud(target, pt, tag);
            } catch (Throwable t) {
                reportError("onHud", t);
            }
        }
    }

    public static void onFrameEnd(Object mc) {
        if ((activeHooksMask & (1L << 7)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onFrameEnd(mc);
            } catch (Throwable t) {
                reportError("onFrameEnd", t);
            }
        }
    }

    public static void onPlayerJoin(Object p) {
        if ((activeHooksMask & (1L << 11)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onPlayerJoin(p);
            } catch (Throwable t) {
                reportError("onPlayerJoin", t);
            }
        }
    }

    public static void onPlayerLeave(Object p) {
        if ((activeHooksMask & (1L << 12)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onPlayerLeave(p);
            } catch (Throwable t) {
                reportError("onPlayerLeave", t);
            }
        }
    }

    public static void onNetC2S(Object pkt) {
        if ((activeHooksMask & (1L << 13)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onNetC2S(pkt);
            } catch (Throwable t) {
                reportError("onNetC2S", t);
            }
        }
    }

    public static int onBlockEvent(int kind, Object a, Object b, Object c, Object d0, int tag) {
        long bit = kind == 6 ? (1L << 20) : kind == 5 ? (1L << 21) : (1L << 22);
        if ((activeHooksMask & bit) == 0L) {
            return 0;
        }
        Dispatcher d = dispatcher;
        if (d == null) {
            return 0;
        }
        try {
            return d.onBlockEvent(kind, a, b, c, d0, tag);
        } catch (Throwable t) {
            reportError("onBlockEvent", t);
            return 0;
        }
    }

    public static void onChunkEvent(int kind, Object level, Object chunkOrPos, int tag) {
        long bit = kind == 9 ? (1L << 23) : (1L << 24);
        if ((activeHooksMask & bit) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onChunkEvent(kind, level, chunkOrPos, tag);
            } catch (Throwable t) {
                reportError("onChunkEvent", t);
            }
        }
    }

    public static void onWorldEvent(int hookBitIdx, Object server, int tag) {
        if ((activeHooksMask & (1L << (hookBitIdx & 63))) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onWorldEvent(hookBitIdx, server, tag);
            } catch (Throwable t) {
                reportError("onWorldEvent", t);
            }
        }
    }

    public static void onWorldRenderInstanced(Object target, Object mv, Object proj, int tag) {
        if ((activeHooksMask & (1L << 27)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onWorldRenderInstanced(target, mv, proj, tag);
            } catch (Throwable t) {
                reportError("onWorldRenderInstanced", t);
            }
        }
    }

    /**
     * Terrain draw head-veto delegate for Minecraft 1.21.1 {@code LevelRenderer.renderSectionLayer}.
     * Forwards directly to {@link VesselRuntime#onTerrainDraw} after the {@link #activeHooksMask} fast-path.
     */
    public static boolean onTerrainDraw(
        Object levelRenderer,
        Object renderType,
        double camX,
        double camY,
        double camZ,
        Object modelView,
        Object projection,
        int versionTag
    ) {
        if ((activeHooksMask & VesselRuntime.HOOK_TERRAIN_DRAW) == 0L) {
            return false;
        }
        return VesselRuntime.onTerrainDraw(
            levelRenderer, renderType, camX, camY, camZ, modelView, projection, versionTag
        );
    }

    /**
     * Terrain draw head-veto delegate for Minecraft 26.1.2 {@code ChunkSectionsToRender.renderGroup}.
     * Forwards directly to {@link VesselRuntime#onTerrainDraw} after the {@link #activeHooksMask} fast-path.
     */
    public static boolean onTerrainDraw(
        Object sectionsToRender,
        Object layerGroup,
        Object sampler,
        int versionTag
    ) {
        if ((activeHooksMask & VesselRuntime.HOOK_TERRAIN_DRAW) == 0L) {
            return false;
        }
        return VesselRuntime.onTerrainDraw(sectionsToRender, layerGroup, sampler, versionTag);
    }

    public static void onScreenOverlay(Object screen, Object gfx, int mx, int my, float pt, int tag) {
        if ((activeHooksMask & (1L << 6)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onScreenOverlay(screen, gfx, mx, my, pt, tag);
            } catch (Throwable t) {
                reportError("onScreenOverlay", t);
            }
        }
    }

    public static void onCommandExec(Object source, String cmd, int tag) {
        if ((activeHooksMask & (1L << 39)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onCommandExec(source, cmd, tag);
            } catch (Throwable t) {
                reportError("onCommandExec", t);
            }
        }
    }

    public static byte[] queryAsset(long pathHash) {
        Dispatcher d = dispatcher;
        if (d == null) {
            return null;
        }
        try {
            return d.queryAsset(pathHash);
        } catch (Throwable t) {
            reportError("queryAsset", t);
            return null;
        }
    }

    public static byte[] queryClotSection(long sectionId) {
        Dispatcher d = dispatcher;
        if (d == null) {
            return null;
        }
        try {
            return d.queryClotSection(sectionId);
        } catch (Throwable t) {
            reportError("queryClotSection", t);
            return null;
        }
    }

    public static Object[] wrapPackSources(Object[] sources, int tag) {
        Dispatcher d = dispatcher;
        if (d == null) {
            return sources;
        }
        try {
            Object[] out = d.wrapPackSources(sources, tag);
            return out != null ? out : sources;
        } catch (Throwable t) {
            reportError("wrapPackSources", t);
            return sources;
        }
    }

    public static Object getProxyContainer(int defId, Object state, Object level, Object pos) {
        Dispatcher d = dispatcher;
        if (d == null) {
            return null;
        }
        try {
            return d.getProxyContainer(defId, state, level, pos);
        } catch (Throwable t) {
            reportError("getProxyContainer", t);
            return null;
        }
    }

    public static void initBlockState(Object builder, int tag) {
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.initBlockState(builder, tag);
            } catch (Throwable t) {
                reportError("initBlockState", t);
            }
        }
    }

    public static Object interactionResult(int code, int tag) {
        Dispatcher d = dispatcher;
        if (d == null) {
            return null;
        }
        try {
            return d.interactionResult(code, tag);
        } catch (Throwable t) {
            reportError("interactionResult", t);
            return null;
        }
    }

    public static int onBlockUse(int defId, Object state, Object level, Object pos, Object player, Object hit, int tag) {
        if ((activeHooksMask & (1L << 22)) == 0L) {
            return 0;
        }
        Dispatcher d = dispatcher;
        if (d == null) {
            return 0;
        }
        try {
            return d.onBlockUse(defId, state, level, pos, player, hit, tag);
        } catch (Throwable t) {
            reportError("onBlockUse", t);
            return 0;
        }
    }

    public static int onBlockInteract(
        int defId, Object stack, Object state, Object level, Object pos,
        Object player, Object hand, Object hit, int tag
    ) {
        if ((activeHooksMask & (1L << 22)) == 0L) {
            return 0;
        }
        Dispatcher d = dispatcher;
        if (d == null) {
            return 0;
        }
        try {
            return d.onBlockInteract(defId, stack, state, level, pos, player, hand, hit, tag);
        } catch (Throwable t) {
            reportError("onBlockInteract", t);
            return 0;
        }
    }

    public static void onBlockPlace(int defId, Object state, Object level, Object pos, Object placer, Object stack, int tag) {
        if ((activeHooksMask & (1L << 20)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onBlockPlace(defId, state, level, pos, placer, stack, tag);
            } catch (Throwable t) {
                reportError("onBlockPlace", t);
            }
        }
    }

    public static void onBlockBreak(int defId, Object state, Object level, Object pos, boolean moved, int tag) {
        if ((activeHooksMask & (1L << 21)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onBlockBreak(defId, state, level, pos, moved, tag);
            } catch (Throwable t) {
                reportError("onBlockBreak", t);
            }
        }
    }

    // Legacy 1.7.10 trampolines (previously MarrowBridge17).

    public static void onReloadResources(Object resourceManager, Object packList) {
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                h.onReloadResources(resourceManager, packList);
            } catch (Throwable t) {
                reportError("onReloadResources", t);
            }
        }
    }

    public static void onRegisterBlocks() {
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                h.onRegisterBlocks(Thread.currentThread().getContextClassLoader());
            } catch (Throwable t) {
                reportError("onRegisterBlocks", t);
            }
        }
    }

    public static void onRegisterItems() {
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                h.onRegisterItems(Thread.currentThread().getContextClassLoader());
            } catch (Throwable t) {
                reportError("onRegisterItems", t);
            }
        }
    }

    public static void onWorldPre(Object entityRenderer, float partialTick) {
        if ((activeHooksMask & (1L << 16)) == 0L) {
            return;
        }
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                h.onWorldPre(entityRenderer, partialTick);
            } catch (Throwable t) {
                reportError("onWorldPre", t);
            }
        }
    }

    public static void onFogColor(Object entityRenderer) {
        int rgba = fogOverrideRgba;
        if ((rgba & 0xFF) == 0) {
            return;
        }
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                h.onFogColor(entityRenderer, rgba);
            } catch (Throwable t) {
                reportError("onFogColor", t);
            }
        }
    }

    public static void onBeforeDisplayCreate() {
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                h.onBeforeDisplayCreate();
            } catch (Throwable t) {
                reportError("onBeforeDisplayCreate", t);
            }
        }
    }

    public static void onChunkLoad(Object chunk) {
        if ((activeHooksMask & (1L << 23)) == 0L) {
            return;
        }
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                h.onChunkLoad(chunk);
            } catch (Throwable t) {
                reportError("onChunkLoad", t);
            }
        }
    }

    public static void onChunkUnload(Object chunk) {
        if ((activeHooksMask & (1L << 24)) == 0L) {
            return;
        }
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                h.onChunkUnload(chunk);
            } catch (Throwable t) {
                reportError("onChunkUnload", t);
            }
        }
    }

    public static boolean onBlockInteract(
        Object player, Object world, Object stack, int x, int y, int z, int face
    ) {
        if ((activeHooksMask & (1L << 22)) == 0L) {
            return false;
        }
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                return isInteractCancelled(h.onBlockInteract(player, world, stack, x, y, z, face));
            } catch (Throwable t) {
                reportError("onBlockInteract17", t);
            }
        }
        return false;
    }

    public static synchronized void registerBlockShape(
        int blockDefId, double minX, double minY, double minZ, double maxX, double maxY, double maxZ
    ) {
        if (blockDefId < 0 || blockDefId >= 65536) {
            return;
        }
        double[][] cur = shapeBoxes;
        int n = blockDefId >= cur.length
            ? Math.min(Math.max(16, Integer.highestOneBit(blockDefId) << 1), 65536)
            : cur.length;
        double[][] next = new double[n][];
        System.arraycopy(cur, 0, next, 0, cur.length);
        next[blockDefId] = new double[] { minX, minY, minZ, maxX, maxY, maxZ };
        shapeBoxes = next;
        shapeGeneration++;
    }

    public static synchronized void clearBlockShapes() {
        shapeBoxes = new double[0][];
        shapeGeneration++;
    }

    public static double[] getBlockShapeBox(int blockDefId) {
        double[][] cur = shapeBoxes;
        if (blockDefId >= 0 && blockDefId < cur.length && cur[blockDefId] != null) {
            return cur[blockDefId];
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                double[] b = d.getBlockShapeBox(blockDefId);
                if (b != null && b.length >= 6) {
                    return b;
                }
            } catch (Throwable t) {
                reportError("getBlockShapeBox", t);
            }
        }
        return FULL_CUBE;
    }

    public static int setActiveRenderLayer(Object block) {
        if (!hasRenderLayers) {
            return 0;
        }
        Dispatcher d = dispatcher;
        int layer = 0;
        if (d != null) {
            try {
                layer = d.getBlockRenderLayer(block);
            } catch (Throwable t) {
                reportError("getBlockRenderLayer", t);
            }
        }
        if (layer != 0) {
            ACTIVE_RENDER_LAYER.get()[0] = layer;
        }
        return layer;
    }

    public static void clearActiveRenderLayer(int layer) {
        if (layer != 0) {
            ACTIVE_RENDER_LAYER.get()[0] = 0;
        }
    }

    public static int activeRenderLayer() {
        return hasRenderLayers ? ACTIVE_RENDER_LAYER.get()[0] : 0;
    }

    public static void setFogOverride(int rgba) {
        fogOverrideRgba = rgba;
    }

    public static float blendFog(float base, int rgba, int shift) {
        float a = (rgba & 0xFF) / 255f;
        return (Float.isFinite(base) ? base : 0f) * (1f - a) + (((rgba >>> shift) & 0xFF) / 255f) * a;
    }

    private static void reportError(String hook, Throwable t) {
        lastError = t;
        long count = ERROR_COUNT.incrementAndGet();
        ErrorSink sink = errorSink;
        if (sink != null) {
            try {
                sink.onHookError(hook, t);
            } catch (Throwable sinkErr) {
                System.err.println("[Marrow] errorSink failed in " + hook + ": " + sinkErr);
            }
        }
        if (count <= MAX_LOGGED_ERRORS) {
            System.err.println("[Marrow] hook error in " + hook + " (#" + count + "): " + t);
        } else if (count == MAX_LOGGED_ERRORS + 1L) {
            System.err.println("[Marrow] further hook errors suppressed on stderr (see errorCount/errorSink)");
        }
    }
}
