package com.marrow.host;

import com.marrow.bridge.MarrowBridge;
import java.io.File;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import static com.marrow.host.HostAbi.*;
import static java.lang.foreign.ValueLayout.*;

public final class NativeRuntime {
    // Global arena keeps marrow.dll mapped for process lifetime (avoids Windows FlsAlloc teardown crash).
    private static final Arena GLOBAL = Arena.global();

    public final MemorySegment frame, eventRing, cmdRing, packetArena, playerInv;
    public final boolean headless, agent;
    public final Path gameDir;
    public final long startNs = System.nanoTime();
    private boolean bound;
    private volatile boolean initialized, clotLoaded;
    private MethodHandle fnAbi, fnInit, fnShutdown, fnDispatch, fnResize, fnPoll, fnReload, fnMmap, fnQuery, fnSetCfg;

    public interface CmdHandler { void accept(int opcode, int flags, byte[] payload); }

    public NativeRuntime(Path agentDir, Path gameDir, String dllProp, String clotProp, boolean headless, boolean agent) {
        this.gameDir = gameDir; this.headless = headless; this.agent = agent;
        frame = GLOBAL.allocate(HOST_FRAME_BYTES, ALIGNMENT); eventRing = GLOBAL.allocate(EVENT_RING_BYTES, ALIGNMENT);
        cmdRing = GLOBAL.allocate(CMD_RING_BYTES, ALIGNMENT); packetArena = GLOBAL.allocate(PACKET_ARENA_BYTES, ALIGNMENT); playerInv = GLOBAL.allocate(PLAYER_INV_BYTES, ALIGNMENT);
        frame.set(INT_LE, OFF_MAGIC, MAGIC); frame.set(INT_LE, OFF_ABI_VERSION, ABI_VERSION);
        frame.set(LONG_LE, OFF_EVENT_RING_ADDR, eventRing.address()); frame.set(LONG_LE, OFF_CMD_RING_ADDR, cmdRing.address());
        frame.set(LONG_LE, OFF_PACKET_ARENA_ADDR, packetArena.address()); frame.set(LONG_LE, OFF_PLAYER_INV_ADDR, playerInv.address()); frame.set(FLOAT_LE, OFF_OUT_FOV_SCALE, 1.0f);
        frame.set(SHORT_LE, HF_BAKE_ICON_CAP, (short) BAKE_ICON_CAP);
        MarrowBridge.frameAddr = frame.address(); MarrowBridge.eventRingAddr = eventRing.address();
        MarrowBridge.cmdRingAddr = cmdRing.address(); MarrowBridge.packetArenaAddr = packetArena.address(); MarrowBridge.frameView = frame.asByteBuffer();

        String libName = libFileName();
        Path dll = findFile(dllProp, agentDir.resolve(libName), gameDir.resolve(".marrow").resolve(libName), gameDir.resolve(libName));
        if (dll == null) { System.out.println("[Marrow] native library not found (" + libName + "); running in passthrough mode"); return; }
        if (!bindFfm(dll)) { System.err.println("[Marrow] failed to bind native library via FFM: " + dll); return; }
        int ver = abiVersion();
        if (ver != ABI_VERSION) { System.err.println("[Marrow] ABI mismatch: host=" + ABI_VERSION + " native=" + ver); bound = false; return; }
        setConfig((headless ? 1L : 0L) | (agent ? 2L : 0L), "game_dir", gameDir.toAbsolutePath().toString());
        int mounted = mountClots(clotProp);
        syncHooksMask();
        System.out.println("[Marrow] loaded " + dll.getFileName() + " via FFM" + (mounted > 0 ? " (+clot" + (mounted > 1 ? " x" + mounted : "") + ")" : ""));
    }

