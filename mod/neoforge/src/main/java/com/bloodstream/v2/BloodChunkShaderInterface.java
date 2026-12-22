package com.bloodstream.v2;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import net.caffeinemc.mods.sodium.client.gl.device.RenderDevice;
import net.caffeinemc.mods.sodium.client.gl.shader.uniform.GlUniformFloat;
import net.caffeinemc.mods.sodium.client.gl.shader.uniform.GlUniformFloat2v;
import net.caffeinemc.mods.sodium.client.gl.shader.uniform.GlUniformFloat3v;
import net.caffeinemc.mods.sodium.client.gl.shader.uniform.GlUniformFloat4v;
import net.caffeinemc.mods.sodium.client.gl.shader.uniform.GlUniformInt;
import net.caffeinemc.mods.sodium.client.gl.shader.uniform.GlUniformMatrix4f;
import net.caffeinemc.mods.sodium.client.render.chunk.shader.ChunkShaderInterface;
import net.caffeinemc.mods.sodium.client.render.chunk.shader.ChunkShaderOptions;
import net.caffeinemc.mods.sodium.client.render.chunk.shader.ShaderBindingContext;
import net.caffeinemc.mods.sodium.client.util.TextureUtil;
import net.caffeinemc.mods.sodium.mixin.core.render.texture.TextureAtlasAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

/**
 * ChunkShaderInterface for the three Bloodstream v2 Sodium programs (gbuffer / shadow / water).
 * Every Sodium uniform is resolved with bindUniformOptional, so shaders that optimize out fog or
 * lightmap uniforms (e.g. sodium_shadow) never throw. Sampler units follow the fixed v2 contract:
 * 0=block atlas, 1=lightmap, 4=depth1, 5=hdrCopy, 6=shadowTex, 7=noise.
 */
public final class BloodChunkShaderInterface implements ChunkShaderInterface {
    private final GlUniformMatrix4f uModelViewMatrix;
    private final GlUniformMatrix4f uProjectionMatrix;
    private final GlUniformFloat3v uRegionOffset;
    private final GlUniformFloat2v uTexCoordShrink;
    private final GlUniformFloat4v uFogColor;
    private final GlUniformFloat uFogStart;
    private final GlUniformFloat uFogEnd;
    private final GlUniformInt uFogShape;
    private final GlUniformInt uBlockTex;
    private final GlUniformInt uLightTex;
    private final GlUniformInt uDepth1;
    private final GlUniformInt uHdrCopy;
    private final GlUniformInt uShadowTex;
    private final GlUniformInt uNoise;
    private final GlUniformInt uShadowTexForward;
    private final GlUniformInt uNoiseForward;
    private final GlUniformInt uSkyClouds;
    private final GlUniformInt uOpaqueHdr;
    private final GlUniformInt uOpaqueDepth;
    private final GlUniformInt uPackNoise;
    private final GlUniformInt uPackAux;
    private final boolean waterKind;
    private final boolean forwardKind;
    private boolean samplersSet = false;

    public BloodChunkShaderInterface(ShaderBindingContext ctx, ChunkShaderOptions options, boolean waterKind) {
        this(ctx, options, waterKind, false);
    }

    public BloodChunkShaderInterface(ShaderBindingContext ctx, ChunkShaderOptions options, boolean waterKind, boolean forwardKind) {
        this.waterKind = waterKind;
        this.forwardKind = forwardKind;
        this.uModelViewMatrix = ctx.bindUniformOptional("u_ModelViewMatrix", GlUniformMatrix4f::new);
        this.uProjectionMatrix = ctx.bindUniformOptional("u_ProjectionMatrix", GlUniformMatrix4f::new);
        this.uRegionOffset = ctx.bindUniformOptional("u_RegionOffset", GlUniformFloat3v::new);
        this.uTexCoordShrink = ctx.bindUniformOptional("u_TexCoordShrink", GlUniformFloat2v::new);
        this.uFogColor = ctx.bindUniformOptional("u_FogColor", GlUniformFloat4v::new);
        this.uFogStart = ctx.bindUniformOptional("u_FogStart", GlUniformFloat::new);
        this.uFogEnd = ctx.bindUniformOptional("u_FogEnd", GlUniformFloat::new);
        this.uFogShape = ctx.bindUniformOptional("u_FogShape", GlUniformInt::new);
        this.uBlockTex = ctx.bindUniformOptional("u_BlockTex", GlUniformInt::new);
        this.uLightTex = ctx.bindUniformOptional("u_LightTex", GlUniformInt::new);
        this.uDepth1 = ctx.bindUniformOptional("uDepth1", GlUniformInt::new);
        this.uHdrCopy = ctx.bindUniformOptional("uHdrCopy", GlUniformInt::new);
        this.uShadowTex = ctx.bindUniformOptional("uShadowTex", GlUniformInt::new);
        this.uNoise = ctx.bindUniformOptional("uNoise", GlUniformInt::new);
        this.uShadowTexForward = ctx.bindUniformOptional("u_ShadowTex", GlUniformInt::new);
        this.uNoiseForward = ctx.bindUniformOptional("u_Noise", GlUniformInt::new);
        this.uSkyClouds = ctx.bindUniformOptional("uSkyClouds", GlUniformInt::new);
        this.uOpaqueHdr = ctx.bindUniformOptional("uOpaqueHdr", GlUniformInt::new);
        this.uOpaqueDepth = ctx.bindUniformOptional("uOpaqueDepth", GlUniformInt::new);
        this.uPackNoise = ctx.bindUniformOptional("uPackNoise", GlUniformInt::new);
        this.uPackAux = ctx.bindUniformOptional("uPackAux", GlUniformInt::new);
        ctx.bindUniformBlockOptional("BloodUbo", 0);
    }

