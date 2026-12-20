package com.bloodstream.forge;

import com.bloodstream.core.BloodKnobs;
import com.bloodstream.core.BloodState;
import com.bloodstream.core.FrameBenchRecorder;
import com.bloodstream.core.PackEntry;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraftforge.client.event.AddGuiOverlayLayersEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.gui.overlay.ForgeLayeredDraw;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLPaths;
import org.lwjgl.glfw.GLFW;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Bloodstream Forge entry point for Minecraft 1.21.1. Wires the Forge key mappings
 * (B, backslash, N, V, [, ], R), the unpaused drawer, the standalone GL 4.1 pipeline at
 * AFTER_BLOCK_ENTITIES / AFTER_LEVEL, the HUD telemetry layer, client ticking, the
 * /bloodstream command and clean shutdown.
 */
@Mod(BloodstreamForge.MOD_ID)
public final class BloodstreamForge {
    public static final String MOD_ID = "bloodstream";
    public static final String MOD_NAME = "Bloodstream";
    public static final String VERSION = "1.0.0";
    private static final String KEY_CATEGORY = "key.categories.bloodstream";

    public static final KeyMapping KEY_OPEN = new KeyMapping("key.bloodstream.open",
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_B, KEY_CATEGORY);
    public static final KeyMapping KEY_TOGGLE = new KeyMapping("key.bloodstream.toggle",
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_BACKSLASH, KEY_CATEGORY);
    public static final KeyMapping KEY_NEXT = new KeyMapping("key.bloodstream.next_pack",
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_N, KEY_CATEGORY);
    public static final KeyMapping KEY_PEEK = new KeyMapping("key.bloodstream.peek",
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_V, KEY_CATEGORY);
    public static final KeyMapping KEY_PROFILE_DOWN = new KeyMapping("key.bloodstream.profile_down",
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_LEFT_BRACKET, KEY_CATEGORY);
    public static final KeyMapping KEY_PROFILE_UP = new KeyMapping("key.bloodstream.profile_up",
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_RIGHT_BRACKET, KEY_CATEGORY);
    public static final KeyMapping KEY_RELOAD = new KeyMapping("key.bloodstream.reload",
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_R, KEY_CATEGORY);

    private static BloodstreamForge INSTANCE;

    private Minecraft mc;
    private BloodState state;
    private FrameBenchRecorder benchRecorder;
    private FrameBenchRecorder.BenchResult lastBenchResult;
    private boolean benchFinishPending;
    private BloodstreamPipeline pipeline;
    private Path configDir;
    private Path configFile;
    private Path atlasJson;
    private Path benchOut;
    private boolean bootstrapped;

    public BloodstreamForge(FMLJavaModLoadingContext context) {
        INSTANCE = this;
        IEventBus modBus = context.getModEventBus();
        modBus.register(this);
        MinecraftForge.EVENT_BUS.register(this);
    }

    public static BloodstreamForge get() {
        return INSTANCE;
    }

    // ------------------------------------------------------------------
    // Mod bus events
    // ------------------------------------------------------------------

