import java.io.*;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.*;
import static java.lang.foreign.ValueLayout.*;

/**
 * Real native cross-package FFI integration test for Marrow on Java 25 FFM.
 *
 * Binds `marrow.dll` (or `libmarrow.dylib` / `libmarrow.so`) in `Arena.global()`
 * so the native library is never unloaded on Windows (avoiding the `FlsAlloc`
 * TLS teardown crash). Verifies the 10-function `marrow_*` C ABI, `.clot`
 * mounting, `EventRing` / `CmdRing` / `PacketArena` round-trips, live
 * `--cdylib --rt-prefix bmod` hot-reload state preservation (`v1` -> `v2`),
 * 3-in-60 trap firewall quarantine (`crashy`), and the live `packages/agent/agent`
 * loopback HTTP/1.1 firewall & endpoints.
 *
 * If `marrow.dll` is not built yet, reports `status: "pending_runtime"` and
 * exits 0 (or exits 2 when `--require-runtime` is passed).
 */
public final class NativeE2eTest {
    private static final Arena GLOBAL = Arena.global();

    private static final int MAGIC = 0x4D525731;
    private static final int ABI_VERSION = 1;
    private static final long ALIGNMENT = 128L;
    private static final long HOST_FRAME_BYTES = 4096L;
    private static final long EVENT_RING_BYTES = 65536L;
    private static final long CMD_RING_BYTES = 65536L;
    private static final long PACKET_ARENA_BYTES = 262144L;
    private static final long PACKET_HALF_BYTES = 131072L;

    private static final int MC_26_1_2 = 260102;
    private static final int HOST_HEADLESS = 1;
    private static final int HOST_AGENT = 2;

    private static final long OFF_MAGIC = 0x000L;
    private static final long OFF_ABI_VERSION = 0x004L;
    private static final long OFF_MC_VERSION_ID = 0x008L;
    private static final long OFF_HOST_FLAGS = 0x00CL;
    private static final long OFF_TRAP_COUNT = 0x01CL;
    private static final long OFF_FRAME_INDEX = 0x020L;
    private static final long OFF_SERVER_TICK = 0x028L;
    private static final long OFF_WALL_TIME_NS = 0x030L;
    private static final long OFF_FB_WIDTH = 0x040L;
    private static final long OFF_FB_HEIGHT = 0x044L;
    private static final long OFF_WIN_WIDTH = 0x048L;
    private static final long OFF_WIN_HEIGHT = 0x04CL;
    private static final long OFF_FOV_DEG = 0x054L;
    private static final long OFF_EVENT_RING_ADDR = 0x068L;
    private static final long OFF_CMD_RING_ADDR = 0x070L;
    private static final long OFF_PACKET_ARENA_ADDR = 0x078L;
    private static final long OFF_OUT_FOV_SCALE = 0x360L;
    private static final long OFF_BOOT_US = 0x400L;
    private static final long OFF_QUARANTINED_COUNT = 0x424L;
    private static final long OFF_STATUS_LEN = 0xD00L;
    private static final long OFF_STATUS_BUF = 0xD04L;

    private static final long RING_WRITE_OFF = 0L;
    private static final long RING_READ_OFF = 128L;
    private static final long RING_DATA_OFF = 256L;
    private static final long EVENT_CAP = 4080L;
    private static final long EVENT_STRIDE = 16L;
    private static final long CMD_DATA_BYTES = 65280L;
    private static final long PACKET_DATA_BYTES = 130816L;

    private static final int EV_KEY = 1;
    private static final int CMD_CHAT = 2;
    private static final int CMD_WRAP = 0xFFFF;
    private static final int PACKET_WRAP_LEN = 0xFFFFFFFF;

    private static final long QUERY_BOOT_US = 1L;
    private static final long QUERY_MOD_LIST_JSON = 3L;

    private static final long HOOK_CLIENT_TICK = 1L << 2;
    private static final long HOOK_SERVER_TICK = 1L << 3;
    private static final long HOOK_HUD_2D = 1L << 6;
    private static final long HOOK_INPUT = 1L << 8;

    private static final ValueLayout.OfShort SHORT_LE = ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfInt INT_LE = ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfLong LONG_LE = ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfFloat FLOAT_LE = ValueLayout.JAVA_FLOAT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

    private record Check(String name, String status, long elapsedMs, String detail) {}

    private static final class Abi {
        final MethodHandle abiVersion, init, shutdown, dispatch, onResize, pollControl, reloadMod, mmapClot, query, setConfig;

