package com.marrow.hostcore;

import com.marrow.hostcore.NativeShaderBridge.MsfuSink;
import com.marrow.hostcore.NativeShaderBridge.ShaderState;
import com.marrow.hostcore.NativeShaderBridge.StateTarget;
import com.marrow.hostcore.ShaderGbufferBridge.GlCallbacks;
import com.marrow.hostcore.ShaderGbufferBridge.ShaderFrameUniforms;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Pure Java 8 standalone regression suite for {@link NativeShaderBridge} covering
 * read-only metadata getters, deduplication invalidation on recycled OpenGL handles,
 * direct pack-swap isolation, and concurrent/re-entrant state synchronization.
 */
public final class NativeShaderBridgeTest {
    private static int checks;

    private NativeShaderBridgeTest() {
    }

    /** Runs all checks and prints a pass summary on exit 0. */
    public static void main(String[] args) throws Exception {
        testSunPathRotationAndShadowMapResolution();
        testInvalidateDeduplicationStateRecycledHandlesAndLifecycle();
        testDirectPackSwapStageIsolationAndUniformRefresh();
        testInvalidateDeduplicationDuringSinkAndQuery();
        testConcurrentStateSyncAndSnapshotConsistency();
        testRuntimeSyncReapplyAndConcurrentRuntimeTargets();
        System.out.println("[NativeShaderBridgeTest] PASS (" + checks + " checks)");
    }

    private static void testSunPathRotationAndShadowMapResolution() {
        NativeShaderBridge nsb = new NativeShaderBridge();
        RecordingTarget target = new RecordingTarget();

        // Initial defaults: sunPathRotation is not carried in the 124 B wire record.
        eqFloat(0.0f, nsb.sunPathRotationDeg(), "initial sunPathRotationDeg == 0.0f");
        eq(0, nsb.shadowMapResolution(), "initial shadowMapResolution == 0");

        int[] progs = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
        progs[ShaderGbufferBridge.STAGE_SHADOW] = 11;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 12;

        byte[] p2048 = ShaderState.encode(true, 2048, 10, 20, 30, progs);
        check(nsb.syncShaderState(p2048, target, 1, 2), "enable 2048");
        eqFloat(0.0f, nsb.sunPathRotationDeg(), "enabled sunPathRotationDeg == 0.0f");
        eq(2048, nsb.shadowMapResolution(), "shadowMapResolution == 2048");

        // Unsigned u16 upper bound (65535).
        byte[] pMax = ShaderState.encode(true, 65535, 10, 20, 30, progs);
        check(nsb.syncShaderState(pMax, target, 1, 2), "update 65535");
        eq(65535, nsb.shadowMapResolution(), "shadowMapResolution == 65535");

        // Composite-only (enabled=true, flags=SUPPRESS_CLOUDS) still reports parsed shadow_res.
        byte[] compOnly = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true, NativeShaderBridge.FLAG_SUPPRESS_CLOUDS, 1024, 0, 0, 0, null, compOnly, 0);
        check(nsb.syncShaderState(compOnly, target, 1, 2), "comp-only disables pipeline");
        eq(1024, nsb.shadowMapResolution(), "comp-only shadowMapResolution == 1024");
        eqFloat(0.0f, nsb.sunPathRotationDeg(), "comp-only sunPathRotationDeg == 0.0f");

        // Explicit disable with non-zero wire shadow_res returns 0.
        byte[] offNonZero = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(false, 0, 4096, 10, 20, 30, progs, offNonZero, 0);
        check(!nsb.syncShaderState(offNonZero, target, 1, 2), "off after comp-only needs no disable");
        eq(0, nsb.shadowMapResolution(), "disabled shadowMapResolution == 0");

        // invalidateDeduplicationState preserves last applied shadowMapResolution until next sync.
        check(nsb.syncShaderState(p2048, target, 1, 2), "re-enable 2048");
        nsb.invalidateDeduplicationState();
        eq(2048, nsb.shadowMapResolution(), "shadowMapResolution retained across invalidateDeduplicationState");

