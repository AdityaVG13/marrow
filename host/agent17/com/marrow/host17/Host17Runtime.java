package com.marrow.host17;

import com.marrow.bridge.MarrowBridge;
import com.marrow.bridge.MarrowNative;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static com.marrow.host17.Host17Abi.*;

/**
 * Pure Java 8 native runtime bridge using 128-byte aligned direct {@link ByteBuffer}s
 * and {@link MarrowNative} JNI forwarders (zero FFM, zero Forge, zero LWJGL3ify).
 */
public final class Host17Runtime {
    private static final int MAX_FONT_PNG_BYTES = 512 * 1024;
    private static final int MAX_JNI_PATH_BYTES = 4096;
    private static final int MAX_JNI_KEY_BYTES = 4096;
    private static final char[] HEX = "0123456789abcdef".toCharArray();
    private static final long MAX_QUERY_BYTES = 64L * 1024L * 1024L;
    private static final String ASCII_FONT_PATH = "textures/font/ascii.png";
    private static final String NONLATIN_FONT_PATH = "textures/font/nonlatin_european.png";

    /** Pluggable JNI backend; defaults to {@link JniBackend} in production and mocks in tests. */
    public interface NativeBackend {
        boolean loadLibrary(String absPath);
        int abiVersion();
        int init(long frameAddr, long glLoader);
        void shutdown();
        int dispatch(long frameAddr, long hookBit);
        void onResize(long frameAddr, int width, int height);
        int pollControl(long frameAddr);
        long query(long kind, long arg, long outAddr, long outCap);
        long directBufferAddress(ByteBuffer buf);
        int mmapClot(int slot, byte[] pathUtf8);
        int reloadMod(int slot, byte[] dllUtf8, byte[] shadowUtf8);
        int setConfig(byte[] keyUtf8, byte[] valUtf8);
        int threadEnter();
        void threadLeave();
        int lastTrap();
    }

    public static final class JniBackend implements NativeBackend {
        public static final JniBackend INSTANCE = new JniBackend();
        private JniBackend() {}
        @Override public boolean loadLibrary(String absPath) { return MarrowNative.loadLibrary(absPath); }
        @Override public int abiVersion() { return MarrowNative.abiVersion(); }
        @Override public int init(long fa, long gl) { return MarrowNative.init(fa, gl); }
        @Override public void shutdown() { MarrowNative.shutdown(); }
        @Override public int dispatch(long fa, long hb) { return MarrowNative.dispatch(fa, hb); }
        @Override public void onResize(long fa, int w, int h) { MarrowNative.onResize(fa, w, h); }
        @Override public int pollControl(long fa) { return MarrowNative.pollControl(fa); }
        @Override public long query(long k, long a, long out, long cap) { return MarrowNative.query(k, a, out, cap); }
        @Override public long directBufferAddress(ByteBuffer b) { return MarrowNative.directBufferAddress(b); }
        @Override public int mmapClot(int s, byte[] p) { return MarrowNative.mmapClot(s, p); }
        @Override public int reloadMod(int s, byte[] d, byte[] sh) { return MarrowNative.reloadMod(s, d, sh); }
        @Override public int setConfig(byte[] k, byte[] v) { return MarrowNative.setConfig(k, v); }
        @Override public int threadEnter() { return MarrowNative.threadEnter(); }
        @Override public void threadLeave() { MarrowNative.threadLeave(); }
        @Override public int lastTrap() { return MarrowNative.lastTrap(); }
    }

    public interface CmdHandler {
        void accept(int opcode, int flags, byte[] payload);
    }

    // Java 8 reachability pin (Reference.reachabilityFence was added in Java 9).
    private static volatile Object gcPin;

    // Backing allocations kept strongly referenced for process lifetime.
    @SuppressWarnings("unused")
    private final ByteBuffer rawFrame, rawEventRing, rawCmdRing, rawPacketArena;

    public final ByteBuffer frame, eventRing, cmdRing, packetArena;
    public final long frameAddr, eventRingAddr, cmdRingAddr, packetArenaAddr;
    public final boolean headless, agent;
    public final Path gameDir;
    public final long startNs = System.nanoTime();

    private final NativeBackend backend;
    private boolean bound;
    private volatile boolean initialized, clotLoaded;
    private volatile int mountedClotCount;
    private volatile long lastAsciiHash, lastNonlatinHash;
    private volatile boolean hasAsciiHash, hasNonlatinHash;
    private volatile String lastJarPathSent;