    private boolean bindFfm(Path dll) {
        try {
            SymbolLookup lib = SymbolLookup.libraryLookup(dll.toAbsolutePath(), GLOBAL);
            Linker lk = Linker.nativeLinker();
            fnAbi = lk.downcallHandle(lib.findOrThrow("marrow_abi_version"), FunctionDescriptor.of(JAVA_INT));
            fnInit = lk.downcallHandle(lib.findOrThrow("marrow_init"), FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG));
            fnShutdown = lk.downcallHandle(lib.findOrThrow("marrow_shutdown"), FunctionDescriptor.ofVoid());
            fnDispatch = lk.downcallHandle(lib.findOrThrow("marrow_dispatch"), FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG), Linker.Option.critical(false));
            fnResize = lk.downcallHandle(lib.findOrThrow("marrow_on_resize"), FunctionDescriptor.ofVoid(ADDRESS, JAVA_INT, JAVA_INT));
            fnPoll = lk.downcallHandle(lib.findOrThrow("marrow_poll_control"), FunctionDescriptor.of(JAVA_INT, ADDRESS));
            fnReload = lk.downcallHandle(lib.findOrThrow("marrow_reload_mod"), FunctionDescriptor.of(JAVA_INT, JAVA_LONG, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG));
            fnMmap = lk.downcallHandle(lib.findOrThrow("marrow_mmap_clot"), FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, ADDRESS, JAVA_LONG));
            fnQuery = lk.downcallHandle(lib.findOrThrow("marrow_query"), FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG, ADDRESS, JAVA_LONG));
            fnSetCfg = lk.downcallHandle(lib.findOrThrow("marrow_set_config"), FunctionDescriptor.of(JAVA_INT, JAVA_LONG, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG));
            return bound = true;
        } catch (Throwable ignored) { return false; }
    }

    public boolean isBound() { return bound; }
    public boolean isInitialized() { return initialized; }
    public boolean hasClot() { return clotLoaded; }
    public void syncHooksMask() { MarrowBridge.activeHooksMask = frame.get(LONG_LE, OFF_ACTIVE_HOOKS_MASK); }

    public int abiVersion() { try { return bound ? (int) fnAbi.invokeExact() : -1; } catch (Throwable t) { return -1; } }
    public synchronized boolean init(long glLoader) {
        if (initialized || !bound) return initialized;
        try {
            int rc = (int) fnInit.invokeExact(frame, glLoader);
            initialized = (rc == 0);
            frame.set(LONG_LE, OFF_BOOT_US, (System.nanoTime() - startNs) / 1000L);
            syncHooksMask();
            return initialized;
        } catch (Throwable t) { System.err.println("[Marrow] init failed: " + t); return false; }
    }

    public synchronized void shutdown() { if (!initialized) return; initialized = false; MarrowBridge.activeHooksMask = 0L; try { fnShutdown.invokeExact(); } catch (Throwable ignored) {} }
    public int dispatch(long hookBit) { if (!initialized) return 0; try { int out = (int) fnDispatch.invokeExact(frame.address(), hookBit); syncHooksMask(); return out; } catch (Throwable t) { return 0; } }
    public int dispatchIfActive(long hookBit) { return (MarrowBridge.activeHooksMask & hookBit) == 0L ? 0 : dispatch(hookBit); }
    public void onResize(int w, int h) { if (initialized) try { fnResize.invokeExact(frame, w, h); syncHooksMask(); } catch (Throwable ignored) {} }
    public int pollControl() { if (!initialized) return 0; try { int rc = (int) fnPoll.invokeExact(frame); syncHooksMask(); return rc; } catch (Throwable t) { return 0; } }

    public int reloadMod(long slot, String dllPath, String shadowDir) { if (!bound || slot < 0L || slot >= 256L || dllPath == null || dllPath.isEmpty()) return -1; try { int rc = call2Str(fnReload, slot, dllPath, shadowDir); syncHooksMask(); return rc; } catch (Throwable t) { return -1; } }
    public long mmapClot(long slot, String clotPath) {
        if (!bound || slot < 0L || slot >= 16L || clotPath == null || clotPath.isEmpty()) return -1L;
        try (Arena a = Arena.ofConfined()) {
            MemorySegment ps = copyUtf8(a, clotPath);
            long n = (long) fnMmap.invokeExact(slot, ps, ps.byteSize());
            if (n > 0L) clotLoaded = true;
            return n;
        } catch (Throwable t) { return -1L; }
    }
    public byte[] queryBytes(long kind, long arg) {
        if (!bound || (kind == QUERY_CLOT_SECTION && (arg < 0L || arg >= 16L))) return null;
        try {
            long need = (long) fnQuery.invokeExact(kind, arg, MemorySegment.NULL, 0L);
            if (need <= 0L || need > 64L * 1024L * 1024L) return null;
            try (Arena a = Arena.ofConfined()) {
                MemorySegment buf = a.allocate(need, 1L);
                return (long) fnQuery.invokeExact(kind, arg, buf, need) == need ? buf.toArray(JAVA_BYTE) : null;
            }
        } catch (Throwable t) { return null; }
    }
    public int setConfig(long flags, String key, String val) { if (!bound || key == null || key.isEmpty()) return -1; try { return call2Str(fnSetCfg, flags, key, val); } catch (Throwable t) { return -1; } }
    private static int call2Str(MethodHandle fn, long first, String s1, String s2) throws Throwable { try (Arena a = Arena.ofConfined()) { MemorySegment m1 = copyUtf8(a, s1), m2 = copyUtf8(a, s2); return (int) fn.invokeExact(first, m1, m1.byteSize(), m2, m2.byteSize()); } }
    public boolean pushEvent(int kind, int mods, int a, int b, int c) {
        long w = eventRing.get(LONG_LE, RING_WRITE_OFF), r = eventRing.get(LONG_LE, RING_READ_OFF);
        if (Long.compareUnsigned(w, r) < 0 || Long.compareUnsigned(w - r, EVENT_CAP) >= 0) return false;
        long off = RING_DATA_OFF + Long.remainderUnsigned(w, EVENT_CAP) * EVENT_STRIDE;
        eventRing.set(SHORT_LE, off, (short) kind); eventRing.set(SHORT_LE, off + 2L, (short) mods);
        eventRing.set(INT_LE, off + 4L, a); eventRing.set(INT_LE, off + 8L, b); eventRing.set(INT_LE, off + 12L, c);
        eventRing.set(LONG_LE, RING_WRITE_OFF, w + 1L);
        return true;
    }
    public void drainCommands(CmdHandler handler) {
        long r = cmdRing.get(LONG_LE, RING_READ_OFF), w = cmdRing.get(LONG_LE, RING_WRITE_OFF);
        if (handler == null || r == w || r < 0L || r >= CMD_DATA_BYTES || w < 0L || w >= CMD_DATA_BYTES || ((r | w) & 7L) != 0L) return;
        for (int g = 0; r != w && g < 512; g++) {
            long off = RING_DATA_OFF + r;
            int op = Short.toUnsignedInt(cmdRing.get(SHORT_LE, off)), fl = Short.toUnsignedInt(cmdRing.get(SHORT_LE, off + 2L)), len = cmdRing.get(INT_LE, off + 4L);
            if (op == CMD_WRAP) { if (r == 0L || w >= r || fl != 0 || len != 0) { r = w; break; } r = 0L; continue; }
            long step = 8L + ((len + 7L) & ~7L);
            if (len < 0 || r + step > CMD_DATA_BYTES || (r < w && r + step > w)) { r = w; break; }
            handler.accept(op, fl, len == 0 ? new byte[0] : cmdRing.asSlice(off + 8L, len).toArray(JAVA_BYTE));
            r += step;
            if (r >= CMD_DATA_BYTES) r = 0L;
        }
        cmdRing.set(LONG_LE, RING_READ_OFF, r);
    }
    int mountClots(String clotProp) {
        if (!bound) return 0;
        List<String> paths = splitClotPaths(clotProp);
        if (clotProp == null || clotProp.isBlank()) { Path d = findFile(null, gameDir.resolve("pack.clot"), gameDir.resolve(".marrow").resolve("pack.clot")); if (d != null) paths = List.of(d.toString()); }
        if (paths.isEmpty()) return 0;
        long t0 = System.nanoTime(); int slot = 0;
        for (String seg : paths) {
            Path p; try { p = Path.of(seg); } catch (InvalidPathException e) { System.err.println("[Marrow] invalid clot path: " + seg); continue; }
            if (!Files.isRegularFile(p)) { System.err.println("[Marrow] clot not found: " + seg); continue; }
            String cs = p.toAbsolutePath().toString();
            if (mmapClot(slot, cs) > 0L) { setConfig(0L, slot == 0 ? "clot_path" : "clot_path." + slot, cs); slot++; }
            else System.err.println("[Marrow] failed to mount clot slot " + slot + ": " + cs);
        }
        if (slot > 0) frame.set(LONG_LE, OFF_CLOT_MMAP_US, Math.max(1L, (System.nanoTime() - t0) / 1000L));
        return slot;
    }
    public static List<String> splitClotPaths(String prop) { return splitClotPaths(prop, File.pathSeparator); }
    static List<String> splitClotPaths(String prop, String sep) {
        if (prop == null || prop.isBlank() || sep == null || sep.isEmpty()) return List.of();
        List<String> out = new ArrayList<>();
        for (int i = 0, j; i <= prop.length() && out.size() < 16; i = j + sep.length()) {
            j = prop.indexOf(sep, i); if (j < 0) j = prop.length();
            String s = prop.substring(i, j).trim(); if (!s.isEmpty()) out.add(s);
        }
        return List.copyOf(out);
    }
    private static MemorySegment copyUtf8(Arena a, String s) { return (s == null || s.isEmpty()) ? MemorySegment.NULL : a.allocateFrom(JAVA_BYTE, s.getBytes(StandardCharsets.UTF_8)); }
    private static Path findFile(String prop, Path... candidates) {
        if (prop != null && !prop.isBlank()) { Path p = Path.of(prop); return Files.isRegularFile(p) ? p : null; }
        for (Path c : candidates) if (Files.isRegularFile(c)) return c; return null;
    }
    public static String libFileName() { String os = System.getProperty("os.name", "").toLowerCase(); return os.contains("win") ? "marrow.dll" : os.contains("mac") ? "libmarrow.dylib" : "libmarrow.so"; }
}