        // invalidateStateCache and reset clear shadowMapResolution to 0.
        nsb.invalidateStateCache();
        eq(0, nsb.shadowMapResolution(), "shadowMapResolution cleared by invalidateStateCache");
        check(nsb.syncShaderState(p2048, target, 1, 2), "re-enable before reset");
        nsb.reset();
        eq(0, nsb.shadowMapResolution(), "shadowMapResolution cleared by reset");
        eqFloat(0.0f, nsb.sunPathRotationDeg(), "sunPathRotationDeg == 0.0f after reset");
    }

    private static void testInvalidateDeduplicationStateRecycledHandlesAndLifecycle() {
        MockBackend backend = new MockBackend();
        NativeShaderBridge nsb = new NativeShaderBridge(new HostDiagRing());
        RecordingTarget target = new RecordingTarget();
        ShaderGbufferBridge gb = new ShaderGbufferBridge(new NoopGl());
        gb.setEnabled(true);
        populateMatrices(gb.getUniforms(), 70.0f);

        // Fresh bridge invalidateDeduplicationState followed by Off does not emit a spurious disable.
        nsb.invalidateDeduplicationState();
        check(!nsb.syncShaderState((byte[]) null, target, 1, 2), "fresh invalidate + null -> false");
        eq(0, target.calls.size(), "no spurious disable on fresh bridge");

        int[] progs = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
        progs[ShaderGbufferBridge.STAGE_SHADOW] = 55;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 66;
        int flags = NativeShaderBridge.FLAG_SHADOW
                | NativeShaderBridge.FLAG_GBUFFERS
                | NativeShaderBridge.FLAG_SUPPRESS_CLOUDS;
        byte[] packA = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true, flags, 2048, 12, 34, 56, progs, packA, 0);
        backend.shaderStateResponse = packA;

        check(nsb.syncShaderState(backend, target, 1, 2), "initial apply packA");
        check(nsb.pushUniforms(gb, backend), "initial MSFU push");
        eq(1, target.calls.size(), "1 state apply");
        eq(1, backend.setConfigCalls.get(), "1 MSFU push");
        int allocsBefore = backend.allocCalls.get();
        check(allocsBefore >= 2, "off-heap scratch buffers allocated");

        // Steady state deduplicates both state and MSFU.
        check(!nsb.syncShaderState(backend, target, 1, 2), "steady state skipped");
        check(!nsb.pushUniforms(gb, backend), "steady MSFU skipped");
        eq(1, target.calls.size(), "still 1 state apply");
        eq(1, backend.setConfigCalls.get(), "still 1 MSFU push");

        // Simulate pack swap where OpenGL recycles the exact same FBO and program IDs.
        nsb.invalidateDeduplicationState();
        check(nsb.hasAppliedState(), "hasAppliedState retained across invalidateDeduplicationState");
        check(nsb.isShaderEnabled(), "isShaderEnabled retained before next sync");
        check(nsb.isSuppressVanillaClouds(), "cloud suppression does not flicker before next sync");
        check(!nsb.copyLastMsfu(new byte[NativeShaderBridge.MSFU_BYTES], 0), "last MSFU cache cleared");
        eq(allocsBefore, backend.allocCalls.get(), "off-heap scratch allocations preserved");

        check(nsb.syncShaderState(backend, target, 1, 2), "recycled IDs re-applied after invalidate");
        eq(2, target.calls.size(), "2 state applies");
        eq(allocsBefore, backend.allocCalls.get(), "no extra off-heap allocation on re-apply");
        check(!nsb.syncShaderState(backend, target, 1, 2), "dedup restored after forced re-apply");
        eq(2, target.calls.size(), "still 2 state applies");

        check(nsb.pushUniforms(gb, backend), "identical MSFU re-pushed after invalidate");
        eq(2, backend.setConfigCalls.get(), "2 MSFU pushes");
        check(!nsb.pushUniforms(gb, backend), "MSFU dedup restored after re-push");
        eq(2, backend.setConfigCalls.get(), "still 2 MSFU pushes");

        // Swap directly to Off right after invalidateDeduplicationState must still disable StateTarget.
        nsb.invalidateDeduplicationState();
        backend.shaderStateResponse = null;
        check(nsb.syncShaderState(backend, target, 1, 2), "invalidate + Off emits disable on StateTarget");
        eq(3, target.calls.size(), "3 state applies");
        check(!target.calls.get(2).enabled, "3rd apply disabled target");
        check(!nsb.isShaderEnabled(), "disabled after Off");
        check(!nsb.isSuppressVanillaClouds(), "cloud suppression cleared after Off");

        // Composite-only stays blocked for MSFU after invalidateDeduplicationState.
        byte[] compOnly = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true, NativeShaderBridge.FLAG_SUPPRESS_CLOUDS, 1024, 0, 0, 0, null, compOnly, 0);
        check(!nsb.syncShaderState(compOnly, target, 1, 2), "comp-only does not activate pipeline");
        nsb.invalidateDeduplicationState();
        check(!nsb.pushUniforms(gb, backend), "comp-only still blocks MSFU after invalidate");
        eq(2, backend.setConfigCalls.get(), "still 2 MSFU pushes in comp-only");
        check(!nsb.syncShaderState(compOnly, target, 1, 2), "repeat comp-only after invalidate does not call apply");
        eq(3, target.calls.size(), "still 3 state applies");

        // Preserves custom queryKind and configKey across reset.
        nsb.setQueryKind(42L);
        nsb.setConfigKey("shader.custom_msfu");
        nsb.reset();
        eq(42L, nsb.queryKind(), "queryKind preserved across reset");
        check("shader.custom_msfu".equals(nsb.configKey()), "configKey preserved across reset");
    }

    private static void testDirectPackSwapStageIsolationAndUniformRefresh() {
        MockBackend backend = new MockBackend();
        NativeShaderBridge nsb = new NativeShaderBridge();
        RecordingTarget target = new RecordingTarget();
        ShaderGbufferBridge gb = new ShaderGbufferBridge(new NoopGl());
        gb.setEnabled(true);
        populateMatrices(gb.getUniforms(), 75.0f);

        // Pack 1 (MakeUp-style): shadow + terrain + water + suppress clouds.
        int[] makeUpProgs = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
        makeUpProgs[ShaderGbufferBridge.STAGE_SHADOW] = 101;
        makeUpProgs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 102;
        makeUpProgs[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 103;
        int makeUpFlags = NativeShaderBridge.FLAG_SHADOW
                | NativeShaderBridge.FLAG_GBUFFERS
                | NativeShaderBridge.FLAG_SUPPRESS_CLOUDS;
        byte[] makeUp = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true, makeUpFlags, 2048, 12, 34, 56, makeUpProgs, makeUp, 0);

        check(nsb.syncShaderState(makeUp, target, 1, 2), "apply MakeUp");
        check(nsb.pushUniforms(gb, backend), "push MSFU for MakeUp");
        eq(1, backend.setConfigCalls.get(), "1 MSFU push before swap");

        // Mutating the delivered array must not corrupt cached appliedState.
        int[] deliveredMakeUp = target.calls.get(0).stagePrograms;
        deliveredMakeUp[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 9999;
        deliveredMakeUp[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 8888;
        ShaderState snap = new ShaderState();
        check(nsb.lastState(snap), "lastState returns true");
        eq(102, snap.stageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "appliedState terrain isolated");
        eq(103, snap.stageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_WATER), "appliedState water isolated");
        check(!nsb.syncShaderState(makeUp, target, 1, 2), "mutation did not break MakeUp dedup");

        // Direct swap to Pack 2 (Bliss-style) without intervening Off: drops shadow and water.
        int[] blissProgs = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
        blissProgs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 202;
        blissProgs[ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED_LIT] = 205;
        byte[] bliss = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true, NativeShaderBridge.FLAG_GBUFFERS, 4096, 15, 0, 0, blissProgs, bliss, 0);

        check(nsb.syncShaderState(bliss, target, 1, 2), "direct swap MakeUp -> Bliss applied");
        ApplyRecord blissRec = target.calls.get(1);
        check(blissRec.stagePrograms != deliveredMakeUp, "fresh stagePrograms array per apply");
        eq(0, blissRec.stagePrograms[ShaderGbufferBridge.STAGE_SHADOW], "Bliss shadow stage cleared");
        eq(202, blissRec.stagePrograms[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN], "Bliss terrain stage");
        eq(0, blissRec.stagePrograms[ShaderGbufferBridge.STAGE_GBUFFERS_WATER], "Bliss water stage cleared");
        eq(205, blissRec.stagePrograms[ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED_LIT], "Bliss textured_lit stage");
        eq(0, blissRec.shadowFbo, "Bliss shadowFbo cleared");
        eq(4096, blissRec.shadowRes, "Bliss shadowRes == 4096");
        eq(4096, nsb.shadowMapResolution(), "bridge shadowMapResolution == 4096");
        check(!nsb.isSuppressVanillaClouds(), "Bliss cleared cloud suppression");
        check(!nsb.isShadowPassActive(), "Bliss shadow pass inactive");
        check(nsb.isGbuffersActive(), "Bliss gbuffers active");

        // Identical MSFU bytes are re-uploaded after direct pack binding swap.
        check(nsb.pushUniforms(gb, backend), "identical MSFU re-uploaded after direct pack swap");
        eq(2, backend.setConfigCalls.get(), "2 MSFU pushes after swap");
        check(!nsb.pushUniforms(gb, backend), "subsequent identical MSFU deduplicated");
    }

    private static void testInvalidateDeduplicationDuringSinkAndQuery() {
        final NativeShaderBridge nsb = new NativeShaderBridge();
        RecordingTarget target = new RecordingTarget();
        MockBackend backend = new MockBackend();
        ShaderGbufferBridge gb = new ShaderGbufferBridge(new NoopGl());
        gb.setEnabled(true);
        populateMatrices(gb.getUniforms(), 65.0f);

        int[] progs = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 77;
        byte[] pkt = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true, NativeShaderBridge.FLAG_GBUFFERS, 1024, 9, 0, 0, progs, pkt, 0);
        backend.shaderStateResponse = pkt;

        check(nsb.syncShaderState(backend, target, 1, 2), "initial sync");
        eq(1, target.calls.size(), "1 apply");

        // Re-entrant invalidateDeduplicationState inside MsfuSink prevents caching that packet.
        final AtomicBoolean triggerInSink = new AtomicBoolean(true);
        final AtomicInteger sinkCalls = new AtomicInteger();
        nsb.setMsfuSink(new MsfuSink() {
            @Override
            public boolean writeMsfu(byte[] bytes, int offset, int length, ByteBuffer directView, long offHeapAddr) {
                sinkCalls.incrementAndGet();
                if (triggerInSink.compareAndSet(true, false)) {
                    nsb.invalidateDeduplicationState();
                }
                return true;
            }
        });
        check(nsb.pushUniforms(gb, backend), "first sink push succeeds");
        check(nsb.pushUniforms(gb, backend), "second identical sink push not deduplicated after re-entrant invalidate");
        check(!nsb.pushUniforms(gb, backend), "third identical sink push deduplicated");
        eq(2, sinkCalls.get(), "sink called twice");

        // The re-entrant invalidateDeduplicationState also forces the next syncShaderState to re-apply.
        check(nsb.syncShaderState(backend, target, 1, 2), "sync re-applies after sink invalidate");
        eq(2, target.calls.size(), "2 applies");
        check(!nsb.syncShaderState(backend, target, 1, 2), "steady sync skipped");

        // Invalidation occurring during backend.query keeps forceStateReapply armed for the next sync.
        final AtomicBoolean triggerInQuery = new AtomicBoolean(true);
        backend.onQuery = new Runnable() {
            @Override
            public void run() {
                if (triggerInQuery.compareAndSet(true, false)) {
                    nsb.invalidateDeduplicationState();
                }
            }
        };
        check(nsb.syncShaderState(backend, target, 1, 2), "query-raced sync applies");
        eq(3, target.calls.size(), "3 applies");
        check(nsb.syncShaderState(backend, target, 1, 2), "follow-up sync re-applies post-invalidation state");
        eq(4, target.calls.size(), "4 applies");
        check(!nsb.syncShaderState(backend, target, 1, 2), "next steady sync skipped");
        eq(4, target.calls.size(), "still 4 applies");
    }

    private static void testConcurrentStateSyncAndSnapshotConsistency() throws Exception {
        final NativeShaderBridge nsb = new NativeShaderBridge();
        int[] progsA = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
        int[] progsB = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
        Arrays.fill(progsA, 111);
        Arrays.fill(progsB, 222);
        final byte[] pktA = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        final byte[] pktB = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true, NativeShaderBridge.FLAG_GBUFFERS, 1024, 11, 0, 0, progsA, pktA, 0);
        ShaderState.encode(true, NativeShaderBridge.FLAG_GBUFFERS, 4096, 22, 0, 0, progsB, pktB, 0);

        final StateTarget noopTarget = new StateTarget() {
            @Override
            public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
            }
        };

        // Re-entrant syncShaderState inside StateTarget.apply completes cleanly without deadlock.
        final AtomicBoolean reenter = new AtomicBoolean(true);
        final AtomicInteger reenterCalls = new AtomicInteger();
        StateTarget reentrantTarget = new StateTarget() {
            @Override
            public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
                reenterCalls.incrementAndGet();
                if (reenter.compareAndSet(true, false)) {
                    nsb.syncShaderState(pktB, noopTarget, 1, 2);
                }
            }
        };
        check(nsb.syncShaderState(pktA, reentrantTarget, 1, 2), "re-entrant outer sync applies");
        eq(1, reenterCalls.get(), "outer target invoked once");
        eq(4096, nsb.shadowMapResolution(), "inner sync state preserved");

        // Concurrent writer alternating packA / packB / reset while reader checks lastState for tearing.
        final CyclicBarrier start = new CyclicBarrier(3);
        final AtomicBoolean done = new AtomicBoolean(false);
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        final int iterations = 2000;

        Thread writer = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    start.await(5L, TimeUnit.SECONDS);
                    for (int i = 0; i < iterations; i++) {
                        int mod = i % 3;
                        if (mod == 0) {
                            nsb.syncShaderState(pktA, noopTarget, 1, 2);
                        } else if (mod == 1) {
                            nsb.syncShaderState(pktB, noopTarget, 1, 2);
                        } else {
                            nsb.invalidateDeduplicationState();
                        }
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                } finally {
                    done.set(true);
                }
            }
        }, "nsb-test-writer");

        Thread reader = new Thread(new Runnable() {
            @Override
            public void run() {
                ShaderState snap = new ShaderState();
                try {
                    start.await(5L, TimeUnit.SECONDS);
                    while (!done.get() && failure.get() == null) {
                        boolean has = nsb.lastState(snap);
                        if (!has || !snap.enabled()) {
                            for (int s = 0; s < NativeShaderBridge.SHADER_STATE_STAGE_COUNT; s++) {
                                if (snap.stageProgram(s) != 0) {
                                    throw new AssertionError("torn disabled stage " + s + "=" + snap.stageProgram(s));
                                }
                            }
                        } else if (snap.shadowRes() == 1024) {
                            for (int s = 0; s < NativeShaderBridge.SHADER_STATE_STAGE_COUNT; s++) {
                                if (snap.stageProgram(s) != 111) {
                                    throw new AssertionError("torn packA stage " + s + "=" + snap.stageProgram(s));
                                }
                            }
                        } else if (snap.shadowRes() == 4096) {
                            for (int s = 0; s < NativeShaderBridge.SHADER_STATE_STAGE_COUNT; s++) {
                                if (snap.stageProgram(s) != 222) {
                                    throw new AssertionError("torn packB stage " + s + "=" + snap.stageProgram(s));
                                }
                            }
                        } else {
                            throw new AssertionError("unexpected shadowRes " + snap.shadowRes());
                        }
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            }
        }, "nsb-test-reader");

        final MockBackend backend = new MockBackend();
        final ShaderGbufferBridge gb = new ShaderGbufferBridge(new NoopGl());
        gb.setEnabled(true);
        populateMatrices(gb.getUniforms(), 70.0f);
        Thread pusher = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    start.await(5L, TimeUnit.SECONDS);
                    while (!done.get() && failure.get() == null) {
                        nsb.pushUniforms(gb, backend);
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            }
        }, "nsb-test-pusher");

        writer.setDaemon(true);
        reader.setDaemon(true);
        pusher.setDaemon(true);
        writer.start();
        reader.start();
        pusher.start();
        writer.join(10_000L);
        reader.join(10_000L);
        pusher.join(10_000L);
        check(!writer.isAlive() && !reader.isAlive() && !pusher.isAlive(), "concurrent threads finished");
        if (failure.get() != null) {
            throw new AssertionError("concurrent test failed", failure.get());
        }
    }

    private static void testRuntimeSyncReapplyAndConcurrentRuntimeTargets() throws Exception {
        Path tmp1 = Files.createTempDirectory("marrow-nsb-rt1");
        Path tmp2 = Files.createTempDirectory("marrow-nsb-rt2");
        MockBackend b1 = new MockBackend();
        MockBackend b2 = new MockBackend();
        HostCoreRuntime rt1 = null;
        HostCoreRuntime rt2 = null;
        try {
            rt1 = new HostCoreRuntime(b1, tmp1, HostAbi.MC_1_21_1, true, false, false);
            rt2 = new HostCoreRuntime(b2, tmp2, HostAbi.MC_1_21_1, true, false, false);
            rt1.setGbufferGlCallbacksForTest(new NoopGl());
            rt2.setGbufferGlCallbacksForTest(new NoopGl());

            rt1.hostFrame().putInt(HostAbi.HF_DEPTHTEX1_FBO, 71);
            rt2.hostFrame().putInt(HostAbi.HF_DEPTHTEX1_FBO, 72);

            int[] progs = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 88;
            int flags = NativeShaderBridge.FLAG_GBUFFERS | NativeShaderBridge.FLAG_DEPTH_SNAPSHOT;
            byte[] pkt = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
            ShaderState.encode(true, flags, 2048, 14, 0, 56, progs, pkt, 0);
            b1.shaderStateResponse = pkt;

            final NativeShaderBridge nsb = new NativeShaderBridge();
            // Enable rt1 before populating HostFrame so pushUniforms performs auto-population.
            check(nsb.syncShaderState(rt1), "syncShaderState enables rt1");
            float[] proj = makePerspective(70.0f, 16.0f / 9.0f, 0.05f, 512.0f);
            float[] mv = makeIdentity();
            writeMat4(rt1.hostFrame(), HostAbi.HF_GBUFFER_PROJ, proj);
            writeMat4(rt1.hostFrame(), HostAbi.HF_GBUFFER_MV, mv);
            check(nsb.pushUniforms(rt1), "pushUniforms auto-populates and pushes MSFU");
            eq(1, nsb.autoPopulatedCountForTest(), "auto-populated tracked for rt1");
            eq(71, rt1.gbufferBridge().getDepthtex1Fbo(), "rt1 depthtex1Fbo == 71");
            eq(2048, nsb.shadowMapResolution(), "nsb shadowMapResolution == 2048");

            // invalidateDeduplicationState preserves auto-populated tracking and forces re-apply + MSFU push.
            nsb.invalidateDeduplicationState();
            eq(1, nsb.autoPopulatedCountForTest(), "auto-populated preserved after invalidateDeduplicationState");
            long appliesBefore = nsb.stateApplyCount();
            long pushesBefore = nsb.uniformPushCount();
            check(nsb.syncFrame(rt1), "syncFrame re-applies and re-pushes after invalidate");
            eq(appliesBefore + 1L, nsb.stateApplyCount(), "stateApplyCount incremented");
            eq(pushesBefore + 1L, nsb.uniformPushCount(), "uniformPushCount incremented");

            // Concurrent syncShaderState on two distinct runtimes routes depthSnapshotFbo per-call.
            final CountDownLatch bothReady = new CountDownLatch(2);
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            final HostCoreRuntime fRt1 = rt1;
            final HostCoreRuntime fRt2 = rt2;
            final byte[] pktCopy = pkt.clone();
            Thread t1 = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        bothReady.countDown();
                        bothReady.await(5L, TimeUnit.SECONDS);
                        for (int i = 0; i < 200; i++) {
                            nsb.syncShaderState(pktCopy, fRt1);
                        }
                    } catch (Throwable t) {
                        err.compareAndSet(null, t);
                    }
                }
            }, "nsb-rt1");
            Thread t2 = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        bothReady.countDown();
                        bothReady.await(5L, TimeUnit.SECONDS);
                        for (int i = 0; i < 200; i++) {
                            nsb.syncShaderState(pktCopy, fRt2);
                        }
                    } catch (Throwable t) {
                        err.compareAndSet(null, t);
                    }
                }
            }, "nsb-rt2");
            t1.setDaemon(true);
            t2.setDaemon(true);
            t1.start();
            t2.start();
            t1.join(10_000L);
            t2.join(10_000L);
            check(!t1.isAlive() && !t2.isAlive(), "runtime sync threads finished");
            if (err.get() != null) {
                throw new AssertionError("runtime sync failed", err.get());
            }
            eq(71, rt1.gbufferBridge().getDepthtex1Fbo(), "rt1 depthtex1Fbo never received rt2 value");
            if (rt2.gbufferBridge().isEnabled()) {
                eq(72, rt2.gbufferBridge().getDepthtex1Fbo(), "rt2 depthtex1Fbo never received rt1 value");
            }
        } finally {
            if (rt1 != null) {
                rt1.shutdown();
            }
            if (rt2 != null) {
                rt2.shutdown();
            }
            Files.deleteIfExists(tmp1);
            Files.deleteIfExists(tmp2);
        }
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private static void populateMatrices(ShaderFrameUniforms u, float fovDeg) {
        u.setGbufferProjection(makePerspective(fovDeg, 16.0f / 9.0f, 0.05f, 512.0f));
        u.setGbufferModelView(makeIdentity());
    }

    private static float[] makeIdentity() {
        return new float[] {
            1.0f, 0.0f, 0.0f, 0.0f,
            0.0f, 1.0f, 0.0f, 0.0f,
            0.0f, 0.0f, 1.0f, 0.0f,
            0.0f, 0.0f, 0.0f, 1.0f
        };
    }

    private static float[] makePerspective(float fovDeg, float aspect, float near, float far) {
        float f = (float) (1.0d / Math.tan(Math.toRadians(fovDeg) * 0.5d));
        float nf = 1.0f / (near - far);
        return new float[] {
            f / aspect, 0.0f, 0.0f, 0.0f,
            0.0f, f, 0.0f, 0.0f,
            0.0f, 0.0f, (far + near) * nf, -1.0f,
            0.0f, 0.0f, (2.0f * far * near) * nf, 0.0f
        };
    }

    private static void writeMat4(OffHeapRegion region, long offset, float[] m) {
        for (int i = 0; i < 16; i++) {
            region.putFloat(offset + (long) i * 4L, m[i]);
        }
    }

    private static final class ApplyRecord {
        final boolean enabled;
        final int[] stagePrograms;
        final int shadowFbo;
        final int shadowRes;

        ApplyRecord(boolean enabled, int[] stagePrograms, int shadowFbo, int shadowRes) {
            this.enabled = enabled;
            this.stagePrograms = stagePrograms;
            this.shadowFbo = shadowFbo;
            this.shadowRes = shadowRes;
        }
    }

    private static final class RecordingTarget implements StateTarget {
        final List<ApplyRecord> calls = new ArrayList<ApplyRecord>();

        @Override
        public void apply(
                boolean enabled,
                int[] stagePrograms,
                int gbufferFbo,
                int shadowFbo,
                int shadowRes,
                int mainColorTex,
                int mainDepthTex,
                int depthTex1) {
            calls.add(new ApplyRecord(enabled, stagePrograms, shadowFbo, shadowRes));
        }
    }

    private static final class NoopGl implements GlCallbacks {
        @Override public void bindFramebuffer(int target, int framebuffer) {}
        @Override public void drawBuffers(int[] buffers) {}
        @Override public void useProgram(int program) {}
        @Override public void viewport(int x, int y, int width, int height) {}
        @Override public void activeTexture(int textureUnit) {}
        @Override public void bindTexture2D(int texture) {}
        @Override public void blitDepth(int s, int d, int sw, int sh, int dw, int dh) {}
        @Override public int getBoundFramebuffer() { return 0; }
        @Override public int getBoundProgram() { return 0; }
    }

    private static final class HeapRegion implements OffHeapRegion {
        private final long addr;
        private final byte[] bytes;
        private final ByteBuffer buf;

        HeapRegion(long addr, int size) {
            this.addr = addr;
            this.bytes = new byte[size];
            this.buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        }

        @Override public long address() { return addr; }
        @Override public long byteSize() { return bytes.length; }
        @Override public byte getByte(long o) { return bytes[(int) o]; }
        @Override public short getShort(long o) { return buf.getShort((int) o); }
        @Override public int getInt(long o) { return buf.getInt((int) o); }
        @Override public long getLong(long o) { return buf.getLong((int) o); }
        @Override public float getFloat(long o) { return buf.getFloat((int) o); }
        @Override public double getDouble(long o) { return buf.getDouble((int) o); }
        @Override public void putByte(long o, byte v) { bytes[(int) o] = v; }
        @Override public void putShort(long o, short v) { buf.putShort((int) o, v); }
        @Override public void putInt(long o, int v) { buf.putInt((int) o, v); }
        @Override public void putLong(long o, long v) { buf.putLong((int) o, v); }
        @Override public void putFloat(long o, float v) { buf.putFloat((int) o, v); }
        @Override public void putDouble(long o, double v) { buf.putDouble((int) o, v); }
        @Override public void getBytes(long o, byte[] dst, int off, int len) { System.arraycopy(bytes, (int) o, dst, off, len); }
        @Override public void putBytes(long o, byte[] src, int off, int len) { System.arraycopy(src, off, bytes, (int) o, len); }
        @Override public long loadLongAcquire(long o) { return buf.getLong((int) o); }
        @Override public void storeLongRelease(long o, long v) { buf.putLong((int) o, v); }
        @Override public void fillZero(long o, long len) { Arrays.fill(bytes, (int) o, (int) (o + len), (byte) 0); }
    }

    private static final class MockBackend implements NativeBackend {
        private long nextAddr = 0x40000000L;
        private final Map<Long, HeapRegion> regions = new LinkedHashMap<Long, HeapRegion>();
        final AtomicInteger allocCalls = new AtomicInteger();
        final AtomicInteger setConfigCalls = new AtomicInteger();
        volatile byte[] shaderStateResponse;
        volatile Runnable onQuery;

        private synchronized HeapRegion find(long addr) {
            return regions.get(Long.valueOf(addr));
        }

        @Override public String backendName() { return "mock-nsb"; }
        @Override public long hostCapBit() { return HostAbi.HCAP_JNI_8; }
        @Override public boolean bind(String absDllPath) { return true; }
        @Override public boolean isBound() { return true; }

        @Override
        public synchronized OffHeapRegion allocAligned(long bytes, long align) {
            allocCalls.incrementAndGet();
            long rem = nextAddr % align;
            if (rem != 0L) {
                nextAddr += align - rem;
            }
            long addr = nextAddr;
            nextAddr += ((bytes + align - 1L) / align) * align;
            HeapRegion r = new HeapRegion(addr, (int) bytes);
            regions.put(Long.valueOf(addr), r);
            return r;
        }

        @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
        @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
        @Override public void shutdown() {}
        @Override public int dispatch(long frameAddr, long hookBit) { return 0; }
        @Override public int pollControl(long frameAddr) { return 0; }
        @Override public void onResize(long frameAddr, int width, int height) {}
        @Override public long mmapClot(long slot, String clotPath) { return 4096L; }
        @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }

        @Override
        public int setConfig(long flags, String key, String val) {
            setConfigCalls.incrementAndGet();
            return 0;
        }

        @Override
        public long query(long kind, long arg, long outAddr, long outCap) {
            if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH) {
                HeapRegion dst = find(outAddr);
                if (dst != null && outCap >= 8L) {
                    dst.putLong(0L, HostAbi.ABI_SCHEMA_HASH);
                }
                return 8L;
            }
            if (kind == NativeShaderBridge.QUERY_SHADER_STATE) {
                Runnable hook = this.onQuery;
                if (hook != null) {
                    hook.run();
                }
                byte[] resp = this.shaderStateResponse;
                if (resp == null) {
                    return -1L;
                }
                if (resp.length == 0) {
                    return 0L;
                }
                HeapRegion dst = find(outAddr);
                if (dst != null && outCap >= resp.length) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            return -1L;
        }

        @Override public int threadEnter() { return 0; }
        @Override public void threadLeave() {}
        @Override public int lastTrap() { return 0; }
        @Override public void releaseFence() {}
        @Override public void acquireFence() {}
        @Override public long loadLongAcquire(long addr) { return 0L; }
        @Override public void storeLongRelease(long addr, long value) {}
    }

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void eq(int expected, int actual, String msg) {
        checks++;
        if (expected != actual) {
            throw new AssertionError("FAIL: " + msg + " (expected " + expected + ", got " + actual + ")");
        }
    }

    private static void eq(long expected, long actual, String msg) {
        checks++;
        if (expected != actual) {
            throw new AssertionError("FAIL: " + msg + " (expected " + expected + ", got " + actual + ")");
        }
    }

    private static void eqFloat(float expected, float actual, String msg) {
        checks++;
        if (Float.floatToRawIntBits(expected) != Float.floatToRawIntBits(actual)) {
            throw new AssertionError("FAIL: " + msg + " (expected " + expected + ", got " + actual + ")");
        }
    }
}
