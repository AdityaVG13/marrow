package com.bloodstream.neoforge;

import com.bloodstream.client.BloodstreamDrawerScreen;
import com.bloodstream.core.BloodKnobs;
import com.bloodstream.core.BloodState;
import com.bloodstream.core.FrameBenchRecorder;
import com.bloodstream.core.PackEntry;
import com.bloodstream.v2.BloodstreamProfiler;
import com.bloodstream.v2.BloodstreamV2State;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.logging.LogUtils;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.worldselection.WorldOpenFlows;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.stb.STBImageWrite;
import org.slf4j.Logger;

import java.lang.reflect.InvocationTargetException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Automated live E2E & 1-30 benchmark driver. ONLY active when -Dbloodstream.bench=true.
 *
 * Modes:
 *   vanilla     - bypass Bloodstream + Iris, measure pure vanilla baseline
 *   bloodstream - loop requested packs (0..30) with 0.00 ms instant swaps, write bs_<NN>_<slug>_<profile>.json
 *   iris        - loop irisList zips via reflection, measure reload wall time + fallback/error, write iris_<stem>.json
 *   showcase    - mid-transition frames, split-screen frames, B drawer all 4 tabs, 12-frame Pulse Wave burst,
 *                 and multi-shader pack stills
 */
public final class BloodstreamBenchDriver {
    private static final Logger LOG = LogUtils.getLogger();

    public static boolean isEnabled() {
        return Boolean.parseBoolean(System.getProperty("bloodstream.bench", "false"));
    }

    private enum Phase { INIT, OPEN_WORLD, WAIT_LEVEL, WAIT_CHUNKS, STABILIZE, NEXT_STEP, MEASURING, SHOWCASE, DONE }

    private static final class Step {
        int kind; // 0 vanilla, 1 bloodstream pack, 2 iris zip
        int packIdx = -1;
        String irisZip = "";
        String file = "";
        IrisInfo irisInfo = null;
        float swapMs = 0f;
    }

    private static final class ShowItem {
        int kind; // 0 transition shot, 1 split, 2 drawer, 3 burst, 4 pack shot
        int a = -1, b = -1, mode = 1, tab = 0;
        float pct = 0.5f;
        String name = "";
        boolean restart = false;
        boolean finishTrans = false;
        long time = -1L;
        int state = 0; // 0 pending, 1 waiting, 2 shot requested
        int wait = 0;
    }

    private static final class IrisInfo {
        boolean present;
        boolean ok;
        boolean fallback;
        float loadMs;
        String error = "";
    }

    private final Minecraft mc;
    private final BloodstreamPipeline pipeline;
    private final FrameBenchRecorder recorder;

    private Phase phase = Phase.INIT;
    private String mode = "bloodstream";
    private String packsSpec = "1";
    private String profileName = "pulse";
    private int profileIdx = 1;
    private String irisListPath = "";
    private int renderDistance = 12;
    private int warmup = 35;
    private int frames = 120;
    private Path outDir;
    private Path shotsDir;
    private boolean screenshots = true;
    private String worldName = "blood_bench";
    private long targetTime = 1500L;
    private boolean quit = true;

    private final List<Step> steps = new ArrayList<>();
    private int stepIndex = 0;
    private Step currentStep = null;
    private final JsonArray resultsJson = new JsonArray();
    private int completedSteps = 0;

    private final List<ShowItem> showItems = new ArrayList<>();
    private int showIndex = 0;
    private boolean burstActive = false;
    private int burstFrame = 0;
    private final List<String> shotLog = new ArrayList<>();

    private int waitTicks = 0;
    private int stabilizeTicks = 0;
    private int quitTicks = 0;
    private boolean quitRequested = false;
    private boolean teleported = false;
    private boolean customPos = false;
    private double spawnX = 0.5, spawnY = 96, spawnZ = 0.5;
    private float spawnYaw = -88.0f;
    private float spawnPitch = 5.0f;
    private int irisSettleTicks = 0;
    private boolean irisStarted = false;
    private boolean irisHudHidden = false;
    private boolean resume = false;

    public BloodstreamBenchDriver(Minecraft mc, BloodstreamPipeline pipeline, FrameBenchRecorder recorder) {
        this.mc = mc;
        this.pipeline = pipeline;
        this.recorder = recorder;
    }

    private static String prop(String key, String def) {
        String v = System.getProperty("bloodstream.bench." + key);
        return (v == null || v.isBlank()) ? def : v.trim();
    }

    private static int propInt(String key, int def) {
        try { return Integer.parseInt(prop(key, String.valueOf(def))); } catch (Exception e) { return def; }
    }

    private static long propLong(String key, long def) {
        try { return Long.parseLong(prop(key, String.valueOf(def))); } catch (Exception e) { return def; }
    }

    private static boolean propBool(String key, boolean def) {
        return Boolean.parseBoolean(prop(key, String.valueOf(def)));
    }

    /** Called once from the mod entrypoint on the client thread. */
    public void init() {
        Path gameDir = mc.gameDirectory.toPath().toAbsolutePath();
        mode = prop("mode", "bloodstream").toLowerCase(Locale.ROOT);
        if (!mode.equals("vanilla") && !mode.equals("iris") && !mode.equals("bloodstream") && !mode.equals("showcase")) {
            LOG.warn("[BloodstreamBench] Unknown mode '{}', using bloodstream", mode);
            mode = "bloodstream";
        }
        packsSpec = prop("packs", "1");
        irisListPath = prop("irisList", "");
        profileName = prop("profile", "pulse").toLowerCase(Locale.ROOT);
        profileIdx = parseProfile(profileName);
        profileName = BloodKnobs.PROFILE_NAMES[profileIdx].toLowerCase(Locale.ROOT);
        renderDistance = propInt("renderDistance", 12);
        warmup = Math.max(0, propInt("warmup", 35));
        frames = Math.max(1, propInt("frames", 120));
        String out = prop("outDir", gameDir.resolve("bloodstream-bench").toString());
        outDir = Path.of(out);
        if (!outDir.isAbsolute()) outDir = gameDir.resolve(outDir);
        outDir = outDir.toAbsolutePath().normalize();
        shotsDir = outDir.resolve("shots");
        screenshots = propBool("screenshots", true);
        worldName = prop("world", "blood_bench");
        targetTime = propLong("time", 1500L);
        quit = propBool("quit", true);
        resume = Boolean.parseBoolean(System.getProperty("bloodstream.bench.resume", "false"));
        if (mode.equals("iris")) {
            try {
                BloodState.get().knobs().showHud = false;
                irisHudHidden = true;
            } catch (Throwable ignored) {
                // hide via hook check as well
            }
        }
        try {
            Files.createDirectories(outDir);
            Files.createDirectories(shotsDir);
        } catch (Throwable t) {
            LOG.error("[BloodstreamBench] cannot create outDir {}", outDir, t);
        }
        String posSpec = prop("pos", "");
        if (!posSpec.isEmpty()) {
            String[] parts = posSpec.split(",");
            if (parts.length >= 3) {
                try {
                    spawnX = Double.parseDouble(parts[0].trim());
                    spawnY = Double.parseDouble(parts[1].trim());
                    spawnZ = Double.parseDouble(parts[2].trim());
                    if (parts.length >= 4) spawnYaw = Float.parseFloat(parts[3].trim());
                    if (parts.length >= 5) spawnPitch = Float.parseFloat(parts[4].trim());
                    customPos = true;
                } catch (Throwable t) {
                    LOG.warn("[BloodstreamBench] invalid -Dbloodstream.bench.pos '{}': {}", posSpec, t.toString());
                }
            }
        }
        String shadowCacheProp = System.getProperty("bloodstream.shadowCache");
        if (shadowCacheProp != null && !shadowCacheProp.isBlank()) {
            try {
                int scm = Math.max(0, Math.min(2, Integer.parseInt(shadowCacheProp.trim())));
                BloodState.get().knobs().shadowCacheMode = scm;
                LOG.info("[BloodstreamBench] shadowCache={} ({})", scm, BloodKnobs.SHADOW_CACHE_NAMES[scm]);
            } catch (Throwable ignored) {
                // keep knob default
            }
        }
        if (!mode.equals("vanilla") && !mode.equals("iris")) {
            BloodstreamProfiler.get().setBenchEnabled(true);
        }
        LOG.info("[BloodstreamBench] INIT mode={} packs={} profile={} rd={} warmup={} frames={} shots={} outDir={} world={} time={} quit={} pos={}",
                mode, packsSpec, profileName, renderDistance, warmup, frames, screenshots, outDir, worldName, targetTime, quit,
                customPos ? (spawnX + "," + spawnY + "," + spawnZ + "," + spawnYaw + "," + spawnPitch) : "auto");
    }

