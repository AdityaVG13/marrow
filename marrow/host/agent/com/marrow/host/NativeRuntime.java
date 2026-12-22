package com.marrow.host;

import com.marrow.bridge.MarrowBridge;
import com.marrow.bridge.MarrowNative;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import static com.marrow.host.HostAbi.*;
import static java.lang.foreign.ValueLayout.*;

public final class NativeRuntime {
    // Global arena keeps marrow.dll mapped for process lifetime (avoids Windows FlsAlloc teardown crash).
    private static final Arena GLOBAL = Arena.global();

    public final MemorySegment frame, eventRing, cmdRing, packetArena;
    public final boolean headless, agent;
    public final Path gameDir;
    public final long startNs = System.nanoTime();
    private boolean ffmBound, jniBound;
    private volatile boolean initialized, clotLoaded;
    private MethodHandle fnAbi, fnInit, fnShutdown, fnDispatch, fnResize, fnPoll, fnReload, fnMmap, fnQuery, fnSetCfg;

    public interface CmdHandler { void accept(int opcode, int flags, byte[] payload); }

    public NativeRuntime(Path agentDir, Path gameDir, String dllProp, String clotProp, boolean headless, boolean agent) {
        this.gameDir = gameDir; this.headless = headless; this.agent = agent;
        this.frame = GLOBAL.allocate(HOST_FRAME_BYTES, ALIGNMENT);
        this.eventRing = GLOBAL.allocate(EVENT_RING_BYTES, ALIGNMENT);
        this.cmdRing = GLOBAL.allocate(CMD_RING_BYTES, ALIGNMENT);
        this.packetArena = GLOBAL.allocate(PACKET_ARENA_BYTES, ALIGNMENT);
        frame.set(INT_LE, OFF_MAGIC, MAGIC);
        frame.set(INT_LE, OFF_ABI_VERSION, ABI_VERSION);
        frame.set(LONG_LE, OFF_EVENT_RING_ADDR, eventRing.address());
        frame.set(LONG_LE, OFF_CMD_RING_ADDR, cmdRing.address());
        frame.set(LONG_LE, OFF_PACKET_ARENA_ADDR, packetArena.address());
        frame.set(FLOAT_LE, OFF_OUT_FOV_SCALE, 1.0f);
        MarrowBridge.frameAddr = frame.address();
        MarrowBridge.eventRingAddr = eventRing.address();
        MarrowBridge.cmdRingAddr = cmdRing.address();
        MarrowBridge.packetArenaAddr = packetArena.address();
        MarrowBridge.frameView = frame.asByteBuffer();

        String libName = libFileName();
        Path dll = findFile(dllProp, agentDir.resolve(libName), gameDir.resolve(".marrow").resolve(libName), gameDir.resolve(libName));
        if (dll == null) { System.out.println("[Marrow] native library not found (" + libName + "); running in passthrough mode"); return; }
        if (!bindFfm(dll) && !(jniBound = MarrowNative.loadLibrary(dll.toAbsolutePath().toString()))) {
            System.err.println("[Marrow] failed to bind native library: " + dll); return;
        }
        int ver = abiVersion();
        if (ver != ABI_VERSION) {
            System.err.println("[Marrow] ABI mismatch: host=" + ABI_VERSION + " native=" + ver); ffmBound = jniBound = false; return;
        }
        setConfig((headless ? 1L : 0L) | (agent ? 2L : 0L), "game_dir", gameDir.toAbsolutePath().toString());
        Path clot = findFile(clotProp, gameDir.resolve("pack.clot"), gameDir.resolve(".marrow").resolve("pack.clot"));
        if (clot != null) {
            long t0 = System.nanoTime(); String cs = clot.toAbsolutePath().toString();
            setConfig(0L, "clot_path", cs);
            clotLoaded = mmapClot(0L, cs) > 0L;
            frame.set(LONG_LE, OFF_CLOT_MMAP_US, Math.max(1L, (System.nanoTime() - t0) / 1000L));
        }
        syncHooksMask();
        System.out.println("[Marrow] loaded " + dll.getFileName() + " via " + (ffmBound ? "FFM" : "JNI") + (clotLoaded ? " (+clot)" : ""));
    }

