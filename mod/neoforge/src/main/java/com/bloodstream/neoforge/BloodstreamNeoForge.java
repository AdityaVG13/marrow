package com.bloodstream.neoforge;

import com.bloodstream.client.BloodstreamDrawerScreen;
import com.bloodstream.client.BloodstreamHud;
import com.bloodstream.core.BloodKnobs;
import com.bloodstream.core.BloodState;
import com.bloodstream.core.FrameBenchRecorder;
import com.bloodstream.core.NativeBloodBridge;
import com.bloodstream.v2.BloodstreamProfiler;
import com.bloodstream.v2.BloodstreamV2Pipeline;
import com.bloodstream.v2.BloodstreamV2State;
import com.bloodstream.v2.NativeBloodV2;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.logging.LogUtils;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * Bloodstream — standalone, Iris-free shader engine for Minecraft 1.21.1 NeoForge.
 * Entrypoint, keybinds, client commands, HUD, world render hooks, tick loop and bench startup.
 */
@Mod(BloodstreamNeoForge.MODID)
public final class BloodstreamNeoForge {
    public static final String MODID = "bloodstream";
    public static final String VERSION = "1.0.0";
    private static final Logger LOG = LogUtils.getLogger();

    private static final FrameBenchRecorder RECORDER = new FrameBenchRecorder();
    private static volatile FrameBenchRecorder.BenchResult lastResult = null;
    private static BloodstreamNeoForge INSTANCE;

    public static final KeyMapping KEY_OPEN = new KeyMapping("key.bloodstream.open", GLFW.GLFW_KEY_B, "key.categories.bloodstream");
    public static final KeyMapping KEY_TOGGLE = new KeyMapping("key.bloodstream.toggle", GLFW.GLFW_KEY_G, "key.categories.bloodstream");
    public static final KeyMapping KEY_RELOAD = new KeyMapping("key.bloodstream.reload", GLFW.GLFW_KEY_R, "key.categories.bloodstream");
    public static final KeyMapping KEY_SPLIT = new KeyMapping("key.bloodstream.split", GLFW.GLFW_KEY_V, "key.categories.bloodstream");
    public static final KeyMapping KEY_NEXT = new KeyMapping("key.bloodstream.next", GLFW.GLFW_KEY_RIGHT_BRACKET, "key.categories.bloodstream");
    public static final KeyMapping KEY_PREV = new KeyMapping("key.bloodstream.prev", GLFW.GLFW_KEY_LEFT_BRACKET, "key.categories.bloodstream");
    public static final KeyMapping KEY_PEEK = new KeyMapping("key.bloodstream.peek", GLFW.GLFW_KEY_P, "key.categories.bloodstream");

    private Minecraft mc;
    private Path gameDir;
    private Path atlasDir;
    private BloodstreamPipeline pipeline;
    private BloodstreamV2Pipeline v2Pipeline;
    private BloodstreamBenchDriver bench;
    private volatile boolean initialized = false;
    private boolean hudLogged = false;

    public BloodstreamNeoForge(IEventBus modBus, ModContainer modContainer) {
        INSTANCE = this;
        BloodstreamV2State.v2Installed = BloodstreamV2State.probeMixinsEnabled()
                && !Boolean.getBoolean("bloodstream.v2.disableMixins");
        LOG.info("[Bloodstream] v2 full pipeline installed={} (Sodium present, Iris absent)", BloodstreamV2State.v2Installed);
        modBus.addListener(this::onRegisterKeyMappings);
        NeoForge.EVENT_BUS.addListener(this::onRegisterClientCommands);
        NeoForge.EVENT_BUS.addListener(this::onRenderLevelStage);
        NeoForge.EVENT_BUS.addListener(this::onRenderGuiLayerPre);
        NeoForge.EVENT_BUS.addListener(this::onRenderGuiPost);
        NeoForge.EVENT_BUS.addListener(this::onRenderFramePre);
        NeoForge.EVENT_BUS.addListener(this::onRenderFramePost);
        NeoForge.EVENT_BUS.addListener(this::onRenderHand);
        NeoForge.EVENT_BUS.addListener(this::onClientTick);
        NeoForge.EVENT_BUS.addListener(this::onLoggingOut);
        LOG.info("[Bloodstream] NeoForge {} loaded (Minecraft 1.21.1)", VERSION);
    }