    private void bloodstream$setBypassed(boolean bypassed) {
        if (pipeline != null) pipeline.setBypassed(bypassed);
        BloodstreamV2State.setBypassed(bypassed);
    }

    public boolean isIrisMode() { return mode.equals("iris"); }
    public boolean hidesHud() { return irisHudHidden || mode.equals("iris"); }

    private static int parseProfile(String p) {
        return switch (p) {
            case "flash", "turbo", "0" -> 0;
            case "pulse", "zerocost", "1" -> 1;
            case "artery", "air60", "2" -> 2;
            case "crimson", "faithful", "3" -> 3;
            case "overdrive", "4" -> 4;
            default -> 1;
        };
    }

    // ------------------------------------------------------------------
    // Tick-driven state machine
    // ------------------------------------------------------------------

    public void tick() {
        try {
            switch (phase) {
                case INIT -> tickInit();
                case OPEN_WORLD -> tickOpenWorld();
                case WAIT_LEVEL -> tickWaitLevel();
                case WAIT_CHUNKS -> tickWaitChunks();
                case STABILIZE -> tickStabilize();
                case NEXT_STEP -> tickNextStep();
                case MEASURING -> tickMeasuring();
                case SHOWCASE -> tickShowcase();
                case DONE -> tickDone();
            }
            if (teleported) keepPlayerFrozen();
        } catch (Throwable t) {
            LOG.error("[BloodstreamBench] tick error in phase {}", phase, t);
        }
    }

    private void tickInit() {
        if (mc.screen == null && mc.level == null) return; // wait for title screen tick
        if (mc.options.pauseOnLostFocus) mc.options.pauseOnLostFocus = false;
        if (renderDistance > 0) {
            try {
                mc.options.renderDistance().set(Math.max(2, renderDistance));
                LOG.info("[BloodstreamBench] renderDistance -> {}", renderDistance);
            } catch (Throwable t) {
                LOG.warn("[BloodstreamBench] could not set renderDistance: {}", t.toString());
            }
        }
        BloodState state = BloodState.get();
        if (mode.equals("bloodstream")) {
            bloodstream$setBypassed(false);
            state.setProfile(profileIdx);
            if (state.hotReloader() != null) state.hotReloader().setProfile(profileIdx);
            state.snapTransition();
            disableIrisQuietly();
            buildBloodstreamSteps(state);
        } else if (mode.equals("showcase")) {
            bloodstream$setBypassed(false);
            state.setProfile(Math.max(1, profileIdx));
            state.snapTransition();
            disableIrisQuietly();
            buildShowcaseItems(state);
        } else if (mode.equals("iris")) {
            bloodstream$setBypassed(true);
            setVanillaFancyClouds();
            buildIrisSteps();
        } else {
            bloodstream$setBypassed(true);
            setVanillaFancyClouds();
            disableIrisQuietly();
            Step s = new Step();
            s.kind = 0;
            s.file = "vanilla";
            steps.add(s);
        }
        LOG.info("[BloodstreamBench] prepared {} step(s) for mode={}", steps.size() + showItems.size(), mode);
        phase = Phase.OPEN_WORLD;
        waitTicks = 0;
    }

    private void tickOpenWorld() {
        if (mc.level != null && mc.player != null) {
            phase = Phase.WAIT_LEVEL;
            waitTicks = 0;
            return;
        }
        WorldOpenFlows wof = mc.createWorldOpenFlows();
        Path save = mc.gameDirectory.toPath().resolve("saves").resolve(worldName);
        if (Files.isDirectory(save)) {
            LOG.info("[BloodstreamBench] opening existing world '{}'", worldName);
            wof.openWorld(worldName, () -> LOG.error("[BloodstreamBench] openWorld error for '{}'", worldName));
        } else {
            LOG.info("[BloodstreamBench] creating fresh Creative Peaceful world '{}' seed=888888", worldName);
            GameRules rules = new GameRules();
            LevelSettings settings = new LevelSettings(worldName, GameType.CREATIVE, false, Difficulty.PEACEFUL, true, rules, WorldDataConfiguration.DEFAULT);
            WorldOptions options = new WorldOptions(888888L, true, false);
            wof.createFreshLevel(worldName, settings, options, WorldPresets::createNormalWorldDimensions, mc.screen);
        }
        phase = Phase.WAIT_LEVEL;
        waitTicks = 0;
    }

    private void tickWaitLevel() {
        waitTicks++;
        boolean ready = mc.level != null && mc.player != null && mc.screen == null && mc.getSingleplayerServer() != null;
        if (ready && waitTicks > 5) {
            LOG.info("[BloodstreamBench] world loaded after {} ticks; configuring time/weather", waitTicks);
            configureServerWorld();
            phase = Phase.WAIT_CHUNKS;
            waitTicks = 0;
            return;
        }
        if (waitTicks > 6000) {
            LOG.error("[BloodstreamBench] timeout waiting for world '{}' to load (screen={}, level={})", worldName, mc.screen, mc.level);
            failAndQuit();
        }
    }

    private void tickWaitChunks() {
        configureServerWorld();
        waitTicks++;
        boolean ok = waitTicks > 10 && chunksAroundSpawn();
        if (ok || waitTicks >= 60) {
            chooseSpawnAndTeleport();
            teleported = true;
            phase = Phase.STABILIZE;
            stabilizeTicks = 0;
        }
    }

