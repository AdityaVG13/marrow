package com.marrow.hostcore;

import java.util.Locale;

/**
 * Unified native transport abstraction spanning Java 8..21 (JNI + direct ByteBuffer) and
 * Java 22+/25 (Foreign Function & Memory API via the multi-release JAR overlay).
 *
 * <p>Callers obtain the active implementation through {@link #create()}. Set system property
 * {@code marrow.backend=jni} to force the JNI backend on newer JVMs, or {@code marrow.backend=ffm}
 * to require the FFM backend and fail loudly if unavailable.
 */
public interface NativeBackend {
    /** System property overriding automatic backend selection ({@code "ffm"} or {@code "jni"}). */
    String BACKEND_PROPERTY = "marrow.backend";

    /** Minimum Java feature release eligible for the FFM backend. */
    int FFM_MIN_JAVA_FEATURE = 22;

    /** Short identifier for diagnostics ({@code "ffm-25"} or {@code "jni-8"}). */
    String backendName();

    /** Corresponding {@code HostAbi.HCAP_*} capability bit for this backend. */
    long hostCapBit();

    /** Loads and binds the native Marrow shared library at {@code absDllPath}. */
    boolean bind(String absDllPath);

    /** Returns {@code true} after {@link #bind(String)} succeeds. */
    boolean isBound();

    /**
     * Allocates a zeroed off-heap region of {@code bytes} aligned to {@code align}
     * (must be a positive power of two; use {@link HostAbi#ALIGNMENT} for shared frames and rings).
     */
    OffHeapRegion allocAligned(long bytes, long align);

    default OffHeapRegion allocateAligned(long byteSize, long byteAlignment) {
        return allocAligned(byteSize, byteAlignment);
    }

    int abiVersion();
    int init(long frameAddr, long glLoaderAddr);
    void shutdown();
    int dispatch(long frameAddr, long hookBit);
    int pollControl(long frameAddr);
    void onResize(long frameAddr, int width, int height);
    long mmapClot(long slot, String clotPath);
    int reloadMod(long slot, String dllPath, String shadowDir);
    int setConfig(long flags, String key, String val);
    long query(long kind, long arg, long outAddr, long outCap);
    int threadEnter();
    void threadLeave();
    int lastTrap();

    default int takeLastTrap() {
        return lastTrap();
    }

    /** Ensures all prior reads and writes are ordered before any subsequent writes. */
    void releaseFence();

    /** Ensures all prior reads are ordered before any subsequent reads and writes. */
    void acquireFence();

    /** Loads a 64-bit little-endian integer from aligned raw native address {@code addr} with acquire ordering. */
    long loadLongAcquire(long addr);

    /** Stores a 64-bit little-endian integer to aligned raw native address {@code addr} with release ordering. */
    void storeLongRelease(long addr, long value);

    default long loadLongAcquire(OffHeapRegion region, long offset) {
        return region.loadLongAcquire(offset);
    }

    default void storeLongRelease(OffHeapRegion region, long offset, long value) {
        region.storeLongRelease(offset, value);
    }

    default byte getByte(OffHeapRegion region, long offset) {
        return region.getByte(offset);
    }

    default short getShort(OffHeapRegion region, long offset) {
        return region.getShort(offset);
    }

    default int getInt(OffHeapRegion region, long offset) {
        return region.getInt(offset);
    }

    default long getLong(OffHeapRegion region, long offset) {
        return region.getLong(offset);
    }

    default float getFloat(OffHeapRegion region, long offset) {
        return region.getFloat(offset);
    }

    default double getDouble(OffHeapRegion region, long offset) {
        return region.getDouble(offset);
    }

    default void getBytes(OffHeapRegion region, long offset, byte[] dst, int dstOff, int len) {
        region.getBytes(offset, dst, dstOff, len);
    }

    default void putByte(OffHeapRegion region, long offset, byte value) {
        region.putByte(offset, value);
    }

    default void putShort(OffHeapRegion region, long offset, short value) {
        region.putShort(offset, value);
    }

    default void putInt(OffHeapRegion region, long offset, int value) {
        region.putInt(offset, value);
    }

    default void putLong(OffHeapRegion region, long offset, long value) {
        region.putLong(offset, value);
    }

    default void putFloat(OffHeapRegion region, long offset, float value) {
        region.putFloat(offset, value);
    }

    default void putDouble(OffHeapRegion region, long offset, double value) {
        region.putDouble(offset, value);
    }

    default void putBytes(OffHeapRegion region, long offset, byte[] src, int srcOff, int len) {
        region.putBytes(offset, src, srcOff, len);
    }

    /**
     * Creates the preferred backend for the current JVM: {@code FfmNativeBackend} on Java 22+
     * when the multi-release overlay is present, and {@link JniNativeBackend} on Java 8..21.
     */
    static NativeBackend create() {
        String forced = System.getProperty(BACKEND_PROPERTY, "").trim().toLowerCase(Locale.ROOT);
        if ("jni".equals(forced)) {
            return new JniNativeBackend();
        }
        int feature = javaFeatureVersion();
        if ("ffm".equals(forced) || feature >= FFM_MIN_JAVA_FEATURE) {
            try {
                Class<?> cls = Class.forName(
                    "com.marrow.hostcore.FfmNativeBackend",
                    true,
                    NativeBackend.class.getClassLoader()
                );
                return (NativeBackend) cls.getDeclaredConstructor().newInstance();
            } catch (ReflectiveOperationException | LinkageError e) {
                if ("ffm".equals(forced)) {
                    throw new IllegalStateException(
                        "Forced FFM backend failed to load on Java " + feature, e
                    );
                }
                System.err.println(
                    "[Marrow] FFM backend unavailable on Java " + feature
                        + " (" + e + "); falling back to JNI backend"
                );
            }
        }
        return new JniNativeBackend();
    }

    /** Parses the running JVM feature version (for example, {@code 8} for {@code "1.8"}, {@code 25} for {@code "25"}). */
    static int javaFeatureVersion() {
        String spec = System.getProperty("java.specification.version", "1.8").trim();
        if (spec.startsWith("1.") && spec.length() > 2) {
            spec = spec.substring(2);
        }
        int end = 0;
        while (end < spec.length() && Character.isDigit(spec.charAt(end))) {
            end++;
        }
        if (end == 0) {
            throw new IllegalStateException("Unparseable java.specification.version: " + spec);
        }
        return Integer.parseInt(spec.substring(0, end));
    }
}