    private static void setInt(GlUniformInt u, int v) {
        if (u != null) u.setInt(v);
    }

    @Override
    public void setupState() {
        if (!samplersSet) {
            setInt(uBlockTex, 0);
            setInt(uLightTex, 1);
            setInt(uDepth1, 4);
            setInt(uHdrCopy, 5);
            setInt(uShadowTex, 6);
            setInt(uNoise, 7);
            setInt(uShadowTexForward, 6);
            setInt(uNoiseForward, 7);
            setInt(uSkyClouds, 8);
            setInt(uOpaqueHdr, 9);
            setInt(uOpaqueDepth, 10);
            setInt(uPackNoise, 11);
            setInt(uPackAux, 12);
            samplersSet = true;
        }

        // Unit 0: block atlas, unit 1: vanilla lightmap (exact Sodium DefaultShaderInterface math)
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        GlStateManager._bindTexture(TextureUtil.getBlockTextureId());
        GlStateManager._activeTexture(GL13.GL_TEXTURE0 + 1);
        GlStateManager._bindTexture(TextureUtil.getLightTextureId());

        if (uTexCoordShrink != null) {
            try {
                TextureAtlasAccessor atlas = (TextureAtlasAccessor) Minecraft.getInstance().getTextureManager()
                        .getTexture(TextureAtlas.LOCATION_BLOCKS);
                double shrinkScale = 1.0 / 32768.0;
                double precision = 1 << RenderDevice.INSTANCE.getSubTexelPrecisionBits();
                uTexCoordShrink.set(
                        (float) (shrinkScale - 1.0 / (atlas.getWidth() * precision)),
                        (float) (shrinkScale - 1.0 / (atlas.getHeight() * precision)));
            } catch (Throwable ignored) {
                uTexCoordShrink.set(0.00001f, 0.00001f);
            }
        }

        if (uFogColor != null) {
            float[] fog = RenderSystem.getShaderFogColor();
            if (fog != null && fog.length >= 4) uFogColor.set(fog);
        }
        if (uFogShape != null) {
            try {
                uFogShape.setInt(RenderSystem.getShaderFogShape().getIndex());
            } catch (Throwable ignored) {
                uFogShape.setInt(0);
            }
        }
        if (uFogStart != null) uFogStart.setFloat(RenderSystem.getShaderFogStart());
        if (uFogEnd != null) uFogEnd.setFloat(RenderSystem.getShaderFogEnd());

        if (waterKind || forwardKind) {
            BloodstreamV2Pipeline p = BloodstreamV2Pipeline.get();
            if (p != null) {
                if (waterKind) {
                    bindUnit(4, p.depth1Tex());
                    bindUnit(5, p.hdrCopyTex());
                }
                bindUnit(6, p.shadowTex());
                bindUnit(7, p.noiseTex());
                if (forwardKind && BloodstreamV2State.isV3HdrMode()) {
                    if (uSkyClouds != null) bindUnit(8, p.skyHalfTex());
                    if (BloodstreamV2State.phase == BloodstreamV2State.Phase.V3_WATER) {
                        if (uOpaqueHdr != null) bindUnit(9, p.v3ReflTex());
                        if (uOpaqueDepth != null) bindUnit(10, p.v3OpaqueDepthTex());
                    }
                    if (uPackNoise != null) bindUnit(11, p.activePackNoiseTex());
                    if (uPackAux != null) bindUnit(12, p.activePackAuxTex());
                }
            }
        }
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
    }

    private static void bindUnit(int unit, int texId) {
        if (unit >= GlStateManager.TEXTURE_COUNT) {
            int prev = GlStateManager._getActiveTexture();
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId);
            GL13.glActiveTexture(prev);
            return;
        }
        GlStateManager._activeTexture(GL13.GL_TEXTURE0 + unit);
        GlStateManager._bindTexture(texId);
    }

    @Override
    public void resetState() {
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
    }

    @Override
    public void setProjectionMatrix(Matrix4fc matrix) {
        if (uProjectionMatrix != null) uProjectionMatrix.set(matrix);
    }

    @Override
    public void setModelViewMatrix(Matrix4fc matrix) {
        if (uModelViewMatrix != null) uModelViewMatrix.set(matrix);
    }

    @Override
    public void setRegionOffset(float x, float y, float z) {
        if (uRegionOffset != null) uRegionOffset.set(x, y, z);
    }
}