    public Host17Runtime(Path agentDir, Path gameDir, String dllProp, String clotProp, boolean headless, boolean agent) {
        this(agentDir, gameDir, dllProp, clotProp, headless, agent, JniBackend.INSTANCE, true);
    }

    public Host17Runtime(
            Path agentDir, Path gameDir, String dllProp, String clotProp,
            boolean headless, boolean agent, NativeBackend backend, boolean publishToBridge) {
        this.gameDir = gameDir != null ? gameDir : Paths.get(".");
        this.headless = headless;
        this.agent = agent;
        this.backend = backend != null ? backend : JniBackend.INSTANCE;

        this.rawFrame = ByteBuffer.allocateDirect(HOST_FRAME_BYTES + ALIGNMENT);
        this.rawEventRing = ByteBuffer.allocateDirect(EVENT_RING_BYTES + ALIGNMENT);
        this.rawCmdRing = ByteBuffer.allocateDirect(CMD_RING_BYTES + ALIGNMENT);
        this.rawPacketArena = ByteBuffer.allocateDirect(PACKET_ARENA_BYTES + ALIGNMENT);

        String libName = libFileName();
        Path dll = findFile(dllProp,
            agentDir != null ? agentDir.resolve(libName) : null,
            this.gameDir.resolve(".marrow").resolve(libName),
            this.gameDir.resolve(libName));

        boolean loadedOk = false;
        if (dll == null) {
            if (backend == JniBackend.INSTANCE) {
                System.out.println("[Marrow17] native library not found (" + libName + "); running in passthrough mode");
            }
        } else {
            loadedOk = this.backend.loadLibrary(dll.toAbsolutePath().toString());
        }

        long fa = 0L;
        long ea = 0L;
        long ca = 0L;
        long pa = 0L;
        ByteBuffer fb = sliceUnaligned(rawFrame, HOST_FRAME_BYTES);
        ByteBuffer eb = sliceUnaligned(rawEventRing, EVENT_RING_BYTES);
        ByteBuffer cb = sliceUnaligned(rawCmdRing, CMD_RING_BYTES);
        ByteBuffer pb = sliceUnaligned(rawPacketArena, PACKET_ARENA_BYTES);

        if (loadedOk) {
            try {
                AlignedSlice af = align128(rawFrame, HOST_FRAME_BYTES, this.backend);
                AlignedSlice ae = align128(rawEventRing, EVENT_RING_BYTES, this.backend);
                AlignedSlice ac = align128(rawCmdRing, CMD_RING_BYTES, this.backend);
                AlignedSlice ap = align128(rawPacketArena, PACKET_ARENA_BYTES, this.backend);
                if (af != null && ae != null && ac != null && ap != null) {
                    fb = af.buf; fa = af.addr;
                    eb = ae.buf; ea = ae.addr;
                    cb = ac.buf; ca = ac.addr;
                    pb = ap.buf; pa = ap.addr;
                    int ver = this.backend.abiVersion();
                    if (ver == ABI_VERSION) {
                        this.bound = true;
                    } else {
                        System.err.println("[Marrow17] ABI mismatch: host=" + ABI_VERSION + " native=" + ver);
                    }
                } else {
                    System.err.println("[Marrow17] directBufferAddress returned 0; native backend disabled");
                }
            } catch (Throwable t) {
                System.err.println("[Marrow17] native JNI symbol bind failed: " + t);
            }
        }

        this.frame = fb;
        this.eventRing = eb;
        this.cmdRing = cb;
        this.packetArena = pb;
        this.frameAddr = fa;
        this.eventRingAddr = ea;
        this.cmdRingAddr = ca;
        this.packetArenaAddr = pa;

        frame.putInt(OFF_MAGIC, MAGIC);
        frame.putInt(OFF_ABI_VERSION, ABI_VERSION);
        frame.putInt(OFF_MC_VERSION_ID, MC_1_7_10);
        frame.putLong(OFF_EVENT_RING_ADDR, ea);
        frame.putLong(OFF_CMD_RING_ADDR, ca);
        frame.putLong(OFF_PACKET_ARENA_ADDR, pa);
        frame.putFloat(OFF_OUT_FOV_SCALE, 1.0f);
        frame.putShort(HF_BAKE_ICON_CAP, (short) BAKE_ICON_CAP);
        frame.putInt(HF_CLICKED_FACE, -1);
        frame.put(HF_TARGET_BLOCK_FACE, (byte) FACE_NONE);

        if (publishToBridge) {
            MarrowBridge.frameAddr = fa;
            MarrowBridge.eventRingAddr = ea;
            MarrowBridge.cmdRingAddr = ca;
            MarrowBridge.packetArenaAddr = pa;
            MarrowBridge.frameView = frame.duplicate().order(ORDER);
        }

        if (this.bound) {
            setConfig("game_dir", this.gameDir.toAbsolutePath().toString());
            int mounted = mountClots(clotProp);
            syncHooksMask();
            System.out.println("[Marrow17] loaded " + dll.getFileName() + " via JNI"
                + (mounted > 0 ? " (+clot" + (mounted > 1 ? " x" + mounted : "") + ")" : ""));
        }
    }

