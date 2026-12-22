package com.marrow.bridge;

import java.nio.ByteBuffer;

public final class MarrowBridge {
    public static volatile long activeHooksMask;
    public static volatile long frameAddr, eventRingAddr, cmdRingAddr, packetArenaAddr;
    public static volatile ByteBuffer frameView;
    public static volatile Dispatcher dispatcher;
    private static volatile boolean errorLogged;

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
    }

    private MarrowBridge() {}

    public static int onHook(long hookBit) {
        if ((activeHooksMask & hookBit) == 0L) return 0;
        Dispatcher d = dispatcher;
        if (d == null) return 0;
        try { return d.onHook(hookBit); } catch (Throwable t) { logOnce(t); return 0; }
    }

    public static void onInit(Object mc, int tag) {
        Dispatcher d = dispatcher; if (d != null) try { d.onInit(mc, tag); } catch (Throwable t) { logOnce(t); }
    }
    public static void onTick(Object mc, int tag) {
        Dispatcher d = dispatcher; if (d != null) try { d.onTick(mc, tag); } catch (Throwable t) { logOnce(t); }
    }
    public static void onShutdown(Object mc) {
        Dispatcher d = dispatcher; if (d != null) try { d.onShutdown(mc); } catch (Throwable t) { logOnce(t); }
    }
    public static void onResize(Object target, int w, int h) {
        Dispatcher d = dispatcher; if (d != null) try { d.onResize(target, w, h); } catch (Throwable t) { logOnce(t); }
    }
    public static void onFrameBegin(Object mc) {
        if ((activeHooksMask & 16L) == 0L) return;
        Dispatcher d = dispatcher; if (d != null) try { d.onFrameBegin(mc); } catch (Throwable t) { logOnce(t); }
    }
    public static void onFrameEnd(Object mc) {
        if ((activeHooksMask & 128L) == 0L) return;
        Dispatcher d = dispatcher; if (d != null) try { d.onFrameEnd(mc); } catch (Throwable t) { logOnce(t); }
    }
    public static void onWorldPost(Object target, Object mv, Object proj, int tag) {
        if ((activeHooksMask & 32L) == 0L) return;
        Dispatcher d = dispatcher; if (d != null) try { d.onWorldPost(target, mv, proj, tag); } catch (Throwable t) { logOnce(t); }
    }
    public static void onHud(Object target, float pt, int tag) {
        if ((activeHooksMask & 64L) == 0L) return;
        Dispatcher d = dispatcher; if (d != null) try { d.onHud(target, pt, tag); } catch (Throwable t) { logOnce(t); }
    }
    public static void onServerTick(Object srv) {
        Dispatcher d = dispatcher; if (d != null) try { d.onServerTick(srv); } catch (Throwable t) { logOnce(t); }
    }
    public static void onPlayerJoin(Object p) {
        if ((activeHooksMask & 2048L) == 0L) return;
        Dispatcher d = dispatcher; if (d != null) try { d.onPlayerJoin(p); } catch (Throwable t) { logOnce(t); }
    }
    public static void onPlayerLeave(Object p) {
        if ((activeHooksMask & 4096L) == 0L) return;
        Dispatcher d = dispatcher; if (d != null) try { d.onPlayerLeave(p); } catch (Throwable t) { logOnce(t); }
    }
    public static void onNetC2S(Object pkt) {
        if ((activeHooksMask & 8192L) == 0L) return;
        Dispatcher d = dispatcher; if (d != null) try { d.onNetC2S(pkt); } catch (Throwable t) { logOnce(t); }
    }

    private static void logOnce(Throwable t) {
        if (!errorLogged) { errorLogged = true; System.err.println("[Marrow] hook error: " + t); }
    }
}