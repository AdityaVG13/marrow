package com.bloodstream.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

public class SelfTest {
    @TempDir Path tmp;

    private static final String SAMPLE_ATLAS = """
            [
              {
                "rank": 0, "id": "vanilla", "name": "Vanilla", "is_vanilla": true,
                "tagline": "Unmodified vanilla passthrough", "category": "vanilla", "source_bytes": 0
              },
              {
                "rank": 9, "id": "09_aurora-demo", "name": "Aurora Demo", "inspired_by": "Demo",
                "tagline": "Clean-room demo pack", "category": "stylized", "source_bytes": 3456,
                "palette": {
                  "sun_noon": "#FFE0C0", "sky_zenith_noon": [0.2, 0.4, 0.9],
                  "fog_day": {"hex": "#AACCEE"}, "water_shallow": "#2ab"
                },
                "optics": {
                  "sun_intensity": 1.6, "cloud_style": "layered", "tonemap": "agx",
                  "exposure": 1.15, "contrast": 1.1, "cel_bands": 4.5
                }
              }
            ]
            """;

    @Test
    void blobSizeMagicAndRoundTrip() {
        PackEntry e = new PackEntry(7, "demo-pack", "Demo Pack");
        e.inspiredBy = "Clean room";
        e.tagline = "Test";
        e.category = "stylized";
        e.sourceBytes = 4242;
        e.palette[0] = 0.25f;
        e.palette[101] = 0.75f;
        e.optics[PackEntry.OPT_EXPOSURE] = 1.33f;
        e.optics[PackEntry.OPT_TONEMAP] = 3f;

        byte[] blob = e.toBinaryBlob();
        assertEquals(640, blob.length);
        assertEquals('B', blob[0]);
        assertEquals('S', blob[1]);
        assertEquals('T', blob[2]);
        assertEquals('1', blob[3]);
        assertEquals(1, blob[4] & 0xff);
        assertEquals(7, blob[6] & 0xff);
        assertEquals(102, (blob[12] & 0xff) | ((blob[13] & 0xff) << 8));
        assertEquals(43, (blob[14] & 0xff) | ((blob[15] & 0xff) << 8));

        PackEntry back = PackEntry.fromBinaryBlob(blob);
        assertEquals(7, back.rank);
        assertEquals(4242, back.sourceBytes);
        assertFalse(back.isVanilla);
        assertArrayEquals(e.palette, back.palette, 0f);
        assertArrayEquals(e.optics, back.optics, 0f);

        byte[] tampered = blob.clone();
        tampered[100] ^= 0x01;
        assertThrows(IllegalArgumentException.class, () -> PackEntry.fromBinaryBlob(tampered));

        PackEntry vanilla = PackEntry.vanilla();
        assertEquals(0, vanilla.rank);
        assertTrue(vanilla.isVanilla);
        byte[] vb = vanilla.toBinaryBlob();
        assertEquals(640, vb.length);
        assertEquals(PackEntry.FLAG_VANILLA, vb[7] & 0xff);
        assertEquals(1, vb[4] & 0xff);
        assertEquals(0, vb[5] & 0xff);
        for (int i = 0; i < 24; i++) assertEquals(0, blob[616 + i]);
    }

    @Test
    void atlasLoadsFromPathAndStream() throws Exception {
        Path p = tmp.resolve("atlas.json");
        Files.writeString(p, SAMPLE_ATLAS, StandardCharsets.UTF_8);
        PackEntry[] packs = AtlasLoader.load(p);
        assertEquals(32, packs.length);
        assertEquals(0, packs[0].rank);
        assertTrue(packs[0].isVanilla);
        assertEquals("vanilla", packs[0].id);

        PackEntry e = packs[9];
        assertEquals(9, e.rank);
        assertEquals("09_aurora-demo", e.id);
        assertEquals("Aurora Demo", e.name);
        assertEquals("Demo", e.inspiredBy);
        assertEquals("Clean-room demo pack", e.tagline);
        assertEquals("stylized", e.category);
        assertEquals(3456, e.sourceBytes);
        assertFalse(e.isVanilla);
        assertEquals(1.0f, e.palette[PackEntry.PAL_SUN_NOON * 3], 0.002f);
        assertEquals(0.2f, e.palette[PackEntry.PAL_ZENITH_NOON * 3], 0.002f);
        assertEquals(0.9f, e.palette[PackEntry.PAL_ZENITH_NOON * 3 + 2], 0.002f);
        assertEquals(0xCC / 255f, e.palette[PackEntry.PAL_FOG_DAY * 3 + 1], 0.002f);
        assertEquals(0x22 / 255f, e.palette[PackEntry.PAL_WATER_SHALLOW * 3], 0.002f);
        assertEquals(1.6f, e.optics[PackEntry.OPT_SUN_INTENSITY], 0.001f);
        assertEquals(4f, e.optics[PackEntry.OPT_CLOUD_STYLE], 0.001f);
        assertEquals(3f, e.optics[PackEntry.OPT_TONEMAP], 0.001f);
        assertEquals(1.15f, e.optics[PackEntry.OPT_EXPOSURE], 0.001f);
        assertEquals(4.5f, e.optics[PackEntry.OPT_CEL_BANDS], 0.001f);
        // Unlisted slots are deterministic placeholders.
        assertEquals("slot-5", packs[5].id);
        assertEquals(31, packs[31].rank);

        PackEntry[] fromStream = AtlasLoader.load(new ByteArrayInputStream(SAMPLE_ATLAS.getBytes(StandardCharsets.UTF_8)));
        assertEquals(32, fromStream.length);
        assertEquals("Aurora Demo", fromStream[9].name);

        PackEntry[] fallback = AtlasLoader.loadOrDefault(tmp.resolve("missing.json"));
        assertEquals(32, fallback.length);
        assertTrue(fallback[0].isVanilla);
        assertFalse(fallback[1].isVanilla);
    }

