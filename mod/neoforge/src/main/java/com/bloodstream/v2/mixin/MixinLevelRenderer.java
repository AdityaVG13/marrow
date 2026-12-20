package com.bloodstream.v2.mixin;

import com.bloodstream.v2.BloodstreamProfiler;
import com.bloodstream.v2.BloodstreamV2Pipeline;
import com.bloodstream.v2.BloodstreamV2State;
import com.mojang.blaze3d.vertex.PoseStack;
import net.caffeinemc.mods.sodium.client.gl.device.RenderDevice;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Drives the 7-phase Bloodstream v2 pipeline from LevelRenderer.renderLevel and suppresses
 * vanilla sky, clouds, and the vanilla/Sodium section layers while v2 is active.
 */
@Mixin(LevelRenderer.class)
public abstract class MixinLevelRenderer {
    @Unique
    private static final String RENDER_LEVEL = "renderLevel(Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/renderer/LightTexture;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V";
    @Unique
    private static final String SECTION_LAYER = "Lnet/minecraft/client/renderer/LevelRenderer;renderSectionLayer(Lnet/minecraft/client/renderer/RenderType;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V";

    @Unique
    private static final ThreadLocal<BloodstreamV2State.FrameCtx> BLOOD$CTX = new ThreadLocal<>();

    @Shadow
    private void renderSectionLayer(RenderType layer, double x, double y, double z, Matrix4f modelMatrix, Matrix4f projectionMatrix) {
        throw new AssertionError();
    }

    @Inject(method = RENDER_LEVEL, at = @At("HEAD"))
    private void bloodstream$capture(DeltaTracker delta, boolean renderOutline, Camera camera, GameRenderer gameRenderer,
                                     LightTexture lightTexture, Matrix4f modelMatrix, Matrix4f projectionMatrix, CallbackInfo ci) {
        if (BloodstreamV2Pipeline.isActive()) {
            BLOOD$CTX.set(new BloodstreamV2State.FrameCtx(delta, camera, modelMatrix, projectionMatrix));
        } else {
            BLOOD$CTX.remove();
        }
    }

    @Inject(method = RENDER_LEVEL, at = @At("RETURN"))
    private void bloodstream$finish(DeltaTracker delta, boolean renderOutline, Camera camera, GameRenderer gameRenderer,
                                    LightTexture lightTexture, Matrix4f modelMatrix, Matrix4f projectionMatrix, CallbackInfo ci) {
        BloodstreamV2State.FrameCtx ctx = BLOOD$CTX.get();
        BloodstreamV2Pipeline p = BloodstreamV2Pipeline.get();
        if (ctx != null && p != null && p.isFrameActive()) {
            Vec3 pos = camera.getPosition();
            p.finishLevel((LevelRenderer) (Object) this, ctx, pos.x, pos.y, pos.z, modelMatrix, projectionMatrix);
        }
        BLOOD$CTX.remove();
        BloodstreamV2State.clearFrame();
    }

    // ---------- 7 renderSectionLayer INVOKE sites (ordinal 0..6) ----------

    @Redirect(method = RENDER_LEVEL, at = @At(value = "INVOKE", target = SECTION_LAYER, ordinal = 0))
    private void bloodstream$solid(LevelRenderer self, RenderType layer, double x, double y, double z,
                                   Matrix4f modelMatrix, Matrix4f projectionMatrix) {
        BloodstreamV2State.FrameCtx ctx = BLOOD$CTX.get();
        BloodstreamV2Pipeline p = BloodstreamV2Pipeline.get();
        if (ctx != null && p != null && BloodstreamV2State.isActive()) {
            p.beginLevel(self, ctx, x, y, z, modelMatrix, projectionMatrix);
            if (p.isFrameActive()) {
                p.beginOpaqueGbuffer(self, ctx, x, y, z, modelMatrix, projectionMatrix);
                SodiumWorldRenderer renderer = SodiumWorldRenderer.instanceNullable();
                if (renderer != null) {
                    RenderDevice.enterManagedCode();
                    try {
                        renderer.drawChunkLayer(RenderType.solid(),
                                new ChunkRenderMatrices(projectionMatrix, modelMatrix), x, y, z);
                    } finally {
                        RenderDevice.exitManagedCode();
                    }
                }
                return;
            }
        }
        this.renderSectionLayer(layer, x, y, z, modelMatrix, projectionMatrix);
    }

    @Redirect(method = RENDER_LEVEL, at = @At(value = "INVOKE", target = SECTION_LAYER, ordinal = 1))
    private void bloodstream$cutoutMipped(LevelRenderer self, RenderType layer, double x, double y, double z,
                                          Matrix4f modelMatrix, Matrix4f projectionMatrix) {
        BloodstreamV2Pipeline p = BloodstreamV2Pipeline.get();
        if (p != null && p.isFrameActive()) {
            return; // already drawn by Sodium's SOLID+CUTOUT drawChunkLayer(RenderType.solid())
        }
        this.renderSectionLayer(layer, x, y, z, modelMatrix, projectionMatrix);
    }

