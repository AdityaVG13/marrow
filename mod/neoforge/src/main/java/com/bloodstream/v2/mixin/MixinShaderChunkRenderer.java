package com.bloodstream.v2.mixin;

import com.bloodstream.v2.BloodChunkShaderInterface;
import com.bloodstream.v2.BloodProgramSet;
import com.bloodstream.v2.BloodstreamV2Pipeline;
import com.bloodstream.v2.BloodstreamV2State;
import com.bloodstream.v2.NativeBloodV2;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.logging.LogUtils;
import net.caffeinemc.mods.sodium.client.gl.device.CommandList;
import net.caffeinemc.mods.sodium.client.gl.device.RenderDevice;
import net.caffeinemc.mods.sodium.client.gl.shader.GlProgram;
import net.caffeinemc.mods.sodium.client.gl.shader.GlShader;
import net.caffeinemc.mods.sodium.client.gl.shader.ShaderConstants;
import net.caffeinemc.mods.sodium.client.gl.shader.ShaderParser;
import net.caffeinemc.mods.sodium.client.gl.shader.ShaderType;
import net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.shader.ChunkFogMode;
import net.caffeinemc.mods.sodium.client.render.chunk.shader.ChunkShaderInterface;
import net.caffeinemc.mods.sodium.client.render.chunk.shader.ChunkShaderOptions;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexType;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Replaces Sodium's chunk shader selection with cached Bloodstream v2 programs
 * (deferred gbuffer/shadow/water + single-pass forward opaque/water) per ChunkShaderOptions.
 * Zero chunk rebuilds on swap.
 */
@Mixin(value = ShaderChunkRenderer.class, remap = false)
public abstract class MixinShaderChunkRenderer {
    private static final int KIND_GBUFFER = 0;
    private static final int KIND_SHADOW = 1;
    private static final int KIND_WATER = 2;
    private static final int KIND_FWD_OPAQUE = 3;
    private static final int KIND_FWD_WATER = 4;

    @Shadow protected RenderDevice device;
    @Shadow protected ChunkVertexType vertexType;
    @Shadow protected GlProgram<ChunkShaderInterface> activeProgram;

    @Unique
    private static final Logger BLOOD$LOG = LogUtils.getLogger();

    @Unique
    private static int bloodstream$sharedReloadEpoch = -1;

    /**
     * Live ShaderChunkRenderer instances owning each RenderDevice's shared v4 pack override cache.
     * Shared GL programs are only deleted when the last owning renderer for a device is deleted
     * (or when {@link BloodstreamV2State#shaderReloadEpoch} advances).
     */
    @Unique
    private static final Map<RenderDevice, Set<Object>> bloodstream$deviceOwners = new IdentityHashMap<>();

    /**
     * Shared lazy v4 per-pack override programs keyed by RenderDevice -> ChunkVertexType -> "<slug>/<slot>".
     * TerrainRenderPass and ChunkFogMode are intentionally omitted: Bloodstream compiles with empty
     * ShaderConstants, decodes alphaCutoff per vertex, and BloodChunkShaderInterface ignores ChunkShaderOptions.
     * A present key mapped to null records a known-absent or failed override to avoid re-reading/recompiling.
     */
    @Unique
    private static final Map<RenderDevice, Map<ChunkVertexType, Map<String, GlProgram<ChunkShaderInterface>>>> bloodstream$sharedPackPrograms = new IdentityHashMap<>();

    @Unique
    private final Map<ChunkShaderOptions, BloodProgramSet> bloodstream$sets = new HashMap<>();

