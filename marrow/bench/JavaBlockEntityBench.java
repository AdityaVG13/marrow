import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/**
 * Honest, apples-to-apples Java BlockEntity baseline simulating 10,000 interconnected
 * Extractor / Smelter / Conduit / Tank nodes stored in a HashMap<Long, BlockEntity>
 * keyed by Minecraft's exact packed BlockPos.asLong(x, y, z) — matching LevelChunk.blockEntities.
 *
 * Also runs a best-case OOP comparator (`direct_ref_oop`) with cached neighbor BlockEntity[]
 * references (eliminating HashMap.get and Long boxing) over the exact same iteration order,
 * asserting bit-exact checksum parity between both modes.
 *
 * Run directly (Java 21/25):
 *   java.exe marrow/bench/JavaBlockEntityBench.java [--nodes 10000] [--warmup 200] [--ticks 1000] [--out path]
 */
public final class JavaBlockEntityBench {

    static final int KIND_EXTRACTOR = 0;
    static final int KIND_CONDUIT = 1;
    static final int KIND_SMELTER = 2;
    static final int KIND_TANK = 3;

    // Exact Minecraft BlockPos.asLong(x, y, z) bit packing
    static long packBlockPos(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38)
                | (((long) z & 0x3FFFFFFL) << 12)
                | ((long) y & 0xFFFL);
    }

    static abstract class BlockEntity {
        final int id;
        final int x, y, z;
        final long packedPos;
        final int cap;
        final int rate;

        int energy;
        int progress;
        int inItem;
        int inQty;
        int outItem;
        int outQty;

        long[] edgeDstPos = new long[0];
        short[] edgeRate = new short[0];
        BlockEntity[] edgeDstRef = new BlockEntity[0];

        BlockEntity(int id, int x, int y, int z, int cap, int rate) {
            this.id = id;
            this.x = x;
            this.y = y;
            this.z = z;
            this.packedPos = packBlockPos(x, y, z);
            this.cap = cap;
            this.rate = rate;
            this.inItem = 1;
            this.outItem = 2;
        }

        void reset() {
            this.energy = 0;
            this.progress = 0;
            this.inQty = 0;
            this.outQty = 0;
        }

        abstract long tickHashMap(HashMap<Long, BlockEntity> world);

        abstract long tickDirect();

        final long pushAlongEdgesHashMap(HashMap<Long, BlockEntity> world, boolean moveItems) {
            long moved = 0L;
            final long[] dsts = this.edgeDstPos;
            final short[] rates = this.edgeRate;
            for (int i = 0; i < dsts.length; i++) {
                BlockEntity dst = world.get(dsts[i]); // Realistic LevelChunk.getBlockEntity(pos)
                if (dst == null) continue;
                int maxE = rates[i] & 0xFFFF;
                int roomE = dst.cap - dst.energy;
                if (roomE > 0 && this.energy > 0) {
                    int send = Math.min(this.energy, Math.min(maxE, roomE));
                    this.energy -= send;
                    dst.energy += send;
                    moved += send;
                }
                if (moveItems && this.outQty > 0 && dst.inQty < 256) {
                    int sendI = Math.min(this.outQty, Math.min(4, 256 - dst.inQty));
                    this.outQty -= sendI;
                    dst.inQty += sendI;
                    moved += sendI * 16L;
                }
            }
            return moved;
        }

        final long pushAlongEdgesDirect(boolean moveItems) {
            long moved = 0L;
            final BlockEntity[] dsts = this.edgeDstRef;
            final short[] rates = this.edgeRate;
            for (int i = 0; i < dsts.length; i++) {
                BlockEntity dst = dsts[i];
                if (dst == null) continue;
                int maxE = rates[i] & 0xFFFF;
                int roomE = dst.cap - dst.energy;
                if (roomE > 0 && this.energy > 0) {
                    int send = Math.min(this.energy, Math.min(maxE, roomE));
                    this.energy -= send;
                    dst.energy += send;
                    moved += send;
                }
                if (moveItems && this.outQty > 0 && dst.inQty < 256) {
                    int sendI = Math.min(this.outQty, Math.min(4, 256 - dst.inQty));
                    this.outQty -= sendI;
                    dst.inQty += sendI;
                    moved += sendI * 16L;
                }
            }
            return moved;
        }
    }

    static final class Extractor extends BlockEntity {
        Extractor(int id, int x, int y, int z, int rate) {
            super(id, x, y, z, 4096, rate);
        }

        @Override
        long tickHashMap(HashMap<Long, BlockEntity> world) {
            int gen = Math.min(rate, cap - energy);
            energy += gen;
            progress++;
            if (progress >= 4) {
                progress = 0;
                if (outQty < 64) outQty++;
            }
            return gen + pushAlongEdgesHashMap(world, true);
        }

        @Override
        long tickDirect() {
            int gen = Math.min(rate, cap - energy);
            energy += gen;
            progress++;
            if (progress >= 4) {
                progress = 0;
                if (outQty < 64) outQty++;
            }
            return gen + pushAlongEdgesDirect(true);
        }
    }

    static final class Conduit extends BlockEntity {
        Conduit(int id, int x, int y, int z, int rate) {
            super(id, x, y, z, 2048, rate);
        }

        @Override
        long tickHashMap(HashMap<Long, BlockEntity> world) {
            // Forward incoming buffer through outQty to downstream consumers
            if (inQty > 0 && outQty < 64) {
                int shift = Math.min(inQty, 64 - outQty);
                inQty -= shift;
                outQty += shift;
            }
            return pushAlongEdgesHashMap(world, true);
        }

        @Override
        long tickDirect() {
            if (inQty > 0 && outQty < 64) {
                int shift = Math.min(inQty, 64 - outQty);
                inQty -= shift;
                outQty += shift;
            }
            return pushAlongEdgesDirect(true);
        }
    }

    static final class Smelter extends BlockEntity {
        Smelter(int id, int x, int y, int z, int rate) {
            super(id, x, y, z, 8192, rate);
        }

        @Override
        long tickHashMap(HashMap<Long, BlockEntity> world) {
            long work = 0L;
            if (energy >= rate && inQty > 0 && outQty < 64) {
                energy -= rate;
                progress++;
                work += rate;
                if (progress >= 2) {
                    progress = 0;
                    inQty--;
                    outQty++;
                    work += 32L;
                }
            }
            return work + pushAlongEdgesHashMap(world, true);
        }

        @Override
        long tickDirect() {
            long work = 0L;
            if (energy >= rate && inQty > 0 && outQty < 64) {
                energy -= rate;
                progress++;
                work += rate;
                if (progress >= 2) {
                    progress = 0;
                    inQty--;
                    outQty++;
                    work += 32L;
                }
            }
            return work + pushAlongEdgesDirect(true);
        }
    }

    static final class Tank extends BlockEntity {
        Tank(int id, int x, int y, int z, int rate) {
            super(id, x, y, z, 65536, rate);
        }

        @Override
        long tickHashMap(HashMap<Long, BlockEntity> world) {
            long drained = 0L;
            // Steady-state sink drain so tanks never stall the factory into a no-op
            if (energy > cap / 2) {
                int d = Math.min(rate * 2, energy);
                energy -= d;
                drained += d;
            }
            if (inQty > 128) {
                int di = inQty - 128;
                inQty = 128;
                outQty = Math.min(4096, outQty + di);
                drained += di * 8L;
            }
            return drained;
        }

        @Override
        long tickDirect() {
            long drained = 0L;
            if (energy > cap / 2) {
                int d = Math.min(rate * 2, energy);
                energy -= d;
                drained += d;
            }
            if (inQty > 128) {
                int di = inQty - 128;
                inQty = 128;
                outQty = Math.min(4096, outQty + di);
                drained += di * 8L;
            }
            return drained;
        }
    }

    // Deterministic SplitMix64 PRNG
    static final class SplitMix64 {
        private long state;
        SplitMix64(long seed) { this.state = seed; }
        long nextLong() {
            long z = (state += 0x9E3779B97F4A7C15L);
            z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
            z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
            return z ^ (z >>> 31);
        }
        int nextInt(int bound) {
            return (int) Long.remainderUnsigned(nextLong(), bound);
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
        final long checksum;

        RunStats(String mode, long[] tickNs, int nodes, int edges, long bytesAlloc,
                 long gcCount, long gcTimeMs, long checksum) {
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
            this.nodesPerSec = nodes / (this.avgUs * 1e-6);
            this.edgesPerSec = edges / (this.avgUs * 1e-6);
            this.bytesAllocated = bytesAlloc;
            this.bytesAllocatedPerTick = bytesAlloc >= 0 ? (bytesAlloc / (double) n) : -1.0;
            this.gcCountDelta = gcCount;
            this.gcTimeMsDelta = gcTimeMs;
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

    static RunStats runMode(String mode, boolean useHashMap, HashMap<Long, BlockEntity> world,
                            BlockEntity[] iterOrder, int edgeCount, int warmup, int ticks) {
        for (BlockEntity be : iterOrder) be.reset();

        long warmSink = 0L;
        for (int t = 0; t < warmup; t++) {
            if (useHashMap) {
                for (BlockEntity be : world.values()) warmSink += be.tickHashMap(world);
            } else {
                for (BlockEntity be : iterOrder) warmSink += be.tickDirect();
            }
        }
        if (warmSink == Long.MIN_VALUE) System.out.println("never");

        // Reset so warmup and measured checksum start from identical initial state
        for (BlockEntity be : iterOrder) be.reset();

        long[] tickNs = new long[ticks];
        long[] gcBefore = snapshotGc();
        long allocBefore = getThreadAllocatedBytes();
        long checksum = 0L;

        for (int t = 0; t < ticks; t++) {
            long t0 = System.nanoTime();
            long acc = 0L;
            if (useHashMap) {
                for (BlockEntity be : world.values()) acc += be.tickHashMap(world);
            } else {
                for (BlockEntity be : iterOrder) acc += be.tickDirect();
            }
            tickNs[t] = System.nanoTime() - t0;
            checksum = checksum * 31L + acc;
        }

        long allocAfter = getThreadAllocatedBytes();
        long[] gcAfter = snapshotGc();
        long bytesAlloc = (allocBefore >= 0 && allocAfter >= 0) ? (allocAfter - allocBefore) : -1L;

        return new RunStats(mode, tickNs, iterOrder.length, edgeCount, bytesAlloc,
                gcAfter[0] - gcBefore[0], gcAfter[1] - gcBefore[1], checksum);
    }

    static String fmt(double v, int digits) {
        return String.format(Locale.ROOT, "%." + digits + "f", v);
    }

    static String esc(String s) {
        if (s == null) return "null";
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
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
                + in2 + "\"checksum\": \"" + Long.toUnsignedString(s.checksum) + "\"\n"
                + indent + "}";
    }

    public static void main(String[] args) throws IOException {
        int nodeCount = 10_000;
        int warmupTicks = 200;
        int measuredTicks = 1_000;
        long seed = 20261222L;
        Path outPath = Path.of("marrow", "bench", "receipts", "java_blockentity_10k.json");

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--nodes" -> nodeCount = Integer.parseInt(args[++i]);
                case "--warmup" -> warmupTicks = Integer.parseInt(args[++i]);
                case "--ticks" -> measuredTicks = Integer.parseInt(args[++i]);
                case "--seed" -> seed = Long.parseLong(args[++i]);
                case "--out" -> outPath = Path.of(args[++i]);
                default -> {}
            }
        }

        SplitMix64 rng = new SplitMix64(seed);

        int nExtractor = (int) Math.round(nodeCount * 0.25);
        int nConduit = (int) Math.round(nodeCount * 0.35);
        int nSmelter = (int) Math.round(nodeCount * 0.25);
        int nTank = Math.max(0, nodeCount - nExtractor - nConduit - nSmelter);

        HashMap<Long, BlockEntity> world = new HashMap<>(nodeCount * 2);
        BlockEntity[] all = new BlockEntity[nodeCount];
        List<BlockEntity> extractors = new ArrayList<>(nExtractor);
        List<BlockEntity> conduits = new ArrayList<>(nConduit);
        List<BlockEntity> smelters = new ArrayList<>(nSmelter);
        List<BlockEntity> tanks = new ArrayList<>(nTank);

        // Allocate nodes at unique scattered world coordinates (32x32 chunks, y=0..63)
        for (int i = 0; i < nodeCount; i++) {
            int x, y, z;
            long key;
            do {
                x = rng.nextInt(512) - 256;
                z = rng.nextInt(512) - 256;
                y = rng.nextInt(64);
                key = packBlockPos(x, y, z);
            } while (world.containsKey(key));

            int rate = 32 + rng.nextInt(96);
            BlockEntity be;
            if (i < nExtractor) {
                be = new Extractor(i, x, y, z, rate);
                extractors.add(be);
            } else if (i < nExtractor + nConduit) {
                be = new Conduit(i, x, y, z, rate * 2);
                conduits.add(be);
            } else if (i < nExtractor + nConduit + nSmelter) {
                be = new Smelter(i, x, y, z, rate);
                smelters.add(be);
            } else {
                be = new Tank(i, x, y, z, rate * 2);
                tanks.add(be);
            }
            all[i] = be;
            world.put(key, be);
        }

        // Build realistic factory DAG + cross-links:
        //   Extractor -> Conduit, Conduit -> Smelter or Conduit or Tank, Smelter -> Conduit or Tank
        @SuppressWarnings("unchecked")
        List<BlockEntity>[] adj = new List[nodeCount];
        for (int i = 0; i < nodeCount; i++) adj[i] = new ArrayList<>(2);
        int edgeCount = 0;

        for (BlockEntity e : extractors) {
            if (!conduits.isEmpty()) {
                adj[e.id].add(conduits.get(rng.nextInt(conduits.size())));
                edgeCount++;
            }
            if (!smelters.isEmpty() && rng.nextInt(4) == 0) {
                adj[e.id].add(smelters.get(rng.nextInt(smelters.size())));
                edgeCount++;
            }
        }
        for (int i = 0; i < conduits.size(); i++) {
            BlockEntity c = conduits.get(i);
            if ((i & 1) == 0 && !smelters.isEmpty()) {
                adj[c.id].add(smelters.get(rng.nextInt(smelters.size())));
                edgeCount++;
            } else if (!tanks.isEmpty()) {
                adj[c.id].add(tanks.get(rng.nextInt(tanks.size())));
                edgeCount++;
            }
            if (conduits.size() > 1 && rng.nextInt(3) == 0) {
                BlockEntity peer = conduits.get((i + 1 + rng.nextInt(7)) % conduits.size());
                if (peer.id != c.id) {
                    adj[c.id].add(peer);
                    edgeCount++;
                }
            }
        }
        for (BlockEntity s : smelters) {
            if (!conduits.isEmpty() && rng.nextInt(2) == 0) {
                adj[s.id].add(conduits.get(rng.nextInt(conduits.size())));
                edgeCount++;
            } else if (!tanks.isEmpty()) {
                adj[s.id].add(tanks.get(rng.nextInt(tanks.size())));
                edgeCount++;
            }
        }

        for (BlockEntity be : all) {
            List<BlockEntity> outs = adj[be.id];
            be.edgeDstPos = new long[outs.size()];
            be.edgeDstRef = new BlockEntity[outs.size()];
            be.edgeRate = new short[outs.size()];
            for (int k = 0; k < outs.size(); k++) {
                BlockEntity dst = outs.get(k);
                be.edgeDstPos[k] = dst.packedPos;
                be.edgeDstRef[k] = dst;
                be.edgeRate[k] = (short) (64 + rng.nextInt(192));
            }
        }

        // Capture exact HashMap.values() iteration order so direct_ref_oop runs identical node order
        BlockEntity[] iterOrder = world.values().toArray(new BlockEntity[0]);

        System.gc();
        RunStats hm = runMode("hashmap_blockentity", true, world, iterOrder, edgeCount, warmupTicks, measuredTicks);
        System.gc();
        RunStats dr = runMode("direct_ref_oop", false, world, iterOrder, edgeCount, warmupTicks, measuredTicks);

        boolean parityOk = hm.checksum == dr.checksum;
        if (!parityOk) {
            throw new IllegalStateException("Checksum mismatch between hashmap (" + hm.checksum
                    + ") and direct_ref (" + dr.checksum + ")");
        }

        String json = "{\n"
                + "  \"schema_version\": \"marrow.receipt/1\",\n"
                + "  \"receipt_type\": \"java_blockentity_10k\",\n"
                + "  \"generated_at\": " + esc(Instant.now().toString()) + ",\n"
                + "  \"generator\": \"marrow/bench/JavaBlockEntityBench.java\",\n"
                + "  \"host\": {\n"
                + "    \"os_name\": " + esc(System.getProperty("os.name")) + ",\n"
                + "    \"os_arch\": " + esc(System.getProperty("os.arch")) + ",\n"
                + "    \"available_processors\": " + Runtime.getRuntime().availableProcessors() + ",\n"
                + "    \"java_version\": " + esc(System.getProperty("java.version")) + ",\n"
                + "    \"java_vm_name\": " + esc(System.getProperty("java.vm.name")) + ",\n"
                + "    \"java_vendor\": " + esc(System.getProperty("java.vendor")) + "\n"
                + "  },\n"
                + "  \"config\": {\n"
                + "    \"node_count\": " + nodeCount + ",\n"
                + "    \"edge_count\": " + edgeCount + ",\n"
                + "    \"breakdown\": { \"extractor\": " + nExtractor + ", \"conduit\": " + nConduit
                + ", \"smelter\": " + nSmelter + ", \"tank\": " + nTank + " },\n"
                + "    \"warmup_ticks\": " + warmupTicks + ",\n"
                + "    \"measured_ticks\": " + measuredTicks + ",\n"
                + "    \"seed\": " + seed + ",\n"
                + "    \"storage\": \"HashMap<Long, BlockEntity> keyed by packed BlockPos.asLong(x,y,z)\",\n"
                + "    \"checksum_parity_verified\": " + parityOk + "\n"
                + "  },\n"
                + "  \"notes\": [\n"
                + "    \"Primary mode (hashmap_blockentity) models standard Minecraft/Forge/Fabric LevelChunk.blockEntities ticking with packed BlockPos HashMap neighbor lookups.\",\n"
                + "    \"Secondary mode (direct_ref_oop) caches direct BlockEntity[] neighbor references (zero HashMap.get or Long boxing) over the exact same iteration order and verifies identical checksum.\",\n"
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
                "[JavaBlockEntityBench] nodes=%d edges=%d warmup=%d ticks=%d parity=%s%n",
                nodeCount, edgeCount, warmupTicks, measuredTicks, parityOk);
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