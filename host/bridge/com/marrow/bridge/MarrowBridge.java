package com.marrow.bridge;

import java.nio.ByteBuffer;

public final class MarrowBridge {
    public static volatile long activeHooksMask;
    public static volatile long frameAddr, eventRingAddr, cmdRingAddr, packetArenaAddr;
    public static volatile ByteBuffer frameView;
    public static volatile Dispatcher dispatcher;
    private static volatile boolean errorLogged;
    private static final double[] FULL_CUBE = { 0d, 0d, 0d, 16d, 16d, 16d };
    private static volatile double[][] shapeBoxes = new double[0][];
    public static volatile int shapeGeneration, fogOverrideRgba;
    public static volatile boolean hasRenderLayers;
    private static final ThreadLocal<int[]> activeRenderLayer = new ThreadLocal<int[]>() { @Override protected int[] initialValue() { return new int[1]; } };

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
        default int onBlockEvent(int kind, Object a, Object b, Object c, Object d, int tag) { return 0; }
        default void onChunkEvent(int kind, Object level, Object chunkOrPos, int tag) {}
        default void onWorldEvent(int hookBitIdx, Object server, int tag) {}
        default void onWorldRenderInstanced(Object target, Object mv, Object proj, int tag) {}
        default void onScreenOverlay(Object screen, Object gfx, int mx, int my, float pt, int tag) {}
        default void onRegisterContent(int tag) {}
        default void onCommandExec(Object source, String cmd, int tag) {}
        default byte[] queryAsset(long pathHash) { return null; }
        default byte[] queryClotSection(long sectionId) { return null; }
        default Object[] wrapPackSources(Object[] sources, int tag) { return sources; }
        default Object getProxyContainer(int defId, Object state, Object level, Object pos) { return null; }
        default void initBlockState(Object builder, int tag) {}
        default Object interactionResult(int code, int tag) { return null; }
        default int onBlockUse(int defId, Object state, Object level, Object pos, Object player, Object hit, int tag) { return 0; }
        default int onBlockInteract(int defId, Object stack, Object state, Object level, Object pos, Object player, Object hand, Object hit, int tag) { return 0; }
        default void onBlockPlace(int defId, Object state, Object level, Object pos, Object placer, Object stack, int tag) {}
        default void onBlockBreak(int defId, Object state, Object level, Object pos, boolean moved, int tag) {}
        default double[] getBlockShapeBox(int defId) { return null; }
        default int getBlockRenderLayer(Object block) { return 0; }
    }

    private MarrowBridge() {}

    public static int onHook(long hookBit) {
        if ((activeHooksMask & hookBit) == 0L) return 0;
        Dispatcher d = dispatcher; if (d == null) return 0;
        try { return d.onHook(hookBit); } catch (Throwable t) { logOnce(t); return 0; }
    }
    public static void onInit(Object mc, int tag) { Dispatcher d = dispatcher; if (d != null) try { d.onInit(mc, tag); } catch (Throwable t) { logOnce(t); } }
    public static void onTick(Object mc, int tag) { Dispatcher d = dispatcher; if (d != null) try { d.onTick(mc, tag); } catch (Throwable t) { logOnce(t); } }
    public static void onShutdown(Object mc) { Dispatcher d = dispatcher; if (d != null) try { d.onShutdown(mc); } catch (Throwable t) { logOnce(t); } }
    public static void onResize(Object target, int w, int h) { Dispatcher d = dispatcher; if (d != null) try { d.onResize(target, w, h); } catch (Throwable t) { logOnce(t); } }
    public static void onServerTick(Object srv) { Dispatcher d = dispatcher; if (d != null) try { d.onServerTick(srv); } catch (Throwable t) { logOnce(t); } }
    public static void onRegisterContent(int tag) { Dispatcher d = dispatcher; if (d != null) try { d.onRegisterContent(tag); } catch (Throwable t) { logOnce(t); } }
    public static void onFrameBegin(Object mc) { if ((activeHooksMask & (1L << 4)) != 0L) { Dispatcher d = dispatcher; if (d != null) try { d.onFrameBegin(mc); } catch (Throwable t) { logOnce(t); } } }
    public static void onWorldPost(Object target, Object mv, Object proj, int tag) { if ((activeHooksMask & (1L << 5)) != 0L) { Dispatcher d = dispatcher; if (d != null) try { d.onWorldPost(target, mv, proj, tag); } catch (Throwable t) { logOnce(t); } } }
    public static void onHud(Object target, float pt, int tag) { if ((activeHooksMask & (1L << 6)) != 0L) { Dispatcher d = dispatcher; if (d != null) try { d.onHud(target, pt, tag); } catch (Throwable t) { logOnce(t); } } }
    public static void onFrameEnd(Object mc) { if ((activeHooksMask & (1L << 7)) != 0L) { Dispatcher d = dispatcher; if (d != null) try { d.onFrameEnd(mc); } catch (Throwable t) { logOnce(t); } } }
    public static void onPlayerJoin(Object p) { if ((activeHooksMask & (1L << 11)) != 0L) { Dispatcher d = dispatcher; if (d != null) try { d.onPlayerJoin(p); } catch (Throwable t) { logOnce(t); } } }
    public static void onPlayerLeave(Object p) { if ((activeHooksMask & (1L << 12)) != 0L) { Dispatcher d = dispatcher; if (d != null) try { d.onPlayerLeave(p); } catch (Throwable t) { logOnce(t); } } }
    public static void onNetC2S(Object pkt) { if ((activeHooksMask & (1L << 13)) != 0L) { Dispatcher d = dispatcher; if (d != null) try { d.onNetC2S(pkt); } catch (Throwable t) { logOnce(t); } } }
    public static int onBlockEvent(int kind, Object a, Object b, Object c, Object d0, int tag) {
        if ((activeHooksMask & (kind == 6 ? (1L << 20) : kind == 5 ? (1L << 21) : (1L << 22))) == 0L) return 0;
        Dispatcher d = dispatcher; if (d == null) return 0;
        try { return d.onBlockEvent(kind, a, b, c, d0, tag); } catch (Throwable t) { logOnce(t); return 0; }
    }
    public static void onChunkEvent(int kind, Object level, Object chunkOrPos, int tag) {
        if ((activeHooksMask & (kind == 9 ? (1L << 23) : (1L << 24))) == 0L) return;
        Dispatcher d = dispatcher; if (d != null) try { d.onChunkEvent(kind, level, chunkOrPos, tag); } catch (Throwable t) { logOnce(t); }
    }
    public static void onWorldEvent(int hookBitIdx, Object server, int tag) {
        if ((activeHooksMask & (1L << (hookBitIdx & 63))) == 0L) return;
        Dispatcher d = dispatcher; if (d != null) try { d.onWorldEvent(hookBitIdx, server, tag); } catch (Throwable t) { logOnce(t); }
    }
    public static void onWorldRenderInstanced(Object target, Object mv, Object proj, int tag) { if ((activeHooksMask & (1L << 27)) != 0L) { Dispatcher d = dispatcher; if (d != null) try { d.onWorldRenderInstanced(target, mv, proj, tag); } catch (Throwable t) { logOnce(t); } } }
    public static void onScreenOverlay(Object screen, Object gfx, int mx, int my, float pt, int tag) { if ((activeHooksMask & (1L << 6)) != 0L) { Dispatcher d = dispatcher; if (d != null) try { d.onScreenOverlay(screen, gfx, mx, my, pt, tag); } catch (Throwable t) { logOnce(t); } } }
    public static void onCommandExec(Object source, String cmd, int tag) { if ((activeHooksMask & (1L << 39)) != 0L) { Dispatcher d = dispatcher; if (d != null) try { d.onCommandExec(source, cmd, tag); } catch (Throwable t) { logOnce(t); } } }
    public static byte[] queryAsset(long pathHash) { Dispatcher d = dispatcher; if (d == null) return null; try { return d.queryAsset(pathHash); } catch (Throwable t) { logOnce(t); return null; } }
    public static byte[] queryClotSection(long sectionId) { Dispatcher d = dispatcher; if (d == null) return null; try { return d.queryClotSection(sectionId); } catch (Throwable t) { logOnce(t); return null; } }
    public static Object[] wrapPackSources(Object[] sources, int tag) { Dispatcher d = dispatcher; if (d == null) return sources; try { Object[] out = d.wrapPackSources(sources, tag); return out != null ? out : sources; } catch (Throwable t) { logOnce(t); return sources; } }
    public static Object getProxyContainer(int defId, Object state, Object level, Object pos) { Dispatcher d = dispatcher; if (d == null) return null; try { return d.getProxyContainer(defId, state, level, pos); } catch (Throwable t) { logOnce(t); return null; } }
    public static void initBlockState(Object builder, int tag) { Dispatcher d = dispatcher; if (d != null) try { d.initBlockState(builder, tag); } catch (Throwable t) { logOnce(t); } }
    public static Object interactionResult(int code, int tag) { Dispatcher d = dispatcher; if (d == null) return null; try { return d.interactionResult(code, tag); } catch (Throwable t) { logOnce(t); return null; } }

    public static int onBlockUse(int defId, Object state, Object level, Object pos, Object player, Object hit, int tag) {
        if ((activeHooksMask & (1L << 22)) == 0L) return 0;
        Dispatcher d = dispatcher; if (d == null) return 0;
        try { return d.onBlockUse(defId, state, level, pos, player, hit, tag); } catch (Throwable t) { logOnce(t); return 0; }
    }
    public static int onBlockInteract(int defId, Object stack, Object state, Object level, Object pos, Object player, Object hand, Object hit, int tag) {
        if ((activeHooksMask & (1L << 22)) == 0L) return 0;
        Dispatcher d = dispatcher; if (d == null) return 0;
        try { return d.onBlockInteract(defId, stack, state, level, pos, player, hand, hit, tag); } catch (Throwable t) { logOnce(t); return 0; }
    }
    public static void onBlockPlace(int defId, Object state, Object level, Object pos, Object placer, Object stack, int tag) {
        if ((activeHooksMask & (1L << 20)) == 0L) return;
        Dispatcher d = dispatcher; if (d != null) try { d.onBlockPlace(defId, state, level, pos, placer, stack, tag); } catch (Throwable t) { logOnce(t); }
    }
    public static void onBlockBreak(int defId, Object state, Object level, Object pos, boolean moved, int tag) {
        if ((activeHooksMask & (1L << 21)) == 0L) return;
        Dispatcher d = dispatcher; if (d != null) try { d.onBlockBreak(defId, state, level, pos, moved, tag); } catch (Throwable t) { logOnce(t); }
    }
    public static synchronized void registerBlockShape(int blockDefId, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if (blockDefId < 0 || blockDefId >= 65536) return;
        double[][] cur = shapeBoxes;
        int n = blockDefId >= cur.length ? Math.min(Math.max(16, Integer.highestOneBit(blockDefId) << 1), 65536) : cur.length;
        double[][] next = new double[n][]; System.arraycopy(cur, 0, next, 0, cur.length);
        next[blockDefId] = new double[] { minX, minY, minZ, maxX, maxY, maxZ };
        shapeBoxes = next; shapeGeneration++;
    }
    public static synchronized void clearBlockShapes() { shapeBoxes = new double[0][]; shapeGeneration++; }
    public static double[] getBlockShapeBox(int blockDefId) {
        double[][] cur = shapeBoxes;
        if (blockDefId >= 0 && blockDefId < cur.length && cur[blockDefId] != null) return cur[blockDefId];
        Dispatcher d = dispatcher;
        if (d != null) try { double[] b = d.getBlockShapeBox(blockDefId); if (b != null && b.length >= 6) return b; } catch (Throwable t) { logOnce(t); }
        return FULL_CUBE;
    }

    public static int setActiveRenderLayer(Object block) { if (!hasRenderLayers) return 0; Dispatcher d = dispatcher; int l = 0; if (d != null) try { l = d.getBlockRenderLayer(block); } catch (Throwable t) { logOnce(t); } if (l != 0) activeRenderLayer.get()[0] = l; return l; }
    public static void clearActiveRenderLayer(int layer) { if (layer != 0) activeRenderLayer.get()[0] = 0; }
    public static int activeRenderLayer() { return hasRenderLayers ? activeRenderLayer.get()[0] : 0; }
    public static void setFogOverride(int rgba) { fogOverrideRgba = rgba; }
    public static float blendFog(float base, int rgba, int shift) { float a = (rgba & 0xFF) / 255f; return (Float.isFinite(base) ? base : 0f) * (1f - a) + (((rgba >>> shift) & 0xFF) / 255f) * a; }
    private static void logOnce(Throwable t) { if (!errorLogged) { errorLogged = true; System.err.println("[Marrow] hook error: " + t); } }
}