    public static BloodstreamNeoForge get() { return INSTANCE; }
    public static FrameBenchRecorder recorder() { return RECORDER; }
    public static FrameBenchRecorder.BenchResult lastBenchResult() { return lastResult; }
    public static void setLastBenchResult(FrameBenchRecorder.BenchResult r) { lastResult = r; }
    public BloodstreamPipeline pipeline() { return pipeline; }
    public BloodstreamV2Pipeline v2Pipeline() { return v2Pipeline; }
    public BloodstreamBenchDriver bench() { return bench; }

    // ------------------------------------------------------------------
    // Mod bus: key mappings
    // ------------------------------------------------------------------

    private void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        event.register(KEY_OPEN);
        event.register(KEY_TOGGLE);
        event.register(KEY_RELOAD);
        event.register(KEY_SPLIT);
        event.register(KEY_NEXT);
        event.register(KEY_PREV);
        event.register(KEY_PEEK);
    }

    // ------------------------------------------------------------------
    // Client init + asset extraction
    // ------------------------------------------------------------------

    private static void extractResource(String resource, Path target, boolean executable) {
        try {
            if (Files.isRegularFile(target)) return;
            byte[] bytes;
            try (InputStream in = BloodstreamNeoForge.class.getResourceAsStream("/" + resource)) {
                if (in == null) return;
                bytes = in.readAllBytes();
            }
            if (bytes.length == 0) return;
            Path parent = target.getParent();
            if (parent != null) Files.createDirectories(parent);
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Throwable atomicFailed) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            if (executable) {
                try {
                    Set<PosixFilePermission> perms = EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE,
                            PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_EXECUTE, PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_EXECUTE);
                    Files.setPosixFilePermissions(target, perms);
                } catch (Throwable ignored) {
                    // non-POSIX filesystem
                }
            }
        } catch (Throwable t) {
            LOG.debug("[Bloodstream] Could not extract {}: {}", resource, t.toString());
        }
    }

    /** Extracts a resource, overwriting any existing target whose file size differs from the bundled resource. */
    private static void extractResourceIfSizeDiffers(String resource, Path target, boolean executable) {
        try {
            byte[] bytes;
            try (InputStream in = BloodstreamNeoForge.class.getResourceAsStream("/" + resource)) {
                if (in == null) return;
                bytes = in.readAllBytes();
            }
            if (bytes.length == 0) return;
            if (Files.isRegularFile(target)) {
                try {
                    if (Files.size(target) == bytes.length) return;
                    LOG.info("[Bloodstream] Refreshing {} (disk {} bytes != jar {} bytes)", target, Files.size(target), bytes.length);
                } catch (Throwable ignored) {
                    // re-extract below
                }
            }
            Path parent = target.getParent();
            if (parent != null) Files.createDirectories(parent);
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.write(tmp, bytes);
            if (executable) {
                try {
                    Set<PosixFilePermission> perms = EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE,
                            PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_EXECUTE, PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_EXECUTE);
                    Files.setPosixFilePermissions(tmp, perms);
                } catch (Throwable ignored) {
                    // non-POSIX filesystem
                }
            }
            Files.deleteIfExists(target);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (Throwable t) {
            LOG.debug("[Bloodstream] Could not extract {}: {}", resource, t.toString());
        }
    }

    private static void extractResourceOverwrite(String resource, Path target, boolean executable) {
        try {
            byte[] bytes;
            try (InputStream in = BloodstreamNeoForge.class.getResourceAsStream("/" + resource)) {
                if (in == null) return;
                bytes = in.readAllBytes();
            }
            if (bytes.length == 0) return;
            Path parent = target.getParent();
            if (parent != null) Files.createDirectories(parent);
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Throwable atomicFailed) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            if (executable) {
                try {
                    Set<PosixFilePermission> perms = EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE,
                            PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_EXECUTE, PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_EXECUTE);
                    Files.setPosixFilePermissions(target, perms);
                } catch (Throwable ignored) {
                    // non-POSIX filesystem
                }
            }
        } catch (Throwable t) {
            LOG.debug("[Bloodstream] Could not extract {}: {}", resource, t.toString());
        }
    }

    private static String nativeLibName() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return os.contains("win") ? "bloodstream.dll" : (os.contains("mac") || os.contains("darwin") ? "libbloodstream.dylib" : "libbloodstream.so");
    }

    private static void extractAssets(Path base) {
        try {
            Files.createDirectories(base);
        } catch (Throwable ignored) {
            // base may be read-only; classpath fallback still works
        }
        // Atlas metadata + LUT PNGs
        extractResource("assets/bloodstream/atlas/atlas.json", base.resolve("atlas.json"), false);
        String[] tex = {"blood_tod_atlas.png", "blood_grade_atlas.png", "blood_noise.png"};
        for (String t : tex) {
            extractResource("assets/bloodstream/atlas/textures/" + t, base.resolve("textures").resolve(t), false);
        }
        // GLSL 410 Core shaders
        String[] shaders = {"fullscreen.vsh", "composite.fsh", "bloom_down.fsh", "bloom_up.fsh", "final.fsh", "flash_final.fsh"};
        for (String s : shaders) {
            extractResource("assets/bloodstream/shaders/" + s, base.resolve("shaders").resolve(s), false);
        }
        // Bloodstream v2 full-pipeline shaders (always refreshed from the jar)
        String[] shadersV2 = {"fullscreen.vsh", "deferred.fsh", "composite.fsh", "bloom_down.fsh", "bloom_up.fsh",
                "final.fsh", "flash_final.fsh", "sodium_gbuffer.vsh", "sodium_gbuffer.fsh",
                "sodium_shadow.vsh", "sodium_shadow.fsh", "sodium_water.vsh", "sodium_water.fsh"};
        for (String s : shadersV2) {
            extractResourceOverwrite("assets/bloodstream/shaders-v2/" + s, base.resolve("shaders-v2").resolve(s), false);
        }
        // Native Blood library + CLI (optional; jar may be built before compiler finishes)
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String plat = (os.contains("mac") || os.contains("darwin")) ? "macos-arm64" : (os.contains("win") ? "windows-x64" : "linux-x64");
        String libName = os.contains("win") ? "bloodstream.dll" : (os.contains("mac") || os.contains("darwin") ? "libbloodstream.dylib" : "libbloodstream.so");
        extractResourceIfSizeDiffers("natives/" + plat + "/" + libName, base.resolve("natives").resolve(libName), true);
        extractResourceIfSizeDiffers("natives/" + plat + "/" + libName, base.resolve(libName), true);
        extractResource("natives/" + plat + "/bloodstream", base.resolve("natives").resolve("bloodstream"), true);
    }

    private static NativeBloodBridge loadBridge(Path base) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String libName = os.contains("win") ? "bloodstream.dll" : (os.contains("mac") || os.contains("darwin") ? "libbloodstream.dylib" : "libbloodstream.so");
        Path extracted = base.resolve("natives").resolve(libName);
        if (Files.isRegularFile(extracted)) {
            NativeBloodBridge b = NativeBloodBridge.loadFromPath(extracted);
            if (b.available()) return b;
            LOG.warn("[Bloodstream] Extracted native unavailable ({}), trying default search", b.lastError());
        }
        return NativeBloodBridge.load();
    }

    private static Path firstExisting(Path... candidates) {
        for (Path p : candidates) {
            try {
                if (p != null && Files.isRegularFile(p)) return p;
            } catch (Throwable ignored) {
                // skip
            }
        }
        return null;
    }

    private void initClient(Minecraft mc) {
        this.mc = mc;
        this.gameDir = mc.gameDirectory.toPath().toAbsolutePath();
        this.atlasDir = gameDir.resolve("bloodstream-atlas");
        extractAssets(atlasDir);

        BloodState state = BloodState.get();
        Path atlasJson = atlasDir.resolve("atlas.json");
        Path configJson = gameDir.resolve("config").resolve("bloodstream.json");
        NativeBloodBridge bridge = loadBridge(atlasDir);

        Path bloodShadersDir = gameDir.resolve("bloodshaders");
        Path cli = firstExisting(
                atlasDir.resolve("natives").resolve("bloodstream"),
                atlasDir.resolve("bloodstream"),
                gameDir.resolve("bloodstream"),
                gameDir.resolve("compiler").resolve("build").resolve("bloodstream"),
                gameDir.resolve("../compiler/build/bloodstream").normalize(),
                gameDir.resolve("../../compiler/build/bloodstream").normalize()
        );
        if (Files.isDirectory(bloodShadersDir) && cli != null && bridge.available()) {
            state.init(atlasJson, configJson, bloodShadersDir, cli, atlasDir.resolve("out"), bridge);
        } else if (Files.isDirectory(bloodShadersDir) && cli != null) {
            state.init(atlasJson, configJson, bloodShadersDir, cli, atlasDir.resolve("out"), bridge);
        } else {
            state.init(atlasJson, configJson, null, null, null, bridge);
        }
        LOG.info("[Bloodstream] State init: {} packs, native={}, atlas={}", state.packsSnapshot().length, state.nativeActive(), Files.isRegularFile(atlasJson) ? atlasJson : "classpath-defaults");

        pipeline = new BloodstreamPipeline(mc, gameDir);

        // Bloodstream v2 native bridge + full-pipeline singleton (only when Sodium present, Iris absent)
        String scProp = System.getProperty("bloodstream.shadowCache");
        if (scProp != null && !scProp.isBlank()) {
            try {
                state.knobs().shadowCacheMode = Math.max(0, Math.min(2, Integer.parseInt(scProp.trim())));
            } catch (Throwable ignored) {
                // keep knob default
            }
        }
        NativeBloodV2.initFromPath(atlasDir.resolve("natives").resolve(nativeLibName()));
        NativeBloodV2 nativeV2 = NativeBloodV2.get();
        LOG.info("[Bloodstream v2] NativeBloodV2 available={} version={} path={} err={}",
                nativeV2.available(), nativeV2.v2Version(), nativeV2.libraryPath(), nativeV2.lastError());
        if (BloodstreamV2State.v2Installed) {
            try {
                v2Pipeline = new BloodstreamV2Pipeline(mc, gameDir);
                LOG.info("[Bloodstream v2] Pipeline singleton created (shadowCacheMode={})", state.knobs().shadowCacheMode);
                if (!BloodstreamBenchDriver.isEnabled() && BloodstreamV2Pipeline.isPrewarmV4Enabled()) {
                    v2Pipeline.prewarm();
                }
            } catch (Throwable t) {
                LOG.error("[Bloodstream v2] Failed to create pipeline; falling back to v1", t);
                BloodstreamV2State.v2Installed = false;
                if (pipeline != null) pipeline.ensureCompiled();
            }
        }
        initialized = true;

        if (BloodstreamBenchDriver.isEnabled()) {
            try {
                bench = new BloodstreamBenchDriver(mc, pipeline, RECORDER);
                bench.init();
            } catch (Throwable t) {
                LOG.error("[BloodstreamBench] Failed to start bench driver", t);
            }
        }
        if (Boolean.getBoolean("bloodstream.logout")) {
            // diagnostics only
        }
    }

    // ------------------------------------------------------------------
    // Game bus: commands
    // ------------------------------------------------------------------

    private void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        var dispatcher = event.getDispatcher();
        var root = Commands.literal("bloodstream")
                .executes(ctx -> {
                    openDrawer();
                    return 1;
                })
                .then(Commands.literal("open").executes(ctx -> {
                    openDrawer();
                    return 1;
                }))
                .then(Commands.literal("off").executes(ctx -> {
                    BloodState.get().toggleOff();
                    return 1;
                }))
                .then(Commands.literal("toggle").executes(ctx -> {
                    BloodState.get().toggleOff();
                    return 1;
                }))
                .then(Commands.literal("pack").then(Commands.argument("target", StringArgumentType.word()).executes(ctx -> {
                    String a = StringArgumentType.getString(ctx, "target");
                    BloodState s = BloodState.get();
                    try {
                        s.selectPack(Integer.parseInt(a), false);
                    } catch (NumberFormatException e) {
                        if (!s.selectBySlug(a, false)) s.setStatus("Unknown pack: " + a);
                    }
                    return 1;
                })).then(Commands.literal("next").executes(ctx -> {
                    BloodState.get().cyclePack(1);
                    return 1;
                })).then(Commands.literal("prev").executes(ctx -> {
                    BloodState.get().cyclePack(-1);
                    return 1;
                })))
                .then(Commands.literal("profile").then(Commands.argument("name", StringArgumentType.word()).executes(ctx -> {
                    String a = StringArgumentType.getString(ctx, "name").toLowerCase(Locale.ROOT);
                    int p = -1;
                    try {
                        p = Integer.parseInt(a);
                    } catch (NumberFormatException e) {
                        for (int i = 0; i < BloodKnobs.PROFILE_NAMES.length; i++) {
                            if (BloodKnobs.PROFILE_NAMES[i].toLowerCase(Locale.ROOT).equals(a)) { p = i; break; }
                        }
                    }
                    if (p >= 0 && p <= 4) {
                        BloodState.get().setProfile(p);
                        if (BloodState.get().hotReloader() != null) BloodState.get().hotReloader().setProfile(p);
                    } else {
                        BloodState.get().setStatus("Unknown profile: " + a);
                    }
                    return 1;
                })))
                .then(Commands.literal("split").executes(ctx -> {
                    BloodState.get().toggleSplitScreen();
                    return 1;
                }))
                .then(Commands.literal("peek").executes(ctx -> {
                    BloodState s = BloodState.get();
                    s.setVanillaPeek(!s.vanillaPeek());
                    return 1;
                }))
                .then(Commands.literal("reload").executes(ctx -> {
                    reloadBlood();
                    return 1;
                }))
                .then(Commands.literal("hud").executes(ctx -> {
                    BloodKnobs k = BloodState.get().knobs();
                    k.showHud = !k.showHud;
                    return 1;
                }))
                .then(Commands.literal("bench").executes(ctx -> {
                    dumpBenchJson();
                    return 1;
                }))
                .then(Commands.literal("status").executes(ctx -> {
                    BloodState s = BloodState.get();
                    String msg = "Bloodstream " + VERSION + " | pack=" + s.getActiveEntry().name
                            + " (" + s.activePackIndex() + ") | profile=" + BloodKnobs.PROFILE_NAMES[Math.max(0, Math.min(4, s.profile()))]
                            + " | native=" + s.nativeActive() + " | split=" + s.splitScreen() + " | transition=" + s.transitionProgress();
                    ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
                    return 1;
                }));
        dispatcher.register(root);
    }

    private void openDrawer() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) mc.setScreen(new BloodstreamDrawerScreen());
    }

    // ------------------------------------------------------------------
    // Game bus: render hooks
    // ------------------------------------------------------------------

    private void onRenderLevelStage(RenderLevelStageEvent event) {
        if (!initialized || pipeline == null || mc == null || mc.level == null) return;
        // When the v2 full pipeline is installed, MixinLevelRenderer drives every phase directly.
        if (BloodstreamV2State.v2Installed) return;
        RenderLevelStageEvent.Stage stage = event.getStage();
        RenderTarget main = mc.getMainRenderTarget();
        if (main == null) return;
        if (stage == RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES) {
            pipeline.captureOpaque(main.width, main.height, main.frameBufferId);
        } else if (stage == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            float pt = event.getPartialTick().getGameTimeDeltaPartialTick(false);
            pipeline.renderPost(mc, event.getModelViewMatrix(), event.getProjectionMatrix(), pt);
        }
    }

    private void onRenderGuiLayerPre(RenderGuiLayerEvent.Pre event) {
        if (!BloodstreamV2State.v2Installed || !initialized) return;
        if (VanillaGuiLayers.CAMERA_OVERLAYS.equals(event.getName())) {
            BloodState s = BloodState.get();
            if (s != null && s.isInitialized() && s.activePackIndex() != 0 && !s.vanillaPeek()) {
                event.setCanceled(true);
            }
        }
    }

    private void onRenderGuiPost(RenderGuiEvent.Post event) {
        if (mc == null) return;
        if (initialized && mc.level != null && mc.player != null) {
            if (bench == null || !bench.hidesHud()) BloodstreamHud.render(event.getGuiGraphics());
            if (!hudLogged) {
                hudLogged = true;
                LOG.info("[Bloodstream] HUD active (pack={}, profile={})", BloodState.get().activePackIndex(), BloodState.get().profile());
            }
        }
    }

    private void onRenderFramePre(RenderFrameEvent.Pre event) {
        if (mc == null) return;
        if (bench != null) {
            try {
                bench.onRenderFramePre();
            } catch (Throwable t) {
                LOG.error("[BloodstreamBench] pre-frame hook error", t);
            }
        }
    }

    private void onRenderFramePost(RenderFrameEvent.Post event) {
        if (mc == null) return;
        RECORDER.onFrame();
        if (bench != null) {
            try {
                bench.onRenderFramePost();
            } catch (Throwable t) {
                LOG.error("[BloodstreamBench] frame hook error", t);
            }
        }
    }

    private void onRenderHand(RenderHandEvent event) {
        if (bench != null && bench.hidesHand()) {
            event.setCanceled(true);
        }
    }

    // ------------------------------------------------------------------
    // Game bus: tick
    // ------------------------------------------------------------------

    private void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return;
        if (!initialized) {
            initClient(mc);
        }
        if (mc.level != null && mc.player != null) {
            while (KEY_OPEN.consumeClick()) openDrawer();
            while (KEY_TOGGLE.consumeClick()) BloodState.get().toggleOff();
            while (KEY_RELOAD.consumeClick()) reloadBlood();
            while (KEY_SPLIT.consumeClick()) BloodState.get().toggleSplitScreen();
            while (KEY_NEXT.consumeClick()) BloodState.get().cyclePack(1);
            while (KEY_PREV.consumeClick()) BloodState.get().cyclePack(-1);
            while (KEY_PEEK.consumeClick()) {
                BloodState s = BloodState.get();
                s.setVanillaPeek(!s.vanillaPeek());
            }
            if (BloodState.demoFixedDt <= 0f) {
                updateStateFrame(mc);
            }
            if (pipeline != null) {
                if (BloodstreamV2State.v2Installed) pipeline.restoreCloudStatus();
                else pipeline.syncCloudStatus(mc, BloodState.get());
            }
        } else if (pipeline != null) {
            // No world loaded (title screen / logging out): always restore vanilla clouds.
            if (BloodstreamV2State.v2Installed) pipeline.restoreCloudStatus();
            else pipeline.syncCloudStatus(mc, BloodState.get());
        }
        if (bench != null) {
            try {
                bench.tick();
            } catch (Throwable t) {
                LOG.error("[BloodstreamBench] tick error", t);
            }
        }
    }

    private static int dimensionId(Level level) {
        if (level.dimension() == Level.NETHER) return -1;
        if (level.dimension() == Level.END) return 1;
        return 0;
    }

    private void updateStateFrame(Minecraft mc) {
        ClientLevel level = mc.level;
        if (level == null) return;
        float worldTime01 = (float) (Math.floorMod(level.getDayTime(), 24000L)) / 24000f;
        float rain = level.getRainLevel(1.0f);
        BloodState.get().updateFrame(worldTime01, rain, dimensionId(level));
    }

    private void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        if (bench != null) {
            try {
                bench.onLoggingOut();
            } catch (Throwable t) {
                LOG.warn("[BloodstreamBench] logout cleanup error", t);
            }
        }
        if (pipeline != null) {
            // Keep GL resources for the next world; restore the user's vanilla cloud setting.
            pipeline.restoreCloudStatus();
        }
    }

    // ------------------------------------------------------------------
    // Static actions used by the drawer Bench tab
    // ------------------------------------------------------------------

    public static void reloadBlood() {
        BloodState s = BloodState.get();
        if (s.hotReloader() != null) {
            s.hotReloader().requestCompile();
            s.setStatus("Hot reload requested");
        } else {
            s.markAtlasDirty();
            s.setStatus("Atlas reload requested");
        }
    }

    public static Path dumpBenchJson() {
        try {
            BloodState s = BloodState.get();
            Minecraft mc = Minecraft.getInstance();
            Path base = mc != null ? mc.gameDirectory.toPath().resolve("bloodstream-bench") : Path.of("bloodstream-bench");
            Files.createDirectories(base);
            Path out = base.resolve("bench_snapshot_" + System.currentTimeMillis() + ".json");
            JsonObject o = new JsonObject();
            o.addProperty("schema", "bloodstream.bench/1");
            o.addProperty("loader", "neoforge");
            o.addProperty("modVersion", VERSION);
            o.addProperty("mcVersion", "1.21.1");
            o.addProperty("pack", s.getActiveEntry().name);
            o.addProperty("packIndex", s.activePackIndex());
            o.addProperty("profile", BloodKnobs.PROFILE_NAMES[Math.max(0, Math.min(4, s.profile()))]);
            o.addProperty("liveFps", RECORDER.liveFps());
            o.addProperty("liveAvgMs", RECORDER.liveAvgMs());
            o.addProperty("liveP95Ms", RECORDER.liveP95Ms());
            o.addProperty("swapMs", s.lastSwapMs());
            o.addProperty("compileMs", s.lastCompileMs());
            o.addProperty("evalUs", s.lastEvalUs());
            o.addProperty("nativeActive", s.nativeActive());
            o.addProperty("pipeline", BloodstreamV2State.v2Installed ? "v2-gbuffer" : "v1-post");
            o.addProperty("shadowCacheMode", s.knobs().shadowCacheMode);
            try {
                o.add("profiler", JsonParser.parseString(BloodstreamProfiler.get().toJsonSnippet()));
            } catch (Throwable ignored) {
                // optional
            }
            FrameBenchRecorder.BenchResult lr = lastResult;
            if (lr != null) o.add("lastResult", lr.toJsonObject());
            Files.writeString(out, new GsonBuilder().setPrettyPrinting().create().toJson(o));
            s.setStatus("Bench JSON -> " + out.getFileName());
            return out;
        } catch (Throwable t) {
            LOG.warn("[Bloodstream] dumpBenchJson failed: {}", t.toString());
            return null;
        }
    }
}