    @Redirect(method = RENDER_LEVEL, at = @At(value = "INVOKE", target = SECTION_LAYER, ordinal = 2))
    private void bloodstream$cutout(LevelRenderer self, RenderType layer, double x, double y, double z,
                                    Matrix4f modelMatrix, Matrix4f projectionMatrix) {
        BloodstreamV2Pipeline p = BloodstreamV2Pipeline.get();
        if (p != null && p.isFrameActive()) {
            p.afterCutout();
            return;
        }
        this.renderSectionLayer(layer, x, y, z, modelMatrix, projectionMatrix);
    }

    @Redirect(method = RENDER_LEVEL, at = @At(value = "INVOKE", target = SECTION_LAYER, ordinal = 3))
    private void bloodstream$translucent(LevelRenderer self, RenderType layer, double x, double y, double z,
                                         Matrix4f modelMatrix, Matrix4f projectionMatrix) {
        bloodstream$translucentImpl(self, layer, x, y, z, modelMatrix, projectionMatrix);
    }

    @Redirect(method = RENDER_LEVEL, at = @At(value = "INVOKE", target = SECTION_LAYER, ordinal = 4))
    private void bloodstream$tripwire(LevelRenderer self, RenderType layer, double x, double y, double z,
                                      Matrix4f modelMatrix, Matrix4f projectionMatrix) {
        BloodstreamV2Pipeline p = BloodstreamV2Pipeline.get();
        if (p != null && p.isFrameActive()) return;
        this.renderSectionLayer(layer, x, y, z, modelMatrix, projectionMatrix);
    }

    @Redirect(method = RENDER_LEVEL, at = @At(value = "INVOKE", target = SECTION_LAYER, ordinal = 5))
    private void bloodstream$translucentFabulous(LevelRenderer self, RenderType layer, double x, double y, double z,
                                                 Matrix4f modelMatrix, Matrix4f projectionMatrix) {
        bloodstream$translucentImpl(self, layer, x, y, z, modelMatrix, projectionMatrix);
    }

    @Redirect(method = RENDER_LEVEL, at = @At(value = "INVOKE", target = SECTION_LAYER, ordinal = 6))
    private void bloodstream$tripwireFabulous(LevelRenderer self, RenderType layer, double x, double y, double z,
                                              Matrix4f modelMatrix, Matrix4f projectionMatrix) {
        BloodstreamV2Pipeline p = BloodstreamV2Pipeline.get();
        if (p != null && p.isFrameActive()) return;
        this.renderSectionLayer(layer, x, y, z, modelMatrix, projectionMatrix);
    }

    @Unique
    private void bloodstream$translucentImpl(LevelRenderer self, RenderType layer, double x, double y, double z,
                                             Matrix4f modelMatrix, Matrix4f projectionMatrix) {
        BloodstreamV2State.FrameCtx ctx = BLOOD$CTX.get();
        BloodstreamV2Pipeline p = BloodstreamV2Pipeline.get();
        if (ctx != null && p != null && p.isFrameActive()) {
            p.endOpaqueAndRunDeferred(self, ctx, x, y, z, modelMatrix, projectionMatrix);
            if (p.isFrameActive()) {
                BloodstreamProfiler prof = BloodstreamProfiler.get();
                prof.beginPhase(BloodstreamProfiler.WATER);
                try {
                    SodiumWorldRenderer renderer = SodiumWorldRenderer.instanceNullable();
                    if (renderer != null) {
                        RenderDevice.enterManagedCode();
                        try {
                            renderer.drawChunkLayer(RenderType.translucent(),
                                    new ChunkRenderMatrices(projectionMatrix, modelMatrix), x, y, z);
                        } finally {
                            RenderDevice.exitManagedCode();
                        }
                    }
                } finally {
                    prof.endPhase(BloodstreamProfiler.WATER);
                }
                p.endTranslucent(self, ctx, x, y, z, modelMatrix, projectionMatrix);
            }
            return;
        }
        this.renderSectionLayer(layer, x, y, z, modelMatrix, projectionMatrix);
    }

    // ---------- Vanilla sky / clouds suppression ----------

    @Redirect(method = RENDER_LEVEL, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;renderSky(Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FLnet/minecraft/client/Camera;ZLjava/lang/Runnable;)V"))
    private void bloodstream$skipSky(LevelRenderer self, Matrix4f modelView, Matrix4f projection, float partialTick,
                                     Camera camera, boolean thickFog, Runnable fogCallback) {
        if (!BloodstreamV2Pipeline.isActive()) {
            self.renderSky(modelView, projection, partialTick, camera, thickFog, fogCallback);
        }
    }

    @Redirect(method = RENDER_LEVEL, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;renderClouds(Lcom/mojang/blaze3d/vertex/PoseStack;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FDDD)V"))
    private void bloodstream$skipClouds(LevelRenderer self, PoseStack pose, Matrix4f modelView, Matrix4f projection,
                                        float partialTick, double x, double y, double z) {
        if (!BloodstreamV2Pipeline.isActive()) {
            self.renderClouds(pose, modelView, projection, partialTick, x, y, z);
        }
    }
}