    @SubscribeEvent
    public void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        event.register(KEY_OPEN);
        event.register(KEY_TOGGLE);
        event.register(KEY_NEXT);
        event.register(KEY_PEEK);
        event.register(KEY_PROFILE_DOWN);
        event.register(KEY_PROFILE_UP);
        event.register(KEY_RELOAD);
    }

    @SubscribeEvent
    public void onAddGuiOverlayLayers(AddGuiOverlayLayersEvent event) {
        ForgeLayeredDraw draw = event.getLayeredDraw();
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(MOD_ID, "hud");
        if (draw.locateStack(ForgeLayeredDraw.VANILLA_ROOT).isPresent()) {
            draw.addAbove(ForgeLayeredDraw.VANILLA_ROOT, id, ForgeLayeredDraw.TAB_LIST,
                    (guiGraphics, deltaTracker) -> BloodstreamHud.render(guiGraphics, deltaTracker));
        } else {
            draw.add(id, (guiGraphics, deltaTracker) -> BloodstreamHud.render(guiGraphics, deltaTracker));
        }
    }

    // ------------------------------------------------------------------
    // Game bus events
    // ------------------------------------------------------------------

    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        registerCommands(event.getDispatcher());
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) return;
        this.mc = minecraft;

        boolean clickOpen = drain(KEY_OPEN);
        boolean clickToggle = drain(KEY_TOGGLE);
        boolean clickNext = drain(KEY_NEXT);
        boolean clickPeek = drain(KEY_PEEK);
        boolean clickProfileDown = drain(KEY_PROFILE_DOWN);
        boolean clickProfileUp = drain(KEY_PROFILE_UP);
        boolean clickReload = drain(KEY_RELOAD);

        if (!ensureBootstrapped()) return;
        if (pipeline != null && state != null) pipeline.syncCloudStatus(mc, state);
        if (mc.player == null || mc.level == null) return;

        if (clickOpen && mc.screen == null) {
            mc.setScreen(new BloodstreamDrawerScreen());
        }
        if (mc.screen == null) {
            if (clickToggle) state.toggleOff();
            if (clickNext) state.cyclePack(isShiftDown() ? -1 : 1);
            if (clickPeek) state.setVanillaPeek(!state.vanillaPeek());
            if (clickProfileDown) setProfile(state.profile() - 1);
            if (clickProfileUp) setProfile(state.profile() + 1);
            if (clickReload) reloadRuntime();
        }

        ClientLevel level = mc.level;
        long dayTime = level.getDayTime();
        float worldTime01 = (float) (Math.floorMod(dayTime, 24000L)) / 24000f;
        int dim = 0;
        if (level.dimension().equals(Level.NETHER)) dim = -1;
        else if (level.dimension().equals(Level.END)) dim = 1;
        float rain = level.getRainLevel(1.0f);
        state.updateFrame(worldTime01, rain, dim);
        if (state.isAtlasDirty()) {
            state.reloadAtlasIfDirty();
            if (pipeline != null) pipeline.reloadTextures();
        }
    }

    @SubscribeEvent
    public void onRenderLevelStage(RenderLevelStageEvent event) {
        if (mc == null || state == null || pipeline == null) return;
        if (mc.level == null || mc.player == null) return;
        RenderLevelStageEvent.Stage stage = event.getStage();
        if (stage == RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES) {
            pipeline.captureOpaque(mc, state);
        } else if (stage == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            long now = System.nanoTime();
            if (benchRecorder != null) benchRecorder.onFrame();
            BloodstreamHud.recordFrame(now);
            if (benchFinishPending && benchRecorder != null && benchRecorder.isDone()) {
                finishBenchNow();
            }
            pipeline.render(event, state);
        }
    }

    @SubscribeEvent
    public void onGameShuttingDown(GameShuttingDownEvent event) {
        shutdown();
    }

    // ------------------------------------------------------------------
    // Bootstrap & runtime plumbing
    // ------------------------------------------------------------------

    private static boolean drain(KeyMapping mapping) {
        boolean clicked = false;
        while (mapping.consumeClick()) clicked = true;
        return clicked;
    }

    private static boolean isShiftDown() {
        long window = Minecraft.getInstance().getWindow().getWindow();
        return InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_SHIFT) || InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_SHIFT);
    }

    private boolean ensureBootstrapped() {
        if (bootstrapped && state != null && pipeline != null) return true;
        try {
            Path config = FMLPaths.CONFIGDIR.get();
            Path gameDir = FMLPaths.GAMEDIR.get();
            configDir = config;
            configFile = config.resolve("bloodstream.json");
            atlasJson = config.resolve("bloodstream-atlas.json");
            benchOut = config.resolve("bloodstream-bench.json");
            extractBundledAtlas();

            BloodState s = BloodState.get();
            Path shadersDir = gameDir.resolve("bloodshaders");
            Path cli = shadersDir.resolve("bloodstream");
            if (Files.isDirectory(shadersDir) && Files.isExecutable(cli)) {
                s.init(atlasJson, configFile, shadersDir, cli, shadersDir.resolve("out"));
            } else {
                s.init(atlasJson, configFile);
            }
            state = s;
            benchRecorder = new FrameBenchRecorder();
            pipeline = new BloodstreamPipeline();
            BloodstreamHud.bind(benchRecorder, s);
            bootstrapped = true;
            return true;
        } catch (Throwable t) {
            bootstrapped = false;
            System.err.println("[Bloodstream] bootstrap failed: " + t);
            return false;
        }
    }

    private void extractBundledAtlas() {
        try {
            if (atlasJson == null) return;
            byte[] bytes;
            try (InputStream in = BloodstreamForge.class.getResourceAsStream("/assets/bloodstream/atlas.json")) {
                if (in == null) return;
                bytes = in.readAllBytes();
            }
            Path parent = atlasJson.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            if (Files.isRegularFile(atlasJson)) {
                byte[] existing = Files.readAllBytes(atlasJson);
                if (java.util.Arrays.equals(existing, bytes)) return;
            }
            Path tmp = atlasJson.resolveSibling(atlasJson.getFileName().toString() + ".tmp");
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, atlasJson, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception atomicFailed) {
                Files.move(tmp, atlasJson, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Throwable ignored) {
            // bundled atlas is optional; defaults / config atlas are used instead
        }
    }

    private void shutdown() {
        try {
            if (state != null) {
                state.saveConfig();
                if (state.hotReloader() != null) {
                    try {
                        state.hotReloader().close();
                    } catch (Throwable ignored) {
                        // best effort
                    }
                }
            }
        } catch (Throwable ignored) {
            // best effort
        }
        try {
            if (pipeline != null) {
                pipeline.restoreCloudStatus(Minecraft.getInstance());
                pipeline.close();
            }
        } catch (Throwable ignored) {
            // best effort
        }
    }

    private void setProfile(int p) {
        int np = Math.max(0, Math.min(4, p));
        state.setProfile(np);
        if (state.hotReloader() != null) state.hotReloader().setProfile(np);
    }

    // ------------------------------------------------------------------
    // Static hooks used by the drawer screen
    // ------------------------------------------------------------------

    public static FrameBenchRecorder benchRecorder() {
        BloodstreamForge inst = INSTANCE;
        if (inst != null && inst.benchRecorder != null) return inst.benchRecorder;
        return null;
    }

    public static FrameBenchRecorder.BenchResult lastBenchResult() {
        BloodstreamForge inst = INSTANCE;
        return inst == null ? null : inst.lastBenchResult;
    }

    public static void clearLastBenchResult() {
        BloodstreamForge inst = INSTANCE;
        if (inst == null) return;
        inst.lastBenchResult = null;
        inst.benchFinishPending = true;
    }

    public static String benchOutLabel() {
        BloodstreamForge inst = INSTANCE;
        if (inst == null || inst.benchOut == null) return "config/bloodstream-bench.json";
        Path cfg = inst.configDir;
        Path out = inst.benchOut;
        if (cfg != null) {
            try {
                return "config/" + cfg.relativize(out).toString().replace('\\', '/');
            } catch (Throwable ignored) {
                // fall through
            }
        }
        return out.getFileName().toString();
    }

    public static void startBench(int frames, int warmup) {
        BloodstreamForge inst = INSTANCE;
        if (inst == null || inst.benchRecorder == null) return;
        BloodState s = BloodState.get();
        PackEntry e = s.getActiveEntry();
        String label = "forge-" + (e != null && e.id != null ? e.id : "pack");
        inst.benchRecorder.start(label, Math.max(0, warmup), Math.max(1, frames));
        inst.lastBenchResult = null;
        inst.benchFinishPending = true;
        s.setStatus("Benchmark started: " + frames + " frames after " + Math.max(0, warmup) + " warmup");
    }

    public static void finishBenchNow() {
        BloodstreamForge inst = INSTANCE;
        if (inst == null || inst.benchRecorder == null) return;
        FrameBenchRecorder rec = inst.benchRecorder;
        inst.benchFinishPending = false;
        if (rec.sampleCount() <= 0) {
            BloodState.get().setStatus("Benchmark had no samples");
            return;
        }
        try {
            inst.lastBenchResult = rec.finish();
            boolean saved = inst.benchOut != null && FrameBenchRecorder.writeJson(inst.benchOut, inst.lastBenchResult);
            BloodState.get().setStatus(String.format(Locale.ROOT, "Bench done: %.1f fps avg, %.2f ms p95%s",
                    inst.lastBenchResult.avgFps, inst.lastBenchResult.p95Ms, saved ? " (saved)" : ""));
        } catch (Throwable t) {
            BloodState.get().setStatus("Bench finish failed: " + t.getMessage());
        }
    }

    public static String saveBenchJson() {
        BloodstreamForge inst = INSTANCE;
        if (inst == null || inst.benchOut == null) return "Bench path unavailable";
        FrameBenchRecorder.BenchResult res = inst.lastBenchResult;
        if (res == null && inst.benchRecorder != null && inst.benchRecorder.sampleCount() > 0) {
            try {
                res = inst.benchRecorder.finish();
                inst.lastBenchResult = res;
            } catch (Throwable t) {
                return "Bench finish failed: " + t.getMessage();
            }
        }
        if (res == null) return "No benchmark result yet";
        boolean ok = FrameBenchRecorder.writeJson(inst.benchOut, res);
        return ok ? ("Saved benchmark JSON to " + benchOutLabel()) : "Failed to write benchmark JSON";
    }

    public static void reloadRuntime() {
        BloodstreamForge inst = INSTANCE;
        if (inst == null) return;
        try {
            inst.extractBundledAtlas();
            BloodState s = BloodState.get();
            s.markAtlasDirty();
            s.reloadAtlasIfDirty();
            if (inst.pipeline != null) inst.pipeline.reloadTextures();
        } catch (Throwable t) {
            BloodState.get().setStatus("Reload failed: " + t.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // /bloodstream command
    // ------------------------------------------------------------------

    private static final SuggestionProvider<CommandSourceStack> PACK_SUGGESTIONS = (ctx, builder) -> {
        BloodState s = BloodState.get();
        PackEntry[] packs = s.packsSnapshot();
        List<String> ids = new ArrayList<>(packs.length);
        for (PackEntry pe : packs) {
            if (pe != null && pe.id != null && !pe.id.isBlank()) ids.add(pe.id);
        }
        return SharedSuggestionProvider.suggest(ids, builder);
    };

    private static final SuggestionProvider<CommandSourceStack> PROFILE_SUGGESTIONS = (ctx, builder) ->
            SharedSuggestionProvider.suggest(new String[]{"0", "1", "2", "3", "4", "flash", "pulse", "artery", "crimson", "overdrive"}, builder);

    private static final SuggestionProvider<CommandSourceStack> BENCH_SUGGESTIONS = (ctx, builder) ->
            SharedSuggestionProvider.suggest(new String[]{"status", "start", "stop", "save"}, builder);

    private static void ok(CommandSourceStack src, String msg) {
        src.sendSuccess(() -> Component.literal("\u00A7c[Bloodstream]\u00A7r " + msg), false);
    }

    private static void fail(CommandSourceStack src, String msg) {
        src.sendFailure(Component.literal("\u00A7c[Bloodstream]\u00A7r " + msg));
    }

    private static void onClient(Runnable task) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null) minecraft.execute(task);
        else task.run();
    }

    private static int parseProfile(String raw) {
        if (raw == null) return -1;
        String t = raw.trim().toLowerCase(Locale.ROOT);
        try {
            int v = Integer.parseInt(t);
            return (v >= 0 && v <= 4) ? v : -1;
        } catch (NumberFormatException ignored) {
            // fall through to names
        }
        return switch (t) {
            case "flash", "turbo", "0" -> 0;
            case "pulse", "zerocost", "zero-cost", "1" -> 1;
            case "artery", "air60", "2" -> 2;
            case "crimson", "faithful", "3" -> 3;
            case "overdrive", "4" -> 4;
            default -> -1;
        };
    }

    private static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("bloodstream")
                .requires(source -> source.hasPermission(0))
                .executes(ctx -> cmdStatus(ctx.getSource()))
                .then(Commands.literal("status").executes(ctx -> cmdStatus(ctx.getSource())))
                .then(Commands.literal("list").executes(ctx -> cmdList(ctx.getSource())))
                .then(Commands.literal("use")
                        .then(Commands.argument("pack", StringArgumentType.word())
                                .suggests(PACK_SUGGESTIONS)
                                .executes(ctx -> cmdUse(ctx.getSource(), StringArgumentType.getString(ctx, "pack")))))
                .then(Commands.literal("next").executes(ctx -> {
                    BloodState s = BloodState.get();
                    s.cyclePack(1);
                    ok(ctx.getSource(), "Pack: " + safeName(s.getActiveEntry()));
                    return 1;
                }))
                .then(Commands.literal("prev").executes(ctx -> {
                    BloodState s = BloodState.get();
                    s.cyclePack(-1);
                    ok(ctx.getSource(), "Pack: " + safeName(s.getActiveEntry()));
                    return 1;
                }))
                .then(Commands.literal("off").executes(ctx -> {
                    BloodState s = BloodState.get();
                    s.toggleOff();
                    ok(ctx.getSource(), s.activePackIndex() == 0 ? "Shaders OFF (vanilla passthrough)" : "Shaders ON: " + safeName(s.getActiveEntry()));
                    return 1;
                }))
                .then(Commands.literal("profile")
                        .then(Commands.argument("profile", StringArgumentType.word())
                                .suggests(PROFILE_SUGGESTIONS)
                                .executes(ctx -> {
                                    String raw = StringArgumentType.getString(ctx, "profile");
                                    int np = parseProfile(raw);
                                    if (np < 0) {
                                        fail(ctx.getSource(), "Unknown profile: " + raw + " (use 0-4 or flash/pulse/artery/crimson/overdrive)");
                                        return 0;
                                    }
                                    onClient(() -> {
                                        BloodstreamForge inst = INSTANCE;
                                        if (inst != null) inst.setProfile(np);
                                    });
                                    ok(ctx.getSource(), "Profile: " + BloodKnobs.PROFILE_NAMES[np]);
                                    return 1;
                                })))
                .then(Commands.literal("split")
                        .executes(ctx -> {
                            BloodState s = BloodState.get();
                            s.toggleSplitScreen();
                            ok(ctx.getSource(), s.splitX() >= 0f ? String.format(Locale.ROOT, "Split-screen ON at x=%.2f (A=%s)", s.splitX(), safeName(s.getEntry(s.splitPackIndex()))) : "Split-screen OFF");
                            return 1;
                        })
                        .then(Commands.literal("on").executes(ctx -> {
                            BloodState s = BloodState.get();
                            if (s.splitX() < 0f) s.toggleSplitScreen();
                            ok(ctx.getSource(), String.format(Locale.ROOT, "Split-screen ON at x=%.2f (A=%s)", s.splitX(), safeName(s.getEntry(s.splitPackIndex()))));
                            return 1;
                        }))
                        .then(Commands.literal("off").executes(ctx -> {
                            BloodState s = BloodState.get();
                            if (s.splitX() >= 0f) s.toggleSplitScreen();
                            ok(ctx.getSource(), "Split-screen OFF");
                            return 1;
                        }))
                        .then(Commands.literal("pin").executes(ctx -> {
                            BloodState s = BloodState.get();
                            int slot = s.pinSplitA();
                            ok(ctx.getSource(), "Pinned " + safeName(s.getEntry(slot)) + " as compare side A (left)");
                            return 1;
                        }))
                        .then(Commands.literal("x")
                                .then(Commands.argument("x", FloatArgumentType.floatArg(0f, 1f))
                                        .executes(ctx -> {
                                            float x = FloatArgumentType.getFloat(ctx, "x");
                                            BloodState s = BloodState.get();
                                            s.setSplitX(x);
                                            ok(ctx.getSource(), String.format(Locale.ROOT, "Split divider x=%.2f", s.splitX()));
                                            return 1;
                                        }))))
                .then(Commands.literal("peek").executes(ctx -> {
                    BloodState s = BloodState.get();
                    s.setVanillaPeek(!s.vanillaPeek());
                    ok(ctx.getSource(), s.vanillaPeek() ? "Vanilla peek ON" : "Vanilla peek OFF");
                    return 1;
                }))
                .then(Commands.literal("hud").executes(ctx -> {
                    BloodState s = BloodState.get();
                    BloodKnobs k = s.knobs();
                    k.showHud = !k.showHud;
                    ok(ctx.getSource(), "Telemetry HUD: " + (k.showHud ? "ON" : "OFF"));
                    return 1;
                }))
                .then(Commands.literal("reload").executes(ctx -> {
                    onClient(BloodstreamForge::reloadRuntime);
                    ok(ctx.getSource(), "Atlas + lookup textures reloaded");
                    return 1;
                }))
                .then(Commands.literal("reset").executes(ctx -> {
                    BloodState s = BloodState.get();
                    s.knobs().reset();
                    s.snapTransition();
                    ok(ctx.getSource(), "Knobs reset to defaults");
                    return 1;
                }))
                .then(Commands.literal("save").executes(ctx -> {
                    BloodState s = BloodState.get();
                    boolean saved = s.saveConfig();
                    if (saved) ok(ctx.getSource(), "Config saved");
                    else fail(ctx.getSource(), "Config save failed");
                    return saved ? 1 : 0;
                }))
                .then(Commands.literal("bench")
                        .executes(ctx -> cmdBenchStatus(ctx.getSource()))
                        .then(Commands.literal("status").executes(ctx -> cmdBenchStatus(ctx.getSource())))
                        .then(Commands.literal("start")
                                .executes(ctx -> cmdBenchStart(ctx.getSource(), 240))
                                .then(Commands.argument("frames", IntegerArgumentType.integer(30, 100000))
                                        .executes(ctx -> cmdBenchStart(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "frames")))))
                        .then(Commands.literal("stop").executes(ctx -> {
                            onClient(() -> {
                                FrameBenchRecorder rec = benchRecorder();
                                if (rec != null) {
                                    if (rec.isRecording() && rec.sampleCount() > 0) {
                                        finishBenchNow();
                                        rec.reset();
                                    } else {
                                        rec.reset();
                                        BloodState.get().setStatus("Benchmark reset");
                                    }
                                }
                            });
                            ok(ctx.getSource(), "Benchmark stopped");
                            return 1;
                        }))
                        .then(Commands.literal("save").executes(ctx -> {
                            ok(ctx.getSource(), saveBenchJson());
                            return 1;
                        }))));
    }

    private static String safeName(PackEntry e) {
        if (e == null) return "none";
        return e.name != null && !e.name.isBlank() ? e.name : (e.id != null ? e.id : "slot " + e.rank);
    }

    private static int cmdStatus(CommandSourceStack src) {
        BloodState s = BloodState.get();
        PackEntry e = s.getActiveEntry();
        FrameBenchRecorder rec = benchRecorder();
        double fps = rec != null ? rec.liveFps() : 0.0;
        String line = String.format(Locale.ROOT,
                "pack=%s (%s) profile=%s split=%s peek=%s hud=%s native=%s eval=%.1fus swap=%.2fms live=%.1ffps status=%s",
                safeName(e), e == null ? "?" : String.valueOf(e.id),
                BloodKnobs.PROFILE_NAMES[Math.max(0, Math.min(4, s.profile()))],
                s.splitX() >= 0f ? String.format(Locale.ROOT, "A=%s x=%.2f", safeName(s.getEntry(s.splitPackIndex())), s.splitX()) : "off",
                s.vanillaPeek() ? "on" : "off",
                s.knobs().showHud ? "on" : "off",
                s.nativeActive() ? "native" : "cpu",
                s.lastEvalUs(), s.lastSwapMs(), fps,
                s.statusMsg());
        ok(src, line);
        return 1;
    }

    private static int cmdList(CommandSourceStack src) {
        BloodState s = BloodState.get();
        PackEntry[] packs = s.packsSnapshot();
        int active = s.activePackIndex();
        ok(src, String.format(Locale.ROOT, "%d atlas slots (active=%d):", packs.length, active));
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (int i = 0; i < packs.length; i++) {
            PackEntry pe = packs[i];
            if (pe == null) continue;
            if (i == 0 || i == active || (pe.sourceBytes > 0)) {
                if (sb.length() > 0) sb.append("\u00A77 | ");
                sb.append(i == active ? "\u00A7c" : "\u00A7f").append(String.format(Locale.ROOT, "%02d %s (%s)", i, safeName(pe), pe.id));
                shown++;
                if (shown >= 16) {
                    src.sendSuccess(() -> Component.literal(sb.toString()), false);
                    sb.setLength(0);
                    shown = 0;
                }
            }
        }
        if (sb.length() > 0) {
            final String tail = sb.toString();
            src.sendSuccess(() -> Component.literal(tail), false);
        }
        return 1;
    }

    private static int cmdUse(CommandSourceStack src, String slug) {
        BloodState s = BloodState.get();
        if (s.selectBySlug(slug, false)) {
            PackEntry e = s.getActiveEntry();
            ok(src, "Using " + safeName(e) + " (" + (e != null ? e.id : slug) + ")");
            return 1;
        }
        fail(src, "Unknown pack: " + slug);
        return 0;
    }

    private static int cmdBenchStart(CommandSourceStack src, int frames) {
        int warmup = Math.min(120, Math.max(0, frames / 4));
        onClient(() -> startBench(frames, warmup));
        ok(src, "Benchmark started: " + frames + " frames after " + warmup + " warmup (JSON -> config/bloodstream-bench.json)");
        return 1;
    }

    private static int cmdBenchStatus(CommandSourceStack src) {
        FrameBenchRecorder rec = benchRecorder();
        FrameBenchRecorder.BenchResult last = lastBenchResult();
        if (rec != null && rec.isRecording()) {
            ok(src, String.format(Locale.ROOT, "bench recording: %d / %d samples (warmup %d / %d), live %.1f fps",
                    rec.sampleCount(), rec.requestedFrames(), rec.warmupCount(), rec.warmupFrames(), rec.liveFps()));
        } else if (last != null) {
            ok(src, String.format(Locale.ROOT, "bench last: avg %.1f fps, median %.1f, p1-low %.1f, avg %.2f ms, p95 %.2f ms, p99 %.2f ms, %d samples, %s",
                    last.avgFps, last.medianFps, last.p1LowFps, last.avgMs, last.p95Ms, last.p99Ms, last.sampleCount, last.nativeActive ? "native" : "cpu"));
        } else {
            ok(src, "bench idle - use /bloodstream bench start [frames]");
        }
        return 1;
    }
}