        Abi(Path dll) {
            SymbolLookup lib = SymbolLookup.libraryLookup(dll.toAbsolutePath(), GLOBAL);
            Linker lk = Linker.nativeLinker();
            abiVersion = lk.downcallHandle(lib.findOrThrow("marrow_abi_version"), FunctionDescriptor.of(JAVA_INT));
            init = lk.downcallHandle(lib.findOrThrow("marrow_init"), FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG));
            shutdown = lk.downcallHandle(lib.findOrThrow("marrow_shutdown"), FunctionDescriptor.ofVoid());
            dispatch = lk.downcallHandle(lib.findOrThrow("marrow_dispatch"),
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG), Linker.Option.critical(false));
            onResize = lk.downcallHandle(lib.findOrThrow("marrow_on_resize"), FunctionDescriptor.ofVoid(ADDRESS, JAVA_INT, JAVA_INT));
            pollControl = lk.downcallHandle(lib.findOrThrow("marrow_poll_control"), FunctionDescriptor.of(JAVA_INT, ADDRESS));
            reloadMod = lk.downcallHandle(lib.findOrThrow("marrow_reload_mod"),
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG));
            mmapClot = lk.downcallHandle(lib.findOrThrow("marrow_mmap_clot"),
                FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, ADDRESS, JAVA_LONG));
            query = lk.downcallHandle(lib.findOrThrow("marrow_query"),
                FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG, ADDRESS, JAVA_LONG));
            setConfig = lk.downcallHandle(lib.findOrThrow("marrow_set_config"),
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG));
        }

        int callSetConfig(long flags, String k, String v) throws Throwable {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment ks = utf8(a, k), vs = utf8(a, v);
                return (int) setConfig.invokeExact(flags, ks, ks.byteSize(), vs, vs.byteSize());
            }
        }

        int callReloadMod(long slot, Path dll, Path shadowDir) throws Throwable {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment ds = utf8(a, dll.toAbsolutePath().toString());
                MemorySegment ss = utf8(a, shadowDir.toAbsolutePath().toString());
                return (int) reloadMod.invokeExact(slot, ds, ds.byteSize(), ss, ss.byteSize());
            }
        }

        long callMmapClot(long slot, Path clot) throws Throwable {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment ps = utf8(a, clot.toAbsolutePath().toString());
                return (long) mmapClot.invokeExact(slot, ps, ps.byteSize());
            }
        }

        byte[] callQuery(long kind, long arg) throws Throwable {
            long need = (long) query.invokeExact(kind, arg, MemorySegment.NULL, 0L);
            if (need <= 0L) return new byte[0];
            if (need > 64L * 1024L * 1024L) throw new IllegalStateException("query size too large: " + need);
            try (Arena a = Arena.ofConfined()) {
                MemorySegment buf = a.allocate(need, 1L);
                long got = (long) query.invokeExact(kind, arg, buf, need);
                if (got != need) throw new IllegalStateException("query short read: need=" + need + " got=" + got);
                return buf.toArray(JAVA_BYTE);
            }
        }

        private static MemorySegment utf8(Arena a, String s) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            return b.length == 0 ? a.allocate(0L) : a.allocateFrom(JAVA_BYTE, b);
        }
    }

    public static void main(String[] args) throws Exception {
        Path dll = null, clot = null, marrowExe = null, bloodExe = null, stdStore = null, modsDir = null, jsonOut = null;
        Path workDir = Path.of(isWin()
            ? "C:\\Users\\Lukem\\AppData\\Local\\Temp\\opencode\\marrow-native-e2e"
            : System.getProperty("java.io.tmpdir") + "/opencode/marrow-native-e2e");
        boolean requireRuntime = false;
        boolean compileModsOnly = false;
        boolean asJson = false;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--dll" -> dll = Path.of(args[++i]);
                case "--clot" -> clot = Path.of(args[++i]);
                case "--marrow-exe" -> marrowExe = Path.of(args[++i]);
                case "--blood" -> bloodExe = Path.of(args[++i]);
                case "--std-store" -> stdStore = Path.of(args[++i]);
                case "--mods-dir" -> modsDir = Path.of(args[++i]);
                case "--work-dir" -> workDir = Path.of(args[++i]);
                case "--json-out" -> jsonOut = Path.of(args[++i]);
                case "--require-runtime" -> requireRuntime = true;
                case "--compile-mods-only" -> compileModsOnly = true;
                case "--json" -> asJson = true;
                default -> {
                    System.err.println("Unknown arg: " + args[i]);
                    System.exit(2);
                }
            }
        }

        List<Check> checks = new ArrayList<>();
        checks.add(crossCheckHostAbi());

        if (compileModsOnly) {
            if (bloodExe == null || !Files.isRegularFile(bloodExe)) {
                checks.add(new Check("compile_child_mods", "fail", 0, "--blood is required for --compile-mods-only"));
                emit(checks, "fail", null, asJson, jsonOut);
                System.exit(1);
            }
            Path modsWork = workDir.resolve("child-mods");
            deleteTree(modsWork);
            long t0 = System.nanoTime();
            try {
                ChildMods cm = buildChildMods(bloodExe, stdStore, modsWork);
                checks.add(new Check("compile_child_mods", "pass", msSince(t0),
                    "built " + cm.v1.getFileName() + " (" + Files.size(cm.v1) + " B), "
                        + cm.v2.getFileName() + " (" + Files.size(cm.v2) + " B), "
                        + cm.crashy.getFileName() + " (" + Files.size(cm.crashy) + " B)"));
                emit(checks, "pass", null, asJson, jsonOut);
                System.exit(0);
            } catch (Throwable t) {
                checks.add(new Check("compile_child_mods", "fail", msSince(t0), t.toString()));
                emit(checks, "fail", null, asJson, jsonOut);
                System.exit(1);
            }
        }

        if (dll == null || !Files.isRegularFile(dll)) {
            String msg = "native runtime not built yet (" + (dll == null ? libFileName() : dll) + ")";
            checks.add(new Check("load_runtime", requireRuntime ? "fail" : "pending_runtime", 0, msg));
            String overall = requireRuntime ? "fail" : "pending_runtime";
            emit(checks, overall, dll == null ? null : dll.toString(), asJson, jsonOut);
            System.exit(requireRuntime ? 2 : 0);
        }

        deleteTree(workDir);
        Path gameDir = workDir.resolve("game");
        Path shadowDir = workDir.resolve("shadow");
        Files.createDirectories(gameDir);
        Files.createDirectories(shadowDir);

        Abi abi;
        try {
            abi = new Abi(dll);
            checks.add(new Check("load_runtime", "pass", 0, "bound 10 FFM symbols via Arena.global() from " + dll.toAbsolutePath()));
        } catch (Throwable t) {
            checks.add(new Check("load_runtime", "fail", 0, "FFM bind failed: " + t));
            emit(checks, "fail", dll.toString(), asJson, jsonOut);
            System.exit(1);
            return;
        }

        MemorySegment frame = GLOBAL.allocate(HOST_FRAME_BYTES, ALIGNMENT);
        MemorySegment eventRing = GLOBAL.allocate(EVENT_RING_BYTES, ALIGNMENT);
        MemorySegment cmdRing = GLOBAL.allocate(CMD_RING_BYTES, ALIGNMENT);
        MemorySegment packetArena = GLOBAL.allocate(PACKET_ARENA_BYTES, ALIGNMENT);
        frame.fill((byte) 0);
        eventRing.fill((byte) 0);
        cmdRing.fill((byte) 0);
        packetArena.fill((byte) 0);

        frame.set(INT_LE, OFF_MAGIC, MAGIC);
        frame.set(INT_LE, OFF_ABI_VERSION, ABI_VERSION);
        frame.set(INT_LE, OFF_MC_VERSION_ID, MC_26_1_2);
        frame.set(INT_LE, OFF_HOST_FLAGS, HOST_HEADLESS | HOST_AGENT);
        frame.set(INT_LE, OFF_FB_WIDTH, 1280);
        frame.set(INT_LE, OFF_FB_HEIGHT, 720);
        frame.set(INT_LE, OFF_WIN_WIDTH, 1280);
        frame.set(INT_LE, OFF_WIN_HEIGHT, 720);
        frame.set(FLOAT_LE, OFF_FOV_DEG, 70.0f);
        frame.set(FLOAT_LE, OFF_OUT_FOV_SCALE, 1.0f);
        frame.set(LONG_LE, OFF_EVENT_RING_ADDR, eventRing.address());
        frame.set(LONG_LE, OFF_CMD_RING_ADDR, cmdRing.address());
        frame.set(LONG_LE, OFF_PACKET_ARENA_ADDR, packetArena.address());

        boolean initialized = false;
        try {
            checks.add(runCheck("abi_version", () -> {
                int v = (int) abi.abiVersion.invokeExact();
                req(v == ABI_VERSION, "expected ABI version " + ABI_VERSION + ", got " + v);
                return "marrow_abi_version() == " + v;
            }));

            checks.add(runCheck("set_config_game_dir", () -> {
                int rc = abi.callSetConfig(HOST_HEADLESS | HOST_AGENT, "game_dir", gameDir.toAbsolutePath().toString());
                req(rc == 0, "marrow_set_config(game_dir) returned " + rc);
                return "game_dir=" + gameDir;
            }));

            Path resolvedClot = clot;
            if (resolvedClot == null && marrowExe != null && Files.isRegularFile(marrowExe)) {
                Path outClot = workDir.resolve("pack.clot");
                Path srcMods = modsDir;
                if (srcMods == null || !Files.isDirectory(srcMods)) {
                    srcMods = workDir.resolve("sample-mods");
                    Path m = srcMods.resolve("e2e_stub");
                    Files.createDirectories(m);
                    Files.writeString(m.resolve("marrow.blood"),
                        "Mod {\n    id: \"e2e_stub\"\n    name: \"E2E Stub\"\n    version: \"0.1.0\"\n    side: .Both\n    mc: [\"1.7.10\", \"1.21.1\", \"26.1.2\"]\n    caps: [.Hud]\n    hooks: [.ClientTick]\n    deps: []\n}\n");
                }
                Path fSrc = srcMods, fMarrow = marrowExe, fWork = workDir;
                checks.add(runCheck("fuse_clot", () -> {
                    exec(List.of(fMarrow.toString(), "fuse", fSrc.toString(), "-o", outClot.toString()), fWork, Map.of());
                    req(Files.isRegularFile(outClot), "fused pack.clot missing");
                    return "fused " + outClot.getFileName() + " (" + Files.size(outClot) + " B)";
                }));
                if (Files.isRegularFile(outClot)) resolvedClot = outClot;
            }

            if (resolvedClot != null && Files.isRegularFile(resolvedClot)) {
                Path fc = resolvedClot;
                checks.add(runCheck("mmap_clot", () -> {
                    abi.callSetConfig(0L, "clot_path", fc.toAbsolutePath().toString());
                    long sz = abi.callMmapClot(0L, fc);
                    req(sz > 0L, "marrow_mmap_clot returned " + sz);
                    return "mounted " + sz + " bytes from " + fc.getFileName();
                }));
            } else {
                checks.add(new Check("mmap_clot", "skipped", 0, "no --clot or --marrow-exe provided"));
            }

            Check initCheck = runCheck("marrow_init", () -> {
                int rc = (int) abi.init.invokeExact(frame, 0L);
                req(rc == 0, "marrow_init returned " + rc);
                return "initialized (boot_us=" + frame.get(LONG_LE, OFF_BOOT_US) + ")";
            });
            checks.add(initCheck);
            initialized = "pass".equals(initCheck.status);

            if (initialized) {
                checks.add(runCheck("query_mod_list_json", () -> {
                    byte[] raw = abi.callQuery(QUERY_MOD_LIST_JSON, 0L);
                    String s = new String(raw, StandardCharsets.UTF_8).trim();
                    req(!s.isEmpty() && (s.startsWith("[") || s.startsWith("{")), "invalid mod list JSON: " + s);
                    return "len=" + s.length() + " preview=" + s.substring(0, Math.min(80, s.length()));
                }));

                checks.add(runCheck("query_boot_us", () -> {
                    byte[] raw = abi.callQuery(QUERY_BOOT_US, 0L);
                    long qVal = parseBootUs(raw);
                    long fVal = frame.get(LONG_LE, OFF_BOOT_US);
                    req(qVal >= 0L && (qVal > 0L || fVal > 0L), "expected positive boot_us, got query=" + qVal + " frame=" + fVal);
                    return "query_boot_us=" + qVal + " frame_boot_us=" + fVal;
                }));

                checks.add(runCheck("dispatch_hooks", () -> {
                    long faddr = frame.address();
                    frame.set(LONG_LE, OFF_FRAME_INDEX, 1L);
                    frame.set(LONG_LE, OFF_SERVER_TICK, 1L);
                    frame.set(LONG_LE, OFF_WALL_TIME_NS, System.nanoTime());
                    int r1 = (int) abi.dispatch.invokeExact(faddr, HOOK_CLIENT_TICK);
                    int r2 = (int) abi.dispatch.invokeExact(faddr, HOOK_SERVER_TICK);
                    int r3 = (int) abi.dispatch.invokeExact(faddr, HOOK_HUD_2D);
                    abi.onResize.invokeExact(frame, 1280, 720);
                    return "CLIENT_TICK=" + r1 + " SERVER_TICK=" + r2 + " HUD_2D=" + r3;
                }));

                // Compile & exercise v1, v2, crashy child --cdylib --rt-prefix bmod modules
                if (bloodExe != null && Files.isRegularFile(bloodExe)) {
                    ChildMods[] holder = new ChildMods[1];
                    Path bExe = bloodExe, sStore = stdStore, fWorkMods = workDir.resolve("child-mods");
                    checks.add(runCheck("compile_child_mods", () -> {
                        holder[0] = buildChildMods(bExe, sStore, fWorkMods);
                        return "compiled v1, v2, crashy";
                    }));

                    ChildMods cm = holder[0];
                    if (cm != null) {
                        checks.add(runCheck("rings_and_packet_arena", () -> {
                            int rc = abi.callReloadMod(0L, cm.v1, shadowDir);
                            req(rc == 0, "marrow_reload_mod(v1) returned " + rc);

                            pushEvent(eventRing, EV_KEY, 0, 'B', 1, 0);
                            long evWrite = eventRing.get(LONG_LE, RING_WRITE_OFF);
                            byte[] ping = "ping-c2s".getBytes(StandardCharsets.UTF_8);
                            long chan = 0x123456789ABCDEF0L;
                            pushPacketC2S(packetArena, chan, 42, ping);

                            tickFrame(frame);
                            long faddr = frame.address();
                            int ignored1 = (int) abi.dispatch.invokeExact(faddr, HOOK_INPUT);
                            int ignored2 = (int) abi.dispatch.invokeExact(faddr, HOOK_CLIENT_TICK);

                            long evRead = eventRing.get(LONG_LE, RING_READ_OFF);
                            req(evRead >= evWrite, "EventRing not drained: read=" + evRead + " write=" + evWrite);

                            String chat = popFirstCmdChat(cmdRing);
                            req("hello-from-blood".equals(chat), "CmdRing expected 'hello-from-blood', got '" + chat + "'");

                            Packet echoed = popPacketS2C(packetArena);
                            req(echoed != null, "PacketArena s2c empty");
                            req(echoed.channel == chan && echoed.sender == 42
                                && Arrays.equals(echoed.payload, ping),
                                "PacketArena mismatch: ch=" + Long.toHexString(echoed.channel) + " sender=" + echoed.sender);

                            return "EventRing drained (" + evRead + "), CmdRing='" + chat + "', PacketArena echoed " + ping.length + " B";
                        }));

                        checks.add(runCheck("hot_reload_v1_to_v2", () -> {
                            long faddr = frame.address();
                            // 1 tick already happened in rings_and_packet_arena; run 2 more -> counter == 3
                            for (int i = 0; i < 2; i++) {
                                tickFrame(frame);
                                int ignored = (int) abi.dispatch.invokeExact(faddr, HOOK_CLIENT_TICK);
                            }
                            String s1 = readStatus(frame);
                            req("v1:3".equals(s1), "expected v1 status 'v1:3', got '" + s1 + "'");

                            int rc = abi.callReloadMod(0L, cm.v2, shadowDir);
                            req(rc == 0, "marrow_reload_mod(v2) returned " + rc);

                            tickFrame(frame);
                            int ignored = (int) abi.dispatch.invokeExact(faddr, HOOK_CLIENT_TICK);
                            String s2 = readStatus(frame);
                            req("v2:1003".equals(s2), "expected v2 status 'v2:1003', got '" + s2 + "'");
                            return s1 + " -> " + s2 + " (state preserved across hot-reload)";
                        }));

                        checks.add(runCheck("trap_firewall_quarantine", () -> {
                            int rc = abi.callReloadMod(1L, cm.crashy, shadowDir);
                            req(rc == 0, "marrow_reload_mod(crashy) returned " + rc);

                            int trapsBefore = frame.get(INT_LE, OFF_TRAP_COUNT);
                            int qBefore = frame.get(INT_LE, OFF_QUARANTINED_COUNT);
                            long faddr = frame.address();
                            for (int i = 0; i < 4; i++) {
                                tickFrame(frame);
                                int ignored = (int) abi.dispatch.invokeExact(faddr, HOOK_CLIENT_TICK);
                            }
                            int trapsAfter4 = frame.get(INT_LE, OFF_TRAP_COUNT);
                            int qAfter4 = frame.get(INT_LE, OFF_QUARANTINED_COUNT);
                            req(trapsAfter4 >= trapsBefore + 3,
                                "expected >= 3 traps, before=" + trapsBefore + " after=" + trapsAfter4);
                            req(qAfter4 >= qBefore + 1,
                                "expected quarantine increment, before=" + qBefore + " after=" + qAfter4);

                            tickFrame(frame);
                            int ignored = (int) abi.dispatch.invokeExact(faddr, HOOK_CLIENT_TICK);
                            int trapsAfter5 = frame.get(INT_LE, OFF_TRAP_COUNT);
                            req(trapsAfter5 == trapsAfter4,
                                "quarantined mod should stop trapping: after4=" + trapsAfter4 + " after5=" + trapsAfter5);
                            return "traps " + trapsBefore + "->" + trapsAfter4 + ", quarantined " + qBefore + "->" + qAfter4 + " (JVM intact)";
                        }));
                    }
                } else {
                    checks.add(new Check("compile_child_mods", "skipped", 0, "--blood not provided"));
                }

                // Live marrow/agent loopback HTTP/1.1 firewall & endpoints
                checks.add(runAgentHttpCheck(abi, frame, gameDir));
            }
        } finally {
            if (initialized) {
                checks.add(runCheck("marrow_shutdown", () -> {
                    abi.shutdown.invokeExact();
                    return "shutdown returned cleanly";
                }));
            }
        }

        boolean allOk = checks.stream().noneMatch(c -> "fail".equals(c.status));
        emit(checks, allOk ? "pass" : "fail", dll.toString(), asJson, jsonOut);
        System.exit(allOk ? 0 : 1);
    }

    private static Check runAgentHttpCheck(Abi abi, MemorySegment frame, Path gameDir) {
        long t0 = System.nanoTime();
        AtomicBoolean polling = new AtomicBoolean(true);
        ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
            Thread th = new Thread(r, "agent-http-client");
            th.setDaemon(true);
            return th;
        });

        try {
            Future<String> fut = exec.submit(() -> {
                Path ctrl = gameDir.resolve(".marrow").resolve("control.json");
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (!Files.isRegularFile(ctrl) && System.nanoTime() < deadline) {
                    Thread.sleep(20);
                }
                req(Files.isRegularFile(ctrl), "control.json not created at " + ctrl);
                String raw = Files.readString(ctrl, StandardCharsets.UTF_8);
                int port = parseJsonInt(raw, "port");
                String token = parseJsonString(raw, "token");
                req(port > 0 && port <= 65535, "invalid control.json port: " + port);
                req(token != null && token.length() >= 16, "invalid control.json token");

                HttpResp badTok = http(port, "GET", "/state", Map.of("Authorization", "Bearer wrong-token"), null);
                req(badTok.status == 401, "expected 401 on bad token, got " + badTok.status);

                HttpResp evilOrigin = http(port, "GET", "/state", Map.of(
                    "Authorization", "Bearer " + token,
                    "Origin", "https://evil.example"
                ), null);
                req(evilOrigin.status == 403, "expected 403 on Origin header, got " + evilOrigin.status);

                Map<String, String> auth = Map.of("Authorization", "Bearer " + token);
                HttpResp st = http(port, "GET", "/state", auth, null);
                req(st.status == 200 && isJson(st.body), "GET /state -> " + st.status + " " + st.body);

                HttpResp tr = http(port, "GET", "/tree", auth, null);
                req(tr.status == 200 && isJson(tr.body), "GET /tree -> " + tr.status + " " + tr.body);

                HttpResp act = http(port, "POST", "/act", auth, "{\"type\":\"key\",\"key\":\"KeyB\",\"action\":\"tap\"}");
                req(act.status == 200, "POST /act -> " + act.status + " " + act.body);

                HttpResp wait = http(port, "POST", "/wait", auth, "{\"frames\":1}");
                req(wait.status == 200, "POST /wait -> " + wait.status + " " + wait.body);

                HttpResp logs = http(port, "GET", "/logs", auth, null);
                req(logs.status == 200 && isJson(logs.body), "GET /logs -> " + logs.status + " " + logs.body);

                HttpResp bench = http(port, "GET", "/bench", auth, null);
                req(bench.status == 200 && isJson(bench.body), "GET /bench -> " + bench.status + " " + bench.body);

                return "port=" + port + " (401/403/state/tree/act/wait/logs/bench all OK)";
            });

            long hardDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
            while (!fut.isDone() && System.nanoTime() < hardDeadline) {
                tickFrame(frame);
                try {
                    int ignored = (int) abi.pollControl.invokeExact(frame);
                } catch (Throwable ignored) {}
                Thread.sleep(5);
            }
            polling.set(false);
            if (!fut.isDone()) {
                fut.cancel(true);
                return new Check("agent_http_endpoints", "fail", msSince(t0), "timed out waiting for agent HTTP checks");
            }
            String summary = fut.get(1, TimeUnit.SECONDS);
            return new Check("agent_http_endpoints", "pass", msSince(t0), summary);
        } catch (ExecutionException e) {
            return new Check("agent_http_endpoints", "fail", msSince(t0), String.valueOf(e.getCause()));
        } catch (Throwable t) {
            return new Check("agent_http_endpoints", "fail", msSince(t0), String.valueOf(t));
        } finally {
            polling.set(false);
            exec.shutdownNow();
        }
    }

    private record HttpResp(int status, String body) {}

    private static HttpResp http(int port, String method, String path, Map<String, String> headers, String body) throws IOException {
        try (Socket sock = new Socket()) {
            sock.connect(new InetSocketAddress("127.0.0.1", port), 2000);
            sock.setSoTimeout(4000);
            byte[] bodyBytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            StringBuilder sb = new StringBuilder();
            sb.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            sb.append("Host: 127.0.0.1:").append(port).append("\r\n");
            sb.append("Connection: close\r\n");
            if (body != null) {
                sb.append("Content-Type: application/json\r\n");
                sb.append("Content-Length: ").append(bodyBytes.length).append("\r\n");
            }
            for (var e : headers.entrySet()) {
                sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
            sb.append("\r\n");
            OutputStream out = sock.getOutputStream();
            out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
            if (bodyBytes.length > 0) out.write(bodyBytes);
            out.flush();

            ByteArrayOutputStream raw = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = sock.getInputStream().read(buf)) != -1) raw.write(buf, 0, n);
            byte[] all = raw.toByteArray();
            int sep = indexOf(all, new byte[]{'\r', '\n', '\r', '\n'});
            if (sep < 0) return new HttpResp(0, new String(all, StandardCharsets.UTF_8));
            String head = new String(all, 0, sep, StandardCharsets.ISO_8859_1);
            String[] lines = head.split("\r\n");
            int status = 0;
            if (lines.length > 0) {
                String[] parts = lines[0].split(" ");
                if (parts.length >= 2) status = Integer.parseInt(parts[1]);
            }
            String respBody = new String(all, sep + 4, all.length - sep - 4, StandardCharsets.UTF_8).trim();
            return new HttpResp(status, respBody);
        }
    }

    private static int indexOf(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static boolean isJson(String s) {
        String t = s.trim();
        return t.startsWith("{") || t.startsWith("[");
    }

    private static int parseJsonInt(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*(\\d+)").matcher(json);
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    private static String parseJsonString(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    private record ChildMods(Path v1, Path v2, Path crashy) {}

    private static final String HELPER_C = """
        #include <stdint.h>
        #include <string.h>
        static int64_t g_counter = 0;
        static int32_t g_did_cmd = 0;
        int64_t e2e_counter_get(void) { return g_counter; }
        void e2e_counter_set(int64_t v) { g_counter = v; }
        int32_t e2e_take_cmd_once(void) { int32_t r = g_did_cmd; g_did_cmd = 1; return r == 0 ? 1 : 0; }
        uint64_t e2e_read_u64(uint64_t addr) { uint64_t v = 0; if (addr) memcpy(&v, (const void *)(uintptr_t)addr, 8); return v; }
        void e2e_write_u64(uint64_t addr, uint64_t v) { if (addr) memcpy((void *)(uintptr_t)addr, &v, 8); }
        uint32_t e2e_read_u32(uint64_t addr) { uint32_t v = 0; if (addr) memcpy(&v, (const void *)(uintptr_t)addr, 4); return v; }
        void e2e_write_u32(uint64_t addr, uint32_t v) { if (addr) memcpy((void *)(uintptr_t)addr, &v, 4); }
        void e2e_write_u16(uint64_t addr, uint16_t v) { if (addr) memcpy((void *)(uintptr_t)addr, &v, 2); }
        void e2e_copy_bytes(uint64_t dst, uint64_t src, uint64_t len) { if (dst && src && len) memcpy((void *)(uintptr_t)dst, (const void *)(uintptr_t)src, (size_t)len); }
        void e2e_write_slice(uint64_t dst, const uint8_t *src, size_t len) { if (dst && src && len) memcpy((void *)(uintptr_t)dst, src, len); }
        """;

    private static ChildMods buildChildMods(Path bloodExe, Path stdStore, Path dir) throws Exception {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("workspace.blood"),
            "Workspace {\n    members: [\"mod_v1\", \"mod_v2\", \"mod_crashy\"]\n}\n");

        writeHelperMod(dir.resolve("mod_v1"), "mod_v1", """
            namespace mod_v1

            pub shareable extern service HelperC {
                fn e2e_counter_get() -> i64 = "e2e_counter_get"
                fn e2e_counter_set(v: i64) = "e2e_counter_set"
                fn e2e_take_cmd_once() -> i32 = "e2e_take_cmd_once"
                fn e2e_read_u64(addr: u64) -> u64 = "e2e_read_u64"
                fn e2e_write_u64(addr: u64, v: u64) = "e2e_write_u64"
                fn e2e_read_u32(addr: u64) -> u32 = "e2e_read_u32"
                fn e2e_write_u32(addr: u64, v: u32) = "e2e_write_u32"
                fn e2e_write_u16(addr: u64, v: u16) = "e2e_write_u16"
                fn e2e_copy_bytes(dst: u64, src: u64, len: u64) = "e2e_copy_bytes"
                fn e2e_write_slice(dst: u64, src: [u8]) = "e2e_write_slice"
            }

            priv fn write_status(frame: u64, msg: str) needs { HelperC } {
                let raw: [u8] = msg
                HelperC.e2e_write_u32(frame + 0xD00u64, raw.len().to_u32())
                HelperC.e2e_write_slice(frame + 0xD04u64, raw)
            }

            priv fn format_v1(val: i64) -> str {
                let b: std.bytes.Bytes = std.bytes.Bytes.new()
                b.push_str("v1:")
                b.push_u64(val.to_u64())
                try { b.to_str()? } catch { std.Malformed { .. } => "v1:0" }
            }

            priv fn handle_dispatch(frame: u64, hook: u64) -> i64 needs { HelperC } {
                // Drain EventRing if anything is pending
                let ev: u64 = HelperC.e2e_read_u64(frame + 0x068u64)
                if ev != 0u64 {
                    let w: u64 = HelperC.e2e_read_u64(ev)
                    let r: u64 = HelperC.e2e_read_u64(ev + 128u64)
                    if w > r {
                        HelperC.e2e_write_u64(ev + 128u64, w)
                    }
                }
                if hook != 4u64 {
                    return 0i64
                }
                let next: i64 = HelperC.e2e_counter_get() + 1i64
                HelperC.e2e_counter_set(next)
                write_status(frame, format_v1(next))

                // Emit one CMD_CHAT command on first client tick
                if HelperC.e2e_take_cmd_once() == 1i32 {
                    let cmd: u64 = HelperC.e2e_read_u64(frame + 0x070u64)
                    if cmd != 0u64 {
                        let woff: u64 = HelperC.e2e_read_u64(cmd)
                        let payload: [u8] = "hello-from-blood"
                        let plen: u64 = payload.len()
                        let base: u64 = cmd + 256u64 + woff
                        HelperC.e2e_write_u16(base, 2u16)
                        HelperC.e2e_write_u16(base + 2u64, 0u16)
                        HelperC.e2e_write_u32(base + 4u64, plen.to_u32())
                        HelperC.e2e_write_slice(base + 8u64, payload)
                        let step: u64 = 8u64 + ((plen + 7u64) & 0xFFFF_FFFF_FFFF_FFF8u64)
                        HelperC.e2e_write_u64(cmd, woff + step)
                    }
                }

                // Echo one PacketArena c2s packet into s2c
                let pkt: u64 = HelperC.e2e_read_u64(frame + 0x078u64)
                if pkt != 0u64 {
                    let c2s_w: u64 = HelperC.e2e_read_u64(pkt)
                    let c2s_r: u64 = HelperC.e2e_read_u64(pkt + 128u64)
                    if c2s_r != c2s_w && c2s_r + 16u64 <= 130816u64 {
                        let src: u64 = pkt + 256u64 + c2s_r
                        let ch: u64 = HelperC.e2e_read_u64(src)
                        let sender: u32 = HelperC.e2e_read_u32(src + 8u64)
                        let plen: u64 = HelperC.e2e_read_u32(src + 12u64).to_u64()
                        if plen != 0xFFFF_FFFFu64 && c2s_r + 16u64 + plen <= 130816u64 {
                            let s2c: u64 = pkt + 131072u64
                            let s2c_w: u64 = HelperC.e2e_read_u64(s2c)
                            let dst: u64 = s2c + 256u64 + s2c_w
                            HelperC.e2e_write_u64(dst, ch)
                            HelperC.e2e_write_u32(dst + 8u64, sender)
                            HelperC.e2e_write_u32(dst + 12u64, plen.to_u32())
                            HelperC.e2e_copy_bytes(dst + 16u64, src + 16u64, plen)
                            let step: u64 = 16u64 + ((plen + 7u64) & 0xFFFF_FFFF_FFFF_FFF8u64)
                            HelperC.e2e_write_u64(s2c, s2c_w + step)
                            HelperC.e2e_write_u64(pkt + 128u64, c2s_r + step)
                        }
                    }
                }
                0i64
            }

            /// Child hot-reload entrypoint for test module v1.
            @export("bmod_entry")
            pub fn bmod_entry(op: u64, a0: u64, a1: u64) -> i64 {
                provide { HelperC } {
                    if op == 0u64 {
                        1i64
                    } else if op == 1u64 || op == 2u64 {
                        0i64
                    } else if op == 3u64 {
                        handle_dispatch(a0, a1)
                    } else if op == 4u64 {
                        if a1 >= 8u64 && a0 != 0u64 {
                            HelperC.e2e_write_u64(a0, HelperC.e2e_counter_get().to_u64())
                            8i64
                        } else {
                            0i64
                        }
                    } else if op == 5u64 {
                        if a1 >= 8u64 && a0 != 0u64 {
                            HelperC.e2e_counter_set(HelperC.e2e_read_u64(a0).to_i64())
                        }
                        0i64
                    } else if op == 6u64 {
                        0x14Cu64.to_i64()
                    } else {
                        0i64
                    }
                }
            }
            """);

        writeHelperMod(dir.resolve("mod_v2"), "mod_v2", """
            namespace mod_v2

            pub shareable extern service HelperC {
                fn e2e_counter_get() -> i64 = "e2e_counter_get"
                fn e2e_counter_set(v: i64) = "e2e_counter_set"
                fn e2e_read_u64(addr: u64) -> u64 = "e2e_read_u64"
                fn e2e_write_u64(addr: u64, v: u64) = "e2e_write_u64"
                fn e2e_write_u32(addr: u64, v: u32) = "e2e_write_u32"
                fn e2e_write_slice(dst: u64, src: [u8]) = "e2e_write_slice"
            }

            priv fn format_v2(val: i64) -> str {
                let b: std.bytes.Bytes = std.bytes.Bytes.new()
                b.push_str("v2:")
                b.push_u64(val.to_u64())
                try { b.to_str()? } catch { std.Malformed { .. } => "v2:0" }
            }

            /// Child hot-reload entrypoint for test module v2 (reports counter + 1000).
            @export("bmod_entry")
            pub fn bmod_entry(op: u64, a0: u64, a1: u64) -> i64 {
                provide { HelperC } {
                    if op == 0u64 {
                        1i64
                    } else if op == 1u64 || op == 2u64 {
                        0i64
                    } else if op == 3u64 {
                        if a1 == 4u64 && a0 != 0u64 {
                            let val: i64 = HelperC.e2e_counter_get() + 1000i64
                            let msg: str = format_v2(val)
                            let raw: [u8] = msg
                            HelperC.e2e_write_u32(a0 + 0xD00u64, raw.len().to_u32())
                            HelperC.e2e_write_slice(a0 + 0xD04u64, raw)
                        }
                        0i64
                    } else if op == 4u64 {
                        if a1 >= 8u64 && a0 != 0u64 {
                            HelperC.e2e_write_u64(a0, HelperC.e2e_counter_get().to_u64())
                            8i64
                        } else {
                            0i64
                        }
                    } else if op == 5u64 {
                        if a1 >= 8u64 && a0 != 0u64 {
                            HelperC.e2e_counter_set(HelperC.e2e_read_u64(a0).to_i64())
                        }
                        0i64
                    } else if op == 6u64 {
                        0x4u64.to_i64()
                    } else {
                        0i64
                    }
                }
            }
            """);

        Path crashDir = dir.resolve("mod_crashy");
        Files.createDirectories(crashDir);
        Files.writeString(crashDir.resolve("package.blood"), """
            Package {
                name: "mod_crashy"
                caps: []
                ffi: Ffi { symbols: ["bmod_entry"] }
            }
            """);
        Files.writeString(crashDir.resolve("lib.blood"), """
            namespace mod_crashy

            priv fn trigger_oob(idx: u64) -> u8 {
                let arr: [u8; 2] = [1u8, 2u8]
                arr[idx]
            }

            /// Child hot-reload entrypoint that deliberately panics out of bounds on dispatch.
            @export("bmod_entry")
            pub fn bmod_entry(op: u64, _a0: u64, a1: u64) -> i64 {
                if op == 0u64 {
                    1i64
                } else if op == 3u64 && a1 == 4u64 {
                    trigger_oob(a1 + 99u64).to_i64()
                } else if op == 6u64 {
                    4i64
                } else {
                    0i64
                }
            }
            """);

        String ext = libExt();
        Path v1Out = dir.resolve("mod_v1." + ext);
        Path v2Out = dir.resolve("mod_v2." + ext);
        Path crOut = dir.resolve("mod_crashy." + ext);
        Map<String, String> env = stdStore != null ? Map.of("BLOOD_STD_STORE", stdStore.toString()) : Map.of();

        exec(List.of(bloodExe.toString(), "--db", dir.resolve("db-v1").toString(),
            "build", "mod_v1.bmod_entry", "--dev", "--cdylib", "--rt-prefix", "bmod", "-o", v1Out.toString()), dir, env);
        exec(List.of(bloodExe.toString(), "--db", dir.resolve("db-v2").toString(),
            "build", "mod_v2.bmod_entry", "--dev", "--cdylib", "--rt-prefix", "bmod", "-o", v2Out.toString()), dir, env);
        exec(List.of(bloodExe.toString(), "--db", dir.resolve("db-cr").toString(),
            "build", "mod_crashy.bmod_entry", "--dev", "--cdylib", "--rt-prefix", "bmod", "-o", crOut.toString()), dir, env);

        return new ChildMods(v1Out, v2Out, crOut);
    }

    private static void writeHelperMod(Path modDir, String name, String libSrc) throws IOException {
        Files.createDirectories(modDir);
        Files.writeString(modDir.resolve("helper.c"), HELPER_C);
        Files.writeString(modDir.resolve("package.blood"), """
            Package {
                name: "%s"
                caps: []
                ffi: Ffi {
                    symbols: ["bmod_entry", "e2e_*"]
                    common: Link { c_sources: ["helper.c"] }
                    windows: Link { c_flags: ["-std=c11", "-O2"] }
                    macos: Link { c_flags: ["-std=c11", "-O2"] }
                    linux: Link { c_flags: ["-std=c11", "-O2"] }
                }
            }
            """.formatted(name));
        Files.writeString(modDir.resolve("lib.blood"), libSrc);
    }

    private static void exec(List<String> cmd, Path cwd, Map<String, String> env) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(cwd.toFile());
        pb.redirectErrorStream(true);
        pb.environment().putAll(env);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        boolean done = p.waitFor(120, TimeUnit.SECONDS);
        if (!done) {
            p.destroyForcibly();
            throw new RuntimeException("command timed out: " + cmd);
        }
        if (p.exitValue() != 0) {
            throw new RuntimeException("command failed (" + p.exitValue() + "): " + String.join(" ", cmd) + "\n" + out);
        }
    }

    private static void tickFrame(MemorySegment frame) {
        long cur = frame.get(LONG_LE, OFF_FRAME_INDEX);
        frame.set(LONG_LE, OFF_FRAME_INDEX, cur + 1L);
        frame.set(LONG_LE, OFF_WALL_TIME_NS, System.nanoTime());
    }

    private static String readStatus(MemorySegment frame) {
        int len = frame.get(INT_LE, OFF_STATUS_LEN);
        if (len <= 0 || len > 764) return "";
        byte[] b = frame.asSlice(OFF_STATUS_BUF, len).toArray(JAVA_BYTE);
        return new String(b, StandardCharsets.UTF_8);
    }

    private static void pushEvent(MemorySegment ring, int kind, int mods, int a, int b, int c) {
        long w = ring.get(LONG_LE, RING_WRITE_OFF);
        long off = RING_DATA_OFF + Math.floorMod(w, EVENT_CAP) * EVENT_STRIDE;
        ring.set(SHORT_LE, off, (short) kind);
        ring.set(SHORT_LE, off + 2L, (short) mods);
        ring.set(INT_LE, off + 4L, a);
        ring.set(INT_LE, off + 8L, b);
        ring.set(INT_LE, off + 12L, c);
        ring.set(LONG_LE, RING_WRITE_OFF, w + 1L);
    }

    private static String popFirstCmdChat(MemorySegment ring) {
        long r = ring.get(LONG_LE, RING_READ_OFF);
        long w = ring.get(LONG_LE, RING_WRITE_OFF);
        String found = null;
        for (int g = 0; r != w && r >= 0L && r + 8L <= CMD_DATA_BYTES && g < 256; g++) {
            long off = RING_DATA_OFF + r;
            int op = Short.toUnsignedInt(ring.get(SHORT_LE, off));
            int len = ring.get(INT_LE, off + 4L);
            if (op == CMD_WRAP) { r = 0L; continue; }
            if (len < 0 || r + 8L + len > CMD_DATA_BYTES) { r = w; break; }
            if (op == CMD_CHAT && found == null) {
                found = new String(ring.asSlice(off + 8L, len).toArray(JAVA_BYTE), StandardCharsets.UTF_8);
            }
            r += 8L + ((len + 7L) & ~7L);
            if (r >= CMD_DATA_BYTES) r = 0L;
        }
        ring.set(LONG_LE, RING_READ_OFF, r);
        return found;
    }

    private record Packet(long channel, int sender, byte[] payload) {}

    private static void pushPacketC2S(MemorySegment arena, long channel, int sender, byte[] payload) {
        long w = arena.get(LONG_LE, RING_WRITE_OFF);
        long step = 16L + ((payload.length + 7L) & ~7L);
        if (w + step > PACKET_DATA_BYTES) {
            arena.set(INT_LE, RING_DATA_OFF + w + 12L, PACKET_WRAP_LEN);
            w = 0L;
        }
        long off = RING_DATA_OFF + w;
        arena.set(LONG_LE, off, channel);
        arena.set(INT_LE, off + 8L, sender);
        arena.set(INT_LE, off + 12L, payload.length);
        MemorySegment.copy(payload, 0, arena, JAVA_BYTE, off + 16L, payload.length);
        arena.set(LONG_LE, RING_WRITE_OFF, w + step >= PACKET_DATA_BYTES ? 0L : w + step);
    }

    private static Packet popPacketS2C(MemorySegment arena) {
        MemorySegment half = arena.asSlice(PACKET_HALF_BYTES, PACKET_HALF_BYTES);
        long r = half.get(LONG_LE, RING_READ_OFF);
        long w = half.get(LONG_LE, RING_WRITE_OFF);
        for (int g = 0; r != w && r >= 0L && r + 16L <= PACKET_DATA_BYTES && g < 256; g++) {
            long off = RING_DATA_OFF + r;
            int len = half.get(INT_LE, off + 12L);
            if (len == PACKET_WRAP_LEN) { r = 0L; continue; }
            if (len < 0 || r + 16L + len > PACKET_DATA_BYTES) break;
            long ch = half.get(LONG_LE, off);
            int sender = half.get(INT_LE, off + 8L);
            byte[] data = half.asSlice(off + 16L, len).toArray(JAVA_BYTE);
            long step = 16L + ((len + 7L) & ~7L);
            r = (r + step >= PACKET_DATA_BYTES) ? 0L : r + step;
            half.set(LONG_LE, RING_READ_OFF, r);
            return new Packet(ch, sender, data);
        }
        return null;
    }

    private static long parseBootUs(byte[] raw) {
        if (raw.length == 8) {
            long v = 0L;
            for (int i = 0; i < 8; i++) v |= ((long) (raw[i] & 0xFF)) << (i * 8);
            if (v >= 0L && v < 1_000_000_000_000L) return v;
        }
        if (raw.length > 0) {
            String s = new String(raw, StandardCharsets.UTF_8).trim();
            try { return Long.parseLong(s); } catch (NumberFormatException ignored) {}
        }
        return 0L;
    }

    private static Check crossCheckHostAbi() {
        try {
            Class<?> cls = Class.forName("com.marrow.host.HostAbi");
            req(cls.getField("MAGIC").getInt(null) == MAGIC, "MAGIC mismatch");
            req(cls.getField("ABI_VERSION").getInt(null) == ABI_VERSION, "ABI_VERSION mismatch");
            req(cls.getField("HOST_FRAME_BYTES").getLong(null) == HOST_FRAME_BYTES, "HOST_FRAME_BYTES mismatch");
            req(cls.getField("OFF_EVENT_RING_ADDR").getLong(null) == OFF_EVENT_RING_ADDR, "OFF_EVENT_RING_ADDR mismatch");
            req(cls.getField("OFF_CMD_RING_ADDR").getLong(null) == OFF_CMD_RING_ADDR, "OFF_CMD_RING_ADDR mismatch");
            req(cls.getField("OFF_PACKET_ARENA_ADDR").getLong(null) == OFF_PACKET_ARENA_ADDR, "OFF_PACKET_ARENA_ADDR mismatch");
            req(cls.getField("OFF_STATUS_LEN").getLong(null) == OFF_STATUS_LEN, "OFF_STATUS_LEN mismatch");
            req(cls.getField("OFF_QUARANTINED_COUNT").getLong(null) == OFF_QUARANTINED_COUNT, "OFF_QUARANTINED_COUNT mismatch");
            return new Check("host_abi_parity", "pass", 0, "matched com.marrow.host.HostAbi constants");
        } catch (ClassNotFoundException e) {
            return new Check("host_abi_parity", "skipped", 0, "marrow-agent.jar not on classpath");
        } catch (Throwable t) {
            return new Check("host_abi_parity", "fail", 0, String.valueOf(t));
        }
    }

    @FunctionalInterface
    private interface CheckBody { String run() throws Throwable; }

    private static Check runCheck(String name, CheckBody body) {
        long t0 = System.nanoTime();
        try {
            String detail = body.run();
            return new Check(name, "pass", msSince(t0), detail);
        } catch (Throwable t) {
            return new Check(name, "fail", msSince(t0), t.getMessage() != null ? t.getMessage() : t.toString());
        }
    }

    private static void req(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static long msSince(long t0) { return (System.nanoTime() - t0) / 1_000_000L; }

    private static boolean isWin() { return System.getProperty("os.name", "").toLowerCase().contains("win"); }
    private static String libExt() {
        String os = System.getProperty("os.name", "").toLowerCase();
        return os.contains("win") ? "dll" : os.contains("mac") ? "dylib" : "so";
    }
    private static String libFileName() {
        String os = System.getProperty("os.name", "").toLowerCase();
        return os.contains("win") ? "marrow.dll" : os.contains("mac") ? "libmarrow.dylib" : "libmarrow.so";
    }

    private static void deleteTree(Path dir) {
        if (!Files.exists(dir)) return;
        try (var s = Files.walk(dir)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
    }

    private static void emit(List<Check> checks, String status, String dll, boolean asJson, Path jsonOut) throws IOException {
        boolean ok = !"fail".equals(status);
        StringBuilder sb = new StringBuilder();
        sb.append("{\"status\":\"").append(esc(status)).append("\",\"ok\":").append(ok);
        sb.append(",\"dll\":").append(dll == null ? "null" : "\"" + esc(dll) + "\"");
        sb.append(",\"checks\":[");
        for (int i = 0; i < checks.size(); i++) {
            Check c = checks.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"name\":\"").append(esc(c.name))
              .append("\",\"status\":\"").append(esc(c.status))
              .append("\",\"elapsedMs\":").append(c.elapsedMs)
              .append(",\"detail\":\"").append(esc(c.detail)).append("\"}");
        }
        sb.append("]}");
        String json = sb.toString();
        if (jsonOut != null) {
            Files.createDirectories(jsonOut.toAbsolutePath().getParent());
            Files.writeString(jsonOut, json, StandardCharsets.UTF_8);
        }
        if (asJson) {
            System.out.println(json);
        } else {
            System.out.println("[native-e2e] status=" + status + " dll=" + (dll == null ? "none" : dll));
            for (Check c : checks) {
                System.out.printf("  [%-15s] %-26s (%d ms) - %s%n", c.status.toUpperCase(), c.name, c.elapsedMs, c.detail);
            }
        }
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }
}