package com.bloodstream.v2.mixin;

import com.bloodstream.v2.BloodChunkShaderInterface;
import com.bloodstream.v2.BloodProgramSet;
import com.bloodstream.v2.BloodstreamV2Pipeline;
import com.bloodstream.v2.BloodstreamV2State;
import com.bloodstream.v2.NativeBloodV2;
import com.mojang.blaze3d.platform.GlStateManager;
import net.caffeinemc.mods.sodium.client.gl.device.CommandList;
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
import java.util.HashMap;
import java.util.Map;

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

    @Shadow protected ChunkVertexType vertexType;
    @Shadow protected GlProgram<ChunkShaderInterface> activeProgram;

    @Unique
    private final Map<ChunkShaderOptions, BloodProgramSet> bloodstream$sets = new HashMap<>();

    @Inject(method = "begin", at = @At("HEAD"), cancellable = true)
    private void bloodstream$begin(TerrainRenderPass pass, CallbackInfo ci) {
        if (!BloodstreamV2State.isActive()) return;
        BloodstreamV2Pipeline p = BloodstreamV2Pipeline.get();
        if (p == null || !p.isHealthy()) return;
        pass.startDrawing();
        if (BloodstreamV2State.phase == BloodstreamV2State.Phase.SHADOW) {
            GL11.glEnable(GL11.GL_CULL_FACE);
            GL11.glCullFace(GL11.GL_BACK);
        } else {
            GL11.glDisable(GL11.GL_CULL_FACE);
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
    }

    @Unique
    private GlProgram<ChunkShaderInterface> bloodstream$select(ChunkShaderOptions options, TerrainRenderPass pass) {
        BloodProgramSet set = bloodstream$sets.computeIfAbsent(options, o -> bloodstream$buildSet(o));
        BloodstreamV2State.Phase phase = BloodstreamV2State.phase;
        if (phase == BloodstreamV2State.Phase.SHADOW) return set.shadow;
        boolean useTrans = BloodstreamV2State.isTransitionOrSplit();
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