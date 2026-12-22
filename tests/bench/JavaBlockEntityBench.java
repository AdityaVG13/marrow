import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;

/**
 * Honest, 1:1 Java BlockEntity baseline matching `cli/cmd_bench_audit.blood` (`BenchResourceGraph`):
 *   - Exact topology of `build_bench_resource_graph(node_count)`: repeating 4-node
 *     `Extractor -> Conduit -> Smelter -> Tank` lanes laid out on a compact grid
 *     (for 10,000 nodes: 2,500 lanes, 2,500 of each kind, 7,500 directed edges).
 *   - Exact 3-phase tick semantics of `bench_graph_step`:
 *       1. Extractors generate up to `rate` energy and `rate` raw output items.
 *       2. Directed edges transfer up to `edge_rate` energy (Smelters retain energy)
 *          and compatible items `src -> dst` in edge order.
 *       3. Smelters consume 1 input item + 1 energy per `SMELT_WORK` (10) progress
 *          to emit 1 refined output item.
 *   - Exact warmup (200 ticks, no reset before measurement) and checksum formula
 *     (`total_transferred ^ total_energy ^ total_items`) from `marrow bench`.
 *
 * Two modes are timed and verified for bit-exact parity:
 *   - `hashmap_blockentity`: `HashMap<Long, BlockEntity>` keyed by packed
 *     `BlockPos.asLong(x, y, z)` (matching `LevelChunk.blockEntities`), iterating
 *     `world.values()` for generation/smelting and performing `world.get(dstPos)`
 *     on every directed transfer edge.
 *   - `direct_ref_oop`: best-case OOP comparator using contiguous `BlockEntity[]`
 *     iteration and cached direct neighbor `BlockEntity[]` references (zero
 *     `HashMap.get` and zero `Long` boxing).
 *
 * Run directly (Java 21/25):
 *   java.exe tests/bench/JavaBlockEntityBench.java [--nodes 10000] [--edges 7500] [--warmup 200] [--ticks 1000] [--seed 0] [--out path]
 *
 * Non-standard parameters require an explicit --out path distinct from
 * tests/bench/receipts/java_blockentity_10k.json and emit receipt_type
 * "java_blockentity_custom".
 */
public final class JavaBlockEntityBench {

    static final int KIND_EXTRACTOR = 0;
    static final int KIND_SMELTER = 1;
    static final int KIND_CONDUIT = 2;
    static final int KIND_TANK = 3;

    static final int DEFAULT_RAW_ITEM = 1;
    static final int DEFAULT_REFINED_ITEM = 2;
    static final int SMELT_WORK = 10;

    static final int CAP_EXTRACTOR = 10_000;
    static final int CAP_SMELTER = 4_000;
    static final int CAP_CONDUIT = 2_000;
    static final int CAP_TANK = 65_000;
    static final int MAX_ITEM_QTY = 65_535;

    static final int DEMO_EDGE_RATE = 16;

    static final int STANDARD_NODES = 10_000;
    static final int STANDARD_EDGES = 7_500;
    static final int STANDARD_WARMUP = 200;
    static final int STANDARD_TICKS = 1_000;
    static final long STANDARD_SEED = 0L;
    static final Path DEFAULT_STANDARD_OUT = Path.of("tests", "bench", "receipts", "java_blockentity_10k.json");
    static final String RECEIPT_TYPE_STANDARD = "java_blockentity_10k";
    static final String RECEIPT_TYPE_CUSTOM = "java_blockentity_custom";