    /** Test-only constructor binding directly to a mock backend without requiring a DLL file on disk. */
    public static Host17Runtime forTesting(Path gameDir, boolean headless, boolean agent, NativeBackend backend) {
        return forTesting(gameDir, null, headless, agent, backend);
    }

    /** Test-only constructor binding to a mock backend with an explicit {@code -Dmarrow.clot} value. */
    public static Host17Runtime forTesting(
            Path gameDir, String clotProp, boolean headless, boolean agent, NativeBackend backend) {
        try {
            Path marker = gameDir.resolve("mock-marrow.bin");
            if (!Files.exists(marker)) {
                Files.createDirectories(gameDir);
                Files.write(marker, new byte[] { 1 });
            }
            return new Host17Runtime(gameDir, gameDir, marker.toString(), clotProp, headless, agent, backend, false);
        } catch (IOException e) {
            throw new IllegalStateException("failed to create mock runtime", e);
        }
    }

    private static final class AlignedSlice {
        final ByteBuffer buf;
        final long addr;
        AlignedSlice(ByteBuffer buf, long addr) {
            this.buf = buf;
            this.addr = addr;
        }
    }

    private static ByteBuffer sliceUnaligned(ByteBuffer raw, int size) {
        ByteBuffer dup = raw.duplicate();
        dup.position(0).limit(size);
        return dup.slice().order(ORDER);
    }

    private static AlignedSlice align128(ByteBuffer raw, int size, NativeBackend backend) {
        long base = backend.directBufferAddress(raw);
        pin(raw);
        if (base == 0L) {
            return null;
        }
        int pad = (int) ((ALIGNMENT - (base & (ALIGNMENT - 1))) & (ALIGNMENT - 1));
        ByteBuffer dup = raw.duplicate();
        dup.position(pad).limit(pad + size);
        ByteBuffer slice = dup.slice().order(ORDER);
        return new AlignedSlice(slice, base + pad);
    }

    private static void pin(Object o) {
        gcPin = o;
    }

    public boolean isBound() { return bound; }
    public boolean isInitialized() { return initialized; }
    public boolean hasClot() { return clotLoaded; }
    public int mountedClotCount() { return mountedClotCount; }
    public void setClotLoadedForTest(boolean v) {
        this.clotLoaded = v;
        if (!v) {
            this.mountedClotCount = 0;
        }
    }

    public void syncHooksMask() {
        MarrowBridge.activeHooksMask = frame.getLong(OFF_ACTIVE_HOOKS_MASK);
    }

    public int abiVersion() {
        if (!bound) {
            return -1;
        }
        try {
            return backend.abiVersion();
        } catch (Throwable t) {
            return -1;
        }
    }

    public synchronized boolean init(long glLoader) {
        if (initialized || !bound) {
            return initialized;
        }
        try {
            int rc = backend.init(frameAddr, glLoader);
            initialized = (rc == 0);
            frame.putLong(OFF_BOOT_US, Math.max(1L, (System.nanoTime() - startNs) / 1000L));
            syncHooksMask();
            return initialized;
        } catch (Throwable t) {
            System.err.println("[Marrow17] init failed: " + t);
            return false;
        }
    }

    public synchronized void shutdown() {
        if (!initialized) {
            return;
        }
        initialized = false;
        MarrowBridge.activeHooksMask = 0L;
        try {
            backend.shutdown();
        } catch (Throwable ignored) {
        }
    }

    public int dispatch(long hookBit) {
        if (!initialized) {
            return 0;
        }
        try {
            int out = backend.dispatch(frameAddr, hookBit);
            syncHooksMask();
            return out;
        } catch (Throwable t) {
            return 0;
        }
    }

