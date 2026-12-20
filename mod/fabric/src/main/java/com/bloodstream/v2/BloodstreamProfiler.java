package com.bloodstream.v2;

import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;

import java.util.Locale;

/**
 * Non-blocking per-phase GPU/CPU profiler backed by a 4-slot GL_TIMESTAMP query ring
 * (GL33.glQueryCounter). Results are only read once GL_QUERY_RESULT_AVAILABLE is non-zero,
 * so profiling never inserts a GPU sync stall. Completely dormant (zero GL calls) unless
 * enabled via -Dbloodstream.profile=true, the open B drawer, or benchmark mode.
 */
public final class BloodstreamProfiler {
    public static final int SHADOW = 0;
    public static final int GBUFFER = 1;
    public static final int DEPTH_COPY = 2;
    public static final int DEFERRED = 3;
    public static final int WATER = 4;
    public static final int COMPOSITE = 5;
    public static final int BLOOM = 6;
    public static final int FINAL = 7;
    public static final int UBO = 8;
    public static final int PHASE_COUNT = 9;
    public static final String[] PHASE_NAMES = {
            "shadow", "gbuffer", "depthCopy", "deferred", "water", "composite", "bloom", "final", "ubo"
    };

    private static final int RING = 4;
    private static final BloodstreamProfiler INSTANCE = new BloodstreamProfiler();

    private final boolean forced = Boolean.getBoolean("bloodstream.profile");
    private volatile boolean drawerOpen = false;
    private volatile boolean benchEnabled = false;

    private final float[] emaGpuMs = new float[PHASE_COUNT];
    private final float[] emaCpuMs = new float[PHASE_COUNT];
    private final float[] lastGpuMs = new float[PHASE_COUNT];
    private final float[] lastCpuMs = new float[PHASE_COUNT];
    private final long[] cpuStartNs = new long[PHASE_COUNT];

    private final int[] qBegin = new int[RING];
    private final int[] qEnd = new int[RING];
    private final int[] slotPhase = new int[RING];
    private final boolean[] slotInFlight = new boolean[RING];
    private final boolean[] slotHasBegin = new boolean[RING];
    private final int[] activeSlot = new int[PHASE_COUNT];
    private int nextSlot = 0;
    private boolean queriesCreated = false;

    private long shadowHits = 0L;
    private long shadowMisses = 0L;
    private long shadowSkips = 0L;
    private volatile float rssMb = 0f;
    private final Runtime runtime = Runtime.getRuntime();

    private BloodstreamProfiler() {
        for (int i = 0; i < RING; i++) {
            slotPhase[i] = -1;
            qBegin[i] = 0;
            qEnd[i] = 0;
        }
        for (int i = 0; i < PHASE_COUNT; i++) activeSlot[i] = -1;
    }

    public static BloodstreamProfiler get() { return INSTANCE; }

    public boolean isEnabled() { return forced || drawerOpen || benchEnabled; }
    public void setDrawerOpen(boolean open) { this.drawerOpen = open; }
    public void setBenchEnabled(boolean on) { this.benchEnabled = on; }

    private void ensureQueries() {
        if (queriesCreated) return;
        queriesCreated = true;
        for (int i = 0; i < RING; i++) {
            qBegin[i] = GL15.glGenQueries();
            qEnd[i] = GL15.glGenQueries();
            slotPhase[i] = -1;
            slotInFlight[i] = false;
            slotHasBegin[i] = false;
        }
        nextSlot = 0;
    }

    /** Starts CPU + GPU timing for a phase. Zero cost when profiling is disabled. */
    public void beginPhase(int phase) {
        if (!isEnabled()) return;
        if (phase < 0 || phase >= PHASE_COUNT) return;
        cpuStartNs[phase] = System.nanoTime();
        try {
            ensureQueries();
            drain();
            int slot = nextSlot;
            nextSlot = (nextSlot + 1) % RING;
            if (slotInFlight[slot] || slotHasBegin[slot]) {
                activeSlot[phase] = -1; // slot still busy on GPU: skip this sample
                return;
            }
            GL33.glQueryCounter(qBegin[slot], GL33.GL_TIMESTAMP);
            slotPhase[slot] = phase;
            slotHasBegin[slot] = true;
            activeSlot[phase] = slot;
        } catch (Throwable ignored) {
            activeSlot[phase] = -1;
        }
    }

