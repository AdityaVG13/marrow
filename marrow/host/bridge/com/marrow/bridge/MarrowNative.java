package com.marrow.bridge;

public final class MarrowNative {
    public static volatile boolean loaded;

    private MarrowNative() {}

    public static boolean loadLibrary(String absPath) {
        if (loaded) return true;
        if (absPath == null || absPath.isEmpty()) return false;
        try {
            System.load(absPath);
            loaded = true;
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static native int abiVersion();
    public static native int init(long frameAddr, long glLoader);
    public static native void shutdown();
    public static native int dispatch(long frameAddr, long hookBit);
    public static native void onResize(long frameAddr, int w, int h);
    public static native int pollControl(long frameAddr);
    public static native int reloadMod(long slot, String dllPath, String shadowDir);
    public static native long mmapClot(long slot, String clotPath);
    public static native long query(long kind, long arg, long outAddr, long outCap);
    public static native int setConfig(long flags, String key, String val);
}