    private void tickStabilize() {
        configureServerWorld();
        keepPlayerFrozen();
        stabilizeTicks++;
        // Let Sodium compile visible chunks + integrated server settle before measuring.
        int need = renderDistance >= 24 ? 240 : 120;
        if (stabilizeTicks < need) return;
        LOG.info("[BloodstreamBench] stabilized at ({}, {}, {}) yaw={} pitch={} ticks={}", spawnX, spawnY, spawnZ, spawnYaw, spawnPitch, stabilizeTicks);
        if (mode.equals("showcase")) {
            phase = Phase.SHOWCASE;
            showIndex = 0;
        } else {
            phase = Phase.NEXT_STEP;
        }
    }

    private void setVanillaFancyClouds() {
        try {
            if (mc != null && mc.options != null) mc.options.cloudStatus().set(CloudStatus.FANCY);
        } catch (Throwable t) {
            LOG.warn("[BloodstreamBench] could not set CloudStatus.FANCY: {}", t.toString());
        }
    }

    private void tickMeasuring() {
        if (currentStep != null && currentStep.kind == 2 && !irisStarted) {
            irisSettleTicks++;
            boolean terrainComplete = sodiumTerrainRenderComplete();
            boolean enoughTicks = irisSettleTicks >= 120 && (terrainComplete || irisSettleTicks >= 200);
            if (enoughTicks) {
                irisStarted = true;
                recorder.start(currentStep.file, warmup, frames);
                LOG.info("[BloodstreamBench] MEASURE start {} after Iris settle ticks={} terrainComplete={} (warmup={}, frames={})",
                        currentStep.file, irisSettleTicks, terrainComplete, warmup, frames);
            } else if (irisSettleTicks == 120 && !terrainComplete) {
                LOG.info("[BloodstreamBench] Iris settle: {} ticks elapsed, waiting for Sodium terrain (max 200)", irisSettleTicks);
            }
        }
    }

    /** Reflectively polls SodiumWorldRenderer.instanceNullable().isTerrainRenderComplete(). */
    private boolean sodiumTerrainRenderComplete() {
        try {
            Class<?> cls = Class.forName("net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer");
            Object inst = cls.getMethod("instanceNullable").invoke(null);
            if (inst == null) return true;
            Object done = inst.getClass().getMethod("isTerrainRenderComplete").invoke(inst);
            return !(done instanceof Boolean b) || b;
        } catch (Throwable t) {
            return true;
        }
    }

    private void tickNextStep() {
        while (stepIndex < steps.size()) {
            Step candidate = steps.get(stepIndex++);
            if (mode.equals("iris") && resume && canResumeStep(candidate)) {
                LOG.info("[BloodstreamBench] SKIP {} (resume=true, existing valid result)", candidate.file);
                completedSteps++;
                try {
                    JsonObject prev = JsonParser.parseString(Files.readString(outDir.resolve(candidate.file + ".json"), StandardCharsets.UTF_8)).getAsJsonObject();
                    resultsJson.add(prev);
                } catch (Throwable ignored) {
                    // best effort summary
                }
                continue;
            }
            currentStep = candidate;
            try {
                startStep(currentStep);
                phase = Phase.MEASURING;
            } catch (Throwable t) {
                LOG.error("[BloodstreamBench] step {} failed to start (continuing sweep)", currentStep != null ? currentStep.file : "?", t);
                currentStep = null;
                phase = Phase.NEXT_STEP;
            }
            return;
        }
        finishAll();
    }

    private boolean canResumeStep(Step s) {
        try {
            Path p = outDir.resolve(s.file + ".json");
            if (!Files.isRegularFile(p)) return false;
            JsonObject o = JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
            int samples = o.has("samples") ? o.get("samples").getAsInt() : 0;
            String err = o.has("irisError") ? o.get("irisError").getAsString() : "";
            return samples >= frames && (err == null || err.isEmpty());
        } catch (Throwable t) {
            return false;
        }
    }

    private void tickDone() {
        if (!quit) return;
        if (!quitRequested) {
            quitRequested = true;
            quitTicks = 0;
            LOG.info("[BloodstreamBench] ALL DONE (mode={}, completed={}) - closing Minecraft", mode, completedSteps);
            try {
                mc.stop();
            } catch (Throwable t) {
                LOG.warn("[BloodstreamBench] mc.stop() failed: {}", t.toString());
            }
            return;
        }
        quitTicks++;
        if (quitTicks > 200) {
            LOG.warn("[BloodstreamBench] graceful stop timed out, forcing exit 0");
            System.exit(0);
        }
    }

    private void failAndQuit() {
        try {
            writeSummary(true, "timeout");
        } catch (Throwable ignored) {
            // best effort
        }
        phase = Phase.DONE;
    }

    // ------------------------------------------------------------------
    // World setup helpers
    // ------------------------------------------------------------------

