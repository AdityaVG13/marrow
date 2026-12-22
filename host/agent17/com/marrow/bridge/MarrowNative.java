package com.marrow.bridge;

import java.nio.ByteBuffer;

/**
 * Pure Java 8 JNI bindings for standalone vanilla Minecraft 1.7.10.
 *
 * <p>Loaded into the bootstrap classloader by {@code MarrowAgent17.premain} alongside
 * {@link MarrowBridge}. {@link #loadLibrary(String)} must execute from this class so
 * the JVM binds {@code marrow.dll}/{@code libmarrow.dylib}/{@code libmarrow.so} to the
 * same classloader that declares these native methods.
 *
 * <p>Signatures match the zero-JDK-header C11 forwarders in
 * {@code packages/engine/sys/c/jni_bridge.c} (commit {@code 6eb2683}).
 */
public final class MarrowNative {
    public static volatile boolean loaded;

    private MarrowNative() {}

    public static synchronized boolean loadLibrary(String absPath) {
        if (loaded) {
            return true;
        }
        if (absPath == null || absPath.isEmpty()) {
            return false;
        }
        try {
            System.load(absPath);
            loaded = true;
            return true;
        } catch (Throwable t) {
            System.err.println("[Marrow17] System.load failed for " + absPath + ": " + t);
            return false;
        }
    }

    public static native int abiVersion();
    public static native int init(long frameAddr, long glLoader);
    public static native void shutdown();
    public static native int dispatch(long frameAddr, long hookBit);
    public static native void onResize(long frameAddr, int width, int height);
    public static native int pollControl(long frameAddr);
    public static native long query(long kind, long arg, long outAddr, long outCap);
    public static native int threadEnter();
    public static native void threadLeave();
    public static native int lastTrap();
    public static native long directBufferAddress(ByteBuffer buf);
    public static native int mmapClot(int slot, byte[] pathUtf8);
    public static native int reloadMod(int slot, byte[] dllUtf8, byte[] shadowUtf8);
    public static native int setConfig(byte[] keyUtf8, byte[] valUtf8);
}