    private boolean bindFfm(Path dll) {
        try {
            SymbolLookup lib = SymbolLookup.libraryLookup(dll.toAbsolutePath(), GLOBAL);
            Linker lk = Linker.nativeLinker();
            fnAbi = lk.downcallHandle(lib.findOrThrow("marrow_abi_version"), FunctionDescriptor.of(JAVA_INT));
            fnInit = lk.downcallHandle(lib.findOrThrow("marrow_init"), FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG));
            fnShutdown = lk.downcallHandle(lib.findOrThrow("marrow_shutdown"), FunctionDescriptor.ofVoid());
            fnDispatch = lk.downcallHandle(lib.findOrThrow("marrow_dispatch"),
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG), Linker.Option.critical(false));
            fnResize = lk.downcallHandle(lib.findOrThrow("marrow_on_resize"), FunctionDescriptor.ofVoid(ADDRESS, JAVA_INT, JAVA_INT));
            fnPoll = lk.downcallHandle(lib.findOrThrow("marrow_poll_control"), FunctionDescriptor.of(JAVA_INT, ADDRESS));
            fnReload = lk.downcallHandle(lib.findOrThrow("marrow_reload_mod"),
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG));
            fnMmap = lk.downcallHandle(lib.findOrThrow("marrow_mmap_clot"),
                FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, ADDRESS, JAVA_LONG));
            fnQuery = lk.downcallHandle(lib.findOrThrow("marrow_query"),
                FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG, ADDRESS, JAVA_LONG));
            fnSetCfg = lk.downcallHandle(lib.findOrThrow("marrow_set_config"),
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG));
            return ffmBound = true;
        } catch (Throwable ignored) { return false; }
    }

    public boolean isBound() { return ffmBound || jniBound; }
    public boolean isInitialized() { return initialized; }
    public boolean hasClot() { return clotLoaded; }
    public void syncHooksMask() { MarrowBridge.activeHooksMask = frame.get(LONG_LE, OFF_ACTIVE_HOOKS_MASK); }

    public int abiVersion() {
        try { return ffmBound ? (int) fnAbi.invokeExact() : jniBound ? MarrowNative.abiVersion() : -1; } catch (Throwable t) { return -1; }
    }

    public synchronized boolean init(long glLoader) {
        if (initialized || !isBound()) return initialized;
        try {
            int rc = ffmBound ? (int) fnInit.invokeExact(frame, glLoader) : MarrowNative.init(frame.address(), glLoader);
            initialized = (rc == 0);
            frame.set(LONG_LE, OFF_BOOT_US, (System.nanoTime() - startNs) / 1000L);
            syncHooksMask();
            return initialized;
        } catch (Throwable t) { System.err.println("[Marrow] init failed: " + t); return false; }
    }

    public synchronized void shutdown() {
        if (!initialized) return;
        initialized = false; MarrowBridge.activeHooksMask = 0L;
        try { if (ffmBound) fnShutdown.invokeExact(); else if (jniBound) MarrowNative.shutdown(); } catch (Throwable ignored) {}
    }

    public int dispatch(long hookBit) {
        if (!initialized) return 0;
        try {
            int out = ffmBound ? (int) fnDispatch.invokeExact(frame.address(), hookBit) : MarrowNative.dispatch(frame.address(), hookBit);
            syncHooksMask();
            return out;
        } catch (Throwable t) { return 0; }
    }

    public int dispatchIfActive(long hookBit) { return (MarrowBridge.activeHooksMask & hookBit) == 0L ? 0 : dispatch(hookBit); }

    public void onResize(int w, int h) {
        if (!initialized) return;
        try { if (ffmBound) fnResize.invokeExact(frame, w, h); else MarrowNative.onResize(frame.address(), w, h); syncHooksMask(); } catch (Throwable ignored) {}
    }

    public int pollControl() {
        if (!initialized) return 0;
        try { int rc = ffmBound ? (int) fnPoll.invokeExact(frame) : MarrowNative.pollControl(frame.address()); syncHooksMask(); return rc; } catch (Throwable t) { return 0; }
    }

    public int reloadMod(long slot, String dllPath, String shadowDir) {
        if (!isBound()) return -1;
        try {
            int rc = ffmBound ? call2Str(fnReload, slot, dllPath, shadowDir) : MarrowNative.reloadMod(slot, dllPath, shadowDir);
            syncHooksMask(); return rc;
        } catch (Throwable t) { return -1; }
    }

    public long mmapClot(long slot, String clotPath) {
        if (!isBound()) return -1L;
        try {
            if (!ffmBound) return MarrowNative.mmapClot(slot, clotPath);
            try (Arena a = Arena.ofConfined()) { MemorySegment ps = copyUtf8(a, clotPath); return (long) fnMmap.invokeExact(slot, ps, ps.byteSize()); }
        } catch (Throwable t) { return -1L; }
    }

    public byte[] queryBytes(long kind, long arg) {
        if (!isBound()) return null;
        try {
            long need = ffmBound ? (long) fnQuery.invokeExact(kind, arg, MemorySegment.NULL, 0L) : MarrowNative.query(kind, arg, 0L, 0L);
            if (need <= 0L || need > 64L * 1024L * 1024L) return null;
            try (Arena a = Arena.ofConfined()) {
                MemorySegment buf = a.allocate(need, 1L);
                long got = ffmBound ? (long) fnQuery.invokeExact(kind, arg, buf, need) : MarrowNative.query(kind, arg, buf.address(), need);
                return got == need ? buf.toArray(JAVA_BYTE) : null;
            }
        } catch (Throwable t) { return null; }
    }

    public int setConfig(long flags, String key, String val) {
        if (!isBound()) return -1;
        try { return ffmBound ? call2Str(fnSetCfg, flags, key, val) : MarrowNative.setConfig(flags, key, val); } catch (Throwable t) { return -1; }
    }

    private static int call2Str(MethodHandle fn, long first, String s1, String s2) throws Throwable {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment m1 = copyUtf8(a, s1), m2 = copyUtf8(a, s2);
            return (int) fn.invokeExact(first, m1, m1.byteSize(), m2, m2.byteSize());
        }
    }

    public boolean pushEvent(int kind, int mods, int a, int b, int c) {
        long w = eventRing.get(LONG_LE, RING_WRITE_OFF), r = eventRing.get(LONG_LE, RING_READ_OFF);
        if (w - r >= EVENT_CAP) return false;
        long off = RING_DATA_OFF + Math.floorMod(w, EVENT_CAP) * EVENT_STRIDE;
        eventRing.set(SHORT_LE, off, (short) kind); eventRing.set(SHORT_LE, off + 2L, (short) mods);
        eventRing.set(INT_LE, off + 4L, a); eventRing.set(INT_LE, off + 8L, b); eventRing.set(INT_LE, off + 12L, c);
        eventRing.set(LONG_LE, RING_WRITE_OFF, w + 1L);
        return true;
    }

    public void drainCommands(CmdHandler handler) {
        long r = cmdRing.get(LONG_LE, RING_READ_OFF), w = cmdRing.get(LONG_LE, RING_WRITE_OFF);
        for (int g = 0; r != w && r >= 0L && r + 8L <= CMD_DATA_BYTES && g < 512; g++) {
            long off = RING_DATA_OFF + r;
            int op = Short.toUnsignedInt(cmdRing.get(SHORT_LE, off)), fl = Short.toUnsignedInt(cmdRing.get(SHORT_LE, off + 2L)), len = cmdRing.get(INT_LE, off + 4L);
            if (op == CMD_WRAP) { r = 0L; continue; }
            if (len < 0 || r + 8L + len > CMD_DATA_BYTES) { r = w; break; }
            handler.accept(op, fl, len == 0 ? new byte[0] : cmdRing.asSlice(off + 8L, len).toArray(JAVA_BYTE));
            r += 8L + ((len + 7L) & ~7L);
            if (r >= CMD_DATA_BYTES) r = 0L;
        }
        cmdRing.set(LONG_LE, RING_READ_OFF, r);
    }

    private static MemorySegment copyUtf8(Arena a, String s) {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        return bytes.length == 0 ? a.allocate(0L) : a.allocateFrom(JAVA_BYTE, bytes);
    }

    private static Path findFile(String prop, Path... candidates) {
        if (prop != null && !prop.isBlank()) { Path p = Path.of(prop); return Files.isRegularFile(p) ? p : null; }
        for (Path c : candidates) if (Files.isRegularFile(c)) return c;
        return null;
    }

    public static String libFileName() {
        String os = System.getProperty("os.name", "").toLowerCase();
        return os.contains("win") ? "marrow.dll" : os.contains("mac") ? "libmarrow.dylib" : "libmarrow.so";
    }
}