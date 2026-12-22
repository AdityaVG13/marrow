package com.bloodstream.core;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Thread-safe singleton holding live Bloodstream engine state: 32 atlas packs,
 * active/previous slot, cinematic transition progress, split-screen, vanilla peek,
 * knobs, CPU-evaluated 64+16 float frames and timing telemetry. Also owns
 * config persistence to {@code config/bloodstream.json}.
 */
public final class BloodState {
    private static final BloodState INSTANCE = new BloodState();

    private final Object lock = new Object();
    /** Set by the hot reloader or loaders when atlas.json must be reloaded. */
    public volatile boolean atlasDirty = false;
    private final PackEntry[] packs = new PackEntry[PackEntry.SLOTS];
    private final CpuFrameEvaluator evaluator = new CpuFrameEvaluator();

    private volatile int activePack = 0;
    private volatile int prevPack = 0;
    private volatile int splitPack = 0;
    private volatile int lastNonVanilla = 1;
    public static volatile float demoFixedDt = -1f;
    private volatile float transitionProgress = 1.0f;
    private volatile boolean vanillaPeek = false;
    private volatile boolean splitScreen = false;
    private volatile int profile = 1;
    private volatile float splitX = -1.0f;

    private volatile BloodKnobs knobs = new BloodKnobs();
    private final float[] frame = new float[64];
    private final float[] prevFrame = new float[64];
    private final float[] style = new float[16];
    private final float[] prevStyle = new float[16];

    private volatile float lastSwapMs = 0f;
    private volatile float lastCompileMs = 0f;
    private volatile float lastEvalUs = 0f;
    private volatile boolean nativeActive = false;
    private volatile String statusMsg = "Bloodstream ready";

    private volatile Path atlasPath;
    private volatile Path configPath;
    private volatile Path bloodshadersDir;
    private volatile Path cliPath;
    private volatile Path outDir;
    private volatile NativeBloodBridge bridge;
    private volatile BloodHotReloader hotReloader;
    private volatile long lastUpdateNs = 0L;
    private volatile BloodKnobs pendingKnobsSnapshot = null;
    private boolean initialized = false;

    private BloodState() {
        for (int i = 0; i < PackEntry.SLOTS; i++) packs[i] = PackEntry.placeholder(i);
        packs[0] = PackEntry.vanilla();
        CpuFrameEvaluator.fillIdentity(frame, style);
        CpuFrameEvaluator.fillIdentity(prevFrame, prevStyle);
        applyProfileDefaults(profile);
    }

    public static BloodState get() { return INSTANCE; }
    public static BloodState getInstance() { return INSTANCE; }

    /** Minimal init: atlas + persisted config. Safe to call repeatedly. */
    public void init(Path atlasJson, Path configPath) {
        init(atlasJson, configPath, null, null, null, null);
    }

    /**
     * Full init: loads atlas.json, knobs + state config, optional native bridge and
     * hot reloader (when bloodshadersDir, cli and outDir are all non-null).
     */
    public void init(Path atlasJson, Path configPath, Path bloodshadersDir, Path cli, Path outDir) {
        init(atlasJson, configPath, bloodshadersDir, cli, outDir, null);
    }