    private void configureServerWorld() {
        try {
            IntegratedServer server = mc.getSingleplayerServer();
            if (server == null) return;
            ServerLevel sl = server.getLevel(Level.OVERWORLD);
            if (sl == null) return;
            GameRules rules = sl.getGameRules();
            rules.getRule(GameRules.RULE_DAYLIGHT).set(false, server);
            rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, server);
            if (sl.getDayTime() != targetTime) sl.setDayTime(targetTime);
            if (sl.isRaining() || sl.isThundering()) sl.setWeatherParameters(6000, 0, false, false);
        } catch (Throwable t) {
            LOG.warn("[BloodstreamBench] configureServerWorld failed: {}", t.toString());
        }
    }

    private boolean chunksAroundSpawn() {
        ClientLevel level = mc.level;
        if (level == null) return false;
        int[][] pts = {{0, 0}, {16, 0}, {-16, 0}, {0, 16}, {0, -16}, {24, 24}, {-24, -24}};
        for (int[] p : pts) {
            if (!level.hasChunkAt(new BlockPos(p[0], 80, p[1]))) return false;
        }
        return true;
    }

    private boolean nearWater(ClientLevel level, int cx, int cz, int h) {
        for (int r : new int[]{10, 20, 30}) {
            for (int dx = -r; dx <= r; dx += 10) {
                for (int dz = -r; dz <= r; dz += 10) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int px = cx + dx, pz = cz + dz;
                    if (!level.hasChunkAt(new BlockPos(px, h, pz))) continue;
                    int wh = level.getHeight(Heightmap.Types.WORLD_SURFACE, px, pz);
                    for (int dy = 1; dy <= 8; dy++) {
                        BlockPos pos = new BlockPos(px, wh - dy, pz);
                        if (level.getBlockState(pos).getFluidState().is(FluidTags.WATER)) return true;
                    }
                }
            }
        }
        return false;
    }

    private static final class SpawnChoice {
        final int x, y, z;
        final boolean water;
        SpawnChoice(int x, int y, int z, boolean water) {
            this.x = x; this.y = y; this.z = z; this.water = water;
        }
    }

    private static boolean waterNearServer(ServerLevel sl, int cx, int cz, int groundY, int rMin, int rMax) {
        for (int r = rMin; r <= rMax; r += 8) {
            int samples = Math.max(8, r / 2);
            for (int i = 0; i < samples; i++) {
                double a = (Math.PI * 2.0 * i) / samples;
                int px = cx + (int) Math.round(Math.cos(a) * r);
                int pz = cz + (int) Math.round(Math.sin(a) * r);
                sl.getChunk(px >> 4, pz >> 4);
                int wh = sl.getHeight(Heightmap.Types.WORLD_SURFACE, px, pz);
                if (wh < groundY - 10 || wh > groundY + 10) continue;
                if (sl.getBlockState(new BlockPos(px, wh - 1, pz)).getFluidState().is(FluidTags.WATER)) return true;
            }
        }
        return false;
    }

    /** Runs on the server thread: force-loads chunks around spawn and reads real WORLD_SURFACE heightmaps. */
    private static SpawnChoice findSpawnOnServer(ServerLevel sl) {
        BlockPos shared = sl.getSharedSpawnPos();
        int sx = shared.getX(), sz = shared.getZ();
        sl.getChunk(sx >> 4, sz >> 4);
        SpawnChoice bestWater = null;
        SpawnChoice bestDry = null;
        for (int r = 0; r <= 96; r += 16) {
            for (int dx = -r; dx <= r; dx += 16) {
                for (int dz = -r; dz <= r; dz += 16) {
                    if (r > 0 && Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int x = sx + dx, z = sz + dz;
                    sl.getChunk(x >> 4, z >> 4);
                    int h = sl.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
                    if (h < 63 || h > 160) continue;
                    BlockPos top = new BlockPos(x, h - 1, z);
                    if (sl.getBlockState(top).getFluidState().is(FluidTags.WATER)) continue;
                    if (!sl.canSeeSky(new BlockPos(x, h, z))) continue;
                    if (bestDry == null || h > bestDry.y) bestDry = new SpawnChoice(x, h, z, false);
                    if (bestWater == null && waterNearServer(sl, x, z, h, 16, 48)) {
                        bestWater = new SpawnChoice(x, h, z, true);
                    }
                }
            }
            if (bestWater != null) break; // nearest ring with open-sky dry spot + water nearby
        }
        return bestWater != null ? bestWater : bestDry;
    }

    private void chooseSpawnAndTeleport() {
        if (customPos) {
            LOG.info("[BloodstreamBench] custom spawn point ({}, {}, {}) yaw={} pitch={}", spawnX, spawnY, spawnZ, spawnYaw, spawnPitch);
            teleportPlayer();
            return;
        }
        ClientLevel level = mc.level;
        IntegratedServer server = mc.getSingleplayerServer();
        SpawnChoice choice = null;
        if (server != null) {
            ServerLevel sl = server.overworld();
            if (sl != null) {
                try {
                    choice = server.submit(() -> findSpawnOnServer(sl)).get(20, TimeUnit.SECONDS);
                } catch (Throwable t) {
                    LOG.warn("[BloodstreamBench] server-side spawn search failed: {}", t.toString());
                }
            }
        }
        if (choice == null && level != null) {
            int h = Math.max(63, level.getHeight(Heightmap.Types.WORLD_SURFACE, 0, 0));
            choice = new SpawnChoice(0, h, 0, false);
        }
        if (choice == null) choice = new SpawnChoice(0, 80, 0, false);
        spawnX = choice.x + 0.5;
        spawnZ = choice.z + 0.5;
        spawnY = choice.y + 14.0;
        LOG.info("[BloodstreamBench] spawn point ({}, {}, {}) groundY={} waterNearby={}", spawnX, spawnY, spawnZ, choice.y, choice.water);
        teleportPlayer();
    }

    private void teleportPlayer() {
        LocalPlayer p = mc.player;
        if (p == null) return;
        p.moveTo(spawnX, spawnY, spawnZ, spawnYaw, spawnPitch);
        p.setPos(spawnX, spawnY, spawnZ);
        p.setYRot(spawnYaw);
        p.setXRot(spawnPitch);
        p.yRotO = spawnYaw;
        p.xRotO = spawnPitch;
        p.yHeadRot = spawnYaw;
        p.yHeadRotO = spawnYaw;
        p.setDeltaMovement(0, 0, 0);
        p.fallDistance = 0f;
        Abilities ab = p.getAbilities();
        ab.flying = true;
        ab.mayfly = true;
        p.onUpdateAbilities();
        IntegratedServer server = mc.getSingleplayerServer();
        if (server != null) {
            ServerLevel sl = server.overworld();
            server.execute(() -> {
                if (sl == null) return;
                ServerPlayer sp = server.getPlayerList().getPlayer(p.getUUID());
                if (sp == null) return;
                Abilities sab = sp.getAbilities();
                sab.mayfly = true;
                sab.flying = true;
                sp.onUpdateAbilities();
                sp.teleportTo(sl, spawnX, spawnY, spawnZ, spawnYaw, spawnPitch);
                sp.setDeltaMovement(0, 0, 0);
                sp.fallDistance = 0f;
            });
        }
    }

    private void keepPlayerFrozen() {
        LocalPlayer p = mc.player;
        if (p == null) return;
        double dx = p.getX() - spawnX, dy = p.getY() - spawnY, dz = p.getZ() - spawnZ;
        if (dx * dx + dy * dy + dz * dz > 0.0004) {
            p.moveTo(spawnX, spawnY, spawnZ, spawnYaw, spawnPitch);
        }
        p.setYRot(spawnYaw);
        p.setXRot(spawnPitch);
        p.yRotO = spawnYaw;
        p.xRotO = spawnPitch;
        p.yHeadRot = spawnYaw;
        p.yHeadRotO = spawnYaw;
        p.setDeltaMovement(0, 0, 0);
        p.fallDistance = 0f;
        Abilities ab = p.getAbilities();
        if (!ab.flying || !ab.mayfly) {
            ab.flying = true;
            ab.mayfly = true;
            p.onUpdateAbilities();
        }
    }

    // ------------------------------------------------------------------
    // Step building
    // ------------------------------------------------------------------

    private static String normalize(String s) {
        if (s == null) return "";
        String lower = s.toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) sb.append(c);
        }
        return sb.toString();
    }

    private static String slugify(String s) {
        if (s == null || s.isBlank()) return "pack";
        String lower = s.toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        boolean dash = false;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                sb.append(c);
                dash = false;
            } else if (!dash && sb.length() > 0) {
                sb.append('-');
                dash = true;
            }
        }
        while (sb.length() > 0 && sb.charAt(sb.length() - 1) == '-') sb.setLength(sb.length() - 1);
        return sb.length() == 0 ? "pack" : sb.toString();
    }

    private static String safeFileStem(String s) {
        if (s == null) return "pack";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.') sb.append(c);
            else sb.append('_');
        }
        return sb.length() == 0 ? "pack" : sb.toString();
    }

    private int resolvePackIndex(BloodState state, String token) {
        try {
            int idx = Integer.parseInt(token.trim());
            return Math.max(0, Math.min(PackEntry.SLOTS - 1, idx));
        } catch (NumberFormatException ignored) {
            // slug lookup
        }
        String want = normalize(token);
        if (want.isEmpty()) return -1;
        PackEntry[] packs = state.packsSnapshot();
        // exact id / name first
        for (PackEntry e : packs) {
            if (e == null) continue;
            if (normalize(e.id).equals(want) || normalize(e.name).equals(want)) return e.rank;
        }
        // contains
        for (PackEntry e : packs) {
            if (e == null || e.rank == 0) continue;
            String id = normalize(e.id), nm = normalize(e.name);
            if (id.contains(want) || nm.contains(want)) return e.rank;
        }
        return -1;
    }

    private void buildBloodstreamSteps(BloodState state) {
        List<String> tokens = new ArrayList<>();
        if (packsSpec.equalsIgnoreCase("all")) {
            for (int i = 0; i < PackEntry.SLOTS; i++) tokens.add(String.valueOf(i));
        } else {
            for (String t : packsSpec.split(",")) {
                String s = t.trim();
                if (!s.isEmpty()) tokens.add(s);
            }
        }
        int skipped = 0;
        for (String tok : tokens) {
            int idx = resolvePackIndex(state, tok);
            if (idx < 0) {
                LOG.warn("[BloodstreamBench] Unknown pack spec '{}' - skipped", tok);
                skipped++;
                continue;
            }
            PackEntry e = state.getEntry(idx);
            Step s = new Step();
            s.kind = 1;
            s.packIdx = idx;
            s.file = String.format(Locale.ROOT, "bs_%02d_%s_%s", idx, slugify(e.id), profileName);
            steps.add(s);
        }
        LOG.info("[BloodstreamBench] bloodstream steps={} (skipped {}) profile={}", steps.size(), skipped, profileName);
    }

    private void buildIrisSteps() {
        Path listPath = irisListPath.isEmpty() ? null : Path.of(irisListPath);
        if (listPath != null && !listPath.isAbsolute()) listPath = mc.gameDirectory.toPath().resolve(listPath);
        List<String> zips = new ArrayList<>();
        if (listPath != null) {
            try {
                if (Files.isRegularFile(listPath)) {
                    for (String line : Files.readAllLines(listPath, StandardCharsets.UTF_8)) {
                        String s = line.trim();
                        if (!s.isEmpty() && !s.startsWith("#")) zips.add(s);
                    }
                } else {
                    LOG.warn("[BloodstreamBench] irisList '{}' not found", listPath);
                }
            } catch (Throwable t) {
                LOG.error("[BloodstreamBench] failed to read irisList '{}': {}", listPath, t.toString());
            }
        }
        if (zips.isEmpty()) {
            LOG.warn("[BloodstreamBench] irisList is empty; single no-op step");
            Step s = new Step();
            s.kind = 2;
            s.irisZip = "";
            s.file = "iris_none";
            steps.add(s);
            return;
        }
        for (String zip : zips) {
            Step s = new Step();
            s.kind = 2;
            s.irisZip = zip;
            String stem = zip;
            int slash = Math.max(stem.lastIndexOf('/'), stem.lastIndexOf('\\'));
            if (slash >= 0) stem = stem.substring(slash + 1);
            if (stem.toLowerCase(Locale.ROOT).endsWith(".zip")) stem = stem.substring(0, stem.length() - 4);
            s.file = "iris_" + safeFileStem(stem);
            steps.add(s);
        }
        LOG.info("[BloodstreamBench] iris steps={}", steps.size());
    }

    // ------------------------------------------------------------------
    // Running steps + measuring
    // ------------------------------------------------------------------

    private void startStep(Step s) {
        BloodState state = BloodState.get();
        irisSettleTicks = 0;
        irisStarted = false;
        switch (s.kind) {
            case 0 -> {
                bloodstream$setBypassed(true);
                disableIrisQuietly();
                setVanillaFancyClouds();
                s.swapMs = 0f;
                LOG.info("[BloodstreamBench] STEP {} vanilla baseline", s.file);
            }
            case 1 -> {
                bloodstream$setBypassed(false);
                if (state.profile() != profileIdx) {
                    state.setProfile(profileIdx);
                    if (state.hotReloader() != null) state.hotReloader().setProfile(profileIdx);
                }
                state.selectPack(s.packIdx, true);
                BloodstreamProfiler.get().resetCacheStats();
                BloodstreamProfiler.get().setBenchEnabled(true);
                s.swapMs = state.lastSwapMs();
                LOG.info("[BloodstreamBench] STEP {} pack={} swap={} ms", s.file, s.packIdx, String.format(Locale.ROOT, "%.3f", s.swapMs));
            }
            case 2 -> {
                bloodstream$setBypassed(true);
                setVanillaFancyClouds();
                try {
                    s.irisInfo = configureIris(true, s.irisZip);
                } catch (Throwable t) {
                    s.irisInfo = new IrisInfo();
                    s.irisInfo.error = t.getClass().getSimpleName() + ": " + t.getMessage();
                    LOG.error("[BloodstreamBench] Iris configure failed for '{}' (continuing)", s.irisZip, t);
                }
                LOG.info("[BloodstreamBench] STEP {} irisZip='{}' irisLoadMs={} ms fallback={} ok={}",
                        s.file, s.irisZip, String.format(Locale.ROOT, "%.1f", s.irisInfo.loadMs), s.irisInfo.fallback, s.irisInfo.ok);
                if (s.irisInfo.fallback || !s.irisInfo.error.isEmpty()) {
                    String err = s.irisInfo.error == null ? "" : s.irisInfo.error;
                    LOG.warn("[BloodstreamBench] Iris fallback={} irisError(first 200)='{}'",
                            s.irisInfo.fallback, err.length() > 200 ? err.substring(0, 200) : err);
                }
            }
        }
        if (s.kind == 2) {
            irisSettleTicks = 0; // wait >=120 ticks + Sodium terrain complete (max 200) before measuring
            return;
        }
        recorder.start(s.file, warmup, frames);
        LOG.info("[BloodstreamBench] MEASURE start {} (warmup={}, frames={})", s.file, warmup, frames);
    }

    /** Called from RenderFrameEvent.Post AFTER recorder.onFrame() has run for this frame. */
    public void onRenderFramePost() {
        try {
            if (phase == Phase.MEASURING && currentStep != null) {
                if (currentStep.kind == 2 && !irisStarted) return;
                if (recorder.isDone()) {
                    finishMeasure(currentStep);
                    currentStep = null;
                    phase = Phase.NEXT_STEP;
                }
            } else if (phase == Phase.SHOWCASE) {
                showcaseFrame();
            }
        } catch (Throwable t) {
            LOG.error("[BloodstreamBench] frame error", t);
        }
    }

    private void finishMeasure(Step s) {
        BloodState state = BloodState.get();
        FrameBenchRecorder.BenchResult res;
        if (s.kind == 1) {
            res = recorder.finish(state.lastSwapMs(), state.lastCompileMs(), state.lastEvalUs(), state.nativeActive());
        } else {
            res = recorder.finish(0f, 0f, 0f, false);
        }
        BloodstreamNeoForge.setLastBenchResult(res);

        JsonObject jo = res.toJsonObject();
        jo.addProperty("schema", "bloodstream.bench/1");
        jo.addProperty("loader", "neoforge");
        jo.addProperty("mode", mode);
        jo.addProperty("mcVersion", "1.21.1");
        jo.addProperty("modVersion", "Bloodstream 1.0.0");
        jo.addProperty("step", s.file);
        String pipelineTag = s.kind == 1
                ? ((BloodstreamV2State.v2Installed && !BloodstreamV2State.bypassed)
                        ? (BloodstreamV2State.isV3HdrMode() ? "v3-hdr-forward+"
                                : (BloodstreamV2State.isForwardMode() ? "v2-forward+" : "v2-deferred"))
                        : "v1-post")
                : (s.kind == 0 ? "vanilla" : "iris");
        jo.addProperty("pipeline", pipelineTag);
        jo.addProperty("shadowCacheMode", BloodState.get().knobs().shadowCacheMode);
        jo.addProperty("shadowCacheHitPct", BloodstreamProfiler.get().shadowCacheHitPct());
        try {
            jo.add("profiler", JsonParser.parseString(BloodstreamProfiler.get().toJsonSnippet()));
        } catch (Throwable ignored) {
            // optional telemetry
        }
        if (s.kind == 1) {
            PackEntry e = state.getEntry(s.packIdx);
            jo.addProperty("packIndex", s.packIdx);
            jo.addProperty("packId", e.id);
            jo.addProperty("packName", e.name);
            jo.addProperty("profile", profileName);
            jo.addProperty("swapMs", s.swapMs);
        } else if (s.kind == 2) {
            IrisInfo ii = s.irisInfo;
            jo.addProperty("irisPack", s.irisZip);
            jo.addProperty("irisPresent", ii != null && ii.present);
            jo.addProperty("irisFallback", ii != null && ii.fallback);
            jo.addProperty("irisError", ii != null ? ii.error : "");
            jo.addProperty("irisLoadMs", ii != null ? ii.loadMs : 0f);
            jo.addProperty("irisOk", ii != null && ii.ok);
        }
        RenderTarget dbgMain = mc.getMainRenderTarget();
        int sw = dbgMain != null ? dbgMain.width : 0;
        int sh = dbgMain != null ? dbgMain.height : 0;
        float glScale = 1f;
        try {
            if (sw > 0 && mc.getWindow() != null && mc.getWindow().getWidth() > 0) {
                glScale = (float) sw / (float) mc.getWindow().getWidth();
            }
        } catch (Throwable ignored) {
            // optional telemetry
        }
        BloodstreamProfiler.get().sampleRss();
        jo.addProperty("glWidth", sw);
        jo.addProperty("glHeight", sh);
        jo.addProperty("glScale", glScale);
        jo.addProperty("rssMb", BloodstreamProfiler.get().rssMb());
        writeJson(outDir.resolve(s.file + ".json"), jo);
        if (screenshots) captureScreenshot(shotsDir.resolve(s.file + ".png"));
        resultsJson.add(jo);
        completedSteps++;
        writeSummary(false, "");
        LOG.info("[BloodstreamBench] DONE {} fps={} avgMs={} p95Ms={} p1LowFps={} samples={}",
                s.file, fmt(res.avgFps), fmt(res.avgMs), fmt(res.p95Ms), fmt(res.p1LowFps), res.sampleCount);
        LOG.info("[BloodstreamBench] RESULT {} glScale={} {}x{} fps={} avgMs={} p95Ms={} swapMs={}",
                s.file, fmt(glScale), sw, sh, fmt(res.avgFps), fmt(res.avgMs), fmt(res.p95Ms), fmt(s.swapMs));
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }

    private static void writeJson(Path path, JsonObject obj) {
        try {
            Path parent = path.getParent();
            if (parent != null) Files.createDirectories(parent);
            Files.writeString(path, new GsonBuilder().setPrettyPrinting().create().toJson(obj), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            LOG.error("[BloodstreamBench] failed writing {}", path, t);
        }
    }

    private void finishAll() {
        if (mode.equals("showcase")) {
            writeShowcaseSummary();
        } else {
            writeSummary(false, "");
        }
        phase = Phase.DONE;
    }

    private void writeSummary(boolean failed, String error) {
        JsonObject sum = new JsonObject();
        sum.addProperty("schema", "bloodstream.bench/1");
        sum.addProperty("loader", "neoforge");
        sum.addProperty("mode", mode);
        sum.addProperty("mcVersion", "1.21.1");
        sum.addProperty("modVersion", "Bloodstream 1.0.0");
        sum.addProperty("ok", !failed);
        sum.addProperty("error", error == null ? "" : error);
        sum.addProperty("profile", profileName);
        sum.addProperty("completed", completedSteps);
        sum.addProperty("requested", steps.size());
        BloodstreamProfiler.get().sampleRss();
        sum.addProperty("usedMemMb", (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1048576.0);
        sum.addProperty("rssMb", BloodstreamProfiler.get().rssMb());
        sum.add("results", resultsJson);
        writeJson(outDir.resolve("summary.json"), sum);
    }

    // ------------------------------------------------------------------
    // Showcase mode
    // ------------------------------------------------------------------

    private void addShowTrans(BloodState state, int a, int b, int mode, float pct, String name, boolean restart, boolean finish) {
        ShowItem it = new ShowItem();
        it.kind = 0; it.a = a; it.b = b; it.mode = mode; it.pct = pct;
        it.name = name; it.restart = restart; it.finishTrans = finish;
        showItems.add(it);
    }

    private void addShowSplit(BloodState state, int a, int b, String name) {
        ShowItem it = new ShowItem();
        it.kind = 1; it.a = a; it.b = b; it.name = name;
        showItems.add(it);
    }

    private void buildShowcaseItems(BloodState state) {
        showItems.clear();
        // Cinematic transitions (Vanilla -> packs, and Complementary -> Insanity)
        addShowTrans(state, 0, 1, 1, 0.35f, "trans_pulse_35", true, false);
        addShowTrans(state, 0, 1, 1, 0.60f, "trans_pulse_60", false, true);
        addShowTrans(state, 0, 3, 2, 0.50f, "trans_artery_50", true, true);
        addShowTrans(state, 0, 4, 3, 0.50f, "trans_iris_50", true, true);
        addShowTrans(state, 1, 11, 4, 0.50f, "trans_dissolve_50", true, true);
        addShowTrans(state, 1, 4, 5, 0.50f, "trans_crossfade_50", true, true);
        // Live split-screen comparisons
        addShowSplit(state, 0, 1, "split_vanilla_vs_comp");
        addShowSplit(state, 3, 4, "split_bsl_vs_photon");
        int solas = resolvePackIndex(state, "Solas");
        int insanity = resolvePackIndex(state, "Insanity");
        if (solas >= 1 && insanity >= 1) addShowSplit(state, solas, insanity, "split_solas_vs_insanity");
        else LOG.warn("[BloodstreamBench] showcase split_solas_vs_insanity skipped (solas={} insanity={})", solas, insanity);
        // B floating drawer open on all 4 tabs over the live shaded world
        String[] tabs = {"packs", "knobs", "fx", "bench"};
        for (int t = 0; t < 4; t++) {
            ShowItem it = new ShowItem();
            it.kind = 2; it.tab = t;
            it.name = "drawer_" + tabs[t];
            showItems.add(it);
        }
        // 30 smooth frames of the Pulse Wave shockwave sweeping progress 0.02 -> 0.98
        for (int i = 0; i < 30; i++) {
            ShowItem it = new ShowItem();
            it.kind = 5; it.a = 0; it.b = 1; it.mode = 1;
            it.pct = 0.02f + (0.96f * (float) i / 29.0f);
            it.name = String.format(Locale.ROOT, "wave_frame_%02d", i);
            showItems.add(it);
        }
        // Time-of-day stills
        ShowItem night = new ShowItem();
        night.kind = 4; night.a = resolvePackIndex(state, "Photon");
        night.name = "night_photon"; night.time = 18000L;
        if (night.a >= 1) showItems.add(night); else LOG.warn("[BloodstreamBench] showcase pack 'Photon' not found - skipped");
        ShowItem sunset = new ShowItem();
        sunset.kind = 4; sunset.a = resolvePackIndex(state, "Solas");
        sunset.name = "sunset_solas"; sunset.time = 12600L;
        if (sunset.a >= 1) showItems.add(sunset); else LOG.warn("[BloodstreamBench] showcase pack 'Solas' not found - skipped");
        ShowItem noon = new ShowItem();
        noon.kind = 4; noon.a = resolvePackIndex(state, "Complementary");
        noon.name = "noon_comp"; noon.time = 6000L;
        if (noon.a >= 1) showItems.add(noon); else LOG.warn("[BloodstreamBench] showcase pack 'Complementary' not found - skipped");
        LOG.info("[BloodstreamBench] showcase items={}", showItems.size());
    }

    private void setWorldTime(long time) {
        try {
            IntegratedServer server = mc.getSingleplayerServer();
            if (server != null) {
                ServerLevel sl = server.overworld();
                if (sl != null) {
                    server.execute(() -> {
                        try {
                            sl.setDayTime(time);
                        } catch (Throwable ignored) {
                            // best effort
                        }
                    });
                }
            }
            if (mc.level != null) {
                // also nudge client-side quickly until server sync arrives
                mc.level.setDayTime(time);
            }
        } catch (Throwable t) {
            LOG.warn("[BloodstreamBench] setWorldTime({}) failed: {}", time, t.toString());
        }
    }

    private void tickShowcase() {
        if (showIndex >= showItems.size()) {
            finishAll();
            return;
        }
        ShowItem it = showItems.get(showIndex);
        BloodState state = BloodState.get();
        if (it.state == 0) {
            switch (it.kind) {
                case 0 -> {
                    if (it.restart) {
                        state.snapTransition();
                        BloodKnobs k = state.knobs();
                        k.transitionMode = it.mode;
                        k.transitionDuration = 4.0f;
                        state.selectPack(it.a, true);
                        state.selectPack(it.b, false);
                        LOG.info("[BloodstreamBench] SHOW {}: mode={} pack {} -> {}", it.name, it.mode, it.a, it.b);
                    }
                    it.state = 1;
                    it.wait = 0;
                }
                case 1 -> {
                    state.snapTransition();
                    state.selectPack(it.a, true);
                    state.pinSplitA();
                    state.setSplitX(0.5f);
                    state.selectPack(it.b, true);
                    LOG.info("[BloodstreamBench] SHOW {}: split 0.50 A={} B={}", it.name, it.a, it.b);
                    it.state = 1;
                    it.wait = 0;
                }
                case 2 -> {
                    state.snapTransition();
                    state.selectPack(1, true);
                    BloodstreamDrawerScreen scr = (mc.screen instanceof BloodstreamDrawerScreen d) ? d : new BloodstreamDrawerScreen();
                    scr.openTab(it.tab);
                    mc.setScreen(scr);
                    LOG.info("[BloodstreamBench] SHOW {}: drawer tab={}", it.name, it.tab);
                    it.state = 1;
                    it.wait = 0;
                }
                case 3 -> {
                    state.snapTransition();
                    BloodKnobs k = state.knobs();
                    k.transitionMode = 1;
                    k.transitionDuration = 0.45f;
                    state.selectPack(0, true);
                    state.selectPack(1, false);
                    burstActive = true;
                    burstFrame = 0;
                    it.state = 5;
                    LOG.info("[BloodstreamBench] SHOW burst: 12-frame Pulse Wave sweep");
                }
                case 4 -> {
                    state.snapTransition();
                    state.selectPack(it.a, true);
                    if (it.time >= 0L) setWorldTime(it.time);
                    LOG.info("[BloodstreamBench] SHOW {}: pack={} time={}", it.name, it.a, it.time);
                    it.state = 1;
                    it.wait = 0;
                }
                case 5 -> {
                    // Direct progress sweep for the 30-frame Pulse Wave animation
                    boolean needReset = state.activePackIndex() != it.b || state.prevPackIndex() != it.a
                            || state.transitionProgress() >= 0.999f;
                    if (needReset) {
                        state.snapTransition();
                        state.selectPack(it.a, true);
                        BloodKnobs k = state.knobs();
                        k.transitionMode = it.mode;
                        k.transitionDuration = 100000f; // freeze drift during frame sweep
                        state.selectPack(it.b, false);
                    }
                    state.setTransitionProgress(it.pct);
                    it.state = 2;
                    it.wait = 0;
                }
            }
            return;
        }
        if (it.state == 1) {
            it.wait++;
            boolean ready = switch (it.kind) {
                case 0 -> state.transitionProgress() >= it.pct;
                case 1 -> it.wait >= 10;
                case 2 -> it.wait >= 4;
                case 4 -> it.wait >= (it.time >= 0L ? 60 : 12);
                default -> false;
            };
            if (it.kind == 4 && it.time >= 0L && it.wait == 1) setWorldTime(it.time);
            if (ready) {
                it.state = 2;
                it.wait = 0;
            }
        } else if (it.state == 2) {
            it.wait++;
            if (it.wait > 60) {
                LOG.warn("[BloodstreamBench] showcase item {} shot timeout - skipping", it.name);
                completeShowItem(it);
            }
        }
    }

    private void showcaseFrame() {
        if (burstActive) {
            String n = String.format(Locale.ROOT, "showcase_burst_%02d", burstFrame);
            if (screenshots) captureScreenshot(shotsDir.resolve(n + ".png"));
            shotLog.add(n);
            burstFrame++;
            if (burstFrame >= 12) {
                burstActive = false;
                BloodKnobs k = BloodState.get().knobs();
                k.transitionDuration = 0.55f;
                BloodState.get().snapTransition();
                completeShowItem(null);
            }
            return;
        }
        if (showIndex >= showItems.size()) return;
        ShowItem it = showItems.get(showIndex);
        if (it.state == 2) {
            if (screenshots) captureScreenshot(shotsDir.resolve(it.name + ".png"));
            shotLog.add(it.name);
            finishShowItem(it);
            completeShowItem(it);
        }
    }

    private void finishShowItem(ShowItem it) {
        BloodState state = BloodState.get();
        switch (it.kind) {
            case 0 -> {
                if (it.finishTrans) {
                    BloodKnobs k = state.knobs();
                    k.transitionDuration = 0.55f;
                    state.snapTransition();
                }
            }
            case 1 -> {
                if (state.splitScreen()) state.toggleSplitScreen();
            }
            case 2 -> mc.setScreen(null);
            case 4 -> {
                if (it.time >= 0L && it.time != targetTime) setWorldTime(targetTime);
            }
            case 5 -> {
                if (it.pct >= 0.979f) {
                    BloodKnobs k = state.knobs();
                    k.transitionDuration = 0.55f;
                    state.snapTransition();
                }
            }
            default -> { }
        }
    }

    private void completeShowItem(ShowItem it) {
        showIndex++;
        LOG.info("[BloodstreamBench] showcase progress {}/{} ({})", showIndex, showItems.size(), it != null ? it.name : "burst");
    }

    private void writeShowcaseSummary() {
        JsonObject sum = new JsonObject();
        sum.addProperty("schema", "bloodstream.bench/1");
        sum.addProperty("loader", "neoforge");
        sum.addProperty("mode", "showcase");
        sum.addProperty("mcVersion", "1.21.1");
        sum.addProperty("modVersion", "Bloodstream 1.0.0");
        sum.addProperty("shotCount", shotLog.size());
        BloodstreamProfiler.get().sampleRss();
        sum.addProperty("usedMemMb", (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1048576.0);
        sum.addProperty("rssMb", BloodstreamProfiler.get().rssMb());
        JsonArray arr = new JsonArray();
        for (String s : shotLog) arr.add(s + ".png");
        sum.add("shots", arr);
        writeJson(outDir.resolve("showcase.json"), sum);
        LOG.info("[BloodstreamBench] showcase complete: {} shots", shotLog.size());
    }

    // ------------------------------------------------------------------
    // Screenshots (synchronous glReadPixels + STBImageWrite)
    // ------------------------------------------------------------------

    private boolean captureScreenshot(Path out) {
        try {
            RenderTarget main = mc.getMainRenderTarget();
            if (main == null) return false;
            int w = main.width, h = main.height;
            if (w <= 0 || h <= 0) return false;
            int prevRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, main.frameBufferId);
            GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
            ByteBuffer raw = BufferUtils.createByteBuffer(w * h * 4);
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            GL11.glReadPixels(0, 0, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, raw);
            int err = GL11.glGetError();
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevRead);
            if (err != GL11.GL_NO_ERROR) {
                LOG.warn("[BloodstreamBench] glReadPixels error 0x{}", Integer.toHexString(err));
            }
            ByteBuffer flipped = BufferUtils.createByteBuffer(w * h * 4);
            byte[] row = new byte[w * 4];
            for (int y = h - 1; y >= 0; y--) {
                raw.position(y * w * 4);
                raw.get(row, 0, w * 4);
                flipped.put(row);
            }
            flipped.flip();
            Files.createDirectories(out.getParent());
            boolean ok = STBImageWrite.stbi_write_png(out.toString(), w, h, 4, flipped, w * 4);
            if (!ok) LOG.warn("[BloodstreamBench] stbi_write_png failed for {}", out);
            else LOG.info("[BloodstreamBench] SHOT {} ({}x{})", out.getFileName(), w, h);
            return ok;
        } catch (Throwable t) {
            LOG.error("[BloodstreamBench] screenshot failed for {}", out, t);
            return false;
        }
    }

    // ------------------------------------------------------------------
    // Iris reflection bridge (optional comparison mode only)
    // ------------------------------------------------------------------

    private static Class<?> irisClass() {
        try {
            return Class.forName("net.irisshaders.iris.Iris");
        } catch (Throwable t) {
            return null;
        }
    }

    private static IrisInfo configureIris(boolean enable, String zip) {
        IrisInfo info = new IrisInfo();
        Class<?> iris = irisClass();
        if (iris == null) {
            info.error = "Iris not installed";
            return info;
        }
        info.present = true;
        try {
            Object cfg = iris.getMethod("getIrisConfig").invoke(null);
            Class<?> cfgCls = Class.forName("net.irisshaders.iris.config.IrisConfig");
            cfgCls.getMethod("setShadersEnabled", boolean.class).invoke(cfg, enable);
            cfgCls.getMethod("setShaderPackName", String.class).invoke(cfg, zip == null ? "" : zip);
            cfgCls.getMethod("save").invoke(cfg);
            long t0 = System.nanoTime();
            try {
                iris.getMethod("reload").invoke(null);
            } catch (InvocationTargetException ite) {
                Throwable c = ite.getCause() == null ? ite : ite.getCause();
                info.error = c.getClass().getSimpleName() + ": " + c.getMessage();
            }
            info.loadMs = (System.nanoTime() - t0) / 1_000_000f;
            try {
                info.fallback = (Boolean) iris.getMethod("isFallback").invoke(null);
            } catch (Throwable ignored) {
                // optional
            }
            try {
                Object opt = iris.getMethod("getStoredError").invoke(null);
                if (opt instanceof Optional<?> o && o.isPresent()) {
                    String e = String.valueOf(o.get());
                    info.error = info.error.isEmpty() ? e : (info.error + " | " + e);
                }
            } catch (Throwable ignored) {
                // optional
            }
            info.ok = info.error.isEmpty() && !info.fallback;
        } catch (Throwable t) {
            Throwable c = (t instanceof InvocationTargetException && t.getCause() != null) ? t.getCause() : t;
            info.error = c.getClass().getSimpleName() + ": " + c.getMessage();
            info.ok = false;
        }
        return info;
    }

    private void disableIrisQuietly() {
        if (irisClass() == null) return;
        try {
            IrisInfo info = configureIris(false, "");
            LOG.info("[BloodstreamBench] Iris disabled for standalone mode (loadMs={}, error='{}')", String.format(Locale.ROOT, "%.1f", info.loadMs), info.error);
        } catch (Throwable t) {
            LOG.warn("[BloodstreamBench] Iris disable failed: {}", t.toString());
        }
    }
}