    // Exact Minecraft BlockPos.asLong(x, y, z) bit packing
    static long packBlockPos(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38)
                | (((long) z & 0x3FFFFFFL) << 12)
                | ((long) y & 0xFFFL);
    }

    // Exact edge count produced by build_bench_resource_graph(nodeCount)
    static int demoFactoryEdgeCount(int nodeCount) {
        if (nodeCount <= 1) return 0;
        int fullLanes = nodeCount / 4;
        int rem = nodeCount % 4;
        return fullLanes * 3 + Math.max(0, rem - 1);
    }

    static long transferEdge(BlockEntity src, BlockEntity dst, int er) {
        final int dc = dst.cap;

        // Energy transfer (Smelters retain energy for processing).
        final int se = src.energy;
        final int de = dst.energy;
        final int dspaceE = dc > de ? dc - de : 0;
        final int allowE = src.kind == KIND_SMELTER ? 0 : 1;
        final int moveE = Math.min(Math.min(se, er), dspaceE) * allowE;
        src.energy = se - moveE;
        dst.energy = de + moveE;

        // Item transfer.
        final int sq = src.outQty;
        final int sItem = src.outItem;
        final int dicap = Math.min(dc, MAX_ITEM_QTY);
        int moveI = 0;
        if (sq > 0) {
            if (dst.kind == KIND_SMELTER) {
                final int dItem = dst.inItem;
                if (dItem == 0 || dItem == sItem) {
                    final int dq = dst.inQty;
                    final int dspaceI = dicap > dq ? dicap - dq : 0;
                    moveI = Math.min(Math.min(sq, er), dspaceI);
                    src.outQty = sq - moveI;
                    dst.inQty = dq + moveI;
                }
            } else {
                final int dq = dst.outQty;
                final int dItem = dst.outItem;
                if (dq == 0 || dItem == 0 || dItem == sItem) {
                    final int dspaceI = dicap > dq ? dicap - dq : 0;
                    moveI = Math.min(Math.min(sq, er), dspaceI);
                    if (moveI > 0) {
                        src.outQty = sq - moveI;
                        dst.outQty = dq + moveI;
                        if (dq == 0 && sItem != 0) {
                            dst.outItem = sItem;
                        }
                    }
                }
            }
        }
        return (long) moveE + (long) moveI;
    }

    static abstract class BlockEntity {
        final int id;
        final int kind;
        final int x, y, z;
        final long packedPos;
        final int cap;
        final int rate;
        final int initInItem;
        final int initOutItem;

        int energy;
        int progress;
        int inItem;
        int inQty;
        int outItem;
        int outQty;

        long[] edgeDstPos = new long[0];
        short[] edgeRate = new short[0];
        BlockEntity[] edgeDstRef = new BlockEntity[0];

        BlockEntity(int id, int kind, int x, int y, int z, int cap, int rate, int inItem, int outItem) {
            this.id = id;
            this.kind = kind;
            this.x = x;
            this.y = y;
            this.z = z;
            this.packedPos = packBlockPos(x, y, z);
            this.cap = cap;
            this.rate = rate;
            this.initInItem = inItem;
            this.initOutItem = outItem;
            this.inItem = inItem;
            this.outItem = outItem;
        }

        void reset() {
            this.energy = 0;
            this.progress = 0;
            this.inItem = this.initInItem;
            this.inQty = 0;
            this.outItem = this.initOutItem;
            this.outQty = 0;
        }

        void phaseGenerate() {}

        void phaseProcess() {}

        final long pushEdgesHashMap(HashMap<Long, BlockEntity> world) {
            long moved = 0L;
            final long[] dsts = this.edgeDstPos;
            final short[] rates = this.edgeRate;
            for (int i = 0; i < dsts.length; i++) {
                BlockEntity dst = world.get(dsts[i]); // LevelChunk.getBlockEntity(pos)
                if (dst != null && dst != this) {
                    moved += transferEdge(this, dst, rates[i] & 0xFFFF);
                }
            }
            return moved;
        }

        final long pushEdgesDirect() {
            long moved = 0L;
            final BlockEntity[] dsts = this.edgeDstRef;
            final short[] rates = this.edgeRate;
            for (int i = 0; i < dsts.length; i++) {
                BlockEntity dst = dsts[i];
                if (dst != null && dst != this) {
                    moved += transferEdge(this, dst, rates[i] & 0xFFFF);
                }
            }
            return moved;
        }
    }

    static final class Extractor extends BlockEntity {
        Extractor(int id, int x, int y, int z, int rate) {
            super(id, KIND_EXTRACTOR, x, y, z, CAP_EXTRACTOR, rate, 0, DEFAULT_RAW_ITEM);
        }

        @Override
        void phaseGenerate() {
            int spaceE = cap > energy ? cap - energy : 0;
            energy += Math.min(rate, spaceE);

            int icap = Math.min(cap, MAX_ITEM_QTY);
            int spaceI = icap > outQty ? icap - outQty : 0;
            outQty += Math.min(rate, spaceI);
        }
    }

    static final class Conduit extends BlockEntity {
        Conduit(int id, int x, int y, int z, int rate) {
            super(id, KIND_CONDUIT, x, y, z, CAP_CONDUIT, rate, 0, 0);
        }
    }

    static final class Smelter extends BlockEntity {
        Smelter(int id, int x, int y, int z, int rate) {
            super(id, KIND_SMELTER, x, y, z, CAP_SMELTER, rate, DEFAULT_RAW_ITEM, DEFAULT_REFINED_ITEM);
        }

        @Override
        void phaseProcess() {
            int icap = Math.min(cap, MAX_ITEM_QTY);
            int spaceO = icap > outQty ? icap - outQty : 0;
            int maxOps = Math.min(Math.min(inQty, energy), spaceO);
            if (maxOps > 0) {
                int nextP = progress + rate;
                int ready = nextP / SMELT_WORK;
                int did = Math.min(ready, maxOps);
                int rem = nextP - did * SMELT_WORK;
                inQty -= did;
                energy -= did;
                outQty += did;
                progress = Math.min(rem, SMELT_WORK - 1);
            }
        }
    }

    static final class Tank extends BlockEntity {
        Tank(int id, int x, int y, int z, int rate) {
            super(id, KIND_TANK, x, y, z, CAP_TANK, rate, 0, 0);
        }
    }

    static final class RunStats {
        final String mode;
        final double avgUs;
        final double p50Us;
        final double p95Us;
        final double p99Us;
        final double minUs;
        final double maxUs;
        final double totalMs;
        final double nodesPerSec;
        final double edgesPerSec;
        final long bytesAllocated;
        final double bytesAllocatedPerTick;
        final long gcCountDelta;
        final long gcTimeMsDelta;
        final long totalTransferred;
        final long checksum;

        RunStats(String mode, long[] tickNs, int nodes, int edges, long bytesAlloc,
                 long gcCount, long gcTimeMs, long totalTransferred, long checksum) {
            this.mode = mode;
            long sumNs = 0L;
            for (long ns : tickNs) sumNs += ns;
            long[] sorted = tickNs.clone();
            Arrays.sort(sorted);
            int n = sorted.length;
            this.avgUs = (sumNs / (double) n) / 1000.0;
            this.p50Us = sorted[(int) (0.50 * (n - 1))] / 1000.0;
            this.p95Us = sorted[(int) (0.95 * (n - 1))] / 1000.0;
            this.p99Us = sorted[(int) (0.99 * (n - 1))] / 1000.0;
            this.minUs = sorted[0] / 1000.0;
            this.maxUs = sorted[n - 1] / 1000.0;
            this.totalMs = sumNs / 1_000_000.0;
            this.nodesPerSec = this.avgUs > 0.0 ? nodes / (this.avgUs * 1e-6) : 0.0;
            this.edgesPerSec = this.avgUs > 0.0 ? edges / (this.avgUs * 1e-6) : 0.0;
            this.bytesAllocated = bytesAlloc;
            this.bytesAllocatedPerTick = bytesAlloc >= 0 ? (bytesAlloc / (double) n) : -1.0;
            this.gcCountDelta = gcCount;
            this.gcTimeMsDelta = gcTimeMs;
            this.totalTransferred = totalTransferred;
            this.checksum = checksum;
        }
    }

    static long getThreadAllocatedBytes() {
        ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        if (bean instanceof com.sun.management.ThreadMXBean sunBean) {
            if (!sunBean.isThreadAllocatedMemoryEnabled()) {
                try { sunBean.setThreadAllocatedMemoryEnabled(true); } catch (Exception ignored) {}
            }
            if (sunBean.isThreadAllocatedMemoryEnabled()) {
                return sunBean.getCurrentThreadAllocatedBytes();
            }
        }
        return -1L;
    }

    static long[] snapshotGc() {
        long count = 0L;
        long timeMs = 0L;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            long c = gc.getCollectionCount();
            long t = gc.getCollectionTime();
            if (c >= 0) count += c;
            if (t >= 0) timeMs += t;
        }
        return new long[]{count, timeMs};
    }

    static long stepOneTick(boolean useHashMap, HashMap<Long, BlockEntity> world, BlockEntity[] all) {
        if (useHashMap) {
            for (BlockEntity be : world.values()) be.phaseGenerate();
            long transferred = 0L;
            for (BlockEntity src : all) transferred += src.pushEdgesHashMap(world);
            for (BlockEntity be : world.values()) be.phaseProcess();
            return transferred;
        } else {
            for (BlockEntity be : all) be.phaseGenerate();
            long transferred = 0L;
            for (BlockEntity src : all) transferred += src.pushEdgesDirect();
            for (BlockEntity be : all) be.phaseProcess();
            return transferred;
        }
    }

    static RunStats runMode(String mode, boolean useHashMap, HashMap<Long, BlockEntity> world,
                            BlockEntity[] all, int edgeCount, int warmup, int ticks) {
        for (BlockEntity be : all) be.reset();

        // Warmup runs directly into the measured state (matches `marrow bench`, no reset).
        long warmSink = 0L;
        for (int t = 0; t < warmup; t++) {
            warmSink += stepOneTick(useHashMap, world, all);
        }
        if (warmSink == Long.MIN_VALUE) System.out.println("never");

        long[] tickNs = new long[ticks];
        long[] gcBefore = snapshotGc();
        long allocBefore = getThreadAllocatedBytes();
        long totalTransferred = 0L;

        for (int t = 0; t < ticks; t++) {
            long t0 = System.nanoTime();
            totalTransferred += stepOneTick(useHashMap, world, all);
            tickNs[t] = System.nanoTime() - t0;
        }

        long allocAfter = getThreadAllocatedBytes();
        long[] gcAfter = snapshotGc();
        long bytesAlloc = (allocBefore >= 0 && allocAfter >= 0) ? (allocAfter - allocBefore) : -1L;

        long totalEnergy = 0L;
        long totalItems = 0L;
        for (BlockEntity be : all) {
            totalEnergy += be.energy;
            totalItems += (long) be.inQty + (long) be.outQty;
        }
        long checksum = totalTransferred ^ totalEnergy ^ totalItems;

        return new RunStats(mode, tickNs, all.length, edgeCount, bytesAlloc,
                gcAfter[0] - gcBefore[0], gcAfter[1] - gcBefore[1], totalTransferred, checksum);
    }

    static String fmt(double v, int digits) {
        return String.format(Locale.ROOT, "%." + digits + "f", v);
    }

    static String esc(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder(s.length() + 2);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    static String requireArg(String[] args, int valueIndex, String flag) {
        if (valueIndex >= args.length) {
            throw new IllegalArgumentException("Missing value for " + flag);
        }
        return args[valueIndex];
    }

    static int parseIntArg(String raw, String flag) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for " + flag + ": " + raw, e);
        }
    }

    static long parseLongArg(String raw, String flag) {
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for " + flag + ": " + raw, e);
        }
    }

    static void printUsage() {
        System.out.println(
                "Usage: java tests/bench/JavaBlockEntityBench.java "
                        + "[--nodes 10000] [--edges 7500] [--warmup 200] [--ticks 1000] [--seed 0] [--out path]");
        System.out.println(
                "Note: custom parameters require --out distinct from " + DEFAULT_STANDARD_OUT + ".");
    }

    private static boolean isSamePath(Path a, Path b) {
        Path absA = a.toAbsolutePath().normalize();
        Path absB = b.toAbsolutePath().normalize();
        if (absA.equals(absB)) return true;
        if (Files.exists(absA) && Files.exists(absB)) {
            try {
                return Files.isSameFile(absA, absB);
            } catch (IOException ignored) {
                return false;
            }
        }
        return false;
    }

    private static final int MAX_SYMLINK_DEPTH = 40;

    private static Path canonicalRoot(Path root) {
        if (root == null) return Path.of("");
        try {
            return root.toRealPath();
        } catch (IOException ignored) {
            return root;
        }
    }

    // Resolve components left-to-right so symlinks expand before collapsing `..`,
    // matching OS path traversal for both existing and dangling destinations.
    private static Path resolveDestination(Path path) {
        Path abs = path.toAbsolutePath();
        Path resolved = canonicalRoot(abs.getRoot());
        ArrayDeque<Path> pending = new ArrayDeque<>();
        for (Path part : abs) {
            pending.addLast(part);
        }
        int symlinkDepth = 0;
        boolean missingTail = false;
        while (!pending.isEmpty()) {
            Path part = pending.removeFirst();
            String name = part.toString();
            if (name.isEmpty() || ".".equals(name)) {
                continue;
            }
            if ("..".equals(name)) {
                Path parent = resolved.getParent();
                if (parent != null) {
                    resolved = parent;
                    if (missingTail) {
                        missingTail = !Files.exists(resolved, LinkOption.NOFOLLOW_LINKS);
                    }
                }
                continue;
            }
            Path candidate = resolved.resolve(part);
            if (!missingTail) {
                if (Files.isSymbolicLink(candidate)) {
                    if (symlinkDepth >= MAX_SYMLINK_DEPTH) {
                        missingTail = true;
                        resolved = candidate;
                        continue;
                    }
                    symlinkDepth++;
                    try {
                        Path target = Files.readSymbolicLink(candidate);
                        if (target.isAbsolute()) {
                            resolved = canonicalRoot(target.getRoot());
                        }
                        for (int i = target.getNameCount() - 1; i >= 0; i--) {
                            pending.addFirst(target.getName(i));
                        }
                        continue;
                    } catch (IOException ignored) {
                        if (Files.exists(candidate)) {
                            try {
                                resolved = candidate.toRealPath();
                                continue;
                            } catch (IOException ignoredReal) {
                                // Fall through to lexical append.
                            }
                        }
                        missingTail = true;
                        resolved = candidate;
                        continue;
                    }
                }
                if (Files.exists(candidate)) {
                    try {
                        resolved = candidate.toRealPath();
                        continue;
                    } catch (IOException ignored) {
                        // Fall through to lexical append.
                    }
                } else {
                    missingTail = true;
                }
            }
            resolved = candidate;
        }
        return resolved.normalize();
    }

    private static boolean matchesReservedCandidate(Path outPath, Path resolvedOut, Path candidate) {
        Path resolvedCandidate = resolveDestination(candidate);
        return isSamePath(outPath, candidate)
                || isSamePath(resolvedOut, candidate)
                || isSamePath(outPath, resolvedCandidate)
                || isSamePath(resolvedOut, resolvedCandidate);
    }

    private static boolean matchesReservedInAncestors(Path outPath, Path resolvedOut, Path startDir) {
        for (Path dir = startDir; dir != null; dir = dir.getParent()) {
            if (matchesReservedCandidate(outPath, resolvedOut, dir.resolve(DEFAULT_STANDARD_OUT))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isReservedStandardOut(Path outPath) {
        Path abs = outPath.toAbsolutePath().normalize();
        Path resolved = resolveDestination(outPath);
        if (abs.endsWith(DEFAULT_STANDARD_OUT) || resolved.endsWith(DEFAULT_STANDARD_OUT)) {
            return true;
        }
        if (matchesReservedCandidate(outPath, resolved, DEFAULT_STANDARD_OUT)) {
            return true;
        }
        Path cwd = Path.of("").toAbsolutePath().normalize();
        if (matchesReservedInAncestors(outPath, resolved, cwd.getParent())) {
            return true;
        }
        Path realCwd = resolveDestination(Path.of(""));
        if (!realCwd.equals(cwd) && matchesReservedInAncestors(outPath, resolved, realCwd)) {
            return true;
        }
        Path absParent = abs.getParent();
        if (absParent != null
                && !absParent.equals(cwd)
                && !absParent.equals(realCwd)
                && matchesReservedInAncestors(outPath, resolved, absParent)) {
            return true;
        }
        Path resolvedParent = resolved.getParent();
        return resolvedParent != null
                && !resolvedParent.equals(cwd)
                && !resolvedParent.equals(realCwd)
                && !resolvedParent.equals(absParent)
                && matchesReservedInAncestors(outPath, resolved, resolvedParent);
    }

    static String statsToJson(RunStats s, String indent) {
        String in2 = indent + "  ";
        return "{\n"
                + in2 + "\"avg_us_per_tick\": " + fmt(s.avgUs, 2) + ",\n"
                + in2 + "\"p50_us\": " + fmt(s.p50Us, 2) + ",\n"
                + in2 + "\"p95_us\": " + fmt(s.p95Us, 2) + ",\n"
                + in2 + "\"p99_us\": " + fmt(s.p99Us, 2) + ",\n"
                + in2 + "\"min_us\": " + fmt(s.minUs, 2) + ",\n"
                + in2 + "\"max_us\": " + fmt(s.maxUs, 2) + ",\n"
                + in2 + "\"total_ms\": " + fmt(s.totalMs, 2) + ",\n"
                + in2 + "\"nodes_per_sec\": " + Math.round(s.nodesPerSec) + ",\n"
                + in2 + "\"edges_per_sec\": " + Math.round(s.edgesPerSec) + ",\n"
                + in2 + "\"bytes_allocated\": " + (s.bytesAllocated >= 0 ? s.bytesAllocated : "null") + ",\n"
                + in2 + "\"bytes_allocated_per_tick\": " + (s.bytesAllocated >= 0 ? fmt(s.bytesAllocatedPerTick, 1) : "null") + ",\n"
                + in2 + "\"gc_count_delta\": " + s.gcCountDelta + ",\n"
                + in2 + "\"gc_time_ms_delta\": " + s.gcTimeMsDelta + ",\n"
                + in2 + "\"total_transferred\": " + Long.toUnsignedString(s.totalTransferred) + ",\n"
                + in2 + "\"checksum\": \"" + Long.toUnsignedString(s.checksum) + "\"\n"
                + indent + "}";
    }

    public static void main(String[] args) {
        try {
            run(args);
        } catch (IllegalArgumentException e) {
            System.err.println("[JavaBlockEntityBench] ERROR: " + e.getMessage());
            System.exit(2);
        } catch (IOException | IllegalStateException e) {
            System.err.println("[JavaBlockEntityBench] ERROR: " + e.getMessage());
            System.exit(1);
        }
    }

    static void run(String[] args) throws IOException {
        int nodeCount = STANDARD_NODES;
        boolean hasRequestedEdges = false;
        int requestedEdges = 0;
        int warmupTicks = STANDARD_WARMUP;
        int measuredTicks = STANDARD_TICKS;
        long seed = STANDARD_SEED;
        Path outPath = null;

        for (int i = 0; i < args.length; i++) {
            String flag = args[i];
            switch (flag) {
                case "-h", "--help" -> {
                    printUsage();
                    return;
                }
                case "--nodes" -> nodeCount = parseIntArg(requireArg(args, ++i, flag), flag);
                case "--edges" -> {
                    hasRequestedEdges = true;
                    requestedEdges = parseIntArg(requireArg(args, ++i, flag), flag);
                }
                case "--warmup" -> warmupTicks = parseIntArg(requireArg(args, ++i, flag), flag);
                case "--ticks" -> measuredTicks = parseIntArg(requireArg(args, ++i, flag), flag);
                case "--seed" -> seed = parseLongArg(requireArg(args, ++i, flag), flag);
                case "--out" -> {
                    String rawOut = requireArg(args, ++i, flag);
                    if (rawOut.isBlank()) throw new IllegalArgumentException("--out must not be blank");
                    outPath = Path.of(rawOut);
                }
                default -> throw new IllegalArgumentException("Unknown argument: " + flag);
            }
        }
        if (nodeCount < 1) throw new IllegalArgumentException("--nodes must be >= 1");
        if (warmupTicks < 0) throw new IllegalArgumentException("--warmup must be >= 0");
        if (measuredTicks < 1) throw new IllegalArgumentException("--ticks must be >= 1");

        int expectedEdges = demoFactoryEdgeCount(nodeCount);
        if (hasRequestedEdges && requestedEdges != expectedEdges) {
            throw new IllegalArgumentException(
                    "Requested --edges " + requestedEdges + " does not match build_bench_resource_graph("
                            + nodeCount + ") which produces exactly " + expectedEdges + " directed edges");
        }

        boolean isStandardRun = nodeCount == STANDARD_NODES
                && expectedEdges == STANDARD_EDGES
                && warmupTicks == STANDARD_WARMUP
                && measuredTicks == STANDARD_TICKS
                && seed == STANDARD_SEED;
        if (isStandardRun) {
            if (outPath == null) outPath = DEFAULT_STANDARD_OUT;
        } else {
            if (outPath == null) {
                throw new IllegalArgumentException(
                        "Custom run parameters require --out (default " + DEFAULT_STANDARD_OUT
                                + " is reserved for the standard 10,000-node baseline)");
            }
            if (isReservedStandardOut(outPath)) {
                throw new IllegalArgumentException(
                        "Refusing to overwrite reserved standard baseline " + DEFAULT_STANDARD_OUT
                                + " with a custom run; pass a different --out path");
            }
        }
        String receiptType = isStandardRun ? RECEIPT_TYPE_STANDARD : RECEIPT_TYPE_CUSTOM;

        HashMap<Long, BlockEntity> world = HashMap.newHashMap(nodeCount);
        BlockEntity[] all = new BlockEntity[nodeCount];
        int nExtractor = 0;
        int nConduit = 0;
        int nSmelter = 0;
        int nTank = 0;

        // Exact build_bench_resource_graph(nodeCount) coordinates, kinds, capacities, and rates.
        for (int i = 0; i < nodeCount; i++) {
            int lane = i / 4;
            int stage = i % 4;
            int gx = (lane % 64) * 5 + stage;
            int gz = (lane / 64) * 2;
            int gy = 64;

            BlockEntity be;
            if (stage == 0) {
                be = new Extractor(i, gx, gy, gz, 8);
                nExtractor++;
            } else if (stage == 1) {
                be = new Conduit(i, gx, gy, gz, 16);
                nConduit++;
            } else if (stage == 2) {
                be = new Smelter(i, gx, gy, gz, 20);
                nSmelter++;
            } else {
                be = new Tank(i, gx, gy, gz, 16);
                nTank++;
            }
            all[i] = be;
            BlockEntity prev = world.put(be.packedPos, be);
            if (prev != null) {
                throw new IllegalStateException("Duplicate packed BlockPos at node " + i + " (" + gx + "," + gy + "," + gz + ")");
            }
        }

        // Exact build_bench_resource_graph(nodeCount) edges: j -> j + 1 for stage < 3, rate = 16.
        int edgeCount = 0;
        for (int j = 0; j < nodeCount; j++) {
            int stage = j % 4;
            if (stage < 3 && j + 1 < nodeCount) {
                BlockEntity src = all[j];
                BlockEntity dst = all[j + 1];
                src.edgeDstPos = new long[]{dst.packedPos};
                src.edgeDstRef = new BlockEntity[]{dst};
                src.edgeRate = new short[]{(short) DEMO_EDGE_RATE};
                edgeCount++;
            }
        }

        if (all.length != nodeCount || world.size() != nodeCount) {
            throw new IllegalStateException("Node count mismatch: expected " + nodeCount
                    + ", got array=" + all.length + " world=" + world.size());
        }
        if (edgeCount != expectedEdges) {
            throw new IllegalStateException("Edge count mismatch: expected " + expectedEdges + ", got " + edgeCount);
        }

        System.gc();
        RunStats hm = runMode("hashmap_blockentity", true, world, all, edgeCount, warmupTicks, measuredTicks);
        System.gc();
        RunStats dr = runMode("direct_ref_oop", false, world, all, edgeCount, warmupTicks, measuredTicks);

        boolean parityOk = hm.checksum == dr.checksum && hm.totalTransferred == dr.totalTransferred;
        if (!parityOk) {
            throw new IllegalStateException("Checksum mismatch between hashmap ("
                    + Long.toUnsignedString(hm.checksum) + ", transferred=" + Long.toUnsignedString(hm.totalTransferred)
                    + ") and direct_ref ("
                    + Long.toUnsignedString(dr.checksum) + ", transferred=" + Long.toUnsignedString(dr.totalTransferred) + ")");
        }

        String json = "{\n"
                + "  \"schema_version\": \"marrow.receipt/1\",\n"
                + "  \"receipt_type\": \"" + receiptType + "\",\n"
                + "  \"generated_at\": " + esc(Instant.now().toString()) + ",\n"
                + "  \"generator\": \"tests/bench/JavaBlockEntityBench.java\",\n"
                + "  \"host\": {\n"
                + "    \"os_name\": " + esc(System.getProperty("os.name")) + ",\n"
                + "    \"os_arch\": " + esc(System.getProperty("os.arch")) + ",\n"
                + "    \"available_processors\": " + Runtime.getRuntime().availableProcessors() + ",\n"
                + "    \"java_version\": " + esc(System.getProperty("java.version")) + ",\n"
                + "    \"java_vm_name\": " + esc(System.getProperty("java.vm.name")) + ",\n"
                + "    \"java_vendor\": " + esc(System.getProperty("java.vendor")) + "\n"
                + "  },\n"
                + "  \"config\": {\n"
                + "    \"topology\": \"demo_factory\",\n"
                + "    \"topology_source\": \"cli/cmd_bench_audit.blood::BenchResourceGraph\",\n"
                + "    \"node_count\": " + nodeCount + ",\n"
                + "    \"edge_count\": " + edgeCount + ",\n"
                + "    \"breakdown\": { \"extractor\": " + nExtractor + ", \"conduit\": " + nConduit
                + ", \"smelter\": " + nSmelter + ", \"tank\": " + nTank + " },\n"
                + "    \"warmup_ticks\": " + warmupTicks + ",\n"
                + "    \"measured_ticks\": " + measuredTicks + ",\n"
                + "    \"seed\": " + seed + ",\n"
                + "    \"deterministic_no_prng\": true,\n"
                + "    \"reset_after_warmup\": false,\n"
                + "    \"storage\": \"HashMap<Long, BlockEntity> keyed by packed BlockPos.asLong(x,y,z)\",\n"
                + "    \"checksum_parity_verified\": " + parityOk + "\n"
                + "  },\n"
                + "  \"notes\": [\n"
                + "    \"Topology, coordinates, capacities, rates, edge order, 3-phase tick semantics, warmup behavior (no reset), and checksum formula match cli/cmd_bench_audit.blood BenchResourceGraph (build_bench_resource_graph / bench_graph_step) and marrow bench identically.\",\n"
                + "    \"build_bench_resource_graph is strictly deterministic without a PRNG; --seed defaults to 0 for schema parity.\",\n"
                + "    \"Primary mode (hashmap_blockentity) models standard Minecraft/Forge/Fabric LevelChunk.blockEntities ticking with packed BlockPos HashMap neighbor lookups.\",\n"
                + "    \"Secondary mode (direct_ref_oop) caches direct BlockEntity[] neighbor references (zero HashMap.get or Long boxing) over contiguous node order and verifies identical checksum.\",\n"
                + "    \"Top-level avg_us_per_tick, p95_us, bytes_allocated, and nodes_per_sec mirror hashmap_blockentity.\"\n"
                + "  ],\n"
                + "  \"avg_us_per_tick\": " + fmt(hm.avgUs, 2) + ",\n"
                + "  \"p95_us\": " + fmt(hm.p95Us, 2) + ",\n"
                + "  \"bytes_allocated\": " + (hm.bytesAllocated >= 0 ? hm.bytesAllocated : "null") + ",\n"
                + "  \"nodes_per_sec\": " + Math.round(hm.nodesPerSec) + ",\n"
                + "  \"modes\": {\n"
                + "    \"hashmap_blockentity\": " + statsToJson(hm, "    ") + ",\n"
                + "    \"direct_ref_oop\": " + statsToJson(dr, "    ") + "\n"
                + "  }\n"
                + "}\n";

        if (outPath.getParent() != null) Files.createDirectories(outPath.getParent());
        Files.writeString(outPath, json, StandardCharsets.UTF_8);

        System.out.printf(Locale.ROOT,
                "[JavaBlockEntityBench] nodes=%d edges=%d warmup=%d ticks=%d transferred=%s checksum=%s parity=%s%n",
                nodeCount, edgeCount, warmupTicks, measuredTicks,
                Long.toUnsignedString(hm.totalTransferred), Long.toUnsignedString(hm.checksum), parityOk);
        System.out.printf(Locale.ROOT,
                "  hashmap_blockentity: avg=%s us/tick  p50=%s us  p95=%s us  p99=%s us  alloc=%d B (%.1f B/tick)  gc=%d (%d ms)  %d nodes/s%n",
                fmt(hm.avgUs, 2), fmt(hm.p50Us, 2), fmt(hm.p95Us, 2), fmt(hm.p99Us, 2),
                hm.bytesAllocated, hm.bytesAllocatedPerTick, hm.gcCountDelta, hm.gcTimeMsDelta, Math.round(hm.nodesPerSec));
        System.out.printf(Locale.ROOT,
                "  direct_ref_oop:      avg=%s us/tick  p50=%s us  p95=%s us  p99=%s us  alloc=%d B (%.1f B/tick)  gc=%d (%d ms)  %d nodes/s%n",
                fmt(dr.avgUs, 2), fmt(dr.p50Us, 2), fmt(dr.p95Us, 2), fmt(dr.p99Us, 2),
                dr.bytesAllocated, dr.bytesAllocatedPerTick, dr.gcCountDelta, dr.gcTimeMsDelta, Math.round(dr.nodesPerSec));
        System.out.println("  wrote " + outPath);
    }
}