    @Test
    void knobsJsonRoundTripAndNames() throws Exception {
        BloodKnobs k = new BloodKnobs();
        assertEquals(32, k.toFloatArray().length);
        assertEquals(6, BloodKnobs.TRANSITION_NAMES.length);
        assertEquals(5, BloodKnobs.PROFILE_NAMES.length);
        assertEquals(7, BloodKnobs.TONEMAP_NAMES.length);
        assertEquals(6, BloodKnobs.CLOUD_NAMES.length);
        assertEquals(6, BloodKnobs.RIM_NAMES.length);

        k.exposureMul = 1.21f;
        k.contrastMul = 0.93f;
        k.saturationMul = 1.17f;
        k.vibranceMul = 0.8f;
        k.sunIntensityMul = 1.4f;
        k.moonIntensityMul = 0.6f;
        k.ambientBoostMul = 1.2f;
        k.shadowStrengthMul = 0.7f;
        k.torchWarmth = 0.45f;
        k.emissiveGlowMul = 1.5f;
        k.temperature = -0.3f;
        k.tonemapOverride = 4;
        k.fogMul = 0.8f;
        k.fogStartAdd = 0.05f;
        k.cloudCoverageMul = 1.3f;
        k.cloudStyleOverride = 4;
        k.waterClarityMul = 1.1f;
        k.waterReflectMul = 0.9f;
        k.waterWaveAmpMul = 1.25f;
        k.foliageWaveAmpMul = 0.75f;
        k.auroraIntensityMul = 1.8f;
        k.starBrightnessMul = 1.6f;
        k.transitionMode = 3;
        k.transitionDuration = 0.9f;
        k.waveRadius = 310f;
        k.rimGlow = 1.4f;
        k.rimColor = 2;
        k.chromaticRipple = 0.35f;
        k.bloomMul = 1.1f;
        k.bloomThresholdMul = 0.95f;
        k.godrayMul = 0.8f;
        k.vignetteMul = 0.5f;
        k.celOverride = 5f;
        k.tiltOverride = 0.4f;
        k.splitX = 0.42f;
        k.splitScreen = true;
        k.timeTint = 0.2f;
        k.showHud = false;

        Path file = tmp.resolve("config/bloodstream.json");
        assertTrue(k.save(file));
        assertTrue(Files.isRegularFile(file));
        BloodKnobs loaded = BloodKnobs.load(file);
        assertArrayEquals(k.toFloatArray(), loaded.toFloatArray(), 0f);
        assertEquals(0.45f, loaded.torchWarmth, 1e-6f);
        assertEquals(4, loaded.tonemapOverride);
        assertEquals(3, loaded.transitionMode);
        assertEquals(2, loaded.rimColor);
        assertEquals(0.42f, loaded.splitX, 1e-6f);
        assertTrue(loaded.splitScreen);
        assertFalse(loaded.showHud);
        assertArrayEquals(BloodKnobs.RIM_COLORS[2], loaded.rimRgb(), 1e-6f);

        BloodKnobs copy = loaded.copy();
        copy.exposureMul = 9f;
        assertEquals(1.21f, loaded.exposureMul, 1e-6f);
        assertEquals(9f, copy.exposureMul, 1e-6f);

        loaded.reset();
        assertArrayEquals(new BloodKnobs().toFloatArray(), loaded.toFloatArray(), 0f);
        assertFalse(loaded.splitScreen);
        assertEquals(1, loaded.transitionMode);

        // Wrapper config ({"knobs": {...}}) also loads.
        Path wrapper = tmp.resolve("wrap.json");
        Files.writeString(wrapper, "{\"activePack\":3,\"knobs\":{\"exposureMul\":1.5,\"rimColor\":4}}");
        BloodKnobs w = BloodKnobs.load(wrapper);
        assertEquals(1.5f, w.exposureMul, 1e-6f);
        assertEquals(4, w.rimColor);
        assertEquals(1.0f, w.contrastMul, 1e-6f);
    }

