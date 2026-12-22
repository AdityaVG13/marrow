package com.marrow.hostcore;

import com.marrow.hostcore.NativeShaderBridge.LightingFlagsListener;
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
        testLightingFlagsDecodeTransitionsAndMsfuDedup();
        testLightingFlagsListenerInvokedOutsideLocks();
        testReentrantUniformSinkBackendSyncDoesNotDeadlock();
        testCommitOrderedSingleDrainerPreventsStaleOverwrite();
        testDeferredRuntimeApplyPreservesFullyResolvedStages();
        testFailedApplyStillDeliversLightingNotification();
        testBackendExceptionDrainsDeferredNotifications();
        testReentrantSyncFrameQueuesUniformUploadAfterApply();
        testDeferredBindingChangesEachUploadIdenticalUniforms();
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

    private static void testLightingFlagsDecodeTransitionsAndMsfuDedup() {
        // Constants match ShaderStateWire.flags bits 4 and 5 and are disjoint from bits 0..3.
        eq(0x10, NativeShaderBridge.FLAG_OLD_LIGHTING_DISABLED, "FLAG_OLD_LIGHTING_DISABLED == 0x10");
        eq(0x20, NativeShaderBridge.FLAG_SEPARATE_AO, "FLAG_SEPARATE_AO == 0x20");
        int lowBits = NativeShaderBridge.FLAG_SHADOW
                | NativeShaderBridge.FLAG_GBUFFERS
                | NativeShaderBridge.FLAG_DEPTH_SNAPSHOT
                | NativeShaderBridge.FLAG_SUPPRESS_CLOUDS;
        eq(0, lowBits & NativeShaderBridge.FLAG_OLD_LIGHTING_DISABLED, "bit 4 disjoint from 0..3");
        eq(0, lowBits & NativeShaderBridge.FLAG_SEPARATE_AO, "bit 5 disjoint from 0..3");

        int[] progs = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 301;

        // ShaderState round-trip preserves all 8 bits (never masked to 0x0F).
        byte[] rawBase = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        byte[] rawOld = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        byte[] rawAo = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        byte[] rawBoth = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        byte[] rawAll = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        int gb = NativeShaderBridge.FLAG_GBUFFERS;
        int fOld = NativeShaderBridge.FLAG_OLD_LIGHTING_DISABLED;
        int fAo = NativeShaderBridge.FLAG_SEPARATE_AO;
        ShaderState.encode(true, gb, 1024, 10, 0, 0, progs, rawBase, 0);
        ShaderState.encode(true, gb | fOld, 1024, 10, 0, 0, progs, rawOld, 0);
        ShaderState.encode(true, gb | fAo, 1024, 10, 0, 0, progs, rawAo, 0);
        ShaderState.encode(true, gb | fOld | fAo, 1024, 10, 0, 0, progs, rawBoth, 0);
        ShaderState.encode(true, 0xFF, 1024, 10, 0, 0, progs, rawAll, 0);

        ShaderState pBase = ShaderState.parse(rawBase);
        ShaderState pOld = ShaderState.parse(rawOld);
        ShaderState pAo = ShaderState.parse(rawAo);
        ShaderState pBoth = ShaderState.parse(rawBoth);
        ShaderState pAll = ShaderState.parse(rawAll);
        eq(gb, pBase.flags(), "pBase flags");
        check(!pBase.oldLightingDisabled() && !pBase.separateAoEnabled(), "pBase accessors false");
        eq(gb | fOld, pOld.flags(), "pOld flags");
        check(pOld.oldLightingDisabled() && !pOld.separateAoEnabled(), "pOld accessors");
        eq(gb | fAo, pAo.flags(), "pAo flags");
        check(!pAo.oldLightingDisabled() && pAo.separateAoEnabled(), "pAo accessors");
        eq(gb | fOld | fAo, pBoth.flags(), "pBoth flags");
        check(pBoth.oldLightingDisabled() && pBoth.separateAoEnabled(), "pBoth accessors");
        eq(0xFF, pAll.flags(), "pAll preserves all 8 flag bits");
        check(pAll.oldLightingDisabled() && pAll.separateAoEnabled(), "pAll accessors");
        check(!pBase.sameAs(pOld), "sameAs detects bit 4");
        check(!pBase.sameAs(pAo), "sameAs detects bit 5");
        check(!pOld.sameAs(pAo), "sameAs distinguishes bit 4 and bit 5");

        final NativeShaderBridge nsb = new NativeShaderBridge();
        final List<String> order = new ArrayList<String>();
        final List<String> events = new ArrayList<String>();
        StateTarget target = new StateTarget() {
            @Override
            public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
                order.add("apply:" + en + ":" + sr);
            }
        };
        LightingFlagsListener listener = new LightingFlagsListener() {
            @Override
            public void onLightingFlagsChanged(boolean oldLightingDisabled, boolean separateAoEnabled) {
                String tag = oldLightingDisabled + ":" + separateAoEnabled;
                events.add(tag);
                order.add("light:" + tag);
            }
        };
        nsb.setLightingFlagsListener(listener);

        // Initial defaults are false.
        check(!nsb.isOldLightingDisabled(), "initial isOldLightingDisabled false");
        check(!nsb.isSeparateAoEnabled(), "initial isSeparateAoEnabled false");

        // Disabled packet carrying bits 4 and 5 stays false and does not fire listener.
        byte[] offWithBits = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(false, gb | fOld | fAo, 1024, 10, 0, 0, progs, offWithBits, 0);
        check(!nsb.syncShaderState(offWithBits, target, 1, 2), "disabled packet with bits 4/5 skipped");
        check(!nsb.isOldLightingDisabled(), "disabled packet oldLighting false");
        check(!nsb.isSeparateAoEnabled(), "disabled packet separateAo false");
        eq(0, nsb.appliedFlags(), "disabled packet appliedFlags == 0");
        eq(0, events.size(), "no listener event on initial disabled packet");

        // Active packet without lighting flags does not fire listener.
        MockBackend backend = new MockBackend();
        ShaderGbufferBridge gbBridge = new ShaderGbufferBridge(new NoopGl());
        gbBridge.setEnabled(true);
        populateMatrices(gbBridge.getUniforms(), 70.0f);
        check(nsb.syncShaderState(rawBase, target, 1, 2), "apply base");
        check(!nsb.isOldLightingDisabled() && !nsb.isSeparateAoEnabled(), "base getters false");
        eq(0, events.size(), "no event when lighting flags remain false");
        check(nsb.pushUniforms(gbBridge, backend), "initial MSFU push");
        check(!nsb.pushUniforms(gbBridge, backend), "identical MSFU deduplicated");

        // Toggle bit 4 on: triggers StateDispatch, runs apply before listener, invalidates MSFU dedup.
        order.clear();
        check(nsb.syncShaderState(rawOld, target, 1, 2), "bit 4 on applies");
        check(nsb.isOldLightingDisabled() && !nsb.isSeparateAoEnabled(), "bit 4 on getters");
        eq(gb | fOld, nsb.appliedFlags(), "appliedFlags includes bit 4");
        eq(1, events.size(), "1 lighting event after bit 4 on");
        check("true:false".equals(events.get(0)), "event 0 is true:false");
        check(order.equals(Arrays.asList("apply:true:1024", "light:true:false")),
                "StateTarget.apply runs before LightingFlagsListener");
        check(nsb.pushUniforms(gbBridge, backend), "bit 4 toggle invalidates MSFU dedup");
        check(!nsb.pushUniforms(gbBridge, backend), "MSFU dedup restored after bit 4 push");

        // Steady-state repeat produces neither apply nor listener event.
        check(!nsb.syncShaderState(rawOld, target, 1, 2), "steady bit 4 skipped");
        eq(1, events.size(), "no duplicate event on steady bit 4");

        // Toggle bit 4 off, bit 5 on: invalidates MSFU dedup and fires (false, true).
        check(nsb.syncShaderState(rawAo, target, 1, 2), "bit 4->5 applies");
        check(!nsb.isOldLightingDisabled() && nsb.isSeparateAoEnabled(), "bit 5 on getters");
        eq(2, events.size(), "2 lighting events");
        check("false:true".equals(events.get(1)), "event 1 is false:true");
        check(nsb.pushUniforms(gbBridge, backend), "bit 5 toggle invalidates MSFU dedup");

        // Both bits on.
        check(nsb.syncShaderState(rawBoth, target, 1, 2), "both bits on applies");
        check(nsb.isOldLightingDisabled() && nsb.isSeparateAoEnabled(), "both bits getters");
        eq(3, events.size(), "3 lighting events");
        check("true:true".equals(events.get(2)), "event 2 is true:true");
        ShaderState snap = new ShaderState();
        check(nsb.lastState(snap), "lastState returns true");
        eq(gb | fOld | fAo, snap.flags(), "lastState preserves bits 4/5");
        check(snap.oldLightingDisabled() && snap.separateAoEnabled(), "lastState accessors true");

        // Unchanged lighting flags with shadowRes change do not fire listener again.
        byte[] rawBoth2048 = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true, gb | fOld | fAo, 2048, 10, 0, 0, progs, rawBoth2048, 0);
        check(nsb.syncShaderState(rawBoth2048, target, 1, 2), "shadowRes update applies");
        eq(3, events.size(), "unchanged lighting flags do not refire listener");
        check(nsb.pushUniforms(gbBridge, backend), "push after shadowRes update");

        // Toggle both bits off back to base invalidates MSFU dedup.
        check(nsb.syncShaderState(rawBase, target, 1, 2), "clear lighting flags applies");
        check(!nsb.isOldLightingDisabled() && !nsb.isSeparateAoEnabled(), "cleared getters false");
        eq(4, events.size(), "4 lighting events");
        check("false:false".equals(events.get(3)), "event 3 is false:false");
        check(nsb.pushUniforms(gbBridge, backend), "clearing lighting bits invalidates MSFU dedup");

        // Explicit DISABLE packet (even with non-zero bits 4/5) clears to (false, false).
        check(nsb.syncShaderState(rawBoth, target, 1, 2), "re-enable both");
        eq(5, events.size(), "5 events");
        check(nsb.syncShaderState(offWithBits, target, 1, 2), "explicit disable applies");
        check(!nsb.isOldLightingDisabled() && !nsb.isSeparateAoEnabled(), "getters cleared on disable");
        eq(6, events.size(), "6 events after disable");
        check("false:false".equals(events.get(5)), "disable fires false:false");
        check(!nsb.syncShaderState(offWithBits, target, 1, 2), "repeat disable skipped");
        eq(6, events.size(), "no duplicate event on repeat disable");

        // DISABLE via null, malformed payload, empty backend query, and unbound backend.
        check(nsb.syncShaderState(rawOld, target, 1, 2), "re-enable old before null");
        check(nsb.syncShaderState((byte[]) null, target, 1, 2), "null disables");
        check(!nsb.isOldLightingDisabled(), "null clears oldLighting");
        check("false:false".equals(events.get(events.size() - 1)), "null fires false:false");

        check(nsb.syncShaderState(rawAo, target, 1, 2), "re-enable ao before malformed");
        check(nsb.syncShaderState(new byte[64], target, 1, 2), "malformed disables");
        check(!nsb.isSeparateAoEnabled(), "malformed clears separateAo");
        check("false:false".equals(events.get(events.size() - 1)), "malformed fires false:false");

        backend.shaderStateResponse = rawOld;
        check(nsb.syncShaderState(backend, target, 1, 2), "backend enable old");
        backend.shaderStateResponse = null;
        check(nsb.syncShaderState(backend, target, 1, 2), "backend empty disables");
        check(!nsb.isOldLightingDisabled(), "backend empty clears oldLighting");
        check("false:false".equals(events.get(events.size() - 1)), "backend empty fires false:false");

        backend.shaderStateResponse = rawAo;
        check(nsb.syncShaderState(backend, target, 1, 2), "backend enable ao");
        backend.bound = false;
        check(nsb.syncShaderState(backend, target, 1, 2), "unbound backend disables");
        check(!nsb.isSeparateAoEnabled(), "unbound backend clears separateAo");
        check("false:false".equals(events.get(events.size() - 1)), "unbound fires false:false");
        backend.bound = true;

        // Composite-only transitions notify listener without activating pipeline.
        int beforeComp = events.size();
        byte[] compOld = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        byte[] compAo = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true, fOld, 1024, 0, 0, 0, null, compOld, 0);
        ShaderState.encode(true, fAo, 1024, 0, 0, 0, null, compAo, 0);
        check(!nsb.syncShaderState(compOld, target, 1, 2), "comp-only old does not activate pipeline");
        check(nsb.isOldLightingDisabled() && !nsb.isSeparateAoEnabled(), "comp-only old getters");
        eq(beforeComp + 1, events.size(), "comp-only old fired listener");
        check("true:false".equals(events.get(beforeComp)), "comp-only old event");
        check(!nsb.syncShaderState(compAo, target, 1, 2), "comp-only ao does not activate pipeline");
        check(!nsb.isOldLightingDisabled() && nsb.isSeparateAoEnabled(), "comp-only ao getters");
        eq(beforeComp + 2, events.size(), "comp-only ao fired listener");
        check("false:true".equals(events.get(beforeComp + 1)), "comp-only ao event");
        check(!nsb.syncShaderState((byte[]) null, target, 1, 2), "comp-only -> null skips pipeline disable");
        check(!nsb.isSeparateAoEnabled(), "comp-only -> null clears ao");
        eq(beforeComp + 3, events.size(), "comp-only -> null fired listener");
        check("false:false".equals(events.get(beforeComp + 2)), "comp-only -> null event");

        // Active -> composite-only retaining bit 4 keeps bit 4 without falsely firing false:false.
        check(nsb.syncShaderState(rawOld, target, 1, 2), "active old before comp-only");
        int afterActiveOld = events.size();
        check(nsb.syncShaderState(compOld, target, 1, 2), "active -> comp-only disables pipeline");
        check(nsb.isOldLightingDisabled(), "comp-only retains oldLighting");
        eq(afterActiveOld, events.size(), "no spurious clear when comp-only retains oldLighting");
        check(!nsb.syncShaderState((byte[]) null, target, 1, 2), "comp-only -> null after active");
        check(!nsb.isOldLightingDisabled(), "null clears retained comp-only oldLighting");
        eq(afterActiveOld + 1, events.size(), "null fires false:false after retained comp-only");

        // invalidateDeduplicationState preserves lighting flags; reset/invalidateStateCache clear and notify.
        check(nsb.syncShaderState(rawBoth, target, 1, 2), "enable both before invalidate");
        int beforeInv = events.size();
        nsb.invalidateDeduplicationState();
        check(nsb.isOldLightingDisabled() && nsb.isSeparateAoEnabled(), "invalidateDedup retains flags");
        eq(beforeInv, events.size(), "invalidateDedup does not fire listener");
        check(nsb.syncShaderState(rawBoth, target, 1, 2), "re-apply identical both after invalidateDedup");
        eq(beforeInv, events.size(), "identical re-apply does not refire listener");

        nsb.reset();
        check(!nsb.isOldLightingDisabled() && !nsb.isSeparateAoEnabled(), "reset clears flags");
        eq(beforeInv + 1, events.size(), "reset fires listener once");
        check("false:false".equals(events.get(beforeInv)), "reset fires false:false");
        nsb.reset();
        eq(beforeInv + 1, events.size(), "repeat reset does not refire listener");

        // Listener is preserved across reset and fires on invalidateStateCache.
        check(nsb.syncShaderState(rawOld, target, 1, 2), "re-enable old after reset");
        eq(beforeInv + 2, events.size(), "listener preserved across reset");
        check("true:false".equals(events.get(beforeInv + 1)), "re-enable event after reset");
        nsb.invalidateStateCache();
        check(!nsb.isOldLightingDisabled(), "invalidateStateCache clears flags");
        eq(beforeInv + 3, events.size(), "invalidateStateCache fires listener");
        check("false:false".equals(events.get(beforeInv + 2)), "invalidateStateCache fires false:false");

        // Clearing listener stops further events; installing late still notifies on reset.
        nsb.setLightingFlagsListener(null);
        check(nsb.syncShaderState(rawBoth, target, 1, 2), "enable both without listener");
        eq(beforeInv + 3, events.size(), "cleared listener receives nothing");
        nsb.setLightingFlagsListener(listener);
        nsb.reset();
        eq(beforeInv + 4, events.size(), "late-installed listener receives reset clear");
        check("false:false".equals(events.get(beforeInv + 3)), "late reset event false:false");
    }

    private static void testLightingFlagsListenerInvokedOutsideLocks() throws Exception {
        final NativeShaderBridge nsb = new NativeShaderBridge();
        final MockBackend backend = new MockBackend();
        final StateTarget noop = new StateTarget() {
            @Override
            public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
            }
        };
        int[] progs = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 404;
        final byte[] pktOld = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        final byte[] pktAo = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true,
                NativeShaderBridge.FLAG_GBUFFERS | NativeShaderBridge.FLAG_OLD_LIGHTING_DISABLED,
                1024, 10, 0, 0, progs, pktOld, 0);
        ShaderState.encode(true,
                NativeShaderBridge.FLAG_GBUFFERS | NativeShaderBridge.FLAG_SEPARATE_AO,
                1024, 10, 0, 0, progs, pktAo, 0);
        backend.shaderStateResponse = pktOld;

        // Verify a distinct thread can acquire stateLock, uniformLock, and queryLock during callback.
        assertListenerOutsideLocks("backend-sync", nsb, backend, noop, true, false, new Runnable() {
            @Override
            public void run() {
                check(nsb.syncShaderState(backend, noop, 1, 2), "backend sync applies pktOld");
            }
        });
        assertListenerOutsideLocks("raw-sync", nsb, backend, noop, false, true, new Runnable() {
            @Override
            public void run() {
                backend.shaderStateResponse = pktAo;
                check(nsb.syncShaderState(pktAo, noop, 1, 2), "raw sync applies pktAo");
            }
        });
        assertListenerOutsideLocks("disable-null", nsb, backend, noop, false, false, new Runnable() {
            @Override
            public void run() {
                backend.shaderStateResponse = null;
                check(nsb.syncShaderState((byte[]) null, noop, 1, 2), "null disable applies");
            }
        });
        backend.shaderStateResponse = pktOld;
        check(nsb.syncShaderState(pktOld, noop, 1, 2), "re-enable before reset lock check");
        assertListenerOutsideLocks("reset", nsb, backend, noop, false, false, new Runnable() {
            @Override
            public void run() {
                backend.shaderStateResponse = null;
                nsb.reset();
            }
        });
        backend.shaderStateResponse = pktAo;
        check(nsb.syncShaderState(pktAo, noop, 1, 2), "re-enable before invalidateStateCache lock check");
        assertListenerOutsideLocks("invalidateStateCache", nsb, backend, noop, false, false, new Runnable() {
            @Override
            public void run() {
                backend.shaderStateResponse = null;
                nsb.invalidateStateCache();
            }
        });

        // Re-entrant syncShaderState inside LightingFlagsListener completes cleanly in commit order.
        final List<String> reentrantEvents = new ArrayList<String>();
        final AtomicBoolean triggered = new AtomicBoolean(true);
        nsb.setLightingFlagsListener(new LightingFlagsListener() {
            @Override
            public void onLightingFlagsChanged(boolean oldLit, boolean sepAo) {
                reentrantEvents.add(oldLit + ":" + sepAo);
                if (triggered.compareAndSet(true, false)) {
                    check(nsb.syncShaderState(pktAo, noop, 1, 2), "re-entrant sync from listener accepted");
                }
            }
        });
        check(nsb.syncShaderState(pktOld, noop, 1, 2), "outer sync for re-entrant listener");
        check(reentrantEvents.equals(Arrays.asList("true:false", "false:true")),
                "re-entrant listener events delivered in commit order");
        check(!nsb.isOldLightingDisabled() && nsb.isSeparateAoEnabled(), "final getters match pktAo");
    }

    private static void assertListenerOutsideLocks(
            final String label,
            final NativeShaderBridge nsb,
            final MockBackend backend,
            final StateTarget noop,
            final boolean expectedOld,
            final boolean expectedAo,
            Runnable trigger) throws Exception {
        final AtomicInteger calls = new AtomicInteger();
        final AtomicReference<Throwable> probeErr = new AtomicReference<Throwable>();
        nsb.setLightingFlagsListener(new LightingFlagsListener() {
            @Override
            public void onLightingFlagsChanged(boolean oldLit, boolean sepAo) {
                if (calls.incrementAndGet() > 1) {
                    return;
                }
                check(oldLit == expectedOld, label + ": callback oldLit");
                check(sepAo == expectedAo, label + ": callback sepAo");
                check(nsb.isOldLightingDisabled() == expectedOld, label + ": getter oldLit inside callback");
                check(nsb.isSeparateAoEnabled() == expectedAo, label + ": getter sepAo inside callback");
                Thread probe = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            nsb.isOldLightingDisabled(); // stateLock
                            nsb.invalidateUniformCache(); // uniformLock
                            nsb.syncShaderState(backend, noop, 1, 2); // queryLock
                        } catch (Throwable t) {
                            probeErr.compareAndSet(null, t);
                        }
                    }
                }, "nsb-lock-probe-" + label);
                probe.setDaemon(true);
                probe.start();
                try {
                    probe.join(5_000L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    probeErr.compareAndSet(null, e);
                }
                if (probe.isAlive()) {
                    probeErr.compareAndSet(null, new AssertionError(label + ": lock held during listener callback"));
                }
            }
        });
        trigger.run();
        nsb.setLightingFlagsListener(null);
        eq(1, calls.get(), label + ": listener invoked once");
        if (probeErr.get() != null) {
            throw new AssertionError(label + ": probe failed", probeErr.get());
        }
    }

    private static void testReentrantUniformSinkBackendSyncDoesNotDeadlock() throws Exception {
        int[] progsA = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
        int[] progsB = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
        progsA[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 501;
        progsB[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 502;
        final byte[] pktA = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        final byte[] pktB = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true, NativeShaderBridge.FLAG_GBUFFERS, 1024, 10, 0, 0, progsA, pktA, 0);
        ShaderState.encode(true,
                NativeShaderBridge.FLAG_GBUFFERS | NativeShaderBridge.FLAG_OLD_LIGHTING_DISABLED,
                2048, 11, 0, 0, progsB, pktB, 0);

        // (a) Thread B holds queryLock and blocks on uniformLock in commitParsedSlice while Thread A is in writeMsfu.
        final HostDiagRing diag = new HostDiagRing();
        final NativeShaderBridge nsb = new NativeShaderBridge(diag);
        final MockBackend backend = new MockBackend();
        final RecordingTarget targetA = new RecordingTarget();
        final RecordingTarget targetB = new RecordingTarget();
        backend.shaderStateResponse = pktA;
        check(nsb.syncShaderState(backend, targetA, 1, 2), "initial sync pktA");
        eq(1, targetA.calls.size(), "initial apply count");

        final ShaderGbufferBridge gb = new ShaderGbufferBridge(new NoopGl());
        gb.setEnabled(true);
        populateMatrices(gb.getUniforms(), 70.0f);

        final CountDownLatch aInSink = new CountDownLatch(1);
        final CountDownLatch bInQuery = new CountDownLatch(1);
        final AtomicBoolean reentrantResult = new AtomicBoolean(true);
        final AtomicReference<Throwable> threadErr = new AtomicReference<Throwable>();
        final AtomicReference<Thread> threadBRef = new AtomicReference<Thread>();

        backend.shaderStateResponse = pktB;
        backend.onQuery = new Runnable() {
            @Override
            public void run() {
                bInQuery.countDown();
                try {
                    check(aInSink.await(5L, TimeUnit.SECONDS), "thread A entered sink while B in query");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    threadErr.compareAndSet(null, e);
                }
            }
        };

        nsb.setMsfuSink(new MsfuSink() {
            @Override
            public boolean writeMsfu(byte[] bytes, int offset, int length, ByteBuffer directView, long offHeapAddr) {
                aInSink.countDown();
                try {
                    Thread tb = threadBRef.get();
                    waitForBlocked(tb, 5_000_000_000L, "thread B blocked on uniformLock");
                    reentrantResult.set(nsb.syncShaderState(backend, targetA, 1, 2));
                } catch (Throwable t) {
                    threadErr.compareAndSet(null, t);
                }
                return true;
            }
        });

        Thread threadA = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    check(bInQuery.await(5L, TimeUnit.SECONDS), "thread B entered query before pushUniforms");
                    nsb.pushUniforms(gb, backend);
                } catch (Throwable t) {
                    threadErr.compareAndSet(null, t);
                }
            }
        }, "nsb-sink-deadlock-a");
        Thread threadB = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    nsb.syncShaderState(backend, targetB, 1, 2);
                } catch (Throwable t) {
                    threadErr.compareAndSet(null, t);
                }
            }
        }, "nsb-sink-deadlock-b");
        threadBRef.set(threadB);
        threadA.setDaemon(true);
        threadB.setDaemon(true);
        threadA.start();
        threadB.start();
        threadA.join(10_000L);
        threadB.join(10_000L);
        check(!threadA.isAlive() && !threadB.isAlive(), "no deadlock in query->uniform re-entrant sink sync");
        if (threadErr.get() != null) {
            throw new AssertionError("deadlock test (a) failed", threadErr.get());
        }
        check(!reentrantResult.get(), "re-entrant backend syncShaderState returned false");
        eq(1, targetA.calls.size(), "re-entrant backend sync did not apply to targetA");
        eq(1, targetB.calls.size(), "thread B applied pktB after uniformLock released");
        eq(2048, targetB.calls.get(0).shadowRes, "targetB received pktB shadowRes");
        boolean sawWarn = false;
        for (HostDiagRing.Entry entry : diag.snapshot()) {
            if ("SHADER_STATE_REENTRANT_SYNC".equals(entry.code())) {
                sawWarn = true;
                break;
            }
        }
        check(sawWarn, "SHADER_STATE_REENTRANT_SYNC warning recorded");

        // Next sync re-applies cleanly because re-entrant rejection armed forceStateReapply.
        backend.onQuery = null;
        check(nsb.syncShaderState(backend, targetA, 1, 2), "follow-up sync re-applies after rejection");
        eq(2, targetA.calls.size(), "targetA updated on follow-up sync");
        eq(2048, targetA.calls.get(1).shadowRes, "targetA received pktB");

        // (b) Unallocated offHeapQuery: Thread B blocks on uniformLock inside ensureOffHeapQueryBuffer.
        final NativeShaderBridge nsb2 = new NativeShaderBridge();
        final MockBackend backend2 = new MockBackend();
        backend2.shaderStateResponse = pktB;
        final RecordingTarget target2A = new RecordingTarget();
        final RecordingTarget target2B = new RecordingTarget();
        final CountDownLatch a2InSink = new CountDownLatch(1);
        final CountDownLatch b2Started = new CountDownLatch(1);
        final AtomicBoolean reentrant2 = new AtomicBoolean(true);
        final AtomicReference<Throwable> err2 = new AtomicReference<Throwable>();
        final AtomicReference<Thread> tb2Ref = new AtomicReference<Thread>();

        nsb2.setMsfuSink(new MsfuSink() {
            @Override
            public boolean writeMsfu(byte[] bytes, int offset, int length, ByteBuffer directView, long offHeapAddr) {
                a2InSink.countDown();
                try {
                    check(b2Started.await(5L, TimeUnit.SECONDS), "thread B2 started");
                    waitForBlocked(tb2Ref.get(), 5_000_000_000L, "thread B2 blocked on ensureOffHeapQueryBuffer");
                    reentrant2.set(nsb2.syncShaderState(backend2, target2A, 1, 2));
                    // Cache invalidation remains callable from the sink without deadlock.
                    nsb2.invalidateUniformCache();
                    nsb2.invalidateDeduplicationState();
                } catch (Throwable t) {
                    err2.compareAndSet(null, t);
                }
                return true;
            }
        });
        Thread ta2 = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    nsb2.pushUniforms(gb, null);
                } catch (Throwable t) {
                    err2.compareAndSet(null, t);
                }
            }
        }, "nsb-sink-alloc-a");
        Thread tb2 = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    check(a2InSink.await(5L, TimeUnit.SECONDS), "thread A2 entered sink");
                    b2Started.countDown();
                    nsb2.syncShaderState(backend2, target2B, 1, 2);
                } catch (Throwable t) {
                    err2.compareAndSet(null, t);
                }
            }
        }, "nsb-sink-alloc-b");
        tb2Ref.set(tb2);
        ta2.setDaemon(true);
        tb2.setDaemon(true);
        ta2.start();
        tb2.start();
        ta2.join(10_000L);
        tb2.join(10_000L);
        check(!ta2.isAlive() && !tb2.isAlive(), "no deadlock when offHeapQuery is unallocated");
        if (err2.get() != null) {
            throw new AssertionError("deadlock test (b) failed", err2.get());
        }
        check(!reentrant2.get(), "re-entrant backend sync (b) returned false");
        eq(0, target2A.calls.size(), "target2A untouched by rejected sync");
        eq(1, target2B.calls.size(), "target2B applied pktB");
        // tb2 acquired uniformLock and queried backend2 after ta2's rejection, so identical pktB deduplicates.
        check(!nsb2.syncShaderState(backend2, target2A, 1, 2), "post-rejection fresh query by tb2 satisfies dedup");
        // Single-threaded re-entrant rejection without a concurrent query arms forceStateReapply for the next sync.
        final AtomicBoolean reentrantSingle = new AtomicBoolean(true);
        final AtomicBoolean fireSingle = new AtomicBoolean(true);
        nsb2.setMsfuSink(new MsfuSink() {
            @Override
            public boolean writeMsfu(byte[] bytes, int offset, int length, ByteBuffer directView, long offHeapAddr) {
                if (fireSingle.compareAndSet(true, false)) {
                    reentrantSingle.set(nsb2.syncShaderState(backend2, target2A, 1, 2));
                }
                return true;
            }
        });
        check(nsb2.pushUniforms(gb, backend2), "single-threaded sink push succeeds");
        check(!reentrantSingle.get(), "single-threaded re-entrant backend sync returned false");
        check(nsb2.syncShaderState(backend2, target2A, 1, 2), "follow-up sync re-applies solely from rejection arm");
        eq(1, target2A.calls.size(), "target2A updated after single-threaded rejection");

        // (c) Re-entrant raw-byte syncShaderState and reset inside writeMsfu defer callbacks until pushUniforms exits.
        final NativeShaderBridge nsb3 = new NativeShaderBridge();
        final List<String> log3 = new ArrayList<String>();
        final StateTarget target3 = new StateTarget() {
            @Override
            public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
                log3.add("apply:" + en + ":" + sr);
            }
        };
        nsb3.setLightingFlagsListener(new LightingFlagsListener() {
            @Override
            public void onLightingFlagsChanged(boolean oldLit, boolean sepAo) {
                log3.add("light:" + oldLit + ":" + sepAo);
            }
        });
        final AtomicInteger sinkAppliesObserved = new AtomicInteger(-1);
        final AtomicBoolean fireRawInSink = new AtomicBoolean(true);
        nsb3.setMsfuSink(new MsfuSink() {
            @Override
            public boolean writeMsfu(byte[] bytes, int offset, int length, ByteBuffer directView, long offHeapAddr) {
                if (fireRawInSink.compareAndSet(true, false)) {
                    check(nsb3.syncShaderState(pktB, target3, 1, 2), "re-entrant raw sync committed");
                    nsb3.reset();
                    sinkAppliesObserved.set(log3.size());
                }
                return true;
            }
        });
        check(nsb3.pushUniforms(gb, null), "pushUniforms (c) succeeds");
        eq(0, sinkAppliesObserved.get(), "callbacks deferred while writeMsfu held uniformLock");
        check(log3.equals(Arrays.asList("apply:true:2048", "light:true:false", "light:false:false")),
                "deferred callbacks drained in commit order after uniformLock released");
    }

    private static void testCommitOrderedSingleDrainerPreventsStaleOverwrite() throws Exception {
        int[] progsA = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
        int[] progsB = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
        progsA[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 601;
        progsB[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 602;
        final byte[] pktA = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        final byte[] pktB = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true,
                NativeShaderBridge.FLAG_GBUFFERS | NativeShaderBridge.FLAG_OLD_LIGHTING_DISABLED,
                1024, 10, 0, 0, progsA, pktA, 0);
        ShaderState.encode(true,
                NativeShaderBridge.FLAG_GBUFFERS | NativeShaderBridge.FLAG_SEPARATE_AO,
                4096, 20, 0, 0, progsB, pktB, 0);

        // (a) Thread A pauses strictly between commit/unlock and drain; Thread B commits and drains both [A, B].
        final NativeShaderBridge nsb = new NativeShaderBridge();
        final List<Integer> appliedRes = new ArrayList<Integer>();
        final List<String> lightingEvents = new ArrayList<String>();
        final StateTarget target = new StateTarget() {
            @Override
            public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
                appliedRes.add(Integer.valueOf(sr));
            }
        };
        nsb.setLightingFlagsListener(new LightingFlagsListener() {
            @Override
            public void onLightingFlagsChanged(boolean oldLit, boolean sepAo) {
                lightingEvents.add(oldLit + ":" + sepAo);
            }
        });

        final CountDownLatch aCommitted = new CountDownLatch(1);
        final CountDownLatch allowADrain = new CountDownLatch(1);
        final AtomicBoolean pauseFirst = new AtomicBoolean(true);
        final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
        nsb.beforeDrainDispatchesForTest = new Runnable() {
            @Override
            public void run() {
                if (pauseFirst.compareAndSet(true, false)) {
                    aCommitted.countDown();
                    try {
                        check(allowADrain.await(5L, TimeUnit.SECONDS), "allowADrain signaled");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        err.compareAndSet(null, e);
                    }
                }
            }
        };

        Thread threadA = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    check(nsb.syncShaderState(pktA, target, 1, 2), "thread A sync pktA returned true");
                } catch (Throwable t) {
                    err.compareAndSet(null, t);
                }
            }
        }, "nsb-order-a");
        threadA.setDaemon(true);
        threadA.start();

        check(aCommitted.await(5L, TimeUnit.SECONDS), "thread A committed pktA");
        check(nsb.syncShaderState(pktB, target, 1, 2), "thread B sync pktB returned true");
        check(appliedRes.equals(Arrays.asList(Integer.valueOf(1024), Integer.valueOf(4096))),
                "thread B drained A then B in commit order");
        allowADrain.countDown();
        threadA.join(10_000L);
        nsb.beforeDrainDispatchesForTest = null;
        check(!threadA.isAlive(), "thread A finished");
        if (err.get() != null) {
            throw new AssertionError("commit-order test (a) failed", err.get());
        }
        check(appliedRes.equals(Arrays.asList(Integer.valueOf(1024), Integer.valueOf(4096))),
                "resuming thread A did not overwrite B with stale A");
        check(lightingEvents.equals(Arrays.asList("true:false", "false:true")),
                "lighting events delivered in commit order");
        check(!nsb.syncShaderState(pktB, target, 1, 2), "subsequent pktB deduplicated with target at B");

        // (b) Re-entrant syncShaderState inside StateTarget.apply defers B until A completes.
        final NativeShaderBridge nsb2 = new NativeShaderBridge();
        final List<Integer> order2 = new ArrayList<Integer>();
        final int[] currentBoundRes = new int[] { 0 };
        final AtomicBoolean reenter = new AtomicBoolean(true);
        final StateTarget[] target2Holder = new StateTarget[1];
        target2Holder[0] = new StateTarget() {
            @Override
            public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
                order2.add(Integer.valueOf(sr));
                if (reenter.compareAndSet(true, false)) {
                    check(nsb2.syncShaderState(pktB, target2Holder[0], 1, 2), "re-entrant pktB committed");
                }
                // Write after re-entrant call: single drainer guarantees B runs after A returns.
                currentBoundRes[0] = sr;
            }
        };
        check(nsb2.syncShaderState(pktA, target2Holder[0], 1, 2), "outer pktA committed");
        check(order2.equals(Arrays.asList(Integer.valueOf(1024), Integer.valueOf(4096))),
                "re-entrant order is [1024, 4096]");
        eq(4096, currentBoundRes[0], "final bound shadowRes is 4096 (not overwritten by A)");

        // (c) Exception during A.apply clears dispatchDraining so queued B drains on next sync.
        final NativeShaderBridge nsb3 = new NativeShaderBridge();
        final List<Integer> order3 = new ArrayList<Integer>();
        final AtomicBoolean failFirst = new AtomicBoolean(true);
        final StateTarget[] target3Holder = new StateTarget[1];
        target3Holder[0] = new StateTarget() {
            @Override
            public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
                order3.add(Integer.valueOf(sr));
                if (failFirst.compareAndSet(true, false)) {
                    check(nsb3.syncShaderState(pktB, target3Holder[0], 1, 2), "queue pktB before throw");
                    throw new IllegalStateException("boom");
                }
            }
        };
        boolean threw = false;
        try {
            nsb3.syncShaderState(pktA, target3Holder[0], 1, 2);
        } catch (IllegalStateException expected) {
            threw = "boom".equals(expected.getMessage());
        }
        check(threw, "callback exception propagated");
        check(!nsb3.syncShaderState(pktB, target3Holder[0], 1, 2), "steady pktB returns false while draining queued B");
        check(order3.equals(Arrays.asList(Integer.valueOf(1024), Integer.valueOf(4096))),
                "queued pktB drained cleanly after exception");

        // (d) Thread A paused inside apply(A) while Thread B commits B and returns non-blockingly.
        final NativeShaderBridge nsb4 = new NativeShaderBridge();
        final List<Integer> order4 = new ArrayList<Integer>();
        final List<String> light4 = new ArrayList<String>();
        final CountDownLatch inApplyA = new CountDownLatch(1);
        final CountDownLatch releaseApplyA = new CountDownLatch(1);
        final AtomicReference<Throwable> err4 = new AtomicReference<Throwable>();
        final StateTarget target4 = new StateTarget() {
            @Override
            public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
                order4.add(Integer.valueOf(sr));
                if (sr == 1024) {
                    inApplyA.countDown();
                    try {
                        check(releaseApplyA.await(5L, TimeUnit.SECONDS), "releaseApplyA signaled");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        err4.compareAndSet(null, e);
                    }
                }
            }
        };
        nsb4.setLightingFlagsListener(new LightingFlagsListener() {
            @Override
            public void onLightingFlagsChanged(boolean oldLit, boolean sepAo) {
                light4.add(oldLit + ":" + sepAo);
            }
        });
        Thread ta4 = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    check(nsb4.syncShaderState(pktA, target4, 1, 2), "ta4 applied pktA");
                } catch (Throwable t) {
                    err4.compareAndSet(null, t);
                }
            }
        }, "nsb-drainer-a");
        ta4.setDaemon(true);
        ta4.start();
        check(inApplyA.await(5L, TimeUnit.SECONDS), "ta4 entered apply(A)");
        check(nsb4.syncShaderState(pktB, target4, 1, 2), "thread B enqueued pktB without blocking on apply(A)");
        releaseApplyA.countDown();
        ta4.join(10_000L);
        check(!ta4.isAlive(), "ta4 finished draining pktB");
        if (err4.get() != null) {
            throw new AssertionError("commit-order test (d) failed", err4.get());
        }
        check(order4.equals(Arrays.asList(Integer.valueOf(1024), Integer.valueOf(4096))),
                "single drainer delivered [1024, 4096]");
        check(light4.equals(Arrays.asList("true:false", "false:true")),
                "single drainer delivered lighting events [true:false, false:true]");
    }

    private static void testDeferredRuntimeApplyPreservesFullyResolvedStages() throws Exception {
        Path tmp1 = Files.createTempDirectory("marrow-nsb-resolved-1");
        Path tmp2 = Files.createTempDirectory("marrow-nsb-resolved-2");
        HostCoreRuntime rt = null;
        HostCoreRuntime rtDirect = null;
        try {
            // (a) Deferred drain after onShaderFrameBegin restores syncingNativeShaderState=false
            //     must keep stageProgramsFullyResolved=true so absent child stages stay disabled.
            final MockBackend backend = new MockBackend();
            rt = new HostCoreRuntime(backend, tmp1, HostAbi.MC_1_21_1, true, false, false);
            rt.setGbufferGlCallbacksForTest(new NoopGl());
            rt.init(0x1234L);
            final NativeShaderBridge nsb = rt.nativeShaderBridge();

            int[] progs = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 104;
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 0;
            final byte[] compOnlyOld = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
            final byte[] terrainOnly = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
            ShaderState.encode(true, NativeShaderBridge.FLAG_OLD_LIGHTING_DISABLED,
                    1024, 0, 0, 0, null, compOnlyOld, 0);
            ShaderState.encode(true,
                    NativeShaderBridge.FLAG_GBUFFERS | NativeShaderBridge.FLAG_OLD_LIGHTING_DISABLED,
                    1024, 12, 0, 0, progs, terrainOnly, 0);

            final CountDownLatch inListener = new CountDownLatch(1);
            final CountDownLatch releaseListener = new CountDownLatch(1);
            final AtomicBoolean pausedOnce = new AtomicBoolean(true);
            final AtomicBoolean releasedInTime = new AtomicBoolean(false);
            final AtomicBoolean threadASynced = new AtomicBoolean(true);
            final AtomicReference<Throwable> threadAErr = new AtomicReference<Throwable>();
            nsb.setLightingFlagsListener(new LightingFlagsListener() {
                @Override
                public void onLightingFlagsChanged(boolean oldLit, boolean sepAo) {
                    if (pausedOnce.compareAndSet(true, false)) {
                        inListener.countDown();
                        try {
                            releasedInTime.set(releaseListener.await(5L, TimeUnit.SECONDS));
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            threadAErr.compareAndSet(null, e);
                        }
                    }
                }
            });

            final HostCoreRuntime fRt = rt;
            Thread drainer = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        threadASynced.set(nsb.syncShaderState(compOnlyOld, fRt));
                    } catch (Throwable t) {
                        threadAErr.compareAndSet(null, t);
                    }
                }
            }, "nsb-deferred-resolved");
            drainer.setDaemon(true);
            drainer.start();
            check(inListener.await(5L, TimeUnit.SECONDS), "drainer entered lighting listener");

            // Frame sync commits terrainOnly while drainer holds dispatchDraining, then returns
            // and restores HostCoreRuntime's internal syncingNativeShaderState flag to false.
            backend.shaderStateResponse = terrainOnly;
            long frameAddr = rt.hostFrame().address();
            rt.onFrameBegin(null);
            rt.onShaderFrameBegin(frameAddr);
            check(!rt.gbufferBridge().isEnabled(), "runtime apply remained deferred while listener ran");
            eq(1L, nsb.stateApplyCount(), "deferred native table committed once");

            releaseListener.countDown();
            drainer.join(10_000L);
            check(!drainer.isAlive(), "drainer finished");
            if (threadAErr.get() != null) {
                throw new AssertionError("drainer thread failed", threadAErr.get());
            }
            check(releasedInTime.get(), "listener release latch signaled");
            check(!threadASynced.get(), "composite-only sync did not activate pipeline");
            check(rt.gbufferBridge().isEnabled(), "deferred runtime apply enabled bridge");
            check(rt.gbufferBridge().isStageProgramsFullyResolved(),
                    "deferred runtime apply preserved stageProgramsFullyResolved=true");
            eq(104, rt.gbufferBridge().getResolvedProgramId(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN),
                    "deferred terrain program bound");
            eq(0, rt.gbufferBridge().getResolvedProgramId(ShaderGbufferBridge.STAGE_GBUFFERS_WATER),
                    "deferred absent water stage stayed 0 instead of inheriting terrain");
            eq(ShaderGbufferBridge.STAGE_NONE,
                    rt.gbufferBridge().resolveStageId(ShaderGbufferBridge.STAGE_GBUFFERS_WATER),
                    "deferred absent water stage resolved to STAGE_NONE");

            // Identical follow-up poll deduplicates and preserves fully resolved state.
            rt.onFrameBegin(null);
            rt.onShaderFrameBegin(frameAddr);
            eq(1L, nsb.stateApplyCount(), "steady poll deduplicated after deferred apply");
            check(rt.gbufferBridge().isStageProgramsFullyResolved(), "steady poll kept fullyResolved=true");
            eq(0, rt.gbufferBridge().getResolvedProgramId(ShaderGbufferBridge.STAGE_GBUFFERS_WATER),
                    "steady poll kept absent water stage at 0");
            if (rt.gbufferBridge().isInFrame()) {
                rt.onShaderFrameEnd();
            }

            // Manual 9-arg setGbufferShaderPrograms remains sparse (fallback enabled).
            rt.setGbufferShaderPrograms(true, progs, 12, 0, 1024, 0, 0, 0, 0);
            check(!rt.gbufferBridge().isStageProgramsFullyResolved(),
                    "manual 9-arg setter remains sparse");
            eq(104, rt.gbufferBridge().getResolvedProgramId(ShaderGbufferBridge.STAGE_GBUFFERS_WATER),
                    "manual 9-arg setter still inherits terrain for water");

            // (b) Direct syncFrame(runtime) also passes fullyResolved=true for native wire tables.
            MockBackend backend2 = new MockBackend();
            backend2.shaderStateResponse = terrainOnly;
            rtDirect = new HostCoreRuntime(backend2, tmp2, HostAbi.MC_1_21_1, true, false, false);
            rtDirect.setGbufferGlCallbacksForTest(new NoopGl());
            NativeShaderBridge nsb2 = new NativeShaderBridge();
            check(nsb2.syncFrame(rtDirect), "direct syncFrame applied native table");
            check(rtDirect.gbufferBridge().isStageProgramsFullyResolved(),
                    "direct syncFrame sets stageProgramsFullyResolved=true");
            eq(0, rtDirect.gbufferBridge().getResolvedProgramId(ShaderGbufferBridge.STAGE_GBUFFERS_WATER),
                    "direct syncFrame kept absent water stage disabled");
        } finally {
            if (rt != null) {
                rt.shutdown();
            }
            if (rtDirect != null) {
                rtDirect.shutdown();
            }
            deleteRecursively(tmp1);
            deleteRecursively(tmp2);
        }
    }

    private static void testFailedApplyStillDeliversLightingNotification() {
        int[] progs = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 202;
        byte[] pktAo = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        byte[] pktOld = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true, NativeShaderBridge.FLAG_GBUFFERS | NativeShaderBridge.FLAG_SEPARATE_AO,
                1024, 10, 0, 0, progs, pktAo, 0);
        ShaderState.encode(true, NativeShaderBridge.FLAG_GBUFFERS | NativeShaderBridge.FLAG_OLD_LIGHTING_DISABLED,
                1024, 10, 0, 0, progs, pktOld, 0);

        final NativeShaderBridge nsb = new NativeShaderBridge();
        final List<String> events = new ArrayList<String>();
        final AtomicReference<RuntimeException> listenerFailure = new AtomicReference<RuntimeException>();
        nsb.setLightingFlagsListener(new LightingFlagsListener() {
            @Override
            public void onLightingFlagsChanged(boolean oldLit, boolean sepAo) {
                events.add(oldLit + ":" + sepAo);
                RuntimeException err = listenerFailure.getAndSet(null);
                if (err != null) {
                    throw err;
                }
            }
        });

        final AtomicBoolean targetEnabled = new AtomicBoolean(false);
        final AtomicReference<RuntimeException> applyRuntimeErr = new AtomicReference<RuntimeException>();
        final AtomicReference<AssertionError> applyAssertErr = new AtomicReference<AssertionError>();
        final StateTarget target = new StateTarget() {
            @Override
            public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
                targetEnabled.set(en);
                RuntimeException re = applyRuntimeErr.getAndSet(null);
                if (re != null) {
                    throw re;
                }
                AssertionError ae = applyAssertErr.getAndSet(null);
                if (ae != null) {
                    throw ae;
                }
            }
        };

        // (a) Disable throws IllegalStateException: listener still receives (false, false).
        check(nsb.syncShaderState(pktAo, target, 1, 2), "enable separate AO");
        check(nsb.isSeparateAoEnabled() && !nsb.isOldLightingDisabled(), "getters show separate AO");
        check(events.equals(Arrays.asList("false:true")), "initial lighting notification recorded");

        IllegalStateException disableEx = new IllegalStateException("disable-boom");
        applyRuntimeErr.set(disableEx);
        Throwable caught = null;
        try {
            nsb.syncShaderState((byte[]) null, target, 1, 2);
        } catch (Throwable t) {
            caught = t;
        }
        check(caught == disableEx, "disable IllegalStateException propagated unchanged");
        check(!targetEnabled.get(), "target disabled before throwing");
        check(!nsb.isSeparateAoEnabled() && !nsb.isOldLightingDisabled(), "getters cleared after failed disable");
        check(events.equals(Arrays.asList("false:true", "false:false")),
                "lighting clear (false, false) delivered despite IllegalStateException in disable");
        check(!nsb.syncShaderState((byte[]) null, target, 1, 2), "duplicate Off deduplicated");
        eq(2, events.size(), "duplicate Off did not emit extra lighting event");

        // (b) Disable throws AssertionError: listener still receives (false, false).
        check(nsb.syncShaderState(pktAo, target, 1, 2), "re-enable separate AO");
        AssertionError disableErr = new AssertionError("disable-assert");
        applyAssertErr.set(disableErr);
        caught = null;
        try {
            nsb.syncShaderState((byte[]) null, target, 1, 2);
        } catch (Throwable t) {
            caught = t;
        }
        check(caught == disableErr, "disable AssertionError propagated unchanged");
        check(events.equals(Arrays.asList("false:true", "false:false", "false:true", "false:false")),
                "lighting clear delivered despite AssertionError in disable");

        // (c) Both apply() and listener throw: primary failure is preserved and secondary suppressed.
        check(nsb.syncShaderState(pktAo, target, 1, 2), "re-enable before double failure");
        IllegalStateException primary = new IllegalStateException("primary-disable");
        IllegalArgumentException secondary = new IllegalArgumentException("secondary-listener");
        applyRuntimeErr.set(primary);
        listenerFailure.set(secondary);
        caught = null;
        try {
            nsb.syncShaderState((byte[]) null, target, 1, 2);
        } catch (Throwable t) {
            caught = t;
        }
        check(caught == primary, "primary disable failure preserved");
        eq(1, primary.getSuppressed().length, "one suppressed secondary listener failure");
        check(primary.getSuppressed()[0] == secondary, "secondary listener failure attached");
        check(events.equals(Arrays.asList(
                "false:true", "false:false", "false:true", "false:false", "false:true", "false:false")),
                "listener invoked even when both callbacks throw");

        // (d) Enable apply() throws while queuing a follow-up node: current lighting fires once and
        //     the queued follow-up node still drains on the next sync.
        final List<String> order = new ArrayList<String>();
        final NativeShaderBridge nsb2 = new NativeShaderBridge();
        nsb2.setLightingFlagsListener(new LightingFlagsListener() {
            @Override
            public void onLightingFlagsChanged(boolean oldLit, boolean sepAo) {
                order.add("light:" + oldLit + ":" + sepAo);
            }
        });
        final AtomicBoolean failEnable = new AtomicBoolean(true);
        final StateTarget[] holder = new StateTarget[1];
        final byte[] fPktAo = pktAo;
        holder[0] = new StateTarget() {
            @Override
            public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
                order.add("apply:" + en);
                if (failEnable.compareAndSet(true, false)) {
                    check(nsb2.syncShaderState(fPktAo, holder[0], 1, 2), "queue follow-up pktAo");
                    throw new IllegalStateException("enable-boom");
                }
            }
        };
        IllegalStateException enableCaught = null;
        try {
            nsb2.syncShaderState(pktOld, holder[0], 1, 2);
        } catch (IllegalStateException e) {
            enableCaught = e;
        }
        check(enableCaught != null && "enable-boom".equals(enableCaught.getMessage()),
                "enable failure propagated");
        check(order.equals(Arrays.asList("apply:true", "light:true:false")),
                "current node lighting delivered immediately after failed enable");
        check(!nsb2.syncShaderState(pktAo, holder[0], 1, 2), "steady pktAo drains queued follow-up");
        check(order.equals(Arrays.asList("apply:true", "light:true:false", "apply:true", "light:false:true")),
                "queued follow-up drained once without duplicating prior lighting notification");
    }

    private static void testBackendExceptionDrainsDeferredNotifications() throws Exception {
        int[] progs = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 303;
        final byte[] pktAo = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true, NativeShaderBridge.FLAG_GBUFFERS | NativeShaderBridge.FLAG_SEPARATE_AO,
                1024, 10, 0, 0, progs, pktAo, 0);

        final StateTarget noop = new StateTarget() {
            @Override
            public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
            }
        };

        // (a) backend.query() invalidates cache and throws: deferred clear drains immediately after unlock.
        final NativeShaderBridge nsbQ = new NativeShaderBridge();
        final MockBackend backendQ = new MockBackend();
        backendQ.shaderStateResponse = pktAo;
        final List<String> eventsQ = new ArrayList<String>();
        final AtomicReference<RuntimeException> listenerErrQ = new AtomicReference<RuntimeException>();
        final AtomicBoolean probeLocksQ = new AtomicBoolean(false);
        final AtomicReference<Throwable> probeErrQ = new AtomicReference<Throwable>();
        nsbQ.setLightingFlagsListener(new LightingFlagsListener() {
            @Override
            public void onLightingFlagsChanged(boolean oldLit, boolean sepAo) {
                eventsQ.add(oldLit + ":" + sepAo);
                if (probeLocksQ.compareAndSet(true, false)) {
                    Thread probe = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                nsbQ.isSeparateAoEnabled();
                                nsbQ.invalidateUniformCache();
                                nsbQ.syncShaderState(backendQ, noop, 1, 2);
                            } catch (Throwable t) {
                                probeErrQ.compareAndSet(null, t);
                            }
                        }
                    }, "nsb-exc-drain-probe");
                    probe.setDaemon(true);
                    probe.start();
                    try {
                        probe.join(5_000L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        probeErrQ.compareAndSet(null, e);
                    }
                    if (probe.isAlive()) {
                        probeErrQ.compareAndSet(null, new AssertionError("lock still held during exception drain"));
                    }
                }
                RuntimeException err = listenerErrQ.getAndSet(null);
                if (err != null) {
                    throw err;
                }
            }
        });
        check(nsbQ.syncShaderState(backendQ, noop, 1, 2), "initial query enabled separate AO");
        check(eventsQ.equals(Arrays.asList("false:true")), "initial query lighting event");

        final IllegalStateException queryEx = new IllegalStateException("query-boom");
        final AtomicBoolean deferredInsideQuery = new AtomicBoolean(false);
        backendQ.onQuery = new Runnable() {
            @Override
            public void run() {
                backendQ.onQuery = null;
                backendQ.shaderStateResponse = null;
                nsbQ.invalidateStateCache();
                deferredInsideQuery.set(eventsQ.size() == 1);
                throw queryEx;
            }
        };
        probeLocksQ.set(true);
        Throwable caught = null;
        try {
            nsbQ.syncShaderState(backendQ, noop, 1, 2);
        } catch (Throwable t) {
            caught = t;
        }
        check(caught == queryEx, "query exception propagated");
        check(deferredInsideQuery.get(), "clear remained deferred while queryLock was held");
        if (probeErrQ.get() != null) {
            throw new AssertionError("lock probe failed during query-exception drain", probeErrQ.get());
        }
        check(eventsQ.equals(Arrays.asList("false:true", "false:false")),
                "deferred clear drained immediately when backend.query threw");

        // (b) backend.query() throws and the drained listener also throws: suppress secondary failure.
        backendQ.shaderStateResponse = pktAo;
        check(nsbQ.syncShaderState(backendQ, noop, 1, 2), "re-enable before query double failure");
        final IllegalStateException queryPrimary = new IllegalStateException("query-primary");
        final IllegalArgumentException querySecondary = new IllegalArgumentException("query-drain-secondary");
        listenerErrQ.set(querySecondary);
        backendQ.onQuery = new Runnable() {
            @Override
            public void run() {
                backendQ.onQuery = null;
                nsbQ.invalidateStateCache();
                throw queryPrimary;
            }
        };
        caught = null;
        try {
            nsbQ.syncShaderState(backendQ, noop, 1, 2);
        } catch (Throwable t) {
            caught = t;
        }
        check(caught == queryPrimary, "query primary exception preserved over drain failure");
        eq(1, queryPrimary.getSuppressed().length, "one suppressed drain failure on query exception");
        check(queryPrimary.getSuppressed()[0] == querySecondary, "drain failure attached to query exception");

        // (c) backend.setConfig() via pushUniforms(bridge, backend) calls reset() and throws.
        final NativeShaderBridge nsbU = new NativeShaderBridge();
        final MockBackend backendU = new MockBackend();
        final List<String> eventsU = new ArrayList<String>();
        final AtomicReference<RuntimeException> listenerErrU = new AtomicReference<RuntimeException>();
        nsbU.setLightingFlagsListener(new LightingFlagsListener() {
            @Override
            public void onLightingFlagsChanged(boolean oldLit, boolean sepAo) {
                eventsU.add(oldLit + ":" + sepAo);
                RuntimeException err = listenerErrU.getAndSet(null);
                if (err != null) {
                    throw err;
                }
            }
        });
        ShaderGbufferBridge gb = new ShaderGbufferBridge(new NoopGl());
        gb.setStagePrograms(progs);
        gb.setEnabled(true);
        populateMatrices(gb.getUniforms(), 70.0f);
        check(nsbU.syncShaderState(pktAo, noop, 1, 2), "enable separate AO before pushUniforms(bridge, backend)");

        final IllegalStateException cfgEx = new IllegalStateException("setConfig-boom");
        final AtomicBoolean deferredInsideCfg = new AtomicBoolean(false);
        backendU.onSetConfig = new Runnable() {
            @Override
            public void run() {
                backendU.onSetConfig = null;
                nsbU.reset();
                deferredInsideCfg.set(eventsU.size() == 1);
                throw cfgEx;
            }
        };
        caught = null;
        try {
            nsbU.pushUniforms(gb, backendU);
        } catch (Throwable t) {
            caught = t;
        }
        check(caught == cfgEx, "setConfig exception propagated from pushUniforms(bridge, backend)");
        check(deferredInsideCfg.get(), "reset clear remained deferred while uniformLock was held");
        check(eventsU.equals(Arrays.asList("false:true", "false:false")),
                "reset clear drained immediately when setConfig threw in pushUniforms(bridge, backend)");

        // (d) backend.setConfig() via pushUniforms(runtime) calls reset() and throws (with secondary failure).
        Path tmp = Files.createTempDirectory("marrow-nsb-exc-rt");
        HostCoreRuntime rt = null;
        try {
            final MockBackend backendR = new MockBackend();
            rt = new HostCoreRuntime(backendR, tmp, HostAbi.MC_1_21_1, true, false, false);
            rt.setGbufferGlCallbacksForTest(new NoopGl());
            writeMat4(rt.hostFrame(), HostAbi.HF_GBUFFER_PROJ,
                    makePerspective(70.0f, 16.0f / 9.0f, 0.05f, 512.0f));
            writeMat4(rt.hostFrame(), HostAbi.HF_GBUFFER_MV, makeIdentity());

            final NativeShaderBridge nsbR = new NativeShaderBridge();
            final List<String> eventsR = new ArrayList<String>();
            final AtomicReference<RuntimeException> listenerErrR = new AtomicReference<RuntimeException>();
            nsbR.setLightingFlagsListener(new LightingFlagsListener() {
                @Override
                public void onLightingFlagsChanged(boolean oldLit, boolean sepAo) {
                    eventsR.add(oldLit + ":" + sepAo);
                    RuntimeException err = listenerErrR.getAndSet(null);
                    if (err != null) {
                        throw err;
                    }
                }
            });
            check(nsbR.syncShaderState(pktAo, rt), "enable runtime before pushUniforms(runtime)");
            final AssertionError rtCfgErr = new AssertionError("setConfig-rt-assert");
            final IllegalArgumentException rtDrainErr = new IllegalArgumentException("setConfig-rt-drain");
            listenerErrR.set(rtDrainErr);
            backendR.onSetConfig = new Runnable() {
                @Override
                public void run() {
                    backendR.onSetConfig = null;
                    nsbR.reset();
                    throw rtCfgErr;
                }
            };
            caught = null;
            try {
                nsbR.pushUniforms(rt);
            } catch (Throwable t) {
                caught = t;
            }
            check(caught == rtCfgErr, "setConfig AssertionError propagated from pushUniforms(runtime)");
            eq(1, rtCfgErr.getSuppressed().length, "one suppressed drain failure on runtime pushUniforms");
            check(rtCfgErr.getSuppressed()[0] == rtDrainErr, "drain failure attached to runtime pushUniforms");
            check(eventsR.equals(Arrays.asList("false:true", "false:false")),
                    "reset clear drained immediately when setConfig threw in pushUniforms(runtime)");
        } finally {
            if (rt != null) {
                rt.shutdown();
            }
            deleteRecursively(tmp);
        }
    }

    private static void testReentrantSyncFrameQueuesUniformUploadAfterApply() throws Exception {
        Path tmp1 = Files.createTempDirectory("marrow-nsb-syncframe-1");
        Path tmp2 = Files.createTempDirectory("marrow-nsb-syncframe-2");
        HostCoreRuntime rt = null;
        HostCoreRuntime rtConc = null;
        try {
            int[] progs = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 104;
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 0;
            byte[] compOnlyOld = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
            final byte[] activeAo = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
            ShaderState.encode(true, NativeShaderBridge.FLAG_OLD_LIGHTING_DISABLED,
                    1024, 0, 0, 0, null, compOnlyOld, 0);
            ShaderState.encode(true,
                    NativeShaderBridge.FLAG_GBUFFERS | NativeShaderBridge.FLAG_SEPARATE_AO,
                    2048, 14, 0, 0, progs, activeAo, 0);

            // (a) Re-entrant syncFrame(runtime) from a composite-only lighting listener while the
            //     G-buffer bridge is still disabled queues its MSFU push right after the deferred apply.
            final MockBackend backend = new MockBackend();
            rt = new HostCoreRuntime(backend, tmp1, HostAbi.MC_1_21_1, true, false, false);
            rt.setGbufferGlCallbacksForTest(new NoopGl());
            float[] proj = makePerspective(70.0f, 16.0f / 9.0f, 0.05f, 512.0f);
            float[] mv = makeIdentity();
            writeMat4(rt.hostFrame(), HostAbi.HF_GBUFFER_PROJ, proj);
            writeMat4(rt.hostFrame(), HostAbi.HF_GBUFFER_MV, mv);

            final NativeShaderBridge nsb = new NativeShaderBridge();
            nsb.setRequirePopulatedProjection(true);
            final List<String> trace = new ArrayList<String>();
            final AtomicBoolean entered = new AtomicBoolean(true);
            final AtomicBoolean nestedResult = new AtomicBoolean(false);
            final AtomicBoolean enabledAfterNested = new AtomicBoolean(true);
            final AtomicInteger pushesAfterNested = new AtomicInteger(-1);
            final HostCoreRuntime fRt = rt;
            backend.onSetConfig = new Runnable() {
                @Override
                public void run() {
                    trace.add("setConfig:enabled=" + fRt.gbufferBridge().isEnabled());
                }
            };
            nsb.setLightingFlagsListener(new LightingFlagsListener() {
                @Override
                public void onLightingFlagsChanged(boolean oldLit, boolean sepAo) {
                    trace.add("light:" + oldLit + ":" + sepAo);
                    if (entered.compareAndSet(true, false)) {
                        backend.shaderStateResponse = activeAo;
                        nestedResult.set(nsb.syncFrame(fRt));
                        enabledAfterNested.set(fRt.gbufferBridge().isEnabled());
                        pushesAfterNested.set((int) nsb.uniformPushCount());
                    }
                }
            });

            check(!rt.gbufferBridge().isEnabled(), "bridge initially disabled");
            check(!nsb.syncShaderState(compOnlyOld, rt), "composite-only outer sync does not activate pipeline");
            check(nestedResult.get(), "nested syncFrame returned true");
            check(!enabledAfterNested.get(), "enable stayed queued until outer drainer resumed");
            eq(0, pushesAfterNested.get(), "uniform push waited for deferred enable instead of skipping early");
            check(rt.gbufferBridge().isEnabled(), "outer drainer enabled runtime bridge");
            eq(1L, nsb.stateApplyCount(), "active pack applied once");
            eq(1L, nsb.uniformPushCount(), "first uniform upload completed after deferred apply");
            eq(0L, nsb.uniformSkipCount(), "no skipped uniform upload");
            eq(1, backend.setConfigCalls.get(), "backend received exactly one MSFU upload");
            check(rt.gbufferBridge().isStageProgramsFullyResolved(), "deferred syncFrame preserved fullyResolved");
            eq(0, rt.gbufferBridge().getResolvedProgramId(ShaderGbufferBridge.STAGE_GBUFFERS_WATER),
                    "deferred syncFrame kept absent water stage disabled");
            check(trace.equals(Arrays.asList("light:true:false", "setConfig:enabled=true", "light:false:true")),
                    "deferred uniform upload ran immediately after runtime apply enabled bridge");
            check(!nsb.syncFrame(rt), "steady syncFrame deduplicates both state and MSFU");
            eq(1L, nsb.uniformPushCount(), "steady syncFrame did not re-upload");

            // (b) Non-deferred syncFrame(runtime) keeps direct push after apply + lighting listener.
            backend.shaderStateResponse = null;
            check(nsb.syncFrame(rt), "disable runtime before direct syncFrame test");
            trace.clear();
            backend.shaderStateResponse = activeAo;
            check(nsb.syncFrame(rt), "direct syncFrame enabled and pushed");
            eq(2L, nsb.uniformPushCount(), "direct syncFrame uploaded once");
            check(trace.equals(Arrays.asList("light:false:true", "setConfig:enabled=true")),
                    "direct syncFrame kept lighting notification before direct uniform push");
            populateMatrices(rt.gbufferBridge().getUniforms(), 90.0f);
            check(nsb.syncFrame(rt), "steady syncFrame uploads updated projection directly");
            eq(3L, nsb.uniformPushCount(), "updated projection uploaded");

            // (c) Concurrent syncFrame(runtime) while another thread holds dispatchDraining also uploads.
            final MockBackend backend2 = new MockBackend();
            rtConc = new HostCoreRuntime(backend2, tmp2, HostAbi.MC_1_21_1, true, false, false);
            rtConc.setGbufferGlCallbacksForTest(new NoopGl());
            writeMat4(rtConc.hostFrame(), HostAbi.HF_GBUFFER_PROJ, proj);
            writeMat4(rtConc.hostFrame(), HostAbi.HF_GBUFFER_MV, mv);
            final NativeShaderBridge nsb2 = new NativeShaderBridge();
            nsb2.setRequirePopulatedProjection(true);
            final CountDownLatch inListener = new CountDownLatch(1);
            final CountDownLatch releaseListener = new CountDownLatch(1);
            final AtomicBoolean pausedOnce = new AtomicBoolean(true);
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            nsb2.setLightingFlagsListener(new LightingFlagsListener() {
                @Override
                public void onLightingFlagsChanged(boolean oldLit, boolean sepAo) {
                    if (pausedOnce.compareAndSet(true, false)) {
                        inListener.countDown();
                        try {
                            releaseListener.await(5L, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            err.compareAndSet(null, e);
                        }
                    }
                }
            });
            final byte[] fCompOnly = compOnlyOld;
            final HostCoreRuntime fRt2 = rtConc;
            Thread tDrainer = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        nsb2.syncShaderState(fCompOnly, fRt2);
                    } catch (Throwable t) {
                        err.compareAndSet(null, t);
                    }
                }
            }, "nsb-syncframe-drainer");
            tDrainer.setDaemon(true);
            tDrainer.start();
            check(inListener.await(5L, TimeUnit.SECONDS), "concurrent drainer entered listener");
            backend2.shaderStateResponse = activeAo;
            check(nsb2.syncFrame(rtConc), "concurrent syncFrame returned true without blocking");
            check(!rtConc.gbufferBridge().isEnabled(), "concurrent enable still deferred while drainer paused");
            releaseListener.countDown();
            tDrainer.join(10_000L);
            check(!tDrainer.isAlive(), "concurrent drainer finished");
            if (err.get() != null) {
                throw new AssertionError("concurrent drainer failed", err.get());
            }
            check(rtConc.gbufferBridge().isEnabled(), "concurrent drainer enabled bridge");
            eq(1L, nsb2.uniformPushCount(), "concurrent drainer uploaded deferred first MSFU");
        } finally {
            if (rt != null) {
                rt.shutdown();
            }
            if (rtConc != null) {
                rtConc.shutdown();
            }
            deleteRecursively(tmp1);
            deleteRecursively(tmp2);
        }
    }

    private static void testDeferredBindingChangesEachUploadIdenticalUniforms() throws Exception {
        Path tmp1 = Files.createTempDirectory("marrow-nsb-def-bind-1");
        Path tmp2 = Files.createTempDirectory("marrow-nsb-def-bind-2");
        Path tmp3 = Files.createTempDirectory("marrow-nsb-def-bind-3");
        HostCoreRuntime rt1 = null;
        HostCoreRuntime rt2 = null;
        HostCoreRuntime rt3 = null;
        try {
            int[] progsA = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
            progsA[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 104;
            int[] progsB = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
            progsB[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 205;

            byte[] compOnlyOld = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
            final byte[] stateA = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
            final byte[] stateAClouds = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
            final byte[] stateB = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
            ShaderState.encode(true, NativeShaderBridge.FLAG_OLD_LIGHTING_DISABLED,
                    1024, 0, 0, 0, null, compOnlyOld, 0);
            ShaderState.encode(true, NativeShaderBridge.FLAG_GBUFFERS | NativeShaderBridge.FLAG_SEPARATE_AO,
                    2048, 14, 0, 0, progsA, stateA, 0);
            ShaderState.encode(true,
                    NativeShaderBridge.FLAG_GBUFFERS | NativeShaderBridge.FLAG_SEPARATE_AO
                            | NativeShaderBridge.FLAG_SUPPRESS_CLOUDS,
                    2048, 14, 0, 0, progsA, stateAClouds, 0);
            ShaderState.encode(true, NativeShaderBridge.FLAG_GBUFFERS | NativeShaderBridge.FLAG_SEPARATE_AO,
                    2048, 14, 0, 0, progsB, stateB, 0);

            float[] proj = makePerspective(70.0f, 16.0f / 9.0f, 0.05f, 512.0f);
            float[] mv = makeIdentity();

            // (a) Two deferred syncFrame calls with different terrain programs and identical uniforms
            //     must each upload once when the queue drains.
            final MockBackend b1 = new MockBackend();
            rt1 = new HostCoreRuntime(b1, tmp1, HostAbi.MC_1_21_1, true, false, false);
            rt1.setGbufferGlCallbacksForTest(new NoopGl());
            writeMat4(rt1.hostFrame(), HostAbi.HF_GBUFFER_PROJ, proj);
            writeMat4(rt1.hostFrame(), HostAbi.HF_GBUFFER_MV, mv);

            final NativeShaderBridge nsb1 = new NativeShaderBridge();
            nsb1.setRequirePopulatedProjection(true);
            final List<String> trace1 = new ArrayList<String>();
            final AtomicBoolean fired1 = new AtomicBoolean(true);
            final HostCoreRuntime fRt1 = rt1;
            b1.onSetConfig = new Runnable() {
                @Override
                public void run() {
                    int terrain = fRt1.gbufferBridge().getResolvedProgramId(
                            ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
                    trace1.add("push:" + terrain);
                }
            };
            nsb1.setLightingFlagsListener(new LightingFlagsListener() {
                @Override
                public void onLightingFlagsChanged(boolean oldLit, boolean sepAo) {
                    if (fired1.compareAndSet(true, false)) {
                        b1.shaderStateResponse = stateA;
                        check(nsb1.syncFrame(fRt1), "first deferred syncFrame returned true");
                        b1.shaderStateResponse = stateB;
                        check(nsb1.syncFrame(fRt1), "second deferred syncFrame returned true");
                    }
                }
            });

            check(!nsb1.syncShaderState(compOnlyOld, rt1), "outer composite-only sync remains inactive");
            eq(2L, nsb1.stateApplyCount(), "both deferred binding states applied");
            eq(2L, nsb1.uniformPushCount(), "each deferred binding change uploaded uniforms");
            eq(0L, nsb1.uniformSkipCount(), "second deferred binding change was not deduplicated");
            eq(2, b1.setConfigCalls.get(), "backend received two MSFU uploads");
            check(trace1.equals(Arrays.asList("push:104", "push:205")),
                    "uploads ran after their respective terrain program bindings: " + trace1);
            check(!nsb1.syncFrame(rt1), "steady syncFrame after drain deduplicates");
            eq(2L, nsb1.uniformPushCount(), "steady syncFrame did not re-upload");
            eq(1L, nsb1.uniformSkipCount(), "steady syncFrame recorded one skip");

            // (b) A follow-up deferred syncFrame that toggles only FLAG_SUPPRESS_CLOUDS (no binding
            //     change) stays deduplicated when uniforms are unchanged.
            final MockBackend b2 = new MockBackend();
            rt2 = new HostCoreRuntime(b2, tmp2, HostAbi.MC_1_21_1, true, false, false);
            rt2.setGbufferGlCallbacksForTest(new NoopGl());
            writeMat4(rt2.hostFrame(), HostAbi.HF_GBUFFER_PROJ, proj);
            writeMat4(rt2.hostFrame(), HostAbi.HF_GBUFFER_MV, mv);

            final NativeShaderBridge nsb2 = new NativeShaderBridge();
            nsb2.setRequirePopulatedProjection(true);
            final AtomicBoolean fired2 = new AtomicBoolean(true);
            final HostCoreRuntime fRt2 = rt2;
            nsb2.setLightingFlagsListener(new LightingFlagsListener() {
                @Override
                public void onLightingFlagsChanged(boolean oldLit, boolean sepAo) {
                    if (fired2.compareAndSet(true, false)) {
                        b2.shaderStateResponse = stateA;
                        check(nsb2.syncFrame(fRt2), "first deferred syncFrame returned true");
                        b2.shaderStateResponse = stateAClouds;
                        check(nsb2.syncFrame(fRt2), "cloud-flag-only deferred syncFrame returned true");
                    }
                }
            });

            check(!nsb2.syncShaderState(compOnlyOld, rt2), "outer composite-only sync remains inactive (b)");
            eq(2L, nsb2.stateApplyCount(), "both states applied (b)");
            eq(1L, nsb2.uniformPushCount(), "non-binding flag toggle stayed deduplicated");
            eq(1L, nsb2.uniformSkipCount(), "non-binding flag toggle recorded one skip");

            // (c) Deferred syncFrame followed by deferred syncShaderState with new bindings leaves
            //     the uniform cache invalidated so the next syncFrame uploads for the new bindings.
            final MockBackend b3 = new MockBackend();
            rt3 = new HostCoreRuntime(b3, tmp3, HostAbi.MC_1_21_1, true, false, false);
            rt3.setGbufferGlCallbacksForTest(new NoopGl());
            writeMat4(rt3.hostFrame(), HostAbi.HF_GBUFFER_PROJ, proj);
            writeMat4(rt3.hostFrame(), HostAbi.HF_GBUFFER_MV, mv);

            final NativeShaderBridge nsb3 = new NativeShaderBridge();
            nsb3.setRequirePopulatedProjection(true);
            final List<String> trace3 = new ArrayList<String>();
            final AtomicBoolean fired3 = new AtomicBoolean(true);
            final HostCoreRuntime fRt3 = rt3;
            b3.onSetConfig = new Runnable() {
                @Override
                public void run() {
                    int terrain = fRt3.gbufferBridge().getResolvedProgramId(
                            ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
                    trace3.add("push:" + terrain);
                }
            };
            nsb3.setLightingFlagsListener(new LightingFlagsListener() {
                @Override
                public void onLightingFlagsChanged(boolean oldLit, boolean sepAo) {
                    if (fired3.compareAndSet(true, false)) {
                        b3.shaderStateResponse = stateA;
                        check(nsb3.syncFrame(fRt3), "deferred syncFrame returned true (c)");
                        b3.shaderStateResponse = stateB;
                        check(nsb3.syncShaderState(fRt3), "deferred syncShaderState returned true (c)");
                    }
                }
            });

            check(!nsb3.syncShaderState(compOnlyOld, rt3), "outer composite-only sync remains inactive (c)");
            eq(2L, nsb3.stateApplyCount(), "both states applied (c)");
            eq(1L, nsb3.uniformPushCount(), "only syncFrame pushed during drain (c)");
            check(nsb3.syncFrame(rt3), "subsequent syncFrame uploads after deferred state-only binding swap");
            eq(2L, nsb3.uniformPushCount(), "subsequent syncFrame uploaded for new terrain program");
            check(trace3.equals(Arrays.asList("push:104", "push:205")),
                    "subsequent upload ran after program 205 was bound: " + trace3);
        } finally {
            if (rt1 != null) {
                rt1.shutdown();
            }
            if (rt2 != null) {
                rt2.shutdown();
            }
            if (rt3 != null) {
                rt3.shutdown();
            }
            deleteRecursively(tmp1);
            deleteRecursively(tmp2);
            deleteRecursively(tmp3);
        }
    }

    private static void deleteRecursively(Path root) {
        if (root == null) {
            return;
        }
        java.io.File file = root.toFile();
        if (!file.exists()) {
            return;
        }
        java.io.File[] children = file.listFiles();
        if (children != null) {
            for (int i = 0; i < children.length; i++) {
                deleteRecursively(children[i].toPath());
            }
        }
        file.delete();
    }
    private static void waitForBlocked(Thread thread, long timeoutNs, String msg) {
        long deadline = System.nanoTime() + timeoutNs;
        while (thread == null || thread.getState() != Thread.State.BLOCKED) {
            if (System.nanoTime() - deadline > 0L) {
                throw new AssertionError("FAIL: timed out waiting for " + msg
                        + " (state=" + (thread != null ? thread.getState() : "null") + ")");
            }
            Thread.yield();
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
        volatile Runnable onSetConfig;
        volatile boolean bound = true;

        private synchronized HeapRegion find(long addr) {
            return regions.get(Long.valueOf(addr));
        }

        @Override public String backendName() { return "mock-nsb"; }
        @Override public long hostCapBit() { return HostAbi.HCAP_JNI_8; }
        @Override public boolean bind(String absDllPath) { return true; }
        @Override public boolean isBound() { return bound; }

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
            Runnable hook = this.onSetConfig;
            if (hook != null) {
                hook.run();
            }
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