    public int dispatchIfActive(long hookBit) {
        return (frame.getLong(OFF_ACTIVE_HOOKS_MASK) & hookBit) == 0L ? 0 : dispatch(hookBit);
    }

    public void onResize(int width, int height) {
        if (!initialized || width <= 0 || height <= 0) {
            return;
        }
        try {
            backend.onResize(frameAddr, width, height);
            syncHooksMask();
        } catch (Throwable ignored) {
        }
    }

    public int pollControl() {
        if (!initialized) {
            return 0;
        }
        try {
            int rc = backend.pollControl(frameAddr);
            syncHooksMask();
            return rc;
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * Mounts up to {@link Host17Abi#MAX_CLOT_SLOTS} (16) {@code .clot} files from a
     * {@link File#pathSeparator}-delimited {@code -Dmarrow.clot} property into slots
     * {@code 0..15}. Falls back to {@code gameDir/pack.clot} or
     * {@code gameDir/.marrow/pack.clot} only when {@code clotProp} is null or blank.
     */
    public int mountClots(String clotProp) {
        if (!bound) {
            return 0;
        }
        List<String> paths = splitClotPaths(clotProp);
        if (clotProp == null || clotProp.trim().isEmpty()) {
            Path def = findFile(null,
                this.gameDir.resolve("pack.clot"),
                this.gameDir.resolve(".marrow").resolve("pack.clot"));
            if (def != null) {
                paths = Collections.singletonList(def.toString());
            }
        }
        if (paths.isEmpty()) {
            return 0;
        }
        long t0 = System.nanoTime();
        int slot = 0;
        for (int i = 0; i < paths.size() && slot < MAX_CLOT_SLOTS; i++) {
            String seg = paths.get(i);
            Path p;
            try {
                p = Paths.get(seg);
            } catch (InvalidPathException e) {
                System.err.println("[Marrow17] invalid clot path: " + seg);
                continue;
            }
            if (!Files.isRegularFile(p)) {
                System.err.println("[Marrow17] clot not found: " + seg);
                continue;
            }
            String cs = p.toAbsolutePath().toString();
            if (mmapClot(slot, cs) > 0) {
                setConfig(slot == 0 ? "clot_path" : ("clot_path." + slot), cs);
                slot++;
            } else {
                System.err.println("[Marrow17] failed to mount clot slot " + slot + ": " + cs);
            }
        }
        if (slot > 0) {
            this.mountedClotCount = slot;
            frame.putLong(OFF_CLOT_MMAP_US, Math.max(1L, (System.nanoTime() - t0) / 1000L));
        }
        return slot;
    }

    public static List<String> splitClotPaths(String prop) {
        return splitClotPaths(prop, File.pathSeparator);
    }

    static List<String> splitClotPaths(String prop, String sep) {
        if (prop == null || prop.trim().isEmpty() || sep == null || sep.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>();
        for (int i = 0, j; i <= prop.length() && out.size() < MAX_CLOT_SLOTS; i = j + sep.length()) {
            j = prop.indexOf(sep, i);
            if (j < 0) {
                j = prop.length();
            }
            String s = prop.substring(i, j).trim();
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return Collections.unmodifiableList(out);
    }

    public int mmapClot(int slot, String clotPath) {
        if (!bound || slot < 0 || slot >= MAX_CLOT_SLOTS || clotPath == null || clotPath.isEmpty()) {
            return -1;
        }
        byte[] bytes = clotPath.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_JNI_PATH_BYTES) {
            return -1;
        }
        try {
            int n = backend.mmapClot(slot, bytes);
            if (n > 0) {
                clotLoaded = true;
            }
            return n;
        } catch (Throwable t) {
            return -1;
        }
    }

    public int reloadMod(int slot, String dllPath, String shadowDir) {
        if (!bound || slot < 0 || slot >= 256 || dllPath == null || dllPath.isEmpty()) {
            return -1;
        }
        byte[] dll = dllPath.getBytes(StandardCharsets.UTF_8);
        byte[] shadow = (shadowDir != null && !shadowDir.isEmpty())
            ? shadowDir.getBytes(StandardCharsets.UTF_8) : null;
        if (dll.length > MAX_JNI_PATH_BYTES || (shadow != null && shadow.length > MAX_JNI_PATH_BYTES)) {
            return -1;
        }
        try {
            int rc = backend.reloadMod(slot, dll, shadow);
            syncHooksMask();
            return rc;
        } catch (Throwable t) {
            return -1;
        }
    }

    public int setConfig(String key, String val) {
        if (!bound || key == null || key.isEmpty()) {
            return -1;
        }
        byte[] kb = key.getBytes(StandardCharsets.UTF_8);
        byte[] vb = (val != null && !val.isEmpty()) ? val.getBytes(StandardCharsets.UTF_8) : null;
        if (kb.length > MAX_JNI_KEY_BYTES || (vb != null && vb.length > MAX_ABI_STR_BYTES)) {
            return -1;
        }
        try {
            return backend.setConfig(kb, vb);
        } catch (Throwable t) {
            return -1;
        }
    }

    public byte[] queryBytes(long kind, long arg) {
        if (!bound || (kind == QUERY_CLOT_SECTION && (arg < 0L || arg >= 16L))) {
            return null;
        }
        try {
            long need = backend.query(kind, arg, 0L, 0L);
            if (need <= 0L || need > MAX_QUERY_BYTES) {
                return null;
            }
            int len = (int) need;
            ByteBuffer buf = ByteBuffer.allocateDirect(len);
            long addr = backend.directBufferAddress(buf);
            if (addr == 0L) {
                pin(buf);
                return null;
            }
            try {
                long got = backend.query(kind, arg, addr, need);
                if (got != need) {
                    return null;
                }
                byte[] out = new byte[len];
                buf.position(0);
                buf.get(out);
                return out;
            } finally {
                pin(buf);
            }
        } catch (Throwable t) {
            return null;
        }
    }

    public boolean pushEvent(int kind, int mods, int a, int b, int c) {
        long w = eventRing.getLong(RING_WRITE_OFF);
        long r = eventRing.getLong(RING_READ_OFF);
        if (Long.compareUnsigned(w, r) < 0 || Long.compareUnsigned(w - r, EVENT_CAP) >= 0) {
            return false;
        }
        int off = RING_DATA_OFF + (int) Long.remainderUnsigned(w, EVENT_CAP) * EVENT_STRIDE;
        eventRing.putShort(off, (short) kind);
        eventRing.putShort(off + 2, (short) mods);
        eventRing.putInt(off + 4, a);
        eventRing.putInt(off + 8, b);
        eventRing.putInt(off + 12, c);
        eventRing.putLong(RING_WRITE_OFF, w + 1L);
        return true;
    }

    public void drainCommands(CmdHandler handler) {
        long r = cmdRing.getLong(RING_READ_OFF);
        long w = cmdRing.getLong(RING_WRITE_OFF);
        if (handler == null || r == w || r < 0L || r >= CMD_DATA_BYTES
                || w < 0L || w >= CMD_DATA_BYTES || ((r | w) & 7L) != 0L) {
            return;
        }
        for (int guard = 0; r != w && guard < 512; guard++) {
            int off = RING_DATA_OFF + (int) r;
            int op = cmdRing.getShort(off) & 0xFFFF;
            int fl = cmdRing.getShort(off + 2) & 0xFFFF;
            int len = cmdRing.getInt(off + 4);
            if (op == CMD_WRAP) {
                if (r == 0L || w >= r || fl != 0 || len != 0) {
                    r = w;
                    break;
                }
                r = 0L;
                continue;
            }
            long step = 8L + ((len + 7L) & ~7L);
            if (len < 0 || r + step > CMD_DATA_BYTES || (r < w && r + step > w)) {
                r = w;
                break;
            }
            byte[] payload;
            if (len == 0) {
                payload = new byte[0];
            } else {
                payload = new byte[len];
                ByteBuffer slice = cmdRing.duplicate();
                slice.position(off + 8);
                slice.get(payload);
            }
            handler.accept(op, fl, payload);
            r += step;
            if (r >= CMD_DATA_BYTES) {
                r = 0L;
            }
        }
        cmdRing.putLong(RING_READ_OFF, r);
    }

    /**
     * Streams {@code ui.mc_jar_path} and active vanilla/resource-pack {@code ascii.png}
     * (plus {@code nonlatin_european.png} if present) into {@code marrow.dll} via
     * {@code marrow_set_config}. Deduplicates uploads by content {@code xxh64}.
     */
    public int streamMinecraftFonts(ClassLoader loader, Object resourceManager, Path mcJarPath) {
        if (!bound) {
            return 0;
        }
        int sent = 0;
        byte[] ascii = readMinecraftAsset(loader, resourceManager, mcJarPath, ASCII_FONT_PATH);
        if (ascii != null && ascii.length > 0 && ascii.length <= MAX_FONT_PNG_BYTES) {
            long h = xxh64(ascii, 0L);
            if (!hasAsciiHash || h != lastAsciiHash) {
                if (setConfig("ui.mc_font_ascii_hex", toHex(ascii)) == 0) {
                    lastAsciiHash = h;
                    hasAsciiHash = true;
                    sent++;
                }
            }
        }
        byte[] nonlatin = readMinecraftAsset(loader, resourceManager, mcJarPath, NONLATIN_FONT_PATH);
        if (nonlatin != null && nonlatin.length > 0 && nonlatin.length <= MAX_FONT_PNG_BYTES) {
            long h = xxh64(nonlatin, 0L);
            if (!hasNonlatinHash || h != lastNonlatinHash) {
                if (setConfig("ui.mc_font_nonlatin_hex", toHex(nonlatin)) == 0) {
                    lastNonlatinHash = h;
                    hasNonlatinHash = true;
                    sent++;
                }
            }
        }
        if (mcJarPath != null && Files.isRegularFile(mcJarPath)) {
            String abs = mcJarPath.toAbsolutePath().toString();
            if (abs.endsWith(".jar") && !abs.equals(lastJarPathSent)) {
                if (setConfig("ui.mc_jar_path", abs) == 0) {
                    lastJarPathSent = abs;
                    sent++;
                }
            }
        }
        return sent;
    }

    public static String toHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0F];
        }
        return new String(out);
    }

    private static byte[] readMinecraftAsset(ClassLoader loader, Object resourceManager, Path mcJarPath, String relPath) {
        if (resourceManager != null && loader != null) {
            try {
                Class<?> rlCls = Class.forName("bqx", false, loader);
                Constructor<?> ctor = rlCls.getConstructor(String.class, String.class);
                Object rl = ctor.newInstance("minecraft", relPath);
                Method getRes = resourceManager.getClass().getMethod("a", rlCls);
                Object res = getRes.invoke(resourceManager, rl);
                if (res != null) {
                    Method getStream = res.getClass().getMethod("b");
                    Object isObj = getStream.invoke(res);
                    if (isObj instanceof InputStream) {
                        try (InputStream in = (InputStream) isObj) {
                            return readBounded(in, MAX_FONT_PNG_BYTES);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (mcJarPath != null && Files.isRegularFile(mcJarPath)) {
            String entryName = "assets/minecraft/" + relPath;
            try (ZipFile zf = new ZipFile(mcJarPath.toFile())) {
                ZipEntry ze = zf.getEntry(entryName);
                if (ze != null && !ze.isDirectory() && ze.getSize() <= MAX_FONT_PNG_BYTES) {
                    try (InputStream in = zf.getInputStream(ze)) {
                        return readBounded(in, MAX_FONT_PNG_BYTES);
                    }
                }
            } catch (IOException ignored) {
            }
        }
        if (loader != null) {
            try (InputStream in = loader.getResourceAsStream("assets/minecraft/" + relPath)) {
                if (in != null) {
                    return readBounded(in, MAX_FONT_PNG_BYTES);
                }
            } catch (IOException ignored) {
            }
        }
        return null;
    }

    static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
        byte[] tmp = new byte[4096];
        int total = 0;
        int n;
        while ((n = in.read(tmp)) != -1) {
            total += n;
            if (total > maxBytes) {
                return null;
            }
            out.write(tmp, 0, n);
        }
        return out.toByteArray();
    }

    public static Path locateMinecraftJar(Class<?> mcClass) {
        if (mcClass == null) {
            return null;
        }
        try {
            CodeSource cs = mcClass.getProtectionDomain().getCodeSource();
            if (cs != null && cs.getLocation() != null) {
                Path p = Paths.get(cs.getLocation().toURI());
                if (Files.isRegularFile(p)) {
                    return p;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Path findFile(String prop, Path... candidates) {
        if (prop != null && !prop.trim().isEmpty()) {
            Path p = Paths.get(prop.trim());
            return Files.isRegularFile(p) ? p : null;
        }
        for (Path c : candidates) {
            if (c != null && Files.isRegularFile(c)) {
                return c;
            }
        }
        return null;
    }

    public static String libFileName() {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("win")) {
            return "marrow.dll";
        }
        if (os.contains("mac")) {
            return "libmarrow.dylib";
        }
        return "libmarrow.so";
    }
}
