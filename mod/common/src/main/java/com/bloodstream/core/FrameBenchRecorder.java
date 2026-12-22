package com.bloodstream.core;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Zero-GC primitive frame-time recorder and live 1-second rolling FPS meter.
 * The measurement buffer is a preallocated {@code long[]} of nanosecond deltas;
 * percentiles are computed from one sorted copy in {@link #finish()}.
 */
public final class FrameBenchRecorder {
    private static final int LIVE_CAP = 512;
    private static final long WINDOW_NS = 1_000_000_000L;
    private static final long LIVE_SPIKE_NS = 200_000_000L;

    private String label = "";
    private int warmupFrames;
    private int requested;
    private int warmupSeen;
    private int recorded;
    private long[] samples = new long[0];
    private long prevRecordNs;
    private volatile boolean recording = false;
    private volatile boolean done = false;

    // Rolling 1s live window.
    private final long[] liveDeltas = new long[LIVE_CAP];
    private final long[] liveTimes = new long[LIVE_CAP];
    private final long[] liveScratch = new long[LIVE_CAP];
    private int liveHead = 0;
    private int liveCount = 0;
    private long lastLiveNs = 0L;
    private long prevFrameNs = 0L;

    private Method processCpuLoadMethod;
    private boolean cpuBeanChecked = false;

    public FrameBenchRecorder() {}

    /** Starts a measurement: discards {@code warmup} deltas, records {@code samples} deltas. */
    public synchronized void start(String label, int warmup, int samples) {
        this.label = label == null ? "" : label;
        this.warmupFrames = Math.max(0, warmup);
        this.requested = Math.max(1, samples);
        this.samples = new long[this.requested];
        this.warmupSeen = 0;
        this.recorded = 0;
        this.prevRecordNs = 0L;
        this.done = false;
        this.recording = true;
    }

    /** Call once per presented frame (after swap). Zero allocation. */
    public void onFrame() {
        long now = System.nanoTime();
        synchronized (this) {
            updateLive(now);
            if (!recording) return;
            if (prevRecordNs == 0L) {
                prevRecordNs = now;
                return;
            }
            long delta = now - prevRecordNs;
            prevRecordNs = now;
            if (delta <= 0L) return;
            offerDeltaLocked(delta);
        }
    }

    /** Feeds an explicit delta in nanoseconds (deterministic tests, synthetic traces). */
    /** Clears the rolling 1s live FPS window (e.g., right after shader warmup so stale compile hitches don't linger). */
    public synchronized void resetLive() {
        this.liveHead = 0;
        this.liveCount = 0;
        this.lastLiveNs = 0L;
        this.prevFrameNs = 0L;
    }

    /** Shifts live frame clock forward by offline capture I/O overhead so the HUD reads actual render FPS. */
    public synchronized void shiftClockNanos(long overheadNs) {
        if (overheadNs <= 0L) return;
        if (prevFrameNs != 0L) prevFrameNs += overheadNs;
        if (prevRecordNs != 0L) prevRecordNs += overheadNs;
    }

    public synchronized void offerDeltaNanos(long deltaNanos) {
        if (deltaNanos <= 0L) return;
        updateLiveSynthetic(deltaNanos);
        if (!recording) return;
        offerDeltaLocked(deltaNanos);
    }

    private void offerDeltaLocked(long delta) {
        if (warmupSeen < warmupFrames) {
            warmupSeen++;
            return;
        }
        if (recorded < requested) {
            samples[recorded++] = delta;
            if (recorded >= requested) {
                done = true;
                recording = false;
            }
        }
    }

    public synchronized boolean isDone() { return done; }
    public synchronized boolean isRecording() { return recording; }
    public synchronized int sampleCount() { return recorded; }
    public synchronized int warmupCount() { return warmupSeen; }
    public synchronized int requestedFrames() { return requested; }
    public synchronized int warmupFrames() { return warmupFrames; }
    public synchronized String label() { return label; }

    /** Resets recording state and the live ring. */
    public synchronized void reset() {
        recording = false;
        done = false;
        recorded = 0;
        warmupSeen = 0;
        prevRecordNs = 0L;
        prevFrameNs = 0L;
        lastLiveNs = 0L;
        liveHead = 0;
        liveCount = 0;
        Arrays.fill(liveDeltas, 0L);
        Arrays.fill(liveTimes, 0L);
    }

    private void updateLive(long now) {
        if (prevFrameNs != 0L) {
            long delta = now - prevFrameNs;
            if (delta > 0L) {
                liveDeltas[liveHead] = delta;
                liveTimes[liveHead] = now;
                liveHead = (liveHead + 1) % LIVE_CAP;
                if (liveCount < LIVE_CAP) liveCount++;
            }
        }
        prevFrameNs = now;
        lastLiveNs = now;
    }

    private void updateLiveSynthetic(long delta) {
        long now = lastLiveNs == 0L ? System.nanoTime() : lastLiveNs + delta;
        liveDeltas[liveHead] = delta;
        liveTimes[liveHead] = now;
        liveHead = (liveHead + 1) % LIVE_CAP;
        if (liveCount < LIVE_CAP) liveCount++;
        lastLiveNs = now;
    }

    private int collectLiveWindow() {
        if (liveCount <= 0 || lastLiveNs == 0L) return 0;
        int n = 0;
        for (int i = 0; i < liveCount; i++) {
            int idx = (liveHead - 1 - i + LIVE_CAP * 2) % LIVE_CAP;
            if (lastLiveNs - liveTimes[idx] > WINDOW_NS) break;
            liveScratch[n++] = liveDeltas[idx];
        }
        return n;
    }

    /**
     * Mean frame delta (ns) over the rolling 1-second window, dropping isolated
     * capture/GC stall spikes ({@code > 200 ms} and {@code > 3.5x} window median)
     * only when at least 4 frames in the window are {@code <= 200 ms}.
     */
    private double liveFilteredMeanNanos() {
        int n = collectLiveWindow();
        if (n == 0) return 0.0;
        int fastCount = 0;
        for (int i = 0; i < n; i++) {
            if (liveScratch[i] <= LIVE_SPIKE_NS) fastCount++;
        }
        boolean filter = fastCount >= 4;
        double spikeLimit = 0.0;
        if (filter) {
            Arrays.sort(liveScratch, 0, n);
            double median = (n & 1) == 1
                    ? liveScratch[n >>> 1]
                    : liveScratch[(n >>> 1) - 1] * 0.5 + liveScratch[n >>> 1] * 0.5;
            spikeLimit = median * 3.5;
        }
        long sum = 0L;
        int kept = 0;
        for (int i = 0; i < n; i++) {
            long d = liveScratch[i];
            if (filter && d > LIVE_SPIKE_NS && d > spikeLimit) continue;
            sum += d;
            kept++;
        }
        return kept == 0 ? 0.0 : sum / (double) kept;
    }

    /** Frames per second over the rolling last 1 second (excluding isolated stall spikes). */
    public synchronized double liveFps() {
        double meanNs = liveFilteredMeanNanos();
        return meanNs <= 0.0 ? 0.0 : 1_000_000_000.0 / meanNs;
    }

    /** Average frame time in ms over the rolling last 1 second (excluding isolated stall spikes). */
    public synchronized double liveAvgMs() {
        double meanNs = liveFilteredMeanNanos();
        return meanNs <= 0.0 ? 0.0 : meanNs / 1_000_000.0;
    }

    /** 95th percentile frame time in ms over the rolling last 1 second. */
    public synchronized double liveP95Ms() {
        int n = collectLiveWindow();
        if (n == 0) return 0.0;
        Arrays.sort(liveScratch, 0, n);
        int idx = Math.max(0, (int) Math.ceil(0.95 * n) - 1);
        return liveScratch[Math.min(n - 1, idx)] / 1_000_000.0;
    }

    /** Finishes using timing telemetry from {@link BloodState}. */
    public BenchResult finish() {
        BloodState s = BloodState.get();
        return finish(s.lastSwapMs(), s.lastCompileMs(), s.lastEvalUs(), s.nativeActive());
    }

    public synchronized BenchResult finish(float swapMs, float compileMs, float evalUs, boolean nativeActive) {
        int n = recorded;
        if (n <= 0) throw new IllegalStateException("Benchmark has no recorded samples");
        long[] sorted = Arrays.copyOf(samples, n);
        Arrays.sort(sorted);
        long sum = 0L;
        for (int i = 0; i < n; i++) sum += sorted[i];
        double avgMs = (sum / (double) n) / 1_000_000.0;
        double avgFps = sum <= 0L ? 0.0 : (n * 1_000_000_000.0) / sum;
        double p50Ms = sorted[percentileIndex(n, 0.50)] / 1_000_000.0;
        double p95Ms = sorted[percentileIndex(n, 0.95)] / 1_000_000.0;
        double p99Ms = sorted[percentileIndex(n, 0.99)] / 1_000_000.0;
        double medianFps = p50Ms > 0 ? 1000.0 / p50Ms : 0.0;
        int k = Math.max(1, (int) Math.ceil(0.01 * n));
        long slowSum = 0L;
        for (int i = n - k; i < n; i++) slowSum += sorted[i];
        double slowMeanMs = (slowSum / (double) k) / 1_000_000.0;
        double p1LowFps = slowMeanMs > 0 ? 1000.0 / slowMeanMs : 0.0;
        double minMs = sorted[0] / 1_000_000.0;
        double maxMs = sorted[n - 1] / 1_000_000.0;

        Runtime rt = Runtime.getRuntime();
        double usedMemMb = (rt.totalMemory() - rt.freeMemory()) / 1048576.0;
        double cpuPct = processCpuPct();

        return new BenchResult(label, n, warmupFrames, requested, avgFps, medianFps, p1LowFps,
                avgMs, p50Ms, p95Ms, p99Ms, minMs, maxMs, usedMemMb, cpuPct,
                swapMs, compileMs, evalUs, nativeActive, System.currentTimeMillis());
    }

    private static int percentileIndex(int n, double p) {
        int idx = (int) Math.ceil(p * n) - 1;
        return Math.max(0, Math.min(n - 1, idx));
    }

    private double processCpuPct() {
        try {
            if (!cpuBeanChecked) {
                cpuBeanChecked = true;
                Class<?> c = Class.forName("com.sun.management.OperatingSystemMXBean");
                Object bean = ManagementFactory.getOperatingSystemMXBean();
                if (c.isInstance(bean)) {
                    Method m = c.getMethod("getProcessCpuLoad");
                    processCpuLoadMethod = m;
                }
            }
            if (processCpuLoadMethod != null) {
                Object bean = ManagementFactory.getOperatingSystemMXBean();
                double load = ((Number) processCpuLoadMethod.invoke(bean)).doubleValue();
                if (load >= 0.0 && Double.isFinite(load)) return Math.max(0.0, Math.min(100.0, load * 100.0));
            }
        } catch (Throwable ignored) {
            // fall through
        }
        try {
            double la = ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage();
            int cpus = Runtime.getRuntime().availableProcessors();
            if (la >= 0 && cpus > 0) return Math.max(0.0, Math.min(100.0, la / cpus * 100.0));
        } catch (Throwable ignored) {
            // fall through
        }
        return 0.0;
    }

    /** Writes the result as JSON atomically. Returns false on I/O failure. */
    public static boolean writeJson(Path out, BenchResult result) {
        if (out == null || result == null) return false;
        try {
            BloodKnobs.writeJsonAtomic(out, result.toJson());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Atomic JSON writer that surfaces I/O errors. */
    public static void writeJsonOrThrow(Path out, BenchResult result) throws IOException {
        BloodKnobs.writeJsonAtomic(out, result.toJson());
    }

    /** Immutable benchmark snapshot with every live telemetry field. */
    public static final class BenchResult {
        public final String label;
        public final int sampleCount;
        public final int warmupFrames;
        public final int requestedFrames;
        public final double avgFps;
        public final double medianFps;
        public final double p1LowFps;
        public final double avgMs;
        public final double p50Ms;
        public final double p95Ms;
        public final double p99Ms;
        public final double minMs;
        public final double maxMs;
        public final double usedMemMb;
        public final double processCpuPct;
        public final double swapMs;
        public final double compileMs;
        public final double evalUs;
        public final boolean nativeActive;
        public final long timestampMs;

        public BenchResult(String label, int sampleCount, int warmupFrames, int requestedFrames,
                           double avgFps, double medianFps, double p1LowFps,
                           double avgMs, double p50Ms, double p95Ms, double p99Ms,
                           double minMs, double maxMs, double usedMemMb, double processCpuPct,
                           double swapMs, double compileMs, double evalUs, boolean nativeActive, long timestampMs) {
            this.label = label;
            this.sampleCount = sampleCount;
            this.warmupFrames = warmupFrames;
            this.requestedFrames = requestedFrames;
            this.avgFps = avgFps;
            this.medianFps = medianFps;
            this.p1LowFps = p1LowFps;
            this.avgMs = avgMs;
            this.p50Ms = p50Ms;
            this.p95Ms = p95Ms;
            this.p99Ms = p99Ms;
            this.minMs = minMs;
            this.maxMs = maxMs;
            this.usedMemMb = usedMemMb;
            this.processCpuPct = processCpuPct;
            this.swapMs = swapMs;
            this.compileMs = compileMs;
            this.evalUs = evalUs;
            this.nativeActive = nativeActive;
            this.timestampMs = timestampMs;
        }

        public JsonObject toJsonObject() {
            JsonObject o = new JsonObject();
            o.addProperty("label", label);
            o.addProperty("samples", sampleCount);
            o.addProperty("warmupFrames", warmupFrames);
            o.addProperty("requestedFrames", requestedFrames);
            o.addProperty("avgFps", avgFps);
            o.addProperty("medianFps", medianFps);
            o.addProperty("p1LowFps", p1LowFps);
            o.addProperty("avgMs", avgMs);
            o.addProperty("p50Ms", p50Ms);
            o.addProperty("p95Ms", p95Ms);
            o.addProperty("p99Ms", p99Ms);
            o.addProperty("minMs", minMs);
            o.addProperty("maxMs", maxMs);
            o.addProperty("usedMemMb", usedMemMb);
            o.addProperty("processCpuPct", processCpuPct);
            o.addProperty("swapMs", swapMs);
            o.addProperty("compileMs", compileMs);
            o.addProperty("evalUs", evalUs);
            o.addProperty("nativeActive", nativeActive);
            o.addProperty("timestampMs", timestampMs);
            return o;
        }

        public String toJson() {
            return new GsonBuilder().setPrettyPrinting().create().toJson(toJsonObject());
        }
    }
}
