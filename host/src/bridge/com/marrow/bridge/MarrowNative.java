package com.marrow.bridge;

import java.nio.ByteBuffer;

/**
 * Pure Java 8 JNI bindings for the Marrow native runtime library.
 *
 * <p>Loaded into the bootstrap classloader alongside {@link MarrowBridge}. Calling
 * {@link #loadLibrary(String)} from this class ensures {@code marrow.dll}, {@code libmarrow.dylib},
 * or {@code libmarrow.so} is bound to the exact classloader that declares these native methods.
 *
 * <p>Signatures match the 15 exported {@code Java_com_marrow_bridge_MarrowNative_*} symbols in
 * {@code packages/runtime/jni_exports.blood} and {@code packages/engine/sys/c/jni_bridge.c}.
 */
public final class MarrowNative {
    public static volatile boolean loaded;
    public static volatile String loadedPath;
    public static volatile Throwable lastLoadError;

    private MarrowNative() {}

    /** Loads the native Marrow shared library at {@code absPath} once. */
    public static synchronized boolean loadLibrary(String absPath) {
        if (loaded) {
            return true;
        }
        if (absPath == null || absPath.isEmpty()) {
            lastLoadError = new IllegalArgumentException("Native library path is empty");
            System.err.println("[Marrow] System.load skipped: native library path is empty");
            return false;
        }
        try {
            System.load(absPath);
            loadedPath = absPath;
            lastLoadError = null;
            loaded = true;
            return true;
        } catch (Throwable t) {
            lastLoadError = t;
            System.err.println("[Marrow] System.load failed for " + absPath + ": " + t);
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
    public static native int setConfigFlags(long flags, byte[] keyUtf8, byte[] valUtf8);
}