    public void init(Path atlasJson, Path configPath, Path bloodshadersDir, Path cli, Path outDir, NativeBloodBridge nativeBridge) {
        synchronized (lock) {
            this.atlasPath = atlasJson;
            this.configPath = configPath;
            this.bloodshadersDir = bloodshadersDir;
            this.cliPath = cli;
            this.outDir = outDir = outDir != null ? outDir : (bloodshadersDir != null ? bloodshadersDir.resolve("out") : null);

            PackEntry[] loaded = AtlasLoader.loadOrDefault(atlasJson);
            System.arraycopy(loaded, 0, packs, 0, PackEntry.SLOTS);
            packs[0] = ensureVanillaSlot(packs[0]);

            int cfgActive = 0;
            int cfgProfile = 1;
            boolean cfgPeek = false;
            boolean cfgSplit = false;
            float cfgSplitX = -1f;
            int cfgSplitPack = 0;
            this.knobs = new BloodKnobs();
            if (configPath != null && Files.isRegularFile(configPath)) {
                try {
                    JsonObject root = com.google.gson.JsonParser.parseString(Files.readString(configPath, StandardCharsets.UTF_8)).getAsJsonObject();
                    if (root.has("knobs") && root.get("knobs").isJsonObject()) {
                        BloodKnobs k = new BloodKnobs();
                        k.loadInto(configPath);
                        this.knobs = k;
                    }
                    cfgActive = getInt(root, "activePack", 0);
                    cfgProfile = getInt(root, "profile", 1);
                    cfgPeek = getBool(root, "vanillaPeek", false);
                    cfgSplit = getBool(root, "splitScreen", false);
                    cfgSplitPack = getInt(root, "splitPack", 0);
                    Path tmpCfg = configPath;
                    // if config was flat knobs without wrapper, loadInto handles it above
                    if (!root.has("knobs")) {
                        BloodKnobs k = new BloodKnobs();
                        k.loadInto(tmpCfg);
                        this.knobs = k;
                    }
                } catch (Exception ignored) {
                    // keep defaults
                }
            }

            activePack = PackEntry.clampRank(cfgActive);
            prevPack = activePack;
            splitPack = PackEntry.clampRank(cfgSplitPack);
            lastNonVanilla = activePack == 0 ? 1 : activePack;
            profile = Math.max(0, Math.min(4, cfgProfile));
            vanillaPeek = cfgPeek;
            splitScreen = cfgSplit;
            splitX = splitScreen ? (cfgSplitX >= 0f ? cfgSplitX : knobs.splitX) : -1f;
            if (cfgSplitX >= 0f) knobs.splitX = cfgSplitX;
            knobs.splitScreen = splitScreen;
            transitionProgress = 1.0f;

            if (nativeBridge != null) {
                this.bridge = nativeBridge;
            } else if (this.bridge == null) {
                this.bridge = NativeBloodBridge.load();
            }
            nativeActive = this.bridge != null && this.bridge.available();
            atlasDirty = false;
            lastUpdateNs = 0L;
            updateFrame(0.25f, 0f, 0, true);
            initialized = true;
            statusMsg = packs[activePack].name + (nativeActive ? " (native)" : " (cpu)");
        }
        if (bloodshadersDir != null && cli != null && outDir != null) {
            startHotReloader();
        }
    }

    private static PackEntry ensureVanillaSlot(PackEntry e) {
        if (e == null) return PackEntry.vanilla();
        e.rank = 0;
        e.isVanilla = true;
        if (e.id == null || e.id.isBlank()) e.id = "vanilla";
        if (e.name == null || e.name.isBlank()) e.name = "Vanilla";
        return e;
    }

    private void startHotReloader() {
        try {
            if (hotReloader != null) hotReloader.close();
            BloodHotReloader r = new BloodHotReloader(bloodshadersDir, outDir, cliPath, this, profile);
            r.start();
            hotReloader = r;
        } catch (Exception e) {
            statusMsg = "Hot reload unavailable: " + e.getMessage();
        }
    }

    public boolean isInitialized() { return initialized; }
    public boolean nativeActive() { return nativeActive; }
    public NativeBloodBridge bridge() { return bridge; }
    public boolean isAtlasDirty() { return atlasDirty; }
    public void markAtlasDirty() { atlasDirty = true; }
    public void setStatus(String msg) { statusMsg = msg == null ? "" : msg; }
    public String statusMsg() { return statusMsg; }
    /** Rounded cloud style of the current frame (uStyle[0].x: 0 off, 1 blocky, 2 wispy, 3 cumulus, 4 layered). */
    public int cloudStyle() {
        synchronized (lock) {
            return Math.max(0, Math.min(4, Math.round(style[0])));
        }
    }

    public float lastSwapMs() { return lastSwapMs; }
    public float lastCompileMs() { return lastCompileMs; }
    public float lastEvalUs() { return lastEvalUs; }
    public int activePackIndex() { return activePack; }
    public int prevPackIndex() { return prevPack; }
    public int splitPackIndex() { return splitPack; }
    public float transitionProgress() { return transitionProgress; }
    public boolean vanillaPeek() { return vanillaPeek; }
    public boolean splitScreen() { return splitScreen; }
    public float splitX() { return splitScreen ? splitX : -1f; }
    public int profile() { return profile; }
    public BloodKnobs knobs() { return knobs; }
    public Path atlasPath() { return atlasPath; }
    public Path configPath() { return configPath; }
    public Path outDir() { return outDir; }
    public BloodHotReloader hotReloader() { return hotReloader; }
    public PackEntry[] packsSnapshot() { return packs.clone(); }

    public PackEntry getEntry(int index) {
        return packs[PackEntry.clampRank(index)];
    }

    public PackEntry getActiveEntry() {
        return packs[PackEntry.clampRank(activePack)];
    }

    public float[] frameCopy() { synchronized (lock) { return frame.clone(); } }
    public float[] prevFrameCopy() { synchronized (lock) { return prevFrame.clone(); } }
    public float[] styleCopy() { synchronized (lock) { return style.clone(); } }
    public float[] prevStyleCopy() { synchronized (lock) { return prevStyle.clone(); } }