    @Inject(method = "begin", at = @At("HEAD"), cancellable = true)
    private void bloodstream$begin(TerrainRenderPass pass, CallbackInfo ci) {
        if (!BloodstreamV2State.isActive()) {
            if (!BloodstreamV2State.v2Installed) return;
            // Restore v.ao packed into a_Color.a (and opaque alpha=1.0) so Vanilla OFF matches true Sodium AO.
            Map<String, GlProgram<ChunkShaderInterface>> pm = bloodstream$acquireSharedPackMap();
            GlProgram<ChunkShaderInterface> vp;
            if (pm.containsKey("__vanilla_ao__")) {
                vp = pm.get("__vanilla_ao__");
            } else {
                String vv = bloodstream$readV3Source("sodium_vanilla_ao.vsh");
                String vf = bloodstream$readV3Source("sodium_vanilla_ao.fsh");
                ChunkShaderOptions vopt = new ChunkShaderOptions(ChunkFogMode.SMOOTH, pass, this.vertexType);
                vp = (vv != null && vf != null)
                        ? bloodstream$tryBuildV3Pack("vanilla", "v4/vanilla_ao", "sodium_vanilla_ao.vsh", vv, "sodium_vanilla_ao.fsh", vf, vopt)
                        : null;
                pm.put("__vanilla_ao__", vp);
            }
            if (vp != null) {
                pass.startDrawing();
                this.activeProgram = vp;
                vp.bind();
                vp.getInterface().setupState();
                ci.cancel();
            }
            return;
        }
        BloodstreamV2Pipeline p = BloodstreamV2Pipeline.get();
        if (p == null || !p.isHealthy()) return;
        pass.startDrawing();
        if (BloodstreamV2State.phase == BloodstreamV2State.Phase.V3_WATER
                || BloodstreamV2State.phase == BloodstreamV2State.Phase.FORWARD_WATER
                || pass == net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses.TRANSLUCENT) {
            GL11.glDisable(GL11.GL_CULL_FACE);
        } else {
            GL11.glEnable(GL11.GL_CULL_FACE);
            GL11.glCullFace(GL11.GL_BACK);
        }
        GlStateManager._enableDepthTest();
        GlStateManager._depthFunc(GL11.GL_LEQUAL);
        GlStateManager._depthMask(true);
        if (BloodstreamV2State.phase == BloodstreamV2State.Phase.FORWARD_WATER
                || BloodstreamV2State.phase == BloodstreamV2State.Phase.V3_WATER) {
            // Single-pass forward / v3 HDR water alpha-blends straight over mainFbo / hdrDepthFbo.
            GlStateManager._enableBlend();
            GlStateManager._blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        } else {
            // Deferred sodium_water already composites alpha=1.0 over uHdrCopy.
            GlStateManager._disableBlend();
        }
        ChunkShaderOptions options = new ChunkShaderOptions(ChunkFogMode.SMOOTH, pass, this.vertexType);
        if (BloodstreamV2State.isV4PacksEnabled() && BloodstreamV2Pipeline.isPrewarmV4Enabled()) {
            Map<String, GlProgram<ChunkShaderInterface>> pm = bloodstream$acquireSharedPackMap();
            if (!pm.containsKey("__prewarmed__")) {
                pm.put("__prewarmed__", null);
                for (String slug : BloodstreamV2Pipeline.V4_PREWARM_SLUGS) {
                    bloodstream$getOrBuildPackV3Variant(slug, false, true, options);
                    bloodstream$getOrBuildPackV3Variant(slug, true, true, options);
                    bloodstream$getOrBuildPackV3Variant(slug, false, false, options);
                    bloodstream$getOrBuildPackV3Variant(slug, true, false, options);
                }
                if (!pm.containsKey("__vanilla_ao__")) {
                    String vv = bloodstream$readV3Source("sodium_vanilla_ao.vsh");
                    String vf = bloodstream$readV3Source("sodium_vanilla_ao.fsh");
                    GlProgram<ChunkShaderInterface> vp = (vv != null && vf != null)
                            ? bloodstream$tryBuildV3Pack("vanilla", "v4/vanilla_ao", "sodium_vanilla_ao.vsh", vv, "sodium_vanilla_ao.fsh", vf, options)
                            : null;
                    pm.put("__vanilla_ao__", vp);
                }
            }
        }
        GlProgram<ChunkShaderInterface> prog = bloodstream$select(options, pass);
        this.activeProgram = prog;
        prog.bind();
        prog.getInterface().setupState();
        ci.cancel();
    }