    /** Ends timing for a phase; reads completed samples from any slot without blocking. */
    public void endPhase(int phase) {
        if (!isEnabled()) return;
        if (phase < 0 || phase >= PHASE_COUNT) return;
        long now = System.nanoTime();
        long dt = now - cpuStartNs[phase];
        if (dt > 0L) {
            float ms = dt / 1_000_000f;
            lastCpuMs[phase] = ms;
            emaCpuMs[phase] = emaCpuMs[phase] <= 0f ? ms : emaCpuMs[phase] * 0.85f + ms * 0.15f;
        }
        int slot = activeSlot[phase];
        activeSlot[phase] = -1;
        try {
            if (slot >= 0 && slotHasBegin[slot] && slotPhase[slot] == phase) {
                GL33.glQueryCounter(qEnd[slot], GL33.GL_TIMESTAMP);
                slotHasBegin[slot] = false;
                slotInFlight[slot] = true;
            }
            drain();
        } catch (Throwable ignored) {
            // keep profiling best-effort
        }
        rssMb = (runtime.totalMemory() - runtime.freeMemory()) / 1048576f;
    }

    private void drain() {
        for (int i = 0; i < RING; i++) {
            if (!slotInFlight[i]) continue;
            int endQ = qEnd[i];
            int beginQ = qBegin[i];
            if (GL15.glGetQueryObjecti(endQ, GL15.GL_QUERY_RESULT_AVAILABLE) == 0) continue;
            if (GL15.glGetQueryObjecti(beginQ, GL15.GL_QUERY_RESULT_AVAILABLE) == 0) continue;
            long t0 = GL33.glGetQueryObjecti64(beginQ, GL15.GL_QUERY_RESULT);
            long t1 = GL33.glGetQueryObjecti64(endQ, GL15.GL_QUERY_RESULT);
            long d = t1 - t0;
            int ph = slotPhase[i];
            if (d > 0L && ph >= 0 && ph < PHASE_COUNT) {
                float ms = d / 1_000_000f;
                lastGpuMs[ph] = ms;
                emaGpuMs[ph] = emaGpuMs[ph] <= 0f ? ms : emaGpuMs[ph] * 0.85f + ms * 0.15f;
            }
            slotInFlight[i] = false;
            slotPhase[i] = -1;
        }
    }

    public void shadowCacheHit() { shadowHits++; }
    public void shadowCacheMiss() { shadowMisses++; }
    public void shadowCacheSkip() { shadowSkips++; }

    public float gpuMs(int phase) {
        return (phase >= 0 && phase < PHASE_COUNT) ? emaGpuMs[phase] : 0f;
    }

    public float cpuMs(int phase) {
        return (phase >= 0 && phase < PHASE_COUNT) ? emaCpuMs[phase] : 0f;
    }

    public float lastGpuMs(int phase) {
        return (phase >= 0 && phase < PHASE_COUNT) ? lastGpuMs[phase] : 0f;
    }

    public float shadowCacheHitPct() {
        long total = shadowHits + shadowMisses;
        if (total <= 0L) return 0f;
        return (shadowHits * 100f) / total;
    }

    public long shadowCacheHits() { return shadowHits; }
    public long shadowCacheMisses() { return shadowMisses; }
    public long shadowCacheSkips() { return shadowSkips; }
    public float rssMb() { return rssMb; }
    public void sampleRss() { rssMb = (runtime.totalMemory() - runtime.freeMemory()) / 1048576f; }

    public void resetCacheStats() {
        shadowHits = 0L;
        shadowMisses = 0L;
        shadowSkips = 0L;
    }

    /** Single-line JSON object with per-phase EMA times, cache stats and RSS. */
    public String toJsonSnippet() {
        StringBuilder sb = new StringBuilder(512);
        sb.append('{');
        sb.append("\"enabled\":").append(isEnabled());
        sb.append(",\"gpuMs\":{");
        float total = 0f;
        for (int i = 0; i < PHASE_COUNT; i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(PHASE_NAMES[i]).append("\":").append(String.format(Locale.ROOT, "%.3f", emaGpuMs[i]));
            total += emaGpuMs[i];
        }
        sb.append("},\"cpuMs\":{");
        for (int i = 0; i < PHASE_COUNT; i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(PHASE_NAMES[i]).append("\":").append(String.format(Locale.ROOT, "%.3f", emaCpuMs[i]));
        }
        sb.append("},\"gpuTotalMs\":").append(String.format(Locale.ROOT, "%.3f", total));
        sb.append(",\"shadowCacheHits\":").append(shadowHits);
        sb.append(",\"shadowCacheMisses\":").append(shadowMisses);
        sb.append(",\"shadowCacheSkips\":").append(shadowSkips);
        sb.append(",\"shadowCacheHitPct\":").append(String.format(Locale.ROOT, "%.1f", shadowCacheHitPct()));
        sb.append(",\"rssMb\":").append(String.format(Locale.ROOT, "%.1f", rssMb));
        sb.append('}');
        return sb.toString();
    }
}
