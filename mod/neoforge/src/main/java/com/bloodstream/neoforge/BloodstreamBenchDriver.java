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
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.logging.LogUtils;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.client.gui.screens.worldselection.WorldOpenFlows;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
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

import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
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

    private enum Phase { INIT, OPEN_WORLD, WAIT_LEVEL, WAIT_CHUNKS, STABILIZE, NEXT_STEP, MEASURING, SHOWCASE, DEMO_PREP, DEMO_RECORDING, SCOUT, DONE }

    private static final class CameraKey {
        double t;
        double x, y, z;
        float yaw, pitch;
    }

    private static final class DemoEvent {
        double t;
        int order;
        String type = "";
        JsonObject raw;
    }

    private static final class CursorMove {
        double startT;
        double dur;
        float startX, startY;
        float targetX, targetY;
        JsonObject target;
        boolean resolved = false;
        boolean startedWhenDrawerOpened = false;
        int resolveAttempts = 0;
    }

    private static final class SliderDrag {
        double startT;
        double dur;
        String label = "";
        boolean hasFromFrac = false;
        float fromFrac = 0f;
        float toFrac = 0.5f;
        boolean started = false;
        int resolveAttempts = 0;
        float sx, sy, ex, lastX;
    }

    private static final class SplitAnim {
        double startT;
        double dur;
        float fromX, toX;
    }

    private static final class ScoutShot {
        String name = "";
        double x, y, z;
        float yaw, pitch;
        boolean hasTime = false;
        long time = 1500L;
        int pack = -1;
        int profile = -1;
        int waitTicks = 25;
        ResourceKey<Level> dimension = Level.OVERWORLD;
        boolean hideHud = true;
        int state = 0; // 0 setup, 1 waiting, 2 shot requested
        int wait = 0;
        int dimWait = 0;
        int dimArriveWait = 0;
    }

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
    private static final int DIM_CHANGE_EXTRA_TICKS = 60;
    private ResourceKey<Level> targetDimension = Level.OVERWORLD;
    private int dimensionExtraWait = 0;
    private int dimensionArriveWait = 0;
    private boolean buildScenic = false;
    private boolean buildScenicForce = false;
    private boolean scenicBuildStarted = false;
    private boolean scenicBuildDone = false;
    private CompletableFuture<Boolean> scenicBuildFuture = null;
    private int irisSettleTicks = 0;
    private boolean irisStarted = false;
    private boolean irisHudHidden = false;
    private boolean resume = false;

    // Demo / scout configuration & state
    private String demoScriptPath = "";
    private ResourceKey<Level> demoDimension = Level.OVERWORLD;
    private boolean hideHand = false;
    private boolean hideHud = Boolean.parseBoolean(prop("hideHud", "false"));
    private boolean demoHideHud = true;
    private boolean demoHideGui = true;
    private int demoGuiScale = -1;
    private Path demoOutMp4;
    private Path demoOutMeta;
    private Path demoOutSummary;
    private int demoWidth = 1920;
    private int demoHeight = 1080;
    private int demoFps = 60;
    private boolean demoFixedStep = false;
    private boolean demoNoRecord = false;
    private int demoFrameIdx = 0;
    private int demoTotalFrames = 0;
    private double demoTimeOffset = 12.0;
    private double demoDurationSec = 10.0;
    private String demoIrisZip = "";
    private boolean demoIsIris = false;
    private boolean demoIsVanilla = false;
    private static final int DEMO_WARMUP_FRAMES_PER_PACK = 4;
    private static final int DEMO_WARMUP_SETTLE_FRAMES = 10;
    private int demoInitialPack = -1;
    private final List<Integer> demoWarmupPacks = new ArrayList<>();
    private int demoWarmupPackIdx = -1;
    private int demoWarmupFrameInPack = 0;
    private int demoWarmupSettleLeft = 0;
    private int demoWarmupRestorePack = 0;
    private boolean demoWarmupActive = false;
    private int demoProfileIdx = 1;
    private double demoDayTimeRate = 0.0;
    private IrisInfo demoIrisInfo = null;

    private final List<CameraKey> demoCamera = new ArrayList<>();
    private double[] camTs, camXs, camYs, camZs, camYaws, camPitches;
    private double[] camMxs, camMys, camMzs, camMyaws, camMpitches;
    private final List<DemoEvent> demoEvents = new ArrayList<>();
    private int demoEventIndex = 0;

    private int demoPrepTicks = 0;
    private int demoPrepNeedTicks = 40;
    private boolean demoPrepConfigured = false;
    private boolean demoStarted = false;
    private long demoStartNs = 0L;
    private long demoLastFrameNs = 0L;
    private long demoPrevPostNs = 0L;
    private double demoBaseDayTime = 1500.0;
    private double demoTimeAnchorSec = 0.0;
    private long demoLastServerDayTime = Long.MIN_VALUE;
    private int demoSrcW = 0;
    private int demoSrcH = 0;
    private int demoMetaLines = 0;
    private AsyncPboRecorder pboRecorder = null;
    private BufferedWriter demoMetaWriter = null;

    private boolean demoCursorActive = false;
    private float demoMx = 0f;
    private float demoMy = 0f;
    private boolean demoPressed = false;
    private float demoClickRipple = 0f;
    private double demoClickReleaseT = -1.0;
    private boolean demoDrawerOpenedThisFrame = false;
    private CursorMove demoCursorMove = null;
    private SliderDrag demoSliderDrag = null;
    private SplitAnim demoSplitAnim = null;

    private final List<ScoutShot> scoutShots = new ArrayList<>();
    private int scoutIndex = 0;
    private String scoutIrisZip = "";
    private int scoutDefaultProfile = 1;
    private ResourceKey<Level> scoutDefaultDimension = Level.OVERWORLD;
    private boolean scoutHideHud = true;
    private boolean scoutIrisConfigured = false;
    private int scoutIrisWait = 0;
    private int scoutIrisNeed = 0;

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
        if (!mode.equals("vanilla") && !mode.equals("iris") && !mode.equals("bloodstream")
                && !mode.equals("showcase") && !mode.equals("demo") && !mode.equals("scout")) {
            LOG.warn("[BloodstreamBench] Unknown mode '{}', using bloodstream", mode);
            mode = "bloodstream";
        }
        demoScriptPath = prop("demoScript", "");
        hideHand = propBool("hideHand", false);
        hideHud = propBool("hideHud", false);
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
        String scenicProp = prop("buildScenic", "").toLowerCase(Locale.ROOT);
        buildScenicForce = scenicProp.equals("force");
        buildScenic = buildScenicForce || scenicProp.equals("true") || scenicProp.equals("1");
        worldName = prop("world", buildScenic ? DemoScenicBuilder.DEFAULT_WORLD : "blood_bench");
        if (buildScenic && DemoScenicBuilder.PROTECTED_WORLD.equalsIgnoreCase(worldName)) {
            LOG.error("[BloodstreamBench] Refusing -Dbloodstream.bench.buildScenic on protected world '{}' - disabling buildScenic", worldName);
            buildScenic = false;
            buildScenicForce = false;
        }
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
            if (!mode.equals("demo") && !mode.equals("scout")) {
                Files.createDirectories(shotsDir);
            }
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
        LOG.info("[BloodstreamBench] INIT mode={} packs={} profile={} rd={} warmup={} frames={} shots={} outDir={} world={} time={} quit={} pos={} buildScenic={}",
                mode, packsSpec, profileName, renderDistance, warmup, frames, screenshots, outDir, worldName, targetTime, quit,
                customPos ? (spawnX + "," + spawnY + "," + spawnZ + "," + spawnYaw + "," + spawnPitch) : "auto",
                buildScenicForce ? "force" : buildScenic);
    }

    private void bloodstream$setBypassed(boolean bypassed) {
        if (pipeline != null) pipeline.setBypassed(bypassed);
        BloodstreamV2State.setBypassed(bypassed);
    }

    public boolean isIrisMode() { return mode.equals("iris"); }
    public boolean hidesHand() { return hideHand || mode.equals("demo") || mode.equals("scout"); }
    public boolean hidesHud() { return hideHud || irisHudHidden || mode.equals("iris") || (mode.equals("demo") && demoHideHud) || (mode.equals("scout") && scoutHideHud); }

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
                case DEMO_PREP -> tickDemoPrep();
                case DEMO_RECORDING -> tickDemoRecording();
                case SCOUT -> tickScout();
                case DONE -> tickDone();
            }
            if (teleported && (phase != Phase.DEMO_RECORDING || demoCamera.isEmpty())) keepPlayerFrozen();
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
        } else if (mode.equals("demo")) {
            if (!loadDemoScript(state)) {
                phase = Phase.DONE;
                return;
            }
        } else if (mode.equals("scout")) {
            if (!loadScoutScript(state)) {
                phase = Phase.DONE;
                return;
            }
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
            boolean isScenicWorld = DemoScenicBuilder.DEFAULT_WORLD.equals(worldName)
                    || (buildScenic && !DemoScenicBuilder.PROTECTED_WORLD.equalsIgnoreCase(worldName));
            long seed = isScenicWorld ? DemoScenicBuilder.SCENIC_SEED : 888888L;
            LOG.info("[BloodstreamBench] creating fresh Creative Peaceful world '{}' seed={}", worldName, seed);
            GameRules rules = new GameRules();
            if (isScenicWorld) {
                rules.getRule(GameRules.RULE_DAYLIGHT).set(false, null);
                rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, null);
                rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
                rules.getRule(GameRules.RULE_DOFIRETICK).set(false, null);
                rules.getRule(GameRules.RULE_DO_VINES_SPREAD).set(false, null);
            }
            LevelSettings settings = new LevelSettings(worldName, GameType.CREATIVE, false, Difficulty.PEACEFUL, true, rules, WorldDataConfiguration.DEFAULT);
            WorldOptions options = new WorldOptions(seed, true, false);
            wof.createFreshLevel(worldName, settings, options, WorldPresets::createNormalWorldDimensions, mc.screen);
        }
        phase = Phase.WAIT_LEVEL;
        waitTicks = 0;
    }

    private void tickWaitLevel() {
        if (scenicBuildStarted && !scenicBuildDone) {
            waitTicks++;
            if (scenicBuildFuture != null && !scenicBuildFuture.isDone()) {
                if (waitTicks % 100 == 0) {
                    LOG.info("[BloodstreamBench] waiting for DemoScenicBuilder on server thread ({} ticks)...", waitTicks);
                }
                return;
            }
            try {
                boolean built = scenicBuildFuture != null && Boolean.TRUE.equals(scenicBuildFuture.get());
                LOG.info("[BloodstreamBench] DemoScenicBuilder complete (built={}, world='{}', out={})",
                        built, worldName, resolveScenicScenesPath());
            } catch (Throwable t) {
                LOG.error("[BloodstreamBench] DemoScenicBuilder failed", t);
            }
            scenicBuildFuture = null;
            scenicBuildDone = true;
            configureServerWorld();
            phase = Phase.WAIT_CHUNKS;
            waitTicks = 0;
            return;
        }
        waitTicks++;
        boolean ready = mc.level != null && mc.player != null && mc.screen == null && mc.getSingleplayerServer() != null;
        if (ready && waitTicks > 5) {
            if (buildScenic && !scenicBuildDone && (mode.equals("scout") || mode.equals("demo"))) {
                if (DemoScenicBuilder.PROTECTED_WORLD.equalsIgnoreCase(worldName)) {
                    LOG.error("[BloodstreamBench] skipping DemoScenicBuilder on protected world '{}'", worldName);
                    scenicBuildDone = true;
                } else {
                    IntegratedServer server = mc.getSingleplayerServer();
                    Path outScenes = resolveScenicScenesPath();
                    boolean force = buildScenicForce;
                    scenicBuildStarted = true;
                    waitTicks = 0;
                    LOG.info("[BloodstreamBench] launching DemoScenicBuilder on server thread (world='{}', out={}, force={})",
                            worldName, outScenes, force);
                    scenicBuildFuture = server.submit(() -> DemoScenicBuilder.buildAll(server, outScenes, force));
                    return;
                }
            }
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
        if (!isInTargetDimension()) {
            dimensionArriveWait++;
            if (dimensionArriveWait < 600) return;
            LOG.warn("[BloodstreamBench] timed out waiting to enter dimension '{}' (current={})",
                    dimensionName(targetDimension), mc.level != null ? mc.level.dimension().location() : "null");
        } else {
            dimensionArriveWait = 0;
        }
        keepPlayerFrozen();
        if (dimensionExtraWait > 0) {
            dimensionExtraWait--;
            return;
        }
        stabilizeTicks++;
        // Let Sodium compile visible chunks + integrated server settle before measuring.
        int need = renderDistance >= 24 ? 240 : 120;
        if (stabilizeTicks < need) return;
        LOG.info("[BloodstreamBench] stabilized dim={} at ({}, {}, {}) yaw={} pitch={} ticks={}",
                dimensionName(targetDimension), spawnX, spawnY, spawnZ, spawnYaw, spawnPitch, stabilizeTicks);
        if (mode.equals("showcase")) {
            phase = Phase.SHOWCASE;
            showIndex = 0;
        } else if (mode.equals("demo")) {
            phase = Phase.DEMO_PREP;
            demoPrepTicks = 0;
            demoPrepConfigured = false;
            demoWarmupActive = false;
        } else if (mode.equals("scout")) {
            phase = Phase.SCOUT;
            scoutIndex = 0;
            scoutIrisConfigured = false;
            scoutIrisWait = 0;
            scoutIrisNeed = 0;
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
        stopDemoRecorderQuietly();
        if (demoCursorActive) {
            demoCursorActive = false;
            BloodstreamDrawerScreen.clearDemoCursor();
        }
        try {
            if (mode.equals("demo") || mode.equals("scout")) writeDemoErrorSummary("timeout");
            else writeSummary(true, "timeout");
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
            LOG.info("[BloodstreamBench] custom spawn point dim={} ({}, {}, {}) yaw={} pitch={}",
                    dimensionName(targetDimension), spawnX, spawnY, spawnZ, spawnYaw, spawnPitch);
            teleportPlayer();
            return;
        }
        if (targetDimension != null && !targetDimension.equals(Level.OVERWORLD)) {
            spawnX = 0.5;
            spawnY = targetDimension.equals(Level.NETHER) ? 48.0 : 80.0;
            spawnZ = 0.5;
            LOG.info("[BloodstreamBench] default {} spawn ({}, {}, {})", dimensionName(targetDimension), spawnX, spawnY, spawnZ);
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

    private boolean isInTargetDimension() {
        ResourceKey<Level> want = targetDimension != null ? targetDimension : Level.OVERWORLD;
        return mc.level != null && mc.player != null
                && mc.level.dimension().equals(want)
                && !(mc.screen instanceof ReceivingLevelScreen);
    }

    private static ResourceKey<Level> parseDimension(String raw, ResourceKey<Level> def) {
        if (raw == null || raw.isBlank()) return def;
        String s = raw.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "overworld", "minecraft:overworld", "0" -> Level.OVERWORLD;
            case "nether", "the_nether", "minecraft:the_nether", "-1" -> Level.NETHER;
            case "end", "the_end", "minecraft:the_end", "1" -> Level.END;
            default -> {
                LOG.warn("[BloodstreamBench] unknown dimension '{}', using {}", raw, dimensionName(def));
                yield def;
            }
        };
    }

    private static String dimensionName(ResourceKey<Level> dim) {
        if (dim == Level.NETHER) return "nether";
        if (dim == Level.END) return "end";
        return "overworld";
    }

    private Path resolveScenicScenesPath() {
        Path dir = mc.gameDirectory.toPath().toAbsolutePath().normalize();
        for (int i = 0; i < 6 && dir != null; i++) {
            if (Files.isDirectory(dir.resolve("bench"))) {
                return dir.resolve("bench").resolve("demo-scenic").resolve("scenes.json").normalize();
            }
            dir = dir.getParent();
        }
        Path cwd = Path.of("").toAbsolutePath().normalize();
        for (int i = 0; i < 3 && cwd != null; i++) {
            if (Files.isDirectory(cwd.resolve("bench"))) {
                return cwd.resolve("bench").resolve("demo-scenic").resolve("scenes.json").normalize();
            }
            cwd = cwd.getParent();
        }
        return mc.gameDirectory.toPath().toAbsolutePath().normalize().resolve("bench").resolve("demo-scenic").resolve("scenes.json");
    }

    private void teleportPlayer() {
        LocalPlayer p = mc.player;
        if (p == null) return;
        final ResourceKey<Level> dim = targetDimension != null ? targetDimension : Level.OVERWORLD;
        final double tx = spawnX, ty = spawnY, tz = spawnZ;
        final float tyaw = spawnYaw, tpitch = spawnPitch;
        final UUID uuid = p.getUUID();
        final boolean changingDim = mc.level != null && !mc.level.dimension().equals(dim);
        if (changingDim) {
            dimensionExtraWait = DIM_CHANGE_EXTRA_TICKS;
            dimensionArriveWait = 0;
            LOG.info("[BloodstreamBench] changing dimension {} -> {} at ({}, {}, {})",
                    mc.level.dimension().location(), dim.location(), fmt(tx), fmt(ty), fmt(tz));
        } else {
            p.moveTo(tx, ty, tz, tyaw, tpitch);
            p.setPos(tx, ty, tz);
            p.setYRot(tyaw);
            p.setXRot(tpitch);
            p.yRotO = tyaw;
            p.xRotO = tpitch;
            p.yHeadRot = tyaw;
            p.yHeadRotO = tyaw;
            p.setDeltaMovement(0, 0, 0);
            p.fallDistance = 0f;
            Abilities ab = p.getAbilities();
            ab.flying = true;
            ab.mayfly = true;
            p.onUpdateAbilities();
        }
        IntegratedServer server = mc.getSingleplayerServer();
        if (server != null) {
            server.execute(() -> {
                ServerLevel sl = server.getLevel(dim);
                if (sl == null) {
                    LOG.warn("[BloodstreamBench] server level '{}' unavailable, falling back to overworld", dim.location());
                    sl = server.overworld();
                }
                if (sl == null) return;
                ServerPlayer sp = server.getPlayerList().getPlayer(uuid);
                if (sp == null) return;
                Abilities sab = sp.getAbilities();
                sab.mayfly = true;
                sab.flying = true;
                sp.onUpdateAbilities();
                sp.teleportTo(sl, tx, ty, tz, tyaw, tpitch);
                ServerPlayer spAfter = server.getPlayerList().getPlayer(uuid);
                if (spAfter != null) {
                    Abilities sab2 = spAfter.getAbilities();
                    sab2.mayfly = true;
                    sab2.flying = true;
                    spAfter.onUpdateAbilities();
                    spAfter.setDeltaMovement(0, 0, 0);
                    spAfter.fallDistance = 0f;
                }
            });
        }
    }

    private void keepPlayerFrozen() {
        LocalPlayer p = mc.player;
        if (p == null || !isInTargetDimension()) return;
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

    /** Called from RenderFrameEvent.Pre before GameRenderer renders the frame. */
    public void onRenderFramePre() {
        try {
            if (phase == Phase.DEMO_RECORDING) {
                demoFramePre();
            }
        } catch (Throwable t) {
            LOG.error("[BloodstreamBench] pre-frame error", t);
        }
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
            } else if (phase == Phase.DEMO_RECORDING) {
                demoFramePost();
            } else if (phase == Phase.SCOUT) {
                scoutFramePost();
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
    // Demo & scout modes (async PBO 60 fps recorder + scripted camera/UI)
    // ------------------------------------------------------------------

    public void onLoggingOut() {
        stopDemoRecorderQuietly();
        demoWarmupActive = false;
        if (demoCursorActive) {
            demoCursorActive = false;
            demoPressed = false;
            demoClickRipple = 0f;
            BloodstreamDrawerScreen.clearDemoCursor();
        }
    }

    private void stopDemoRecorderQuietly() {
        if (pboRecorder != null) {
            try {
                pboRecorder.stop();
            } catch (Throwable t) {
                LOG.warn("[BloodstreamBench] failed stopping AsyncPboRecorder: {}", t.toString());
            }
            pboRecorder = null;
        }
        closeDemoMetaWriter();
    }

    private void closeDemoMetaWriter() {
        if (demoMetaWriter != null) {
            try {
                demoMetaWriter.flush();
                demoMetaWriter.close();
            } catch (Throwable t) {
                LOG.warn("[BloodstreamBench] failed closing demo meta writer: {}", t.toString());
            }
            demoMetaWriter = null;
        }
    }

    private Path resolveScriptPath() {
        if (demoScriptPath == null || demoScriptPath.isBlank()) return null;
        Path p = Path.of(demoScriptPath.trim());
        if (!p.isAbsolute()) p = mc.gameDirectory.toPath().toAbsolutePath().resolve(p);
        return p.toAbsolutePath().normalize();
    }

    private Path resolveOutputPath(String raw, Path def) {
        if (raw == null || raw.isBlank()) return def;
        Path p = Path.of(raw.trim());
        if (!p.isAbsolute()) p = outDir.resolve(p);
        return p.toAbsolutePath().normalize();
    }

    private static boolean hasNum(JsonObject o, String key) {
        return o != null && o.has(key) && o.get(key).isJsonPrimitive() && o.get(key).getAsJsonPrimitive().isNumber();
    }

    private static String jsonStr(JsonObject o, String key, String def) {
        try {
            if (o != null && o.has(key) && !o.get(key).isJsonNull()) return o.get(key).getAsString();
        } catch (Throwable ignored) {
            // use default
        }
        return def;
    }

    private static int jsonInt(JsonObject o, String key, int def) {
        try {
            if (o != null && o.has(key) && !o.get(key).isJsonNull()) return o.get(key).getAsInt();
        } catch (Throwable ignored) {
            // use default
        }
        return def;
    }

    private static long jsonLong(JsonObject o, String key, long def) {
        try {
            if (o != null && o.has(key) && !o.get(key).isJsonNull()) return o.get(key).getAsLong();
        } catch (Throwable ignored) {
            // use default
        }
        return def;
    }

    private static float jsonFloat(JsonObject o, String key, float def) {
        try {
            if (o != null && o.has(key) && !o.get(key).isJsonNull()) return o.get(key).getAsFloat();
        } catch (Throwable ignored) {
            // use default
        }
        return def;
    }

    private static double jsonDouble(JsonObject o, String key, double def) {
        try {
            if (o != null && o.has(key) && !o.get(key).isJsonNull()) return o.get(key).getAsDouble();
        } catch (Throwable ignored) {
            // use default
        }
        return def;
    }

    private static boolean jsonBool(JsonObject o, String key, boolean def) {
        try {
            if (o != null && o.has(key) && !o.get(key).isJsonNull()) return o.get(key).getAsBoolean();
        } catch (Throwable ignored) {
            // use default
        }
        return def;
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static double clamp01(double v) {
        return v <= 0.0 ? 0.0 : (v >= 1.0 ? 1.0 : v);
    }

    private static double easeInOutCubic(double u) {
        double t = clamp01(u);
        return t < 0.5 ? 4.0 * t * t * t : 1.0 - Math.pow(-2.0 * t + 2.0, 3.0) / 2.0;
    }

    private static double unwrapAngle(double prev, double next) {
        double delta = ((next - prev + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
        return prev + delta;
    }

    private static double[] computeHermiteTangents(double[] ts, double[] vs) {
        int n = vs.length;
        double[] m = new double[n];
        if (n < 3) return m;
        double[] h = new double[n - 1];
        double[] d = new double[n - 1];
        for (int i = 0; i < n - 1; i++) {
            h[i] = Math.max(0.0, ts[i + 1] - ts[i]);
            d[i] = h[i] > 1e-9 ? (vs[i + 1] - vs[i]) / h[i] : 0.0;
        }
        for (int i = 1; i < n - 1; i++) {
            if (d[i - 1] * d[i] <= 0.0) {
                m[i] = 0.0;
            } else {
                double w1 = 2.0 * h[i] + h[i - 1];
                double w2 = h[i] + 2.0 * h[i - 1];
                double denom = (w1 / d[i - 1]) + (w2 / d[i]);
                m[i] = Math.abs(denom) > 1e-12 ? (w1 + w2) / denom : 0.0;
            }
        }
        return m;
    }

    private static double evalHermite(double t, double[] ts, double[] vs, double[] ms, int i) {
        double h = ts[i + 1] - ts[i];
        if (h <= 1e-9) return vs[i + 1];
        double u = clamp01((t - ts[i]) / h);
        double u2 = u * u;
        double u3 = u2 * u;
        double h00 = 2.0 * u3 - 3.0 * u2 + 1.0;
        double h10 = u3 - 2.0 * u2 + u;
        double h01 = -2.0 * u3 + 3.0 * u2;
        double h11 = u3 - u2;
        return h00 * vs[i] + h10 * h * ms[i] + h01 * vs[i + 1] + h11 * h * ms[i + 1];
    }

    private int resolvePackField(BloodState state, JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return -1;
        JsonElement el = obj.get(key);
        if (el.isJsonPrimitive()) {
            JsonPrimitive prim = el.getAsJsonPrimitive();
            if (prim.isNumber()) return clampInt(prim.getAsInt(), 0, PackEntry.SLOTS - 1);
            if (prim.isString()) return resolvePackIndex(state, prim.getAsString());
        }
        return -1;
    }

    private static int parseProfileField(JsonObject obj, String key, int def) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return def;
        JsonElement el = obj.get(key);
        if (el.isJsonPrimitive()) {
            JsonPrimitive prim = el.getAsJsonPrimitive();
            if (prim.isNumber()) return clampInt(prim.getAsInt(), 0, 4);
            if (prim.isString()) return parseProfile(prim.getAsString().trim().toLowerCase(Locale.ROOT));
        }
        return def;
    }

    private static void appendJsonEscaped(StringBuilder sb, String s) {
        if (s == null) return;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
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
    }

    private static int dimensionId(Level level) {
        if (level.dimension() == Level.NETHER) return -1;
        if (level.dimension() == Level.END) return 1;
        return 0;
    }

    private boolean chunksNear(double x, double z) {
        ClientLevel level = mc.level;
        if (level == null) return false;
        int bx = (int) Math.floor(x);
        int bz = (int) Math.floor(z);
        int[][] pts = {{0, 0}, {16, 0}, {-16, 0}, {0, 16}, {0, -16}, {24, 24}, {-24, -24}};
        for (int[] p : pts) {
            if (!level.hasChunkAt(new BlockPos(bx + p[0], 80, bz + p[1]))) return false;
        }
        return true;
    }

    private boolean loadDemoScript(BloodState state) {
        Path scriptPath = resolveScriptPath();
        if (scriptPath == null || !Files.isRegularFile(scriptPath)) {
            LOG.error("[BloodstreamBench] demo mode requires valid -Dbloodstream.bench.demoScript (got '{}')", demoScriptPath);
            writeDemoErrorSummary("missing demoScript: " + demoScriptPath);
            return false;
        }
        try {
            JsonObject root = JsonParser.parseString(Files.readString(scriptPath, StandardCharsets.UTF_8)).getAsJsonObject();
            String scriptOutDir = jsonStr(root, "outDir", "");
            if (!scriptOutDir.isBlank()) {
                outDir = resolveOutputPath(scriptOutDir, outDir);
                Files.createDirectories(outDir);
            }
            demoOutMp4 = resolveOutputPath(jsonStr(root, "outMp4", ""), outDir.resolve("demo.mp4"));
            demoOutMeta = resolveOutputPath(jsonStr(root, "outMeta", ""), outDir.resolve("demo_meta.jsonl"));
            demoOutSummary = resolveOutputPath(jsonStr(root, "outSummary", ""), outDir.resolve("demo_summary.json"));
            demoWidth = Math.max(2, jsonInt(root, "width", 1920));
            demoHeight = Math.max(2, jsonInt(root, "height", 1080));
            demoFps = Math.max(1, hasNum(root, "fps") ? jsonInt(root, "fps", 60) : jsonInt(root, "targetFps", 60));
            String capMode = jsonStr(root, "captureMode", "realtime").trim().toLowerCase(Locale.ROOT);
            demoFixedStep = capMode.equals("fixed") || jsonBool(root, "fixedStep", false);
            demoNoRecord = jsonBool(root, "noRecord", false);
            demoTimeOffset = jsonDouble(root, "timeOffset", 12.0);
            demoFrameIdx = 0;
            demoIrisZip = jsonStr(root, "irisZip", "").trim();
            demoIsVanilla = demoIrisZip.equalsIgnoreCase("VANILLA");
            demoIsIris = !demoIrisZip.isEmpty() && !demoIsVanilla;
            demoProfileIdx = parseProfileField(root, "profile", profileIdx);
            profileIdx = demoProfileIdx;
            profileName = BloodKnobs.PROFILE_NAMES[profileIdx].toLowerCase(Locale.ROOT);
            demoInitialPack = (root.has("initialPack") && !root.get("initialPack").isJsonNull())
                    ? resolvePackField(state, root, "initialPack") : -1;
            demoWarmupPacks.clear();
            if (root.has("warmupPacks") && root.get("warmupPacks").isJsonArray()) {
                for (JsonElement el : root.getAsJsonArray("warmupPacks")) {
                    if (el == null || !el.isJsonPrimitive()) continue;
                    JsonPrimitive prim = el.getAsJsonPrimitive();
                    int idx = -1;
                    if (prim.isNumber()) idx = clampInt(prim.getAsInt(), 0, PackEntry.SLOTS - 1);
                    else if (prim.isString()) idx = resolvePackIndex(state, prim.getAsString());
                    if (idx >= 0) demoWarmupPacks.add(idx);
                }
            }
            demoDayTimeRate = jsonDouble(root, "dayTimeRate", 0.0);
            demoHideGui = jsonBool(root, "hideGui", true);
            demoHideHud = jsonBool(root, "hideHud", true);
            demoGuiScale = hasNum(root, "guiScale") ? jsonInt(root, "guiScale", -1) : -1;

            if (hasNum(root, "time")) targetTime = jsonLong(root, "time", targetTime);
            else if (hasNum(root, "initialTime")) targetTime = jsonLong(root, "initialTime", targetTime);
            if (hasNum(root, "renderDistance")) {
                renderDistance = Math.max(2, jsonInt(root, "renderDistance", renderDistance));
                if (mc.options != null) mc.options.renderDistance().set(renderDistance);
            }
            if (System.getProperty("bloodstream.bench.world") == null) {
                String w = jsonStr(root, "world", "").trim();
                if (!w.isEmpty()) {
                    if (buildScenic && DemoScenicBuilder.PROTECTED_WORLD.equalsIgnoreCase(w)) {
                        LOG.warn("[BloodstreamBench] ignoring script world '{}' while buildScenic is enabled (keeping '{}')", w, worldName);
                    } else {
                        worldName = w;
                    }
                }
            }
            demoDimension = parseDimension(jsonStr(root, "dimension", "overworld"), Level.OVERWORLD);
            targetDimension = demoDimension;

            demoCamera.clear();
            double maxT = 0.0;
            if (root.has("camera") && root.get("camera").isJsonArray()) {
                for (JsonElement el : root.getAsJsonArray("camera")) {
                    if (!el.isJsonObject()) continue;
                    JsonObject o = el.getAsJsonObject();
                    CameraKey k = new CameraKey();
                    k.t = jsonDouble(o, "t", 0.0);
                    k.x = jsonDouble(o, "x", spawnX);
                    k.y = jsonDouble(o, "y", spawnY);
                    k.z = jsonDouble(o, "z", spawnZ);
                    k.yaw = jsonFloat(o, "yaw", spawnYaw);
                    k.pitch = jsonFloat(o, "pitch", spawnPitch);
                    demoCamera.add(k);
                    if (k.t > maxT) maxT = k.t;
                }
            }
            demoCamera.sort(Comparator.comparingDouble(k -> k.t));
            int cn = demoCamera.size();
            if (cn > 0) {
                camTs = new double[cn];
                camXs = new double[cn];
                camYs = new double[cn];
                camZs = new double[cn];
                camYaws = new double[cn];
                camPitches = new double[cn];
                for (int i = 0; i < cn; i++) {
                    CameraKey k = demoCamera.get(i);
                    camTs[i] = k.t;
                    camXs[i] = k.x;
                    camYs[i] = k.y;
                    camZs[i] = k.z;
                    camYaws[i] = (i == 0) ? k.yaw : unwrapAngle(camYaws[i - 1], k.yaw);
                    camPitches[i] = k.pitch;
                }
                camMxs = computeHermiteTangents(camTs, camXs);
                camMys = computeHermiteTangents(camTs, camYs);
                camMzs = computeHermiteTangents(camTs, camZs);
                camMyaws = computeHermiteTangents(camTs, camYaws);
                camMpitches = computeHermiteTangents(camTs, camPitches);

                CameraKey k0 = demoCamera.get(0);
                spawnX = k0.x;
                spawnY = k0.y;
                spawnZ = k0.z;
                spawnYaw = k0.yaw;
                spawnPitch = k0.pitch;
                customPos = true;
            }

            demoEvents.clear();
            if (root.has("events") && root.get("events").isJsonArray()) {
                int ord = 0;
                for (JsonElement el : root.getAsJsonArray("events")) {
                    if (!el.isJsonObject()) continue;
                    JsonObject o = el.getAsJsonObject();
                    DemoEvent ev = new DemoEvent();
                    ev.t = jsonDouble(o, "t", 0.0);
                    ev.order = ord++;
                    String ty = jsonStr(o, "type", "");
                    if (ty.isEmpty()) ty = jsonStr(o, "op", "");
                    if (ty.isEmpty()) ty = jsonStr(o, "event", "");
                    ev.type = ty.trim();
                    ev.raw = o;
                    demoEvents.add(ev);
                    if (ev.t > maxT) maxT = ev.t;
                }
            }
            demoEvents.sort(Comparator.comparingDouble((DemoEvent e) -> e.t).thenComparingInt(e -> e.order));
            demoDurationSec = hasNum(root, "durationSec")
                    ? Math.max(0.1, jsonDouble(root, "durationSec", 10.0))
                    : Math.max(5.0, maxT + 2.0);

            if (demoIsIris || demoIsVanilla) {
                bloodstream$setBypassed(true);
                setVanillaFancyClouds();
                BloodstreamProfiler.get().setBenchEnabled(false);
                irisHudHidden = true;
                try { state.knobs().showHud = false; } catch (Throwable ignored) {}
            } else {
                bloodstream$setBypassed(false);
                state.setProfile(demoProfileIdx);
                if (state.hotReloader() != null) state.hotReloader().setProfile(demoProfileIdx);
                state.snapTransition();
                disableIrisQuietly();
            }

            LOG.info("[BloodstreamBench] DEMO script loaded: {} ({}x{}@{}fps dur={}s dim={} camKeys={} events={} irisZip='{}' initialPack={} warmupPacks={} hideHud={} hideGui={} profile={})",
                    scriptPath, demoWidth, demoHeight, demoFps, fmt(demoDurationSec), dimensionName(demoDimension), demoCamera.size(), demoEvents.size(),
                    demoIrisZip, demoInitialPack, demoWarmupPacks, demoHideHud, demoHideGui, profileName);
            return true;
        } catch (Throwable t) {
            LOG.error("[BloodstreamBench] failed parsing demoScript '{}'", scriptPath, t);
            writeDemoErrorSummary("failed parsing demoScript: " + t.getMessage());
            return false;
        }
    }

    private void tickDemoPrep() {
        if (!demoPrepConfigured) {
            demoPrepConfigured = true;
            demoPrepTicks = 0;
            if (mc.options != null) {
                mc.options.hideGui = demoHideGui;
                try { mc.options.bobView().set(false); } catch (Throwable ignored) {}
                if (demoGuiScale >= 0) {
                    try {
                        mc.options.guiScale().set(demoGuiScale);
                        mc.resizeDisplay();
                    } catch (Throwable t) {
                        LOG.warn("[BloodstreamBench] failed applying guiScale={}: {}", demoGuiScale, t.toString());
                    }
                }
            }
            targetDimension = demoDimension;
            if (!demoCamera.isEmpty()) {
                CameraKey k0 = demoCamera.get(0);
                spawnX = k0.x; spawnY = k0.y; spawnZ = k0.z; spawnYaw = k0.yaw; spawnPitch = k0.pitch;
                teleportPlayer();
            } else if (!isInTargetDimension()) {
                teleportPlayer();
            }
            if (demoIsIris) {
                bloodstream$setBypassed(true);
                setVanillaFancyClouds();
                try {
                    demoIrisInfo = configureIris(true, demoIrisZip);
                } catch (Throwable t) {
                    demoIrisInfo = new IrisInfo();
                    demoIrisInfo.error = t.getClass().getSimpleName() + ": " + t.getMessage();
                    LOG.error("[BloodstreamBench] demo Iris configure failed for '{}'", demoIrisZip, t);
                }
                LOG.info("[BloodstreamBench] DEMO Iris '{}' configured: loadMs={} ok={} fallback={} err='{}'",
                        demoIrisZip, fmt(demoIrisInfo.loadMs), demoIrisInfo.ok, demoIrisInfo.fallback,
                        demoIrisInfo.error == null ? "" : demoIrisInfo.error);
                demoPrepNeedTicks = 160;
            } else if (demoIsVanilla) {
                bloodstream$setBypassed(true);
                setVanillaFancyClouds();
                if (irisClass() != null) {
                    demoIrisInfo = configureIris(false, "");
                    demoPrepNeedTicks = 60;
                } else {
                    demoPrepNeedTicks = 40;
                }
            } else {
                bloodstream$setBypassed(false);
                BloodState state = BloodState.get();
                state.setProfile(demoProfileIdx);
                if (state.hotReloader() != null) state.hotReloader().setProfile(demoProfileIdx);
                if (demoInitialPack >= 0) {
                    state.snapTransition();
                    state.selectPack(demoInitialPack, true);
                }
                demoPrepNeedTicks = renderDistance >= 24 ? 180 : (renderDistance >= 16 ? 120 : 60);
            }
            setWorldTime(targetTime);
            return;
        }
        if (!isInTargetDimension()) {
            dimensionArriveWait++;
            if (dimensionArriveWait < 600) return;
            LOG.warn("[BloodstreamBench] DEMO prep timed out waiting for dimension '{}'", dimensionName(targetDimension));
        } else {
            dimensionArriveWait = 0;
        }
        if (dimensionExtraWait > 0) {
            dimensionExtraWait--;
            return;
        }
        demoPrepTicks++;
        if (demoPrepTicks < demoPrepNeedTicks) return;
        boolean chunksOk = chunksNear(spawnX, spawnZ);
        boolean terrainOk = sodiumTerrainRenderComplete();
        int maxWait = Math.max(demoIsIris ? 360 : 280, renderDistance >= 24 ? 540 : (renderDistance >= 16 ? 380 : 240));
        if ((!chunksOk || !terrainOk) && demoPrepTicks < maxWait) return;

        LOG.info("[BloodstreamBench] DEMO prep complete after {} ticks (chunksOk={} terrainOk={})",
                demoPrepTicks, chunksOk, terrainOk);
        demoStarted = false;
        if (!demoIsIris && !demoIsVanilla && !demoWarmupPacks.isEmpty()) {
            demoWarmupActive = true;
            demoWarmupPackIdx = -1;
            demoWarmupFrameInPack = 0;
            demoWarmupSettleLeft = 0;
            demoWarmupRestorePack = demoInitialPack >= 0 ? demoInitialPack : BloodState.get().activePackIndex();
            LOG.info("[BloodstreamBench] DEMO warmup starting: packs={} ({} frames each + {} settle frames -> initialPack={})",
                    demoWarmupPacks, DEMO_WARMUP_FRAMES_PER_PACK, DEMO_WARMUP_SETTLE_FRAMES, demoWarmupRestorePack);
        } else {
            demoWarmupActive = false;
        }
        phase = Phase.DEMO_RECORDING;
    }

    private void stepDemoWarmup() {
        BloodState state = BloodState.get();
        if (demoWarmupSettleLeft > 0) {
            demoWarmupSettleLeft--;
            if (demoWarmupSettleLeft == 0) {
                demoWarmupActive = false;
                LOG.info("[BloodstreamBench] DEMO warmup complete (activePack={})", state.activePackIndex());
            }
            return;
        }
        if (demoWarmupPackIdx < 0 || demoWarmupFrameInPack >= DEMO_WARMUP_FRAMES_PER_PACK) {
            demoWarmupPackIdx++;
            demoWarmupFrameInPack = 0;
            if (demoWarmupPackIdx < demoWarmupPacks.size()) {
                int pack = demoWarmupPacks.get(demoWarmupPackIdx);
                state.snapTransition();
                state.selectPack(pack, true);
                demoWarmupFrameInPack = 1;
                LOG.info("[BloodstreamBench] DEMO warmup pack [{}/{}] -> {}",
                        demoWarmupPackIdx + 1, demoWarmupPacks.size(), pack);
                return;
            }
            state.snapTransition();
            state.selectPack(demoWarmupRestorePack, true);
            demoWarmupSettleLeft = DEMO_WARMUP_SETTLE_FRAMES - 1;
            LOG.info("[BloodstreamBench] DEMO warmup restoring initialPack={} ({} settle frames)",
                    demoWarmupRestorePack, DEMO_WARMUP_SETTLE_FRAMES);
            return;
        }
        demoWarmupFrameInPack++;
    }

    private void tickDemoRecording() {
        LocalPlayer p = mc.player;
        if (p == null) return;
        p.noPhysics = true;
        p.setDeltaMovement(0.0, 0.0, 0.0);
        p.fallDistance = 0f;
        Abilities ab = p.getAbilities();
        if (!ab.mayfly || !ab.flying) {
            ab.mayfly = true;
            ab.flying = true;
            p.onUpdateAbilities();
        }
    }

    private void startDemoRecording() {
        demoStarted = true;
        RenderTarget main = mc.getMainRenderTarget();
        demoSrcW = main != null ? main.width : (mc.getWindow() != null ? mc.getWindow().getWidth() : demoWidth);
        demoSrcH = main != null ? main.height : (mc.getWindow() != null ? mc.getWindow().getHeight() : demoHeight);

        demoFrameIdx = 0;
        demoTotalFrames = Math.max(1, (int) Math.round(demoDurationSec * demoFps));
        if (!demoNoRecord) {
            try {
                pboRecorder = new AsyncPboRecorder();
                pboRecorder.start(demoOutMp4, demoWidth, demoHeight, demoFps);
            } catch (Throwable t) {
                LOG.error("[BloodstreamBench] failed to start AsyncPboRecorder", t);
                pboRecorder = null;
                writeDemoErrorSummary("AsyncPboRecorder start failed: " + t.getMessage());
                phase = Phase.DONE;
                return;
            }
        } else {
            pboRecorder = null;
        }

        if (demoOutMeta != null) {
            try {
                Path parent = demoOutMeta.getParent();
                if (parent != null) Files.createDirectories(parent);
                demoMetaWriter = Files.newBufferedWriter(demoOutMeta, StandardCharsets.UTF_8);
                demoMetaLines = 0;
            } catch (IOException e) {
                LOG.warn("[BloodstreamBench] failed opening demo meta '{}': {}", demoOutMeta, e.toString());
                demoMetaWriter = null;
            }
        }

        int capSamples = Math.min(300_000, Math.max(10_000, (int) Math.ceil(demoDurationSec * 240.0)));
        recorder.resetLive();
        recorder.start("demo", 0, capSamples);
        demoStartNs = System.nanoTime();
        demoLastFrameNs = demoStartNs;
        demoPrevPostNs = demoStartNs;
        demoEventIndex = 0;
        demoBaseDayTime = mc.level != null ? mc.level.getDayTime() : targetTime;
        demoTimeAnchorSec = 0.0;
        demoLastServerDayTime = Math.round(demoBaseDayTime);
        demoCursorActive = false;
        demoPressed = false;
        demoClickRipple = 0f;
        demoClickReleaseT = -1.0;
        demoCursorMove = null;
        demoSliderDrag = null;
        demoSplitAnim = null;
        BloodstreamDrawerScreen.clearDemoCursor();

        LOG.info("[BloodstreamBench] DEMO recording started: {} ({}x{}@{}fps, src={}x{}, dur={}s)",
                demoOutMp4, demoWidth, demoHeight, demoFps, demoSrcW, demoSrcH, fmt(demoDurationSec));
    }

    private void demoFramePre() {
        if (mc.level == null || mc.player == null) return;
        if (demoWarmupActive) {
            applyDemoCamera(0.0);
            stepDemoWarmup();
            if (!demoIsIris && !demoIsVanilla) {
                BloodState state = BloodState.get();
                if (state.isInitialized()) {
                    double effectiveDay = mc.level.getDayTime();
                    float worldTime01 = (float) ((((effectiveDay % 24000.0) + 24000.0) % 24000.0) / 24000.0);
                    float rain = mc.level.getRainLevel(1.0f);
                    state.updateFrame(worldTime01, rain, dimensionId(mc.level));
                }
            }
            return;
        }
        if (!demoStarted) {
            startDemoRecording();
            if (phase != Phase.DEMO_RECORDING) return;
        }

        long nowNs = System.nanoTime();
        double t;
        float dt;
        if (demoFixedStep) {
            dt = (float) (1.0 / demoFps);
            t = demoFrameIdx / (double) demoFps;
            BloodState.demoFixedDt = dt;
            com.bloodstream.v2.BloodstreamV2Pipeline.demoFixedTimeSec = (float) (demoTimeOffset + t);
        } else {
            t = Math.max(0.0, (nowNs - demoStartNs) * 1e-9);
            dt = (float) Math.max(0.0, Math.min(0.25, (nowNs - demoLastFrameNs) * 1e-9));
            BloodState.demoFixedDt = -1f;
            com.bloodstream.v2.BloodstreamV2Pipeline.demoFixedTimeSec = Float.NaN;
        }
        demoLastFrameNs = nowNs;
        demoDrawerOpenedThisFrame = false;

        // 1. Interpolate camera and advance dayTime smoothly.
        applyDemoCamera(t);
        double curDayTime = demoBaseDayTime;
        if (demoDayTimeRate != 0.0) {
            curDayTime = demoBaseDayTime + (t - demoTimeAnchorSec) * demoDayTimeRate;
            long rounded = Math.round(curDayTime);
            mc.level.setDayTime(rounded);
            if (rounded != demoLastServerDayTime) {
                demoLastServerDayTime = rounded;
                IntegratedServer server = mc.getSingleplayerServer();
                if (server != null) {
                    ServerLevel sl = server.overworld();
                    if (sl != null) {
                        server.execute(() -> {
                            try { sl.setDayTime(rounded); } catch (Throwable ignored) {}
                        });
                    }
                }
            }
        }

        // 2. Fire all due events in exact order.
        while (demoEventIndex < demoEvents.size() && demoEvents.get(demoEventIndex).t <= t) {
            DemoEvent ev = demoEvents.get(demoEventIndex++);
            try {
                dispatchDemoEvent(ev, t);
            } catch (Throwable err) {
                LOG.warn("[BloodstreamBench] demo event '{}' at t={} failed: {}", ev.type, fmt(ev.t), err.toString());
            }
        }

        // 3. Update active UI cursor / ripple / slider / split animations.
        updateDemoAnimations(t, dt);

        // 4. Push demo cursor state to BloodstreamDrawerScreen when open.
        if (mc.screen instanceof BloodstreamDrawerScreen) {
            if (demoCursorActive) {
                BloodstreamDrawerScreen.setDemoCursor(true, demoMx, demoMy, demoPressed, demoClickRipple);
            } else {
                BloodstreamDrawerScreen.clearDemoCursor();
            }
        }

        // 5. Evaluate BloodState at render rate so transitions, knob drags, and time-of-day are silky smooth.
        if (!demoIsIris && !demoIsVanilla) {
            BloodState state = BloodState.get();
            if (state.isInitialized()) {
                double effectiveDay = demoDayTimeRate != 0.0 ? curDayTime : (double) mc.level.getDayTime();
                float worldTime01 = (float) ((((effectiveDay % 24000.0) + 24000.0) % 24000.0) / 24000.0);
                float rain = mc.level.getRainLevel(1.0f);
                state.updateFrame(worldTime01, rain, dimensionId(mc.level));
            }
        }
    }

    private void applyDemoCamera(double t) {
        if (demoCamera.isEmpty() || camTs == null) return;
        LocalPlayer p = mc.player;
        if (p == null) return;
        int n = camTs.length;
        double x, y, z, yawD, pitchD;
        if (n == 1 || t <= camTs[0]) {
            x = camXs[0]; y = camYs[0]; z = camZs[0]; yawD = camYaws[0]; pitchD = camPitches[0];
        } else if (t >= camTs[n - 1]) {
            x = camXs[n - 1]; y = camYs[n - 1]; z = camZs[n - 1]; yawD = camYaws[n - 1]; pitchD = camPitches[n - 1];
        } else {
            int seg = 0;
            while (seg < n - 2 && camTs[seg + 1] < t) seg++;
            x = evalHermite(t, camTs, camXs, camMxs, seg);
            y = evalHermite(t, camTs, camYs, camMys, seg);
            z = evalHermite(t, camTs, camZs, camMzs, seg);
            yawD = evalHermite(t, camTs, camYaws, camMyaws, seg);
            pitchD = evalHermite(t, camTs, camPitches, camMpitches, seg);
        }
        float yaw = (float) yawD;
        float pitch = (float) Math.max(-89.9, Math.min(89.9, pitchD));

        p.noPhysics = true;
        Abilities ab = p.getAbilities();
        if (!ab.mayfly || !ab.flying) {
            ab.mayfly = true;
            ab.flying = true;
            p.onUpdateAbilities();
        }
        p.setDeltaMovement(0.0, 0.0, 0.0);
        p.fallDistance = 0f;
        p.setPos(x, y, z);
        p.xo = x;
        p.yo = y;
        p.zo = z;
        p.xOld = x;
        p.yOld = y;
        p.zOld = z;
        p.setYRot(yaw);
        p.yRotO = yaw;
        p.yHeadRot = yaw;
        p.yHeadRotO = yaw;
        p.setXRot(pitch);
        p.xRotO = pitch;
        p.yBob = yaw;
        p.yBobO = yaw;
        p.xBob = pitch;
        p.xBobO = pitch;
    }

    private void dispatchDemoEvent(DemoEvent ev, double t) {
        JsonObject o = ev.raw;
        BloodState state = BloodState.get();
        boolean bsActive = !demoIsIris && !demoIsVanilla;
        switch (ev.type) {
            case "setPack" -> {
                if (!bsActive) return;
                int idx = resolvePackField(state, o, "pack");
                if (idx < 0) return;
                boolean instant = jsonBool(o, "instant", false);
                if (!instant) {
                    BloodKnobs k = state.knobs();
                    if (hasNum(o, "mode")) k.transitionMode = clampInt(jsonInt(o, "mode", k.transitionMode), 0, 5);
                    if (hasNum(o, "duration")) k.transitionDuration = Math.max(0.05f, jsonFloat(o, "duration", k.transitionDuration));
                    if (hasNum(o, "rimColor")) k.rimColor = clampInt(jsonInt(o, "rimColor", k.rimColor), 0, BloodKnobs.RIM_COLORS.length - 1);
                }
                state.selectPack(idx, instant);
            }
            case "setProfile" -> {
                if (!bsActive) return;
                int p = parseProfileField(o, "profile", -1);
                if (p >= 0 && p <= 4) {
                    state.setProfile(p);
                    if (state.hotReloader() != null) state.hotReloader().setProfile(p);
                }
            }
            case "setTime" -> {
                long time = jsonLong(o, "time", targetTime);
                demoBaseDayTime = time;
                demoTimeAnchorSec = t;
                demoLastServerDayTime = time;
                setWorldTime(time);
            }
            case "setSplit" -> {
                if (!bsActive) return;
                boolean on = jsonBool(o, "on", false);
                if (on) {
                    int curB = state.activePackIndex();
                    if (o.has("packB") && !o.get("packB").isJsonNull()) {
                        int pb = resolvePackField(state, o, "packB");
                        if (pb >= 0) curB = pb;
                    }
                    if (o.has("packA") && !o.get("packA").isJsonNull()) {
                        int packA = resolvePackField(state, o, "packA");
                        if (packA >= 0) {
                            state.snapTransition();
                            state.selectPack(packA, true);
                            state.pinSplitA();
                            state.selectPack(curB, true);
                        }
                    } else if (!state.splitScreen()) {
                        state.toggleSplitScreen();
                    }
                    if (hasNum(o, "splitX")) state.setSplitX(jsonFloat(o, "splitX", 0.5f));
                } else {
                    if (state.splitScreen()) state.toggleSplitScreen();
                    demoSplitAnim = null;
                }
            }
            case "animateSplit" -> {
                if (!bsActive) return;
                SplitAnim sa = new SplitAnim();
                sa.startT = t;
                sa.dur = Math.max(0.001, jsonDouble(o, "dur", 1.0));
                float curX = state.splitX() >= 0f ? state.splitX() : state.knobs().splitX;
                sa.fromX = jsonFloat(o, "fromX", curX);
                sa.toX = jsonFloat(o, "toX", 0.5f);
                demoSplitAnim = sa;
            }
            case "setTransitionMode" -> {
                if (!bsActive) return;
                BloodKnobs k = state.knobs();
                if (hasNum(o, "mode")) k.transitionMode = clampInt(jsonInt(o, "mode", k.transitionMode), 0, 5);
                if (hasNum(o, "duration")) k.transitionDuration = Math.max(0.05f, jsonFloat(o, "duration", k.transitionDuration));
                if (hasNum(o, "rimColor")) k.rimColor = clampInt(jsonInt(o, "rimColor", k.rimColor), 0, BloodKnobs.RIM_COLORS.length - 1);
            }
            case "setKnob" -> {
                if (!bsActive) return;
                applyDemoKnob(state.knobs(), jsonStr(o, "name", ""), jsonFloat(o, "value", 0f));
            }
            case "resetKnobs" -> {
                if (!bsActive) return;
                boolean keepHud = state.knobs().showHud;
                state.knobs().reset();
                state.knobs().showHud = keepHud;
            }
            case "openDrawer" -> {
                if (!bsActive) return;
                BloodstreamDrawerScreen scr = (mc.screen instanceof BloodstreamDrawerScreen d) ? d : new BloodstreamDrawerScreen();
                int tab = clampInt(jsonInt(o, "tab", 0), 0, 3);
                scr.openTab(tab);
                if (o.has("hoverPreview") && !o.get("hoverPreview").isJsonNull()) {
                    scr.setHoverPreview(o.get("hoverPreview").getAsBoolean());
                }
                if (hasNum(o, "scroll")) {
                    scr.setScroll(tab, jsonFloat(o, "scroll", 0f));
                }
                if (mc.screen != scr) mc.setScreen(scr);
                if (!demoCursorActive) {
                    int guiW = mc.getWindow() != null ? mc.getWindow().getGuiScaledWidth() : 640;
                    int pw = scr.panelWidth() > 0 ? scr.panelWidth() : 272;
                    int px = scr.panelX() > 0 ? scr.panelX() : Math.max(4, guiW - pw - 8);
                    demoMx = Math.max(10f, px - 30f);
                    demoMy = 120f;
                    demoCursorActive = true;
                    demoPressed = false;
                    demoClickRipple = 0f;
                }
                demoDrawerOpenedThisFrame = true;
            }
            case "closeDrawer" -> {
                cancelActiveSliderDrag();
                if (mc.screen instanceof BloodstreamDrawerScreen) mc.setScreen(null);
                demoCursorActive = false;
                demoPressed = false;
                demoClickRipple = 0f;
                demoClickReleaseT = -1.0;
                demoCursorMove = null;
                BloodstreamDrawerScreen.clearDemoCursor();
            }
            case "setScroll" -> {
                if (mc.screen instanceof BloodstreamDrawerScreen scr) {
                    int tab = hasNum(o, "tab") ? clampInt(jsonInt(o, "tab", scr.currentTab()), 0, 3) : scr.currentTab();
                    float val = hasNum(o, "value") ? jsonFloat(o, "value", 0f)
                            : (hasNum(o, "val") ? jsonFloat(o, "val", 0f) : jsonFloat(o, "scroll", 0f));
                    scr.setScroll(tab, val);
                    demoDrawerOpenedThisFrame = true;
                }
            }
            case "cursorMove" -> {
                cancelActiveSliderDrag();
                CursorMove cm = new CursorMove();
                cm.startT = t;
                cm.dur = Math.max(0.001, jsonDouble(o, "dur", 0.35));
                cm.startX = demoMx;
                cm.startY = demoMy;
                cm.targetX = demoMx;
                cm.targetY = demoMy;
                cm.target = (o.has("target") && o.get("target").isJsonObject()) ? o.getAsJsonObject("target") : null;
                cm.startedWhenDrawerOpened = demoDrawerOpenedThisFrame;
                demoCursorMove = cm;
            }
            case "cursorClick" -> {
                if (mc.screen instanceof BloodstreamDrawerScreen scr) {
                    if (demoCursorMove != null) {
                        if (!demoCursorMove.resolved) {
                            float[] pt = resolveDemoTarget(scr, demoCursorMove.target);
                            if (pt != null) {
                                demoCursorMove.targetX = pt[0];
                                demoCursorMove.targetY = pt[1];
                                demoCursorMove.resolved = true;
                            }
                        }
                        if (demoCursorMove.resolved) {
                            demoMx = demoCursorMove.targetX;
                            demoMy = demoCursorMove.targetY;
                        }
                        demoCursorMove = null;
                    }
                    scr.mouseClicked(demoMx, demoMy, 0);
                    demoCursorActive = true;
                    demoPressed = true;
                    demoClickRipple = 0.01f;
                    demoClickReleaseT = t + 0.065;
                    demoDrawerOpenedThisFrame = true;
                }
            }
            case "cursorDragSlider" -> {
                demoCursorMove = null;
                cancelActiveSliderDrag();
                SliderDrag sd = new SliderDrag();
                sd.startT = t;
                sd.dur = Math.max(0.001, jsonDouble(o, "dur", 0.6));
                sd.label = jsonStr(o, "label", "");
                sd.hasFromFrac = hasNum(o, "fromFrac");
                sd.fromFrac = jsonFloat(o, "fromFrac", 0f);
                sd.toFrac = Math.max(0f, Math.min(1f, jsonFloat(o, "toFrac", 0.5f)));
                demoSliderDrag = sd;
            }
            case "setHud" -> {
                boolean show = jsonBool(o, "show", false);
                demoHideHud = !show;
                if (mc.options != null) mc.options.hideGui = !show;
                if (bsActive) state.knobs().showHud = show;
            }
            default -> LOG.warn("[BloodstreamBench] unknown demo event type '{}'", ev.type);
        }
    }

    private void cancelActiveSliderDrag() {
        if (demoSliderDrag != null) {
            if (demoSliderDrag.started && mc.screen instanceof BloodstreamDrawerScreen scr) {
                scr.mouseReleased(demoSliderDrag.lastX, demoSliderDrag.sy, 0);
            }
            demoSliderDrag = null;
            demoPressed = false;
        }
    }

    private void applyDemoKnob(BloodKnobs k, String name, float v) {
        switch (name) {
            case "fogMul" -> k.fogMul = v;
            case "exposureMul" -> k.exposureMul = v;
            case "temperature" -> k.temperature = v;
            case "cloudCoverageMul" -> k.cloudCoverageMul = v;
            case "saturationMul" -> k.saturationMul = v;
            case "bloomMul" -> k.bloomMul = v;
            case "waterWaveAmpMul" -> k.waterWaveAmpMul = v;
            case "sunIntensityMul" -> k.sunIntensityMul = v;
            case "contrastMul" -> k.contrastMul = v;
            case "vibranceMul" -> k.vibranceMul = v;
            case "bloomThresholdMul" -> k.bloomThresholdMul = v;
            case "godrayMul" -> k.godrayMul = v;
            case "vignetteMul" -> k.vignetteMul = v;
            case "waterClarityMul" -> k.waterClarityMul = v;
            case "waterReflectMul" -> k.waterReflectMul = v;
            case "rimGlow" -> k.rimGlow = v;
            case "shadowStrengthMul" -> k.shadowStrengthMul = v;
            case "ambientBoostMul" -> k.ambientBoostMul = v;
            default -> LOG.warn("[BloodstreamBench] unknown demo knob '{}'", name);
        }
    }

    private float[] resolveDemoTarget(BloodstreamDrawerScreen scr, JsonObject tgt) {
        if (tgt == null) return null;
        String kind = jsonStr(tgt, "kind", "");
        String key = jsonStr(tgt, "key", "");
        int index = jsonInt(tgt, "index", 0);
        if (kind.equals("xy")) {
            float x = jsonFloat(tgt, "x", demoMx);
            float y = jsonFloat(tgt, "y", demoMy);
            boolean likelyNorm = x >= 0f && x <= 1f && y >= 0f && y <= 1f && (x > 0f || y > 0f);
            if (jsonBool(tgt, "normalized", likelyNorm) && mc.getWindow() != null) {
                x *= mc.getWindow().getGuiScaledWidth();
                y *= mc.getWindow().getGuiScaledHeight();
            }
            return new float[]{x, y};
        }
        if (scr == null) return null;
        if (kind.equals("slider")) {
            String lbl = !key.isEmpty() ? key : jsonStr(tgt, "label", "");
            if (hasNum(tgt, "frac")) {
                float[] r = scr.findSliderRect(lbl);
                if (r != null && r.length >= 4 && r[2] > 0f) {
                    float frac = Math.max(0f, Math.min(1f, jsonFloat(tgt, "frac", 0.5f)));
                    return new float[]{r[0] + r[2] * frac, r[1] + r[3] * 0.5f};
                }
            }
            float[] c = scr.findTargetCenter("slider", lbl, index);
            return (c != null && c.length >= 2) ? c : null;
        }
        float[] c = scr.findTargetCenter(kind, key, index);
        return (c != null && c.length >= 2) ? c : null;
    }

    private void updateDemoAnimations(double t, float dt) {
        BloodstreamDrawerScreen scr = (mc.screen instanceof BloodstreamDrawerScreen d) ? d : null;

        if (demoClickRipple > 0f) {
            demoClickRipple += dt / 0.28f;
            if (demoClickRipple >= 1.0f) demoClickRipple = 0f;
        }

        if (demoClickReleaseT >= 0.0 && t >= demoClickReleaseT) {
            demoClickReleaseT = -1.0;
            if (demoSliderDrag == null) {
                if (scr != null) scr.mouseReleased(demoMx, demoMy, 0);
                demoPressed = false;
            }
        }

        if (demoCursorMove != null) {
            CursorMove cm = demoCursorMove;
            if (!cm.resolved || (cm.startedWhenDrawerOpened && cm.resolveAttempts < 2)) {
                float[] pt = resolveDemoTarget(scr, cm.target);
                cm.resolveAttempts++;
                if (pt != null) {
                    cm.targetX = pt[0];
                    cm.targetY = pt[1];
                    cm.resolved = true;
                    if (!demoDrawerOpenedThisFrame) cm.startedWhenDrawerOpened = false;
                }
            }
            double u = clamp01((t - cm.startT) / cm.dur);
            if (cm.resolved) {
                double e = easeInOutCubic(u);
                demoMx = (float) (cm.startX + (cm.targetX - cm.startX) * e);
                demoMy = (float) (cm.startY + (cm.targetY - cm.startY) * e);
                demoCursorActive = true;
            }
            if (u >= 1.0 && (cm.resolved || cm.resolveAttempts > 20)) {
                demoCursorMove = null;
            }
        }

        if (demoSliderDrag != null) {
            SliderDrag sd = demoSliderDrag;
            if (scr == null) {
                demoSliderDrag = null;
                demoPressed = false;
            } else {
                if (!sd.started) {
                    float[] r = scr.findSliderRect(sd.label);
                    if (r != null && r.length >= 4 && r[2] > 0f) {
                        sd.sy = r[1] + r[3] * 0.5f;
                        sd.sx = sd.hasFromFrac ? (r[0] + r[2] * Math.max(0f, Math.min(1f, sd.fromFrac))) : demoMx;
                        sd.ex = r[0] + r[2] * sd.toFrac;
                        sd.lastX = sd.sx;
                        demoMx = sd.sx;
                        demoMy = sd.sy;
                        scr.mouseClicked(sd.sx, sd.sy, 0);
                        demoCursorActive = true;
                        demoPressed = true;
                        demoClickRipple = 0.01f;
                        sd.started = true;
                    } else if (++sd.resolveAttempts > 30) {
                        LOG.warn("[BloodstreamBench] cursorDragSlider could not find slider '{}'", sd.label);
                        demoSliderDrag = null;
                    }
                }
                if (sd.started) {
                    double u = clamp01((t - sd.startT) / sd.dur);
                    double e = easeInOutCubic(u);
                    float x = (float) (sd.sx + (sd.ex - sd.sx) * e);
                    double dx = x - sd.lastX;
                    sd.lastX = x;
                    demoMx = x;
                    demoMy = sd.sy;
                    scr.mouseDragged(x, sd.sy, 0, dx, 0.0);
                    if (u >= 1.0) {
                        scr.mouseReleased(sd.ex, sd.sy, 0);
                        demoPressed = false;
                        demoSliderDrag = null;
                    }
                }
            }
        }

        if (demoSplitAnim != null && !demoIsIris && !demoIsVanilla) {
            SplitAnim sa = demoSplitAnim;
            double u = clamp01((t - sa.startT) / sa.dur);
            double e = easeInOutCubic(u);
            BloodState.get().setSplitX((float) (sa.fromX + (sa.toX - sa.fromX) * e));
            if (u >= 1.0) demoSplitAnim = null;
        }
    }

    private void demoFramePost() {
        if (!demoStarted) return;
        long nowNs = System.nanoTime();
        double t = demoFixedStep ? (demoFrameIdx / (double) demoFps) : Math.max(0.0, (nowNs - demoStartNs) * 1e-9);
        long deltaNs = nowNs - demoPrevPostNs;
        double instFps = deltaNs > 0L ? (1_000_000_000.0 / deltaNs) : 0.0;
        double liveFps = recorder.liveFps();

        RenderTarget main = mc.getMainRenderTarget();
        long pboStartNs = System.nanoTime();
        if (main != null && pboRecorder != null && pboRecorder.isActive()) {
            demoSrcW = main.width;
            demoSrcH = main.height;
            boolean captured = demoFixedStep
                    ? pboRecorder.captureExactFrame(main.frameBufferId, main.width, main.height, 1)
                    : pboRecorder.captureIfDue(main.frameBufferId, main.width, main.height, nowNs);
            if (captured && demoMetaWriter != null) {
                writeDemoMetaLine(t, instFps, liveFps);
            }
        } else if (demoNoRecord && demoMetaWriter != null) {
            writeDemoMetaLine(t, instFps, liveFps);
        }
        long pboElapsedNs = System.nanoTime() - pboStartNs;
        if (pboElapsedNs > 0L) {
            recorder.shiftClockNanos(pboElapsedNs);
        }
        demoPrevPostNs = System.nanoTime();

        demoFrameIdx++;
        if (demoFixedStep ? (demoFrameIdx >= demoTotalFrames) : (t >= demoDurationSec)) {
            finishDemo();
        }
    }

    private void writeDemoMetaLine(double t, double instFps, double liveFps) {
        int pack;
        String packName;
        int transMode;
        float transPct;
        boolean split;
        float splitX;
        boolean drawer = mc.screen instanceof BloodstreamDrawerScreen;
        if (demoIsIris) {
            pack = -1;
            packName = demoIrisZip;
            transMode = 0;
            transPct = 100f;
            split = false;
            splitX = -1f;
        } else if (demoIsVanilla) {
            pack = 0;
            packName = "Vanilla";
            transMode = 0;
            transPct = 100f;
            split = false;
            splitX = -1f;
        } else {
            BloodState state = BloodState.get();
            pack = state.activePackIndex();
            packName = state.getActiveEntry().name;
            transMode = state.knobs().transitionMode;
            transPct = state.transitionProgress() * 100f;
            split = state.splitScreen();
            splitX = state.splitX();
        }
        StringBuilder sb = new StringBuilder(192);
        sb.append("{\"t\":").append(String.format(Locale.ROOT, "%.4f", t))
          .append(",\"instFps\":").append(String.format(Locale.ROOT, "%.2f", instFps))
          .append(",\"liveFps\":").append(String.format(Locale.ROOT, "%.2f", liveFps))
          .append(",\"pack\":").append(pack)
          .append(",\"packName\":\"");
        appendJsonEscaped(sb, packName);
        sb.append("\",\"transMode\":").append(transMode)
          .append(",\"transPct\":").append(String.format(Locale.ROOT, "%.1f", transPct))
          .append(",\"split\":").append(split)
          .append(",\"splitX\":").append(String.format(Locale.ROOT, "%.3f", splitX))
          .append(",\"drawer\":").append(drawer)
          .append("}\n");
        try {
            demoMetaWriter.write(sb.toString());
            if (++demoMetaLines % 60 == 0) demoMetaWriter.flush();
        } catch (IOException e) {
            LOG.warn("[BloodstreamBench] failed writing demo meta line: {}", e.toString());
        }
    }

    private void finishDemo() {
        double actualDur = demoStartNs > 0L ? Math.max(0.0, (System.nanoTime() - demoStartNs) * 1e-9) : 0.0;
        long written = 0L, dropped = 0L, unique = 0L;
        if (pboRecorder != null) {
            pboRecorder.stop();
            written = pboRecorder.writtenFrames();
            dropped = pboRecorder.droppedFrames();
            unique = pboRecorder.uniqueCaptures();
            pboRecorder = null;
        }
        closeDemoMetaWriter();
        cancelActiveSliderDrag();
        demoCursorActive = false;
        BloodState.demoFixedDt = -1f;
        com.bloodstream.v2.BloodstreamV2Pipeline.demoFixedTimeSec = Float.NaN;
        demoPressed = false;
        demoClickRipple = 0f;
        demoClickReleaseT = -1.0;
        demoCursorMove = null;
        demoSplitAnim = null;
        BloodstreamDrawerScreen.clearDemoCursor();

        double avgFps = 0.0, medianFps = 0.0, p1LowFps = 0.0;
        int samples = recorder.sampleCount();
        if (samples > 0) {
            FrameBenchRecorder.BenchResult res = recorder.finish(0f, 0f, 0f,
                    !demoIsIris && !demoIsVanilla && BloodState.get().nativeActive());
            avgFps = res.avgFps;
            medianFps = res.medianFps;
            p1LowFps = res.p1LowFps;
        }

        int actualGuiScale = mc.getWindow() != null ? (int) Math.round(mc.getWindow().getGuiScale()) : demoGuiScale;
        JsonObject sum = new JsonObject();
        sum.addProperty("ok", true);
        sum.addProperty("mode", "demo");
        sum.addProperty("avgFps", avgFps);
        sum.addProperty("medianFps", medianFps);
        sum.addProperty("p1LowFps", p1LowFps);
        sum.addProperty("samples", samples);
        sum.addProperty("writtenFrames", written);
        sum.addProperty("droppedFrames", dropped);
        sum.addProperty("uniqueCaptures", unique);
        sum.addProperty("durationSec", actualDur);
        sum.addProperty("requestedDurationSec", demoDurationSec);
        sum.addProperty("srcW", demoSrcW);
        sum.addProperty("srcH", demoSrcH);
        sum.addProperty("outW", demoWidth);
        sum.addProperty("outH", demoHeight);
        sum.addProperty("fps", demoFps);
        sum.addProperty("guiScale", actualGuiScale);
        sum.addProperty("irisZip", demoIrisZip);
        sum.addProperty("initialPack", demoInitialPack);
        sum.addProperty("profile", demoProfileIdx);
        sum.addProperty("outMp4", demoOutMp4 != null ? demoOutMp4.toString() : "");
        sum.addProperty("outMeta", demoOutMeta != null ? demoOutMeta.toString() : "");
        if (demoIrisInfo != null) {
            sum.addProperty("irisOk", demoIrisInfo.ok);
            sum.addProperty("irisFallback", demoIrisInfo.fallback);
            sum.addProperty("irisLoadMs", demoIrisInfo.loadMs);
            sum.addProperty("irisError", demoIrisInfo.error == null ? "" : demoIrisInfo.error);
        }
        Path summaryPath = demoOutSummary != null ? demoOutSummary : outDir.resolve("demo_summary.json");
        writeJson(summaryPath, sum);
        completedSteps = 1;
        LOG.info("[BloodstreamBench] DEMO complete: avgFps={} medianFps={} p1Low={} written={} dropped={} dur={}s -> {}",
                fmt(avgFps), fmt(medianFps), fmt(p1LowFps), written, dropped, fmt(actualDur), summaryPath);
        phase = Phase.DONE;
    }

    private void writeDemoErrorSummary(String error) {
        JsonObject sum = new JsonObject();
        sum.addProperty("ok", false);
        sum.addProperty("mode", mode);
        sum.addProperty("error", error == null ? "" : error);
        Path target = demoOutSummary != null ? demoOutSummary : outDir.resolve("demo_summary.json");
        writeJson(target, sum);
    }

    // ---- Scout mode ----

    private boolean loadScoutScript(BloodState state) {
        Path scriptPath = resolveScriptPath();
        if (scriptPath == null || !Files.isRegularFile(scriptPath)) {
            if (buildScenic && (demoScriptPath == null || demoScriptPath.isBlank())) {
                scoutShots.clear();
                LOG.info("[BloodstreamBench] scout build-only scenic run (no demoScript; 0 shots)");
                return true;
            }
            LOG.error("[BloodstreamBench] scout mode requires valid -Dbloodstream.bench.demoScript (got '{}')", demoScriptPath);
            writeDemoErrorSummary("missing demoScript: " + demoScriptPath);
            return false;
        }
        try {
            JsonObject root = JsonParser.parseString(Files.readString(scriptPath, StandardCharsets.UTF_8)).getAsJsonObject();
            String scriptOutDir = jsonStr(root, "outDir", "");
            if (!scriptOutDir.isBlank()) {
                outDir = resolveOutputPath(scriptOutDir, outDir);
                Files.createDirectories(outDir);
            }
            scoutIrisZip = jsonStr(root, "irisZip", "").trim();
            scoutDefaultProfile = parseProfileField(root, "profile", profileIdx);
            profileIdx = scoutDefaultProfile;
            profileName = BloodKnobs.PROFILE_NAMES[profileIdx].toLowerCase(Locale.ROOT);
            if (hasNum(root, "renderDistance")) {
                renderDistance = Math.max(2, jsonInt(root, "renderDistance", renderDistance));
                if (mc.options != null) mc.options.renderDistance().set(renderDistance);
            }
            if (System.getProperty("bloodstream.bench.world") == null) {
                String w = jsonStr(root, "world", "").trim();
                if (!w.isEmpty()) {
                    if (buildScenic && DemoScenicBuilder.PROTECTED_WORLD.equalsIgnoreCase(w)) {
                        LOG.warn("[BloodstreamBench] ignoring script world '{}' while buildScenic is enabled (keeping '{}')", w, worldName);
                    } else {
                        worldName = w;
                    }
                }
            }
            scoutDefaultDimension = parseDimension(jsonStr(root, "dimension", "overworld"), Level.OVERWORLD);
            boolean scoutDefaultHideHud = jsonBool(root, "hideHud", true);
            scoutHideHud = scoutDefaultHideHud;

            scoutShots.clear();
            if (root.has("shots") && root.get("shots").isJsonArray()) {
                int idx = 0;
                for (JsonElement el : root.getAsJsonArray("shots")) {
                    if (!el.isJsonObject()) continue;
                    JsonObject o = el.getAsJsonObject();
                    ScoutShot s = new ScoutShot();
                    s.name = safeFileStem(jsonStr(o, "name", String.format(Locale.ROOT, "shot_%02d", idx)));
                    s.x = jsonDouble(o, "x", spawnX);
                    s.y = jsonDouble(o, "y", spawnY);
                    s.z = jsonDouble(o, "z", spawnZ);
                    s.yaw = jsonFloat(o, "yaw", spawnYaw);
                    s.pitch = jsonFloat(o, "pitch", spawnPitch);
                    s.hasTime = hasNum(o, "time");
                    s.time = jsonLong(o, "time", targetTime);
                    s.pack = resolvePackField(state, o, "pack");
                    s.profile = parseProfileField(o, "profile", -1);
                    s.waitTicks = Math.max(1, jsonInt(o, "waitTicks", 25));
                    s.dimension = parseDimension(jsonStr(o, "dimension", ""), scoutDefaultDimension);
                    s.hideHud = jsonBool(o, "hideHud", scoutDefaultHideHud);
                    scoutShots.add(s);
                    idx++;
                }
            }
            if (!scoutShots.isEmpty()) {
                ScoutShot s0 = scoutShots.get(0);
                spawnX = s0.x; spawnY = s0.y; spawnZ = s0.z; spawnYaw = s0.yaw; spawnPitch = s0.pitch;
                targetDimension = s0.dimension;
                scoutHideHud = s0.hideHud;
                customPos = true;
                if (s0.hasTime) targetTime = s0.time;
            } else {
                targetDimension = scoutDefaultDimension;
            }
            if (!scoutIrisZip.isEmpty()) {
                bloodstream$setBypassed(true);
                setVanillaFancyClouds();
                BloodstreamProfiler.get().setBenchEnabled(false);
                irisHudHidden = true;
                try { state.knobs().showHud = false; } catch (Throwable ignored) {}
            } else {
                bloodstream$setBypassed(false);
                state.setProfile(scoutDefaultProfile);
                if (state.hotReloader() != null) state.hotReloader().setProfile(scoutDefaultProfile);
                state.snapTransition();
                disableIrisQuietly();
            }
            LOG.info("[BloodstreamBench] SCOUT script loaded: {} ({} shots, outDir={}, irisZip='{}')",
                    scriptPath, scoutShots.size(), outDir, scoutIrisZip);
            return true;
        } catch (Throwable t) {
            LOG.error("[BloodstreamBench] failed parsing scout script '{}'", scriptPath, t);
            writeDemoErrorSummary("failed parsing scout script: " + t.getMessage());
            return false;
        }
    }

    private void tickScout() {
        if (!scoutIrisConfigured) {
            scoutIrisConfigured = true;
            scoutIrisWait = 0;
            scoutIrisNeed = 0;
            if (!scoutIrisZip.isEmpty()) {
                if (scoutIrisZip.equalsIgnoreCase("VANILLA")) {
                    if (irisClass() != null) {
                        configureIris(false, "");
                        scoutIrisNeed = 60;
                    } else {
                        scoutIrisNeed = 10;
                    }
                } else {
                    configureIris(true, scoutIrisZip);
                    scoutIrisNeed = 160;
                }
            }
        }
        if (scoutIrisWait < scoutIrisNeed) {
            scoutIrisWait++;
            return;
        }
        if (!scoutIrisZip.isEmpty() && !scoutIrisZip.equalsIgnoreCase("VANILLA")
                && !sodiumTerrainRenderComplete() && scoutIrisWait < 240) {
            scoutIrisWait++;
            return;
        }
        if (scoutIndex >= scoutShots.size()) {
            JsonObject sum = new JsonObject();
            sum.addProperty("ok", true);
            sum.addProperty("mode", "scout");
            sum.addProperty("shotCount", shotLog.size());
            JsonArray arr = new JsonArray();
            for (String n : shotLog) arr.add(n.endsWith(".png") ? n : (n + ".png"));
            sum.add("shots", arr);
            writeJson(outDir.resolve("scout.json"), sum);
            completedSteps = scoutShots.size();
            LOG.info("[BloodstreamBench] SCOUT complete: {} shots in {}", shotLog.size(), outDir);
            phase = Phase.DONE;
            return;
        }
        ScoutShot s = scoutShots.get(scoutIndex);
        if (s.state == 0) {
            boolean dimSwitch = (mc.level != null && !mc.level.dimension().equals(s.dimension))
                    || !s.dimension.equals(targetDimension);
            targetDimension = s.dimension;
            scoutHideHud = s.hideHud;
            spawnX = s.x; spawnY = s.y; spawnZ = s.z; spawnYaw = s.yaw; spawnPitch = s.pitch;
            teleportPlayer();
            if (s.hasTime && s.dimension.equals(Level.OVERWORLD)) setWorldTime(s.time);
            if (scoutIrisZip.isEmpty()) {
                BloodState state = BloodState.get();
                int prof = s.profile >= 0 ? s.profile : scoutDefaultProfile;
                if (state.profile() != prof) {
                    state.setProfile(prof);
                    if (state.hotReloader() != null) state.hotReloader().setProfile(prof);
                }
                if (s.pack >= 0) {
                    state.snapTransition();
                    state.selectPack(s.pack, true);
                }
            }
            if (mc.options != null) mc.options.hideGui = s.hideHud;
            if (mc.screen != null && !(mc.screen instanceof ReceivingLevelScreen)) mc.setScreen(null);
            s.state = 1;
            s.wait = 0;
            s.dimWait = dimSwitch ? DIM_CHANGE_EXTRA_TICKS : 0;
            s.dimArriveWait = 0;
            LOG.info("[BloodstreamBench] SCOUT {}/{}: {} dim={} ({}, {}, {}) yaw={} pitch={} time={} pack={} wait={} hideHud={}",
                    scoutIndex + 1, scoutShots.size(), s.name, dimensionName(s.dimension),
                    fmt(s.x), fmt(s.y), fmt(s.z), fmt(s.yaw), fmt(s.pitch),
                    s.hasTime ? s.time : -1L, s.pack, s.waitTicks, s.hideHud);
            return;
        }
        if (s.state == 1) {
            if (!isInTargetDimension()) {
                s.dimArriveWait++;
                if (s.dimArriveWait < 600) return;
                LOG.warn("[BloodstreamBench] SCOUT '{}' timed out waiting for dimension '{}'", s.name, dimensionName(s.dimension));
            }
            if (s.dimWait > 0) {
                s.dimWait--;
                if (s.dimWait == 0) {
                    if (s.hasTime && s.dimension.equals(Level.OVERWORLD)) setWorldTime(s.time);
                    if (mc.options != null) mc.options.hideGui = s.hideHud;
                }
                return;
            }
            if (mc.options != null && mc.options.hideGui != s.hideHud) mc.options.hideGui = s.hideHud;
            s.wait++;
            if (s.hasTime && s.wait == 2 && s.dimension.equals(Level.OVERWORLD)) setWorldTime(s.time);
            boolean ready = s.wait >= s.waitTicks
                    && ((chunksNear(s.x, s.z) && sodiumTerrainRenderComplete())
                        || s.wait >= Math.max(s.waitTicks + 120, 160));
            if (ready) {
                s.state = 2;
                s.wait = 0;
            }
        } else if (s.state == 2) {
            s.wait++;
            if (s.wait > 60) {
                LOG.warn("[BloodstreamBench] SCOUT shot '{}' timed out - skipping", s.name);
                scoutIndex++;
            }
        }
    }

    private void scoutFramePost() {
        if (scoutIndex >= scoutShots.size()) return;
        ScoutShot s = scoutShots.get(scoutIndex);
        if (s.state == 2) {
            String fname = s.name.endsWith(".png") ? s.name : (s.name + ".png");
            boolean ok = captureScreenshot(outDir.resolve(fname));
            if (ok) shotLog.add(s.name);
            scoutIndex++;
            LOG.info("[BloodstreamBench] SCOUT progress {}/{} ({})", scoutIndex, scoutShots.size(), fname);
        }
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