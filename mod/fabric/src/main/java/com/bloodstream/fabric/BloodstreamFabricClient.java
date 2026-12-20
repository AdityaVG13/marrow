package com.bloodstream.fabric;

import com.bloodstream.core.BloodHotReloader;
import com.bloodstream.core.BloodKnobs;
import com.bloodstream.core.BloodState;
import com.bloodstream.core.FrameBenchRecorder;
import com.bloodstream.core.NativeBloodBridge;
import com.bloodstream.core.PackEntry;
import com.bloodstream.v2.BloodstreamV2Pipeline;
import com.bloodstream.v2.BloodstreamV2State;
import com.bloodstream.v2.NativeBloodV2;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Bloodstream Fabric/Quilt client entrypoint. 100% standalone: no Iris, no mixins.
 */
public final class BloodstreamFabricClient implements ClientModInitializer {
    private static final System.Logger LOG = System.getLogger("bloodstream");
    public static final String CATEGORY = "key.categories.bloodstream";

    public static final FrameBenchRecorder LIVE = new FrameBenchRecorder();
    public static final FrameBenchRecorder BENCH = new FrameBenchRecorder();

    private static BloodState state;
    private static BloodstreamPipeline pipeline;
    private static BloodstreamV2Pipeline v2Pipeline;
    private static NativeBloodBridge bridge;
    private static Path gameDir;
    private static Path configPath;
    private static Path outDir;
    private static Path atlasPath;

    private static KeyMapping keyOpen;
    private static KeyMapping keyToggle;
    private static KeyMapping keyPeek;
    private static KeyMapping keyPrev;
    private static KeyMapping keyNext;
    private static KeyMapping keyReload;

    public static BloodState state() {
        return state != null ? state : BloodState.get();
    }

    public static BloodstreamPipeline pipeline() {
        return pipeline;
    }

    public static Path configPath() {
        return configPath;
    }

    @Override
    public void onInitializeClient() {
        gameDir = FabricLoader.getInstance().getGameDir();
        Path configDir = FabricLoader.getInstance().getConfigDir();
        configPath = configDir.resolve("bloodstream.json");
        outDir = gameDir.resolve("bloodshaders").resolve("out");
        atlasPath = firstExisting(
                gameDir.resolve("bloodshaders/out/atlas.json"),
                gameDir.resolve("bloodshaders/atlas.json"),
                configDir.resolve("bloodstream/atlas.json"),
                configDir.resolve("bloodstream/atlas.json").getParent() == null ? null : gameDir.resolve("config/bloodstream/atlas.json")
        );
        if (atlasPath == null) {
            atlasPath = extractEmbeddedAtlas(configDir);
        }

        state = BloodState.get();
        bridge = loadBridge(gameDir, configDir);
        Path cli = findCli(gameDir);
        Path watchDir = gameDir.resolve("bloodshaders");
        if (cli != null && Files.isDirectory(watchDir)) {
            state.init(atlasPath, configPath, watchDir, cli, outDir, bridge);
        } else {
            state.init(atlasPath, configPath, null, null, null, bridge);
        }
        pipeline = new BloodstreamPipeline(state);

        // Bloodstream v2 full pipeline (Sodium present, Iris absent), same contract as NeoForge.
        BloodstreamV2State.v2Installed = BloodstreamV2State.probeMixinsEnabled()
                && !Boolean.getBoolean("bloodstream.v2.disableMixins");
        NativeBloodV2.initFromPath(gameDir.resolve("bloodstream-atlas").resolve("natives").resolve("libbloodstream.dylib"));
        if (BloodstreamV2State.v2Installed) {
            try {
                v2Pipeline = new BloodstreamV2Pipeline(Minecraft.getInstance(), gameDir);
            } catch (Throwable t) {
                BloodstreamV2State.v2Installed = false;
                LOG.log(System.Logger.Level.WARNING, "Bloodstream v2 pipeline unavailable; falling back to v1: " + t);
            }
        }

        registerKeybinds();
        registerEvents();
        registerCommands();

        LOG.log(System.Logger.Level.INFO, "Bloodstream Fabric initialized: packs=" + state.packsSnapshot().length
                + " active=" + state.activePackIndex()
                + " native=" + state.nativeActive()
                + " atlas=" + (atlasPath == null ? "embedded-defaults" : atlasPath));
    }