    /** Copies the current frame vectors into dst (no allocation when sizes match). */
    public void copyFrame(float[] frameOut, float[] styleOut) {
        synchronized (lock) {
            if (frameOut != null && frameOut.length >= 64) System.arraycopy(frame, 0, frameOut, 0, 64);
            if (styleOut != null && styleOut.length >= 16) System.arraycopy(style, 0, styleOut, 0, 16);
        }
    }

    public void copyPrevFrame(float[] frameOut, float[] styleOut) {
        synchronized (lock) {
            if (frameOut != null && frameOut.length >= 64) System.arraycopy(prevFrame, 0, frameOut, 0, 64);
            if (styleOut != null && styleOut.length >= 16) System.arraycopy(prevStyle, 0, styleOut, 0, 16);
        }
    }

    /** Reloads atlas.json when {@link #atlasDirty} is set. Preserves active rank. */
    public boolean reloadAtlasIfDirty() {
        if (!atlasDirty) return false;
        synchronized (lock) {
            if (!atlasDirty || atlasPath == null) return false;
            try {
                PackEntry[] loaded = AtlasLoader.load(atlasPath);
                System.arraycopy(loaded, 0, packs, 0, PackEntry.SLOTS);
                packs[0] = ensureVanillaSlot(packs[0]);
                atlasDirty = false;
                statusMsg = "Atlas reloaded (" + packs.length + " slots)";
                return true;
            } catch (Exception e) {
                statusMsg = "Atlas reload failed: " + e.getMessage();
                return false;
            }
        }
    }

    // ---- Pack selection & transitions ----

    public void selectPack(int rank, boolean instant) {
        long t0 = System.nanoTime();
        int target = PackEntry.clampRank(rank);
        synchronized (lock) {
            int old = activePack;
            if (target == old) {
                if (instant || knobs.transitionMode == 0) transitionProgress = 1.0f;
                lastSwapMs = (System.nanoTime() - t0) / 1_000_000f;
                return;
            }
            int mode = knobs.transitionMode;
            prevPack = old;
            activePack = target;
            if (target != 0) lastNonVanilla = target;
            boolean snap = instant || mode == 0;
            transitionProgress = snap ? 1.0f : 0.0f;
            lastUpdateNs = System.nanoTime();
            long t1 = System.nanoTime();
            statusMsg = packs[target].name + " - " + (snap ? "instant" : BloodKnobs.TRANSITION_NAMES[Math.max(0, Math.min(5, mode))]);
            lastSwapMs = (t1 - t0) / 1_000_000f;
        }
    }

    public boolean selectBySlug(String slug, boolean instant) {
        if (slug == null) return false;
        String want = normalizeSlug(slug);
        if (want.isEmpty()) return false;
        for (int i = 0; i < PackEntry.SLOTS; i++) {
            PackEntry e = packs[i];
            if (e == null) continue;
            if (normalizeSlug(e.id).equals(want) || normalizeSlug(e.name).equals(want)) {
                selectPack(i, instant);
                return true;
            }
            String id = e.id == null ? "" : e.id.toLowerCase(Locale.ROOT);
            if (id.equals(slug.trim().toLowerCase(Locale.ROOT))) {
                selectPack(i, instant);
                return true;
            }
        }
        return false;
    }