    @Inject(method = "compileProgram", at = @At("HEAD"), cancellable = true)
    private void bloodstream$compileProgram(ChunkShaderOptions options, CallbackInfoReturnable<GlProgram<ChunkShaderInterface>> cir) {
        if (!BloodstreamV2State.isActive()) return;
        BloodstreamV2Pipeline p = BloodstreamV2Pipeline.get();
        if (p == null || !p.isHealthy()) return;
        cir.setReturnValue(bloodstream$select(options, options.pass()));
    }

    @Inject(method = "delete", at = @At("HEAD"))
    private void bloodstream$delete(CommandList commands, CallbackInfo ci) {
        for (BloodProgramSet set : bloodstream$sets.values()) {
            try {
                set.delete();
            } catch (Throwable ignored) {
                // best effort
            }
        }
        bloodstream$sets.clear();
        bloodstream$releaseSharedPackPrograms();
    }

    @Unique
    private GlProgram<ChunkShaderInterface> bloodstream$select(ChunkShaderOptions options, TerrainRenderPass pass) {
        int epoch = BloodstreamV2State.shaderReloadEpoch;
        if (bloodstream$sharedReloadEpoch != epoch) {
            bloodstream$sharedReloadEpoch = epoch;
            bloodstream$clearAllSharedPackPrograms();
        }
        BloodProgramSet set = bloodstream$sets.computeIfAbsent(options, o -> bloodstream$buildSet(o));
        BloodstreamV2State.Phase phase = BloodstreamV2State.phase;
        if (phase == BloodstreamV2State.Phase.SHADOW) return set.shadow;
        boolean useTrans = BloodstreamV2State.isTransitionOrSplit();
        if (phase == BloodstreamV2State.Phase.V3_OPAQUE || phase == BloodstreamV2State.Phase.V3_WATER) {
            String slug = BloodstreamV2State.activePackSlug;
            if (slug != null && BloodstreamV2State.isV4PacksEnabled()) {
                GlProgram<ChunkShaderInterface> custom = bloodstream$getOrBuildPackV3Variant(
                        slug, phase == BloodstreamV2State.Phase.V3_WATER, !useTrans, options);
                if (custom != null) return custom;
            }
        }
        if (phase == BloodstreamV2State.Phase.V3_OPAQUE) {
            GlProgram<ChunkShaderInterface> p = useTrans ? set.v3Opaque : (set.v3OpaqueFast != null ? set.v3OpaqueFast : set.v3Opaque);
            if (p != null) return p;
        }
        if (phase == BloodstreamV2State.Phase.V3_WATER) {
            GlProgram<ChunkShaderInterface> p = useTrans ? set.v3Water : (set.v3WaterFast != null ? set.v3WaterFast : set.v3Water);
            if (p != null) return p;
        }
        if (phase == BloodstreamV2State.Phase.FORWARD_OPAQUE) return useTrans ? set.fwdOpaqueTrans : set.fwdOpaqueFast;
        if (phase == BloodstreamV2State.Phase.FORWARD_WATER) return useTrans ? set.fwdWaterTrans : set.fwdWaterFast;
        if (phase == BloodstreamV2State.Phase.GBUFFER) return set.gbuffer;
        if (phase == BloodstreamV2State.Phase.WATER) return set.water;
        if (pass.isTranslucent()) return set.water;
        return set.gbuffer;
    }

    @Unique
    private Map<String, GlProgram<ChunkShaderInterface>> bloodstream$acquireSharedPackMap() {
        RenderDevice dev = this.device;
        Set<Object> owners = bloodstream$deviceOwners.computeIfAbsent(
                dev, k -> Collections.newSetFromMap(new IdentityHashMap<>()));
        if (owners.add(this) && owners.size() > 1) {
            BLOOD$LOG.info("[Bloodstream v4] Sharing Sodium chunk override cache across {} ShaderChunkRenderer instances (device={})",
                    owners.size(), System.identityHashCode(dev));
        }
        Map<ChunkVertexType, Map<String, GlProgram<ChunkShaderInterface>>> byVertex =
                bloodstream$sharedPackPrograms.computeIfAbsent(dev, k -> new IdentityHashMap<>());
        return byVertex.computeIfAbsent(this.vertexType, k -> new HashMap<>());
    }