    private static void registerKeybinds() {
        keyOpen = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.bloodstream.open", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_B, CATEGORY));
        keyToggle = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.bloodstream.toggle", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_BACKSLASH, CATEGORY));
        keyPeek = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.bloodstream.peek", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_N, CATEGORY));
        keyPrev = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.bloodstream.prev", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_LEFT_BRACKET, CATEGORY));
        keyNext = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.bloodstream.next", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_RIGHT_BRACKET, CATEGORY));
        keyReload = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.bloodstream.reload", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_R, CATEGORY));
    }

    private static void registerEvents() {
        ClientTickEvents.END_CLIENT_TICK.register(BloodstreamFabricClient::onClientTick);
        ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> shutdown());
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> registerCommandTree(dispatcher));
        WorldRenderEvents.AFTER_ENTITIES.register(ctx -> {
            if (pipeline != null && !BloodstreamV2State.v2Installed) pipeline.captureOpaque(ctx);
        });
        WorldRenderEvents.END.register(ctx -> {
            if (pipeline != null && !BloodstreamV2State.v2Installed) pipeline.renderPost(ctx);
            LIVE.onFrame();
            BENCH.onFrame();
        });
        BloodstreamHud.register();
    }

    private static void registerCommands() {
        // Command tree is registered through the Fabric callback in registerEvents().
    }

    private static void onClientTick(Minecraft mc) {
        try {
            while (keyOpen != null && keyOpen.consumeClick()) {
                mc.setScreen(new BloodstreamDrawerScreen());
            }
            while (keyToggle != null && keyToggle.consumeClick()) {
                state.toggleOff();
                state.saveConfig();
            }
            while (keyPeek != null && keyPeek.consumeClick()) {
                state.setVanillaPeek(!state.vanillaPeek());
            }
            while (keyPrev != null && keyPrev.consumeClick()) {
                state.cyclePack(-1);
            }
            while (keyNext != null && keyNext.consumeClick()) {
                state.cyclePack(1);
            }
            while (keyReload != null && keyReload.consumeClick()) {
                reloadNow();
            }
            if (state.reloadAtlasIfDirty()) {
                if (pipeline != null) pipeline.requestReload();
            }
            if (mc.level != null) {
                long dayTime = mc.level.getDayTime();
                float worldTime01 = (float) (Math.floorMod(dayTime, 24000L) / 24000.0);
                float rain = mc.level.getRainLevel(1.0f);
                int dim = 0;
                try {
                    if (mc.level.dimension() == net.minecraft.world.level.Level.NETHER) dim = -1;
                    else if (mc.level.dimension() == net.minecraft.world.level.Level.END) dim = 1;
                } catch (Throwable ignored) {
                    dim = 0;
                }
                state.updateFrame(worldTime01, rain, dim);
            }
            if (pipeline != null) {
                if (BloodstreamV2State.v2Installed) pipeline.restoreCloudStatus(mc);
                else pipeline.syncCloudStatus(mc);
            }
        } catch (Throwable t) {
            LOG.log(System.Logger.Level.WARNING, "Bloodstream client tick error: " + t);
        }
    }

    public static void reloadNow() {
        BloodState s = state();
        s.markAtlasDirty();
        boolean reloaded = s.reloadAtlasIfDirty();
        if (pipeline != null) pipeline.requestReload();
        BloodHotReloader hr = s.hotReloader();
        if (hr != null && hr.isRunning()) hr.requestCompile();
        s.setStatus(reloaded ? "Atlas + shaders reloaded" : "Shaders reloaded");
    }

    private static void shutdown() {
        try {
            if (pipeline != null && !BloodstreamV2State.v2Installed) pipeline.restoreCloudStatus(Minecraft.getInstance());
            if (state != null) {
                state.saveConfig();
                BloodHotReloader hr = state.hotReloader();
                if (hr != null) hr.close();
            }
            if (bridge != null) bridge.close();
        } catch (Throwable ignored) {
            // best effort
        }
    }

    // =========================================================================
    // /bloodstream client command
    // =========================================================================

    private static void registerCommandTree(CommandDispatcher<FabricClientCommandSource> dispatcher) {
        dispatcher.register(ClientCommandManager.literal("bloodstream")
                .executes(ctx -> cmdStatus(ctx.getSource()))
                .then(ClientCommandManager.literal("status").executes(ctx -> cmdStatus(ctx.getSource())))
                .then(ClientCommandManager.literal("list").executes(ctx -> cmdList(ctx.getSource())))
                .then(ClientCommandManager.literal("use")
                        .then(ClientCommandManager.argument("target", StringArgumentType.greedyString())
                                .executes(ctx -> cmdUse(ctx.getSource(), StringArgumentType.getString(ctx, "target")))))
                .then(ClientCommandManager.literal("off").executes(ctx -> {
                    state().selectPack(0, true);
                    ctx.getSource().sendFeedback(Component.literal("[Bloodstream] OFF (vanilla passthrough)"));
                    return 1;
                }))
                .then(ClientCommandManager.literal("on").executes(ctx -> {
                    state().toggleOff();
                    ctx.getSource().sendFeedback(Component.literal("[Bloodstream] " + state().statusMsg()));
                    return 1;
                }))
                .then(ClientCommandManager.literal("profile")
                        .then(ClientCommandManager.argument("profile", StringArgumentType.word())
                                .executes(ctx -> cmdProfile(ctx.getSource(), StringArgumentType.getString(ctx, "profile")))))
                .then(ClientCommandManager.literal("split").executes(ctx -> {
                    boolean on = state().toggleSplitScreen();
                    ctx.getSource().sendFeedback(Component.literal("[Bloodstream] Split-screen " + (on ? "ON" : "OFF")));
                    return 1;
                }))
                .then(ClientCommandManager.literal("peek").executes(ctx -> {
                    boolean on = !state().vanillaPeek();
                    state().setVanillaPeek(on);
                    ctx.getSource().sendFeedback(Component.literal("[Bloodstream] Vanilla peek " + (on ? "ON" : "OFF")));
                    return 1;
                }))
                .then(ClientCommandManager.literal("hud").executes(ctx -> {
                    BloodKnobs k = state().knobs();
                    k.showHud = !k.showHud;
                    ctx.getSource().sendFeedback(Component.literal("[Bloodstream] HUD " + (k.showHud ? "ON" : "OFF")));
                    return 1;
                }))
                .then(ClientCommandManager.literal("transition")
                        .then(ClientCommandManager.argument("mode", IntegerArgumentType.integer(0, 5))
                                .executes(ctx -> {
                                    int m = IntegerArgumentType.getInteger(ctx, "mode");
                                    BloodKnobs k = state().knobs();
                                    k.transitionMode = m;
                                    state().triggerTransition(m);
                                    ctx.getSource().sendFeedback(Component.literal("[Bloodstream] Transition: " + BloodKnobs.TRANSITION_NAMES[m]));
                                    return 1;
                                })))
                .then(ClientCommandManager.literal("reload").executes(ctx -> {
                    reloadNow();
                    ctx.getSource().sendFeedback(Component.literal("[Bloodstream] Reloaded atlas + shaders"));
                    return 1;
                }))
                .then(ClientCommandManager.literal("save").executes(ctx -> {
                    boolean ok = state().saveConfig();
                    ctx.getSource().sendFeedback(Component.literal("[Bloodstream] Config " + (ok ? "saved" : "save failed")));
                    return 1;
                }))
        );
    }

    private static int cmdStatus(FabricClientCommandSource src) {
        BloodState s = state();
        PackEntry e = s.getActiveEntry();
        String msg = String.format(Locale.ROOT,
                "[Bloodstream] pack=%d:%s profile=%s split=%s trans=%.2f native=%s fps=%.0f swap=%.2fms render=%s",
                s.activePackIndex(), e == null ? "?" : e.name,
                BloodKnobs.PROFILE_NAMES[Math.max(0, Math.min(4, s.profile()))],
                s.splitScreen() ? "on" : "off", s.transitionProgress(),
                s.nativeActive() ? "on" : "cpu",
                LIVE.liveFps(), s.lastSwapMs(),
                pipeline != null && pipeline.isBroken() ? "broken" : "ok");
        src.sendFeedback(Component.literal(msg));
        return 1;
    }

    private static int cmdList(FabricClientCommandSource src) {
        BloodState s = state();
        PackEntry[] packs = s.packsSnapshot();
        StringBuilder sb = new StringBuilder("[Bloodstream] 32 slots:");
        int shown = 0;
        for (PackEntry e : packs) {
            if (e == null) continue;
            if (e.rank != 0 && e.isVanilla) continue;
            if (e.rank > 0 && ("slot-" + e.rank).equals(e.id)) continue;
            sb.append(' ').append(e.rank).append('=').append(e.id);
            shown++;
        }
        if (shown <= 1) sb.append(" (only vanilla; atlas.json not loaded)");
        src.sendFeedback(Component.literal(sb.toString()));
        return 1;
    }

    private static int cmdUse(FabricClientCommandSource src, String raw) {
        String t = raw == null ? "" : raw.trim();
        if (t.isEmpty()) {
            src.sendError(Component.literal("[Bloodstream] Usage: /bloodstream use <slot|id|next|prev>"));
            return 0;
        }
        BloodState s = state();
        if (t.equalsIgnoreCase("next")) {
            s.cyclePack(1);
        } else if (t.equalsIgnoreCase("prev") || t.equalsIgnoreCase("previous")) {
            s.cyclePack(-1);
        } else {
            try {
                int n = Integer.parseInt(t);
                s.selectPack(n, true);
            } catch (NumberFormatException ex) {
                if (!s.selectBySlug(t, true)) {
                    src.sendError(Component.literal("[Bloodstream] Pack not found: " + t));
                    return 0;
                }
            }
        }
        src.sendFeedback(Component.literal("[Bloodstream] Active: " + s.getActiveEntry().name + " (" + s.lastSwapMs() + " ms)"));
        return 1;
    }

    private static int cmdProfile(FabricClientCommandSource src, String raw) {
        String t = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        int p = -1;
        try {
            p = Integer.parseInt(t);
        } catch (NumberFormatException ignored) {
            for (int i = 0; i < BloodKnobs.PROFILE_NAMES.length; i++) {
                if (BloodKnobs.PROFILE_NAMES[i].equalsIgnoreCase(t)
                        || (i == 0 && t.equals("turbo"))
                        || (i == 1 && t.equals("zerocost"))
                        || (i == 2 && t.equals("air60"))
                        || (i == 3 && t.equals("faithful"))) {
                    p = i;
                    break;
                }
            }
        }
        if (p < 0 || p > 4) {
            src.sendError(Component.literal("[Bloodstream] Unknown profile: " + raw + " (0-4 or flash/pulse/artery/crimson/overdrive)"));
            return 0;
        }
        state().setProfile(p);
        src.sendFeedback(Component.literal("[Bloodstream] Profile: " + BloodKnobs.PROFILE_NAMES[p]));
        return 1;
    }

    // =========================================================================
    // Path helpers
    // =========================================================================

    /** Extracts the bundled 32-slot atlas.json (if the jar was built with one) into config on first run. */
    private static Path extractEmbeddedAtlas(Path configDir) {
        try (java.io.InputStream in = BloodstreamFabricClient.class.getResourceAsStream("/assets/bloodstream/atlas/atlas.json")) {
            if (in == null) return null;
            Path dest = configDir.resolve("bloodstream/atlas.json");
            Files.createDirectories(dest.getParent());
            Files.write(dest, in.readAllBytes());
            return Files.isRegularFile(dest) ? dest : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Path firstExisting(Path... candidates) {
        for (Path p : candidates) {
            if (p != null && Files.isRegularFile(p)) return p;
        }
        return null;
    }

    private static Path findCli(Path gameDir) {
        Path[] candidates = {
                gameDir.resolve("bloodshaders/bloodstream"),
                gameDir.resolve("bloodstream"),
                gameDir.resolve("compiler/build/bloodstream"),
                gameDir.resolve("../compiler/build/bloodstream").normalize()
        };
        for (Path p : candidates) {
            if (p != null && Files.isRegularFile(p) && Files.isExecutable(p)) return p;
        }
        return null;
    }

    private static NativeBloodBridge loadBridge(Path gameDir, Path configDir) {
        Path[] candidates = {
                gameDir.resolve("bloodshaders/libbloodstream.dylib"),
                gameDir.resolve("libbloodstream.dylib"),
                configDir.resolve("bloodstream/libbloodstream.dylib"),
                gameDir.resolve("compiler/build/libbloodstream.dylib")
        };
        for (Path p : candidates) {
            if (p != null && Files.isRegularFile(p)) {
                NativeBloodBridge b = NativeBloodBridge.loadFromPath(p);
                if (b.available()) return b;
            }
        }
        try {
            return NativeBloodBridge.load();
        } catch (Throwable t) {
            return NativeBloodBridge.disabled();
        }
    }
}