    @Test
    void evaluatorIdentityFiniteAndTimeVariation() {
        float[] frame = new float[64];
        float[] style = new float[16];
        PackEntry vanilla = PackEntry.vanilla();
        BloodKnobs knobs = new BloodKnobs();
        knobs.exposureMul = 2.5f;
        knobs.temperature = 0.8f;
        knobs.tonemapOverride = 3;
        for (float t : new float[]{0f, 0.25f, 0.5f, 0.75f}) {
            for (int dim : new int[]{0, -1, 1}) {
                CpuFrameEvaluator.evaluateStatic(vanilla, t, 1f, dim, knobs, frame, style);
                assertTrue(CpuFrameEvaluator.isIdentity(frame, style), "slot 0 must stay exact identity");
            }
        }
        CpuFrameEvaluator.evaluateStatic(null, 0.3f, 0f, 0, knobs, frame, style);
        assertTrue(CpuFrameEvaluator.isIdentity(frame, style));

        BloodKnobs hot = new BloodKnobs();
        hot.exposureMul = 1.4f;
        hot.saturationMul = 1.3f;
        hot.temperature = -0.5f;
        hot.tonemapOverride = 3;
        hot.cloudStyleOverride = 4;
        hot.celOverride = 6f;
        hot.tiltOverride = 0.6f;
        PackEntry[] packs = AtlasLoader.defaultPacks();
        PackEntry custom = new PackEntry(5, "custom", "Custom");
        custom.palette[PackEntry.PAL_SUN_NOON * 3] = 0.9f;
        custom.optics[PackEntry.OPT_SUN_INTENSITY] = 1.8f;

        for (PackEntry e : packs) {
            for (float t : new float[]{0f, 0.13f, 0.25f, 0.4f, 0.5f, 0.6f, 0.75f, 0.9f}) {
                for (float rain : new float[]{0f, 0.5f, 1f}) {
                    for (int dim : new int[]{0, -1, 1}) {
                        CpuFrameEvaluator.evaluateStatic(e, t, rain, dim, hot, frame, style);
                        for (int i = 0; i < 64; i++) assertTrue(Float.isFinite(frame[i]), "non-finite frame " + i);
                        for (int i = 0; i < 16; i++) assertTrue(Float.isFinite(style[i]), "non-finite style " + i);
                        assertTrue(frame[56] >= 0f);
                        assertTrue(style[15] >= 0f && style[15] <= 5f);
                    }
                }
            }
        }

        // Time variation: dawn vs noon vs night differ on a real pack.
        PackEntry demo = packs[9];
        CpuFrameEvaluator.evaluateStatic(demo, 0.0f, 0f, 0, new BloodKnobs(), frame, style);
        float[] dawn = frame.clone();
        CpuFrameEvaluator.evaluateStatic(demo, 0.25f, 0f, 0, new BloodKnobs(), frame, style);
        float[] noon = frame.clone();
        CpuFrameEvaluator.evaluateStatic(demo, 0.75f, 0f, 0, new BloodKnobs(), frame, style);
        float[] night = frame.clone();
        assertNotEquals(dawn[1], noon[1], "sun colour must change dawn -> noon");
        assertNotEquals(noon[1], night[1], "sun colour must change noon -> night");
        // Rain desaturates and fogs.
        CpuFrameEvaluator.evaluateStatic(demo, 0.25f, 0f, 0, new BloodKnobs(), frame, style);
        float drySun = frame[4];
        CpuFrameEvaluator.evaluateStatic(demo, 0.25f, 1f, 0, new BloodKnobs(), frame, style);
        assertTrue(frame[23] > 0f, "rain must raise fog density");
        assertTrue(Float.isFinite(drySun));

        // Knob overrides reach the output.
        CpuFrameEvaluator.evaluateStatic(custom, 0.25f, 0f, 0, hot, frame, style);
        assertEquals(6f, style[3 * 4 + 0], 1e-6f);
        assertEquals(0.6f, style[3 * 4 + 1], 1e-6f);
        assertEquals(2f, style[3 * 4 + 3], 1e-6f); // ACES
        assertEquals(3f, style[0], 1e-6f); // cloudStyleOverride 4 -> layered (index 3)
        CpuFrameEvaluator.evaluateStatic(custom, 0.25f, 0.5f, -1, new BloodKnobs(), frame, style);
        assertEquals(0f, style[0], 1e-6f, "Nether clouds off");
        assertEquals(0f, frame[19], 1e-6f, "Nether stars off");
    }