    @Unique
    private void bloodstream$releaseSharedPackPrograms() {
        RenderDevice dev = this.device;
        Set<Object> owners = bloodstream$deviceOwners.get(dev);
        if (owners == null || !owners.remove(this) || !owners.isEmpty()) {
            return;
        }
        bloodstream$deviceOwners.remove(dev);
        Map<ChunkVertexType, Map<String, GlProgram<ChunkShaderInterface>>> byVertex =
                bloodstream$sharedPackPrograms.remove(dev);
        if (byVertex != null) {
            bloodstream$deleteUniquePrograms(byVertex);
        }
    }

    @Unique
    private static void bloodstream$clearAllSharedPackPrograms() {
        for (Map<ChunkVertexType, Map<String, GlProgram<ChunkShaderInterface>>> byVertex : bloodstream$sharedPackPrograms.values()) {
            bloodstream$deleteUniquePrograms(byVertex);
            byVertex.clear();
        }
    }

    @Unique
    private static void bloodstream$deleteUniquePrograms(
            Map<ChunkVertexType, Map<String, GlProgram<ChunkShaderInterface>>> byVertex) {
        Set<GlProgram<ChunkShaderInterface>> unique = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Map<String, GlProgram<ChunkShaderInterface>> packMap : byVertex.values()) {
            for (GlProgram<ChunkShaderInterface> prog : packMap.values()) {
                if (prog != null) unique.add(prog);
            }
        }
        for (GlProgram<ChunkShaderInterface> prog : unique) {
            try {
                prog.delete();
            } catch (Throwable ignored) {
                // best effort
            }
        }
    }

    @Unique
    private GlProgram<ChunkShaderInterface> bloodstream$getOrBuildPackV3Variant(
            String slug, boolean isWater, boolean wantFast, ChunkShaderOptions options) {
        String fullSlot = isWater ? "water" : "opaque";
        String fastSlot = isWater ? "water_fast" : "opaque_fast";
        String fullKey = slug + "/" + fullSlot;
        String fastKey = slug + "/" + fastSlot;
        String reqKey = wantFast ? fastKey : fullKey;

        Map<String, GlProgram<ChunkShaderInterface>> packMap = bloodstream$acquireSharedPackMap();
        if (packMap.containsKey(reqKey)) {
            return packMap.get(reqKey);
        }

        String vshFile = isWater ? "sodium_water_hdr.vsh" : "sodium_fwd_hdr.vsh";
        String fshFile = isWater ? "sodium_water_hdr.fsh" : "sodium_fwd_hdr.fsh";
        String fastFshFile = isWater ? "sodium_water_hdr_fast.fsh" : "sodium_fwd_hdr_fast.fsh";

        String vshOv = BloodstreamV2Pipeline.readPackShaderOverride(slug, vshFile);
        String fshOv = BloodstreamV2Pipeline.readPackShaderOverride(slug, fshFile);
        String fastFshOv = BloodstreamV2Pipeline.readPackShaderOverride(slug, fastFshFile);
        if (vshOv == null && fshOv == null && fastFshOv == null) {
            packMap.put(fullKey, null);
            packMap.put(fastKey, null);
            return null;
        }

        boolean hasFull = (vshOv != null || fshOv != null);
        boolean hasFast = (fastFshOv != null || (vshOv != null && fshOv == null));
        String fullFsh = hasFull ? (fshOv != null ? fshOv : bloodstream$readV3Source(fshFile)) : null;
        String fastFsh = hasFast ? (fastFshOv != null ? fastFshOv : bloodstream$readV3Source(fastFshFile)) : null;
        boolean sameSource = hasFull && hasFast && fullFsh.equals(fastFsh);

        if (sameSource) {
            String otherKey = wantFast ? fullKey : fastKey;
            if (packMap.containsKey(otherKey)) {
                GlProgram<ChunkShaderInterface> shared = packMap.get(otherKey);
                packMap.put(reqKey, shared);
                return shared;
            }
        }

        String baseVsh = vshOv != null ? vshOv : bloodstream$readV3Source(vshFile);
        String vshLabel = vshOv != null ? "v4/" + slug + "/" + vshFile : vshFile;
        String fullFshLabel = fshOv != null ? "v4/" + slug + "/" + fshFile : fshFile;
        String fastFshLabel = fastFshOv != null ? "v4/" + slug + "/" + fastFshFile : fastFshFile;

        if (wantFast) {
            if (hasFast) {
                GlProgram<ChunkShaderInterface> built = bloodstream$tryBuildV3Pack(
                        slug, "v4/" + slug + "/" + fastSlot, vshLabel, baseVsh, fastFshLabel, fastFsh, options);
                if (sameSource) {
                    packMap.put(fullKey, built);
                    packMap.put(fastKey, built);
                    if (built != null) {
                        BLOOD$LOG.info("[Bloodstream v4] Sharing compiled override 'v4/{}/{}' with 'v4/{}/{}' (identical source)",
                                slug, fastSlot, slug, fullSlot);
                    }
                    return built;
                }
                if (built != null || !hasFull) {
                    packMap.put(fastKey, built);
                    return built;
                }
                // Fast variant failed to compile; fall back to full variant matching prior behavior.
            }
            GlProgram<ChunkShaderInterface> fallback;
            if (packMap.containsKey(fullKey)) {
                fallback = packMap.get(fullKey);
            } else {
                fallback = bloodstream$tryBuildV3Pack(
                        slug, "v4/" + slug + "/" + fullSlot, vshLabel, baseVsh, fullFshLabel, fullFsh, options);
                packMap.put(fullKey, fallback);
            }
            packMap.put(fastKey, fallback);
            return fallback;
        }

        if (!hasFull) {
            packMap.put(fullKey, null);
            return null;
        }
        GlProgram<ChunkShaderInterface> built = bloodstream$tryBuildV3Pack(
                slug, "v4/" + slug + "/" + fullSlot, vshLabel, baseVsh, fullFshLabel, fullFsh, options);
        packMap.put(fullKey, built);
        if (sameSource) {
            packMap.put(fastKey, built);
            if (built != null) {
                BLOOD$LOG.info("[Bloodstream v4] Sharing compiled override 'v4/{}/{}' with 'v4/{}/{}' (identical source)",
                        slug, fullSlot, slug, fastSlot);
            }
        }
        return built;
    }

    @Unique
    private static GlProgram<ChunkShaderInterface> bloodstream$tryBuildV3Pack(
            String slug, String progPath, String vshLabel, String vshSrc, String fshLabel, String fshSrc,
            ChunkShaderOptions options) {
        String parsedVsh = null;
        String parsedFsh = null;
        GlShader vsh = null;
        GlShader fsh = null;
        try {
            ShaderConstants constants = ShaderConstants.builder().build();
            parsedVsh = ShaderParser.parseShader(vshSrc, constants);
            parsedFsh = ShaderParser.parseShader(fshSrc, constants);
            ResourceLocation vshId = ResourceLocation.fromNamespaceAndPath("bloodstream", vshLabel);
            ResourceLocation fshId = ResourceLocation.fromNamespaceAndPath("bloodstream", fshLabel);
            vsh = new GlShader(ShaderType.VERTEX, vshId, parsedVsh);
            fsh = new GlShader(ShaderType.FRAGMENT, fshId, parsedFsh);
            GlProgram<ChunkShaderInterface> prog = GlProgram.builder(ResourceLocation.fromNamespaceAndPath("bloodstream", progPath))
                    .attachShader(vsh)
                    .attachShader(fsh)
                    .bindAttribute("a_Position", 0)
                    .bindAttribute("a_Color", 1)
                    .bindAttribute("a_TexCoord", 2)
                    .bindAttribute("a_LightAndData", 3)
                    .bindFragmentData("fragColor", 0)
                    .link(ctx -> new BloodChunkShaderInterface(ctx, options, false, true));
            BLOOD$LOG.info("[Bloodstream v4] Compiled Sodium chunk override '{}' ({} / {})", progPath, vshLabel, fshLabel);
            return prog;
        } catch (Throwable t) {
            String diag = bloodstream$collectGlDiag(parsedVsh, parsedFsh, vshLabel, fshLabel);
            BLOOD$LOG.error("[Bloodstream v4] Failed to compile Sodium chunk override '{}' (pack={}, vsh={}, fsh={}); falling back to shaders-v3: {}{}",
                    progPath, slug, vshLabel, fshLabel, t.getMessage(), diag.isEmpty() ? "" : "\n" + diag);
            return null;
        } finally {
            if (vsh != null) vsh.delete();
            if (fsh != null) fsh.delete();
        }
    }

    @Unique
    private static String bloodstream$collectGlDiag(String vshSrc, String fshSrc, String vshLabel, String fshLabel) {
        StringBuilder sb = new StringBuilder();
        int vs = 0;
        int fs = 0;
        int pr = 0;
        try {
            if (vshSrc != null) {
                vs = GL20.glCreateShader(GL20.GL_VERTEX_SHADER);
                GL20.glShaderSource(vs, vshSrc);
                GL20.glCompileShader(vs);
                if (GL20.glGetShaderi(vs, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
                    sb.append(vshLabel).append(": ").append(GL20.glGetShaderInfoLog(vs, 4096).trim());
                }
            }
            if (fshSrc != null) {
                fs = GL20.glCreateShader(GL20.GL_FRAGMENT_SHADER);
                GL20.glShaderSource(fs, fshSrc);
                GL20.glCompileShader(fs);
                if (GL20.glGetShaderi(fs, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(fshLabel).append(": ").append(GL20.glGetShaderInfoLog(fs, 4096).trim());
                }
            }
            if (sb.length() == 0 && vs != 0 && fs != 0) {
                pr = GL20.glCreateProgram();
                GL20.glAttachShader(pr, vs);
                GL20.glAttachShader(pr, fs);
                GL20.glLinkProgram(pr);
                if (GL20.glGetProgrami(pr, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
                    sb.append("link: ").append(GL20.glGetProgramInfoLog(pr, 4096).trim());
                }
            }
        } catch (Throwable ignored) {
            // best effort
        } finally {
            if (pr != 0) GL20.glDeleteProgram(pr);
            if (vs != 0) GL20.glDeleteShader(vs);
            if (fs != 0) GL20.glDeleteShader(fs);
        }
        return sb.toString();
    }

    @Unique
    private BloodProgramSet bloodstream$buildSet(ChunkShaderOptions options) {
        GlProgram<ChunkShaderInterface> gbuffer = bloodstream$build("bloodstream:sodium_gbuffer",
                "sodium_gbuffer.vsh", "sodium_gbuffer.fsh", KIND_GBUFFER, options);
        GlProgram<ChunkShaderInterface> shadow = bloodstream$build("bloodstream:sodium_shadow",
                "sodium_shadow.vsh", "sodium_shadow.fsh", KIND_SHADOW, options);
        GlProgram<ChunkShaderInterface> water = bloodstream$build("bloodstream:sodium_water",
                "sodium_water.vsh", "sodium_water.fsh", KIND_WATER, options);
        GlProgram<ChunkShaderInterface> fwdOpaqueFast = bloodstream$buildForward("bloodstream:fwd_opaque_fast",
                "sodium_fast.vsh", "sodium_fast.fsh", 6, 7, KIND_FWD_OPAQUE, options);
        GlProgram<ChunkShaderInterface> fwdOpaqueTrans = bloodstream$buildForward("bloodstream:fwd_opaque_trans",
                "sodium_forward.vsh", "sodium_forward.fsh", 0, 1, KIND_FWD_OPAQUE, options);
        GlProgram<ChunkShaderInterface> fwdWaterFast = bloodstream$buildForward("bloodstream:fwd_water_fast",
                "sodium_water_fast.vsh", "sodium_water_fast.fsh", 8, 9, KIND_FWD_WATER, options);
        GlProgram<ChunkShaderInterface> fwdWaterTrans = bloodstream$buildForward("bloodstream:fwd_water_trans",
                "sodium_water_forward.vsh", "sodium_water_forward.fsh", 2, 3, KIND_FWD_WATER, options);
        GlProgram<ChunkShaderInterface> v3Opaque = bloodstream$buildV3("bloodstream:v3_opaque",
                "sodium_fwd_hdr.vsh", "sodium_fwd_hdr.fsh", options);
        GlProgram<ChunkShaderInterface> v3OpaqueFast = bloodstream$buildV3("bloodstream:v3_opaque_fast",
                "sodium_fwd_hdr.vsh", "sodium_fwd_hdr_fast.fsh", options);
        GlProgram<ChunkShaderInterface> v3Water = bloodstream$buildV3("bloodstream:v3_water",
                "sodium_water_hdr.vsh", "sodium_water_hdr.fsh", options);
        GlProgram<ChunkShaderInterface> v3WaterFast = bloodstream$buildV3("bloodstream:v3_water_fast",
                "sodium_water_hdr.vsh", "sodium_water_hdr_fast.fsh", options);
        return new BloodProgramSet(gbuffer, shadow, water, fwdOpaqueFast, fwdOpaqueTrans, fwdWaterFast, fwdWaterTrans,
                v3Opaque, v3OpaqueFast, v3Water, v3WaterFast);
    }

    @Unique
    private static String bloodstream$readV3Source(String file) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.gameDirectory != null) {
                Path p = mc.gameDirectory.toPath().resolve("bloodstream-atlas").resolve("shaders-v3").resolve(file);
                if (Files.isRegularFile(p)) return Files.readString(p, StandardCharsets.UTF_8);
            }
        } catch (Throwable ignored) {
            // fall through
        }
        String resource = "/assets/bloodstream/shaders-v3/" + file;
        try (InputStream in = BloodstreamV2State.class.getResourceAsStream(resource)) {
            if (in != null) return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            // missing
        }
        throw new RuntimeException("Bloodstream v3 shader not found: " + file);
    }

    @Unique
    private static GlProgram<ChunkShaderInterface> bloodstream$buildV3(String name, String vshFile, String fshFile,
                                                                       ChunkShaderOptions options) {
        ResourceLocation vshId = ResourceLocation.fromNamespaceAndPath("bloodstream", vshFile);
        ResourceLocation fshId = ResourceLocation.fromNamespaceAndPath("bloodstream", fshFile);
        ShaderConstants constants = ShaderConstants.builder().build();
        GlShader vsh = new GlShader(ShaderType.VERTEX, vshId, ShaderParser.parseShader(bloodstream$readV3Source(vshFile), constants));
        GlShader fsh = new GlShader(ShaderType.FRAGMENT, fshId, ShaderParser.parseShader(bloodstream$readV3Source(fshFile), constants));
        try {
            return GlProgram.builder(ResourceLocation.fromNamespaceAndPath("bloodstream", name.substring(name.indexOf(':') + 1)))
                    .attachShader(vsh)
                    .attachShader(fsh)
                    .bindAttribute("a_Position", 0)
                    .bindAttribute("a_Color", 1)
                    .bindAttribute("a_TexCoord", 2)
                    .bindAttribute("a_LightAndData", 3)
                    .bindFragmentData("fragColor", 0)
                    .link(ctx -> new BloodChunkShaderInterface(ctx, options, false, true));
        } finally {
            vsh.delete();
            fsh.delete();
        }
    }

    @Unique
    private static GlShader bloodstream$loadShader(ShaderType type, ResourceLocation id, String file, ShaderConstants constants) {
        String resource = "/assets/bloodstream/shaders/" + file;
        try (InputStream in = BloodstreamV2State.class.getResourceAsStream(resource)) {
            if (in == null) throw new RuntimeException("Bloodstream shader not found: " + resource);
            String src = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return new GlShader(type, id, ShaderParser.parseShader(src, constants));
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new RuntimeException("Failed to read Bloodstream shader: " + resource, t);
        }
    }

    /** Forward+ source: disk override (instant iteration) -> NativeBloodV2 emit -> classpath. */
    @Unique
    private static String bloodstream$readForwardSource(String file, int kind) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.gameDirectory != null) {
                Path p = mc.gameDirectory.toPath().resolve("bloodstream-atlas").resolve("shaders-fwd").resolve(file);
                if (Files.isRegularFile(p)) return Files.readString(p, StandardCharsets.UTF_8);
            }
        } catch (Throwable ignored) {
            // fall through
        }
        try {
            String emitted = NativeBloodV2.get().emitForwardShader(kind);
            if (emitted != null && !emitted.isEmpty()) return emitted;
        } catch (Throwable ignored) {
            // fall through
        }
        String resource = "/assets/bloodstream/shaders-fwd/" + file;
        try (InputStream in = BloodstreamV2State.class.getResourceAsStream(resource)) {
            if (in != null) return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            // missing
        }
        throw new RuntimeException("Bloodstream forward shader not found: " + file);
    }

    @Unique
    private static GlShader bloodstream$loadForwardShader(ShaderType type, ResourceLocation id, String file, int kind,
                                                          ShaderConstants constants) {
        String src = bloodstream$readForwardSource(file, kind);
        return new GlShader(type, id, ShaderParser.parseShader(src, constants));
    }

    @Unique
    private static GlProgram<ChunkShaderInterface> bloodstream$build(String name, String vshFile, String fshFile,
                                                                     int kind, ChunkShaderOptions options) {
        ResourceLocation vshId = ResourceLocation.fromNamespaceAndPath("bloodstream", vshFile);
        ResourceLocation fshId = ResourceLocation.fromNamespaceAndPath("bloodstream", fshFile);
        ShaderConstants constants = ShaderConstants.builder().build();
        // Load from this mod's classloader (Sodium's ShaderLoader only sees Sodium's own module resources).
        GlShader vsh = bloodstream$loadShader(ShaderType.VERTEX, vshId, vshFile, constants);
        GlShader fsh = bloodstream$loadShader(ShaderType.FRAGMENT, fshId, fshFile, constants);
        try {
            GlProgram.Builder builder = GlProgram.builder(ResourceLocation.fromNamespaceAndPath("bloodstream", name.substring(name.indexOf(':') + 1)))
                    .attachShader(vsh)
                    .attachShader(fsh)
                    .bindAttribute("a_Position", 0)
                    .bindAttribute("a_Color", 1)
                    .bindAttribute("a_TexCoord", 2)
                    .bindAttribute("a_LightAndData", 3);
            if (kind == KIND_GBUFFER) {
                builder.bindFragmentData("gAlbedo", 0)
                        .bindFragmentData("gNormalMat", 1)
                        .bindFragmentData("gLight", 2);
            } else if (kind == KIND_WATER) {
                builder.bindFragmentData("fragColor", 0);
            }
            return builder.link(ctx -> new BloodChunkShaderInterface(ctx, options, kind == KIND_WATER, false));
        } finally {
            vsh.delete();
            fsh.delete();
        }
    }

    @Unique
    private static GlProgram<ChunkShaderInterface> bloodstream$buildForward(String name, String vshFile, String fshFile,
                                                                            int vshKind, int fshKind, int kind,
                                                                            ChunkShaderOptions options) {
        ResourceLocation vshId = ResourceLocation.fromNamespaceAndPath("bloodstream", vshFile);
        ResourceLocation fshId = ResourceLocation.fromNamespaceAndPath("bloodstream", fshFile);
        ShaderConstants constants = ShaderConstants.builder().build();
        GlShader vsh = bloodstream$loadForwardShader(ShaderType.VERTEX, vshId, vshFile, vshKind, constants);
        GlShader fsh = bloodstream$loadForwardShader(ShaderType.FRAGMENT, fshId, fshFile, fshKind, constants);
        try {
            GlProgram.Builder builder = GlProgram.builder(ResourceLocation.fromNamespaceAndPath("bloodstream", name.substring(name.indexOf(':') + 1)))
                    .attachShader(vsh)
                    .attachShader(fsh)
                    .bindAttribute("a_Position", 0)
                    .bindAttribute("a_Color", 1)
                    .bindAttribute("a_TexCoord", 2)
                    .bindAttribute("a_LightAndData", 3)
                    .bindFragmentData("fragColor", 0);
            return builder.link(ctx -> new BloodChunkShaderInterface(ctx, options, false,
                    kind == KIND_FWD_OPAQUE || kind == KIND_FWD_WATER));
        } finally {
            vsh.delete();
            fsh.delete();
        }
    }
}