    private static String normalizeSlug(String s) {
        if (s == null) return "";
        String lower = s.trim().toLowerCase(Locale.ROOT);
        // Strip leading rank prefix like "01_" or "01-".
        if (lower.length() > 3 && Character.isDigit(lower.charAt(0)) && Character.isDigit(lower.charAt(1))
                && (lower.charAt(2) == '_' || lower.charAt(2) == '-')) {
            lower = lower.substring(3);
        }
        StringBuilder sb = new StringBuilder(lower.length());
        boolean lastDash = false;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                sb.append(c);
                lastDash = false;
            } else if (!lastDash) {
                sb.append('-');
                lastDash = true;
            }
        }
        while (sb.length() > 0 && sb.charAt(sb.length() - 1) == '-') sb.setLength(sb.length() - 1);
        return sb.toString();
    }

    /** Toggles between slot 0 (OFF) and the last non-vanilla pack. */
    public void toggleOff() {
        long t0 = System.nanoTime();
        synchronized (lock) {
            if (activePack == 0) {
                int target = lastNonVanilla == 0 ? 1 : lastNonVanilla;
                prevPack = 0;
                activePack = PackEntry.clampRank(target);
                transitionProgress = (knobs.transitionMode == 0) ? 1.0f : 0.0f;
                statusMsg = packs[activePack].name;
            } else {
                lastNonVanilla = activePack;
                prevPack = activePack;
                activePack = 0;
                transitionProgress = (knobs.transitionMode == 0) ? 1.0f : 0.0f;
                statusMsg = "OFF (vanilla passthrough)";
            }
            lastUpdateNs = System.nanoTime();
            lastSwapMs = (System.nanoTime() - t0) / 1_000_000f;
        }
    }

    public void setVanillaPeek(boolean on) {
        vanillaPeek = on;
        statusMsg = on ? "Vanilla peek ON" : (packs[activePack].name + " active");
    }

    public void cyclePack(int delta) {
        int next = Math.floorMod(activePack + delta, PackEntry.SLOTS);
        selectPack(next, false);
    }

    public boolean toggleSplitScreen() {
        splitScreen = !splitScreen;
        if (splitScreen) {
            if (splitX < 0f) splitX = Math.max(0f, Math.min(1f, knobs.splitX < 0f ? 0.5f : knobs.splitX));
            if (splitPack == activePack) splitPack = prevPack;
            knobs.splitScreen = true;
        } else {
            splitX = -1f;
            knobs.splitScreen = false;
        }
        statusMsg = splitScreen ? "Split-screen ON" : "Split-screen OFF";
        return splitScreen;
    }

    /** Pins the current pack as compare side A and returns its slot. */
    public int pinSplitA() {
        splitPack = activePack;
        if (splitX < 0f) splitX = Math.max(0f, Math.min(1f, knobs.splitX < 0f ? 0.5f : knobs.splitX));
        knobs.splitX = splitX;
        knobs.splitScreen = true;
        splitScreen = true;
        statusMsg = "Pinned " + packs[splitPack].name + " as compare A";
        return splitPack;
    }

    public void setSplitX(float x) {
        splitX = Math.max(0f, Math.min(1f, x));
        knobs.splitX = splitX;
    }

    public void setProfile(int p) {
        int np = Math.max(0, Math.min(4, p));
        profile = np;
        applyProfileDefaults(np);
        statusMsg = "Profile: " + BloodKnobs.PROFILE_NAMES[np];
    }

    private void applyProfileDefaults(int p) {
        // Profiles adjust GPU pipeline cost; the CPU vector stays pack-driven.
        // Store the profile index only; UI/driver reads profile().
    }

    /** Restarts the cinematic transition with the given mode (0..5) on the next frame. */
    public void triggerTransition(int mode) {
        long t0 = System.nanoTime();
        synchronized (lock) {
            knobs.transitionMode = Math.max(0, Math.min(5, mode));
            prevPack = activePack;
            transitionProgress = knobs.transitionMode == 0 ? 1.0f : 0.0f;
            lastUpdateNs = System.nanoTime();
            statusMsg = "Transition: " + BloodKnobs.TRANSITION_NAMES[knobs.transitionMode];
            lastSwapMs = (System.nanoTime() - t0) / 1_000_000f;
        }
    }

    public void snapTransition() {
        transitionProgress = 1.0f;
    }

    /** Directly sets transition progress (benchmark / showcase frame capture). */
    public void setTransitionProgress(float progress) {
        synchronized (lock) {
            float p = progress;
            if (!(p >= 0f)) p = 0f;
            if (p > 1f) p = 1f;
            transitionProgress = p;
            lastUpdateNs = System.nanoTime();
        }
    }

    // ---- Frame evaluation ----

    public void updateFrame(float worldTime01, float rain, int dim) {
        updateFrame(worldTime01, rain, dim, false);
    }

    private void updateFrame(float worldTime01, float rain, int dim, boolean forceInstant) {
        synchronized (lock) {
            long now = System.nanoTime();
            if (!forceInstant && lastUpdateNs != 0L && transitionProgress < 1.0f) {
                float dt = demoFixedDt > 0f ? demoFixedDt : ((now - lastUpdateNs) / 1e9f);
                float dur = Math.max(0.05f, knobs.transitionDuration);
                float p = transitionProgress + dt / dur;
                if (p >= 1.0f) {
                    p = 1.0f;
                    prevPack = activePack;
                }
                transitionProgress = p;
            }
            lastUpdateNs = now;

            long t0 = System.nanoTime();
            boolean useNative = false;
            boolean peek = vanillaPeek;
            int aIdx = PackEntry.clampRank(activePack);
            // Prev-pack frame is only consumed during transitions or split-screen.
            boolean needPrev = transitionProgress < 1.0f || (splitScreen && splitX >= 0f);
            int pIdx;
            if (splitScreen && splitX >= 0f) pIdx = PackEntry.clampRank(splitPack);
            else if (transitionProgress < 1.0f) pIdx = PackEntry.clampRank(prevPack);
            else pIdx = aIdx;

            if (peek) {
                CpuFrameEvaluator.fillIdentity(frame, style);
                if (needPrev) CpuFrameEvaluator.fillIdentity(prevFrame, prevStyle);
                useNative = nativeActive;
            } else {
                float[] knobs32 = knobs.toFloatArray();
                boolean okA = false;
                if (nativeActive && bridge != null) {
                    okA = bridge.evalFrame(packs[aIdx], worldTime01, rain, dim, knobs32, frame, style);
                    if (!okA) {
                        nativeActive = false;
                        statusMsg = "Native eval failed, using CPU: " + bridge.lastError();
                        CpuFrameEvaluator.evaluateStatic(packs[aIdx], worldTime01, rain, dim, knobs, frame, style);
                    }
                    useNative = okA;
                } else {
                    CpuFrameEvaluator.evaluateStatic(packs[aIdx], worldTime01, rain, dim, knobs, frame, style);
                    useNative = false;
                }
                if (needPrev) {
                    if (pIdx == aIdx) {
                        System.arraycopy(frame, 0, prevFrame, 0, 64);
                        System.arraycopy(style, 0, prevStyle, 0, 16);
                    } else if (useNative && bridge != null) {
                        boolean okP = bridge.evalFrame(packs[pIdx], worldTime01, rain, dim, knobs32, prevFrame, prevStyle);
                        if (!okP) {
                            CpuFrameEvaluator.evaluateStatic(packs[pIdx], worldTime01, rain, dim, knobs, prevFrame, prevStyle);
                        }
                    } else {
                        CpuFrameEvaluator.evaluateStatic(packs[pIdx], worldTime01, rain, dim, knobs, prevFrame, prevStyle);
                    }
                }
                if (!useNative && nativeActive) nativeActive = false;
            }
            lastEvalUs = (System.nanoTime() - t0) / 1000f;
        }
    }

    // ---- Config ----

    /** Saves active slot, profile, split state and all knobs to config/bloodstream.json. */
    public boolean saveConfig() {
        Path path = configPath;
        if (path == null) return false;
        synchronized (lock) {
            try {
                JsonObject root = new JsonObject();
                root.addProperty("version", 1);
                root.addProperty("activePack", activePack);
                root.addProperty("profile", profile);
                root.addProperty("vanillaPeek", vanillaPeek);
                root.addProperty("splitScreen", splitScreen);
                root.addProperty("splitX", splitX);
                root.addProperty("splitPack", splitPack);
                root.add("knobs", knobs.toJsonObject());
                String json = new GsonBuilder().setPrettyPrinting().create().toJson(root);
                BloodKnobs.writeJsonAtomic(path, json);
                return true;
            } catch (Exception e) {
                statusMsg = "Config save failed: " + e.getMessage();
                return false;
            }
        }
    }

    /** Resets state to defaults (for tests). Stops hot reloader and closes bridge. */
    public void resetForTests() {
        synchronized (lock) {
            if (hotReloader != null) {
                hotReloader.close();
                hotReloader = null;
            }
            if (bridge != null) {
                bridge.close();
                bridge = null;
            }
            for (int i = 0; i < PackEntry.SLOTS; i++) packs[i] = PackEntry.placeholder(i);
            packs[0] = PackEntry.vanilla();
            activePack = 0;
            prevPack = 0;
            splitPack = 0;
            lastNonVanilla = 1;
            transitionProgress = 1f;
            vanillaPeek = false;
            splitScreen = false;
            profile = 1;
            splitX = -1f;
            knobs = new BloodKnobs();
            CpuFrameEvaluator.fillIdentity(frame, style);
            CpuFrameEvaluator.fillIdentity(prevFrame, prevStyle);
            lastSwapMs = 0f;
            lastCompileMs = 0f;
            lastEvalUs = 0f;
            nativeActive = false;
            atlasDirty = false;
            statusMsg = "Bloodstream reset";
            atlasPath = null;
            configPath = null;
            bloodshadersDir = null;
            cliPath = null;
            outDir = null;
            lastUpdateNs = 0L;
            initialized = false;
        }
    }

    private static int getInt(JsonObject o, String key, int def) {
        try {
            return o.has(key) && !o.get(key).isJsonNull() ? Math.round(o.get(key).getAsFloat()) : def;
        } catch (Exception e) {
            return def;
        }
    }

    private static boolean getBool(JsonObject o, String key, boolean def) {
        try {
            return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsBoolean() : def;
        } catch (Exception e) {
            return def;
        }
    }
}