    @Test
    void swapLatencyUnderOneMillisecond() {
        BloodState s = BloodState.get();
        s.resetForTests();
        s.init(null, null, null, null, null, NativeBloodBridge.disabled());
        s.selectPack(0, true);
        // Warm up JIT.
        for (int i = 0; i < 200; i++) s.selectPack((i % 31) + 1, false);
        long worst = 0L;
        for (int i = 0; i < 200; i++) {
            long t0 = System.nanoTime();
            s.selectPack((i % 31) + 1, (i & 1) == 0);
            long dt = System.nanoTime() - t0;
            assertTrue(s.lastSwapMs() < 1.0f, "swap reported " + s.lastSwapMs() + " ms");
            if (dt > worst) worst = dt;
        }
        assertTrue(worst < 1_000_000L, "worst swap " + (worst / 1e6) + " ms");
        s.resetForTests();
    }

    @Test
    void benchPercentilesAndJson() throws Exception {
        FrameBenchRecorder rec = new FrameBenchRecorder();
        rec.start("unit", 0, 100);
        assertFalse(rec.isDone());
        for (int i = 1; i <= 100; i++) rec.offerDeltaNanos(i * 1_000_000L);
        assertTrue(rec.isDone());
        assertEquals(100, rec.sampleCount());

        FrameBenchRecorder.BenchResult r = rec.finish(0.2f, 12.5f, 4.5f, false);
        assertEquals(100, r.sampleCount);
        assertEquals(50.5, r.avgMs, 1e-9);
        assertEquals(100.0 * 1e9 / (5050.0 * 1e6), r.avgFps, 1e-9);
        assertEquals(50.0, r.p50Ms, 1e-9);
        assertEquals(95.0, r.p95Ms, 1e-9);
        assertEquals(99.0, r.p99Ms, 1e-9);
        assertEquals(1.0, r.minMs, 1e-9);
        assertEquals(100.0, r.maxMs, 1e-9);
        assertEquals(20.0, r.medianFps, 1e-9);
        assertEquals(10.0, r.p1LowFps, 1e-9);
        assertEquals(0.2, r.swapMs, 1e-6);
        assertEquals(12.5, r.compileMs, 1e-6);
        assertEquals(4.5, r.evalUs, 1e-6);
        assertFalse(r.nativeActive);
        assertTrue(r.usedMemMb > 0.0);
        assertTrue(r.processCpuPct >= 0.0 && r.processCpuPct <= 100.0);

        Path out = tmp.resolve("bench.json");
        assertTrue(FrameBenchRecorder.writeJson(out, r));
        String json = Files.readString(out);
        assertTrue(json.contains("\"avgFps\""));
        assertTrue(json.contains("\"p1LowFps\""));
        assertTrue(json.contains("\"nativeActive\""));

        // Warmup discard + percentile rounding on 10 samples.
        rec.start("warm", 2, 10);
        rec.offerDeltaNanos(9_000_000_000L);
        rec.offerDeltaNanos(9_000_000_000L);
        for (int i = 1; i <= 10; i++) rec.offerDeltaNanos(i * 1_000_000L);
        assertTrue(rec.isDone());
        FrameBenchRecorder.BenchResult w = rec.finish();
        assertEquals(10, w.sampleCount);
        assertEquals(2, w.warmupFrames);
        assertEquals(5.5, w.avgMs, 1e-9);
        assertEquals(10.0, w.p99Ms, 1e-9);
        assertEquals(100.0, w.p1LowFps, 1e-9);

        // Rolling live window.
        rec.reset();
        for (int i = 0; i < 10; i++) rec.offerDeltaNanos(10_000_000L);
        assertEquals(100.0, rec.liveFps(), 1e-9);
        assertEquals(10.0, rec.liveAvgMs(), 1e-9);
        assertEquals(10.0, rec.liveP95Ms(), 1e-9);
        rec.reset();
        assertEquals(0.0, rec.liveFps(), 1e-9);
    }

    @Test
    void stateLifecycleConfigAndHotReloader() throws Exception {
        Path atlas = tmp.resolve("atlas.json");
        Files.writeString(atlas, SAMPLE_ATLAS, StandardCharsets.UTF_8);
        Path cfg = tmp.resolve("config/bloodstream.json");

        BloodState s = BloodState.get();
        s.resetForTests();
        s.init(atlas, cfg, null, null, null, NativeBloodBridge.disabled());
        assertEquals(32, s.packsSnapshot().length);
        assertFalse(s.nativeActive());
        assertEquals("Aurora Demo", s.getEntry(9).name);
        assertEquals("Vanilla", s.getActiveEntry().name);

        s.selectPack(9, true);
        s.selectPack(0, true);
        assertTrue(s.selectBySlug("aurora-demo", true));
        assertEquals(9, s.activePackIndex());
        assertTrue(s.lastSwapMs() < 1.0f);
        assertEquals(1.0f, s.transitionProgress(), 0f);

        s.cyclePack(1);
        assertEquals(10, s.activePackIndex());
        s.cyclePack(-1);
        assertEquals(9, s.activePackIndex());

        s.toggleOff();
        assertEquals(0, s.activePackIndex());
        s.toggleOff();
        assertEquals(9, s.activePackIndex());

        s.setVanillaPeek(true);
        s.updateFrame(0.25f, 0f, 0);
        float[] f = new float[64];
        float[] st = new float[16];
        s.copyFrame(f, st);
        assertTrue(CpuFrameEvaluator.isIdentity(f, st));
        s.setVanillaPeek(false);

        s.setProfile(3);
        assertEquals(3, s.profile());
        s.triggerTransition(2);
        assertEquals(2, s.knobs().transitionMode);
        assertTrue(s.transitionProgress() < 1.0f);
        s.updateFrame(0.25f, 0.3f, 0);
        s.copyFrame(f, st);
        s.copyPrevFrame(f, st);
        for (float v : f) assertTrue(Float.isFinite(v));
        for (float v : st) assertTrue(Float.isFinite(v));

        int pinned = s.pinSplitA();
        assertEquals(9, pinned);
        assertTrue(s.splitScreen());
        assertTrue(s.splitX() >= 0f);
        assertTrue(s.toggleSplitScreen() == false);
        assertTrue(s.splitX() < 0f);

        s.knobs().exposureMul = 1.37f;
        s.knobs().rimColor = 3;
        assertTrue(s.saveConfig());
        assertTrue(Files.isRegularFile(cfg));
        String saved = Files.readString(cfg);
        assertTrue(saved.contains("\"activePack\""));
        assertTrue(saved.contains("\"knobs\""));

        // Reload from config into a fresh state.
        s.resetForTests();
        s.init(atlas, cfg, null, null, null, NativeBloodBridge.disabled());
        assertEquals(9, s.activePackIndex());
        assertEquals(3, s.profile());
        assertEquals(1.37f, s.knobs().exposureMul, 1e-6f);
        assertEquals(3, s.knobs().rimColor);

        // Atlas dirty reload preserves active rank.
        Files.writeString(atlas, SAMPLE_ATLAS.replace("Aurora Demo", "Aurora Reloaded"), StandardCharsets.UTF_8);
        s.atlasDirty = true;
        assertTrue(s.reloadAtlasIfDirty());
        assertEquals("Aurora Reloaded", s.getEntry(9).name);
        assertEquals(9, s.activePackIndex());

        // Hot reloader registers, starts and closes without a CLI.
        Path shaders = tmp.resolve("bloodshaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("01_demo.blood"), "// test\n");
        BloodHotReloader hr = new BloodHotReloader(shaders, tmp.resolve("out"), null, s, 1, 50);
        hr.start();
        assertTrue(hr.isRunning());
        hr.requestCompile();
        Thread.sleep(120L);
        hr.close();
        assertFalse(hr.isRunning());
        s.resetForTests();
    }

    @Test
    void nativeBridgeDegradesGracefully() {
        NativeBloodBridge b = NativeBloodBridge.loadFromPath(Path.of("/nonexistent/libbloodstream.dylib"));
        assertFalse(b.available());
        assertFalse(b.lastError().isEmpty());
        float[] frame = new float[64];
        float[] style = new float[16];
        assertFalse(b.evalFrame(PackEntry.placeholder(3), 0.25f, 0f, 0, new BloodKnobs().toFloatArray(), frame, style));
        b.close();
        b.close();
        assertFalse(b.available());
        assertFalse(b.runCliCompile(null, null, null, 1));
    }
}
