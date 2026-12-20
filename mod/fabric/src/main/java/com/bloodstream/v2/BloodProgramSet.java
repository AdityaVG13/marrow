package com.bloodstream.v2;

import net.caffeinemc.mods.sodium.client.gl.shader.GlProgram;
import net.caffeinemc.mods.sodium.client.render.chunk.shader.ChunkShaderInterface;

/** Cached Sodium chunk shader programs (deferred gbuffer/shadow/water + forward + v3 HDR). */
public final class BloodProgramSet {
    public final GlProgram<ChunkShaderInterface> gbuffer;
    public final GlProgram<ChunkShaderInterface> shadow;
    public final GlProgram<ChunkShaderInterface> water;
    public final GlProgram<ChunkShaderInterface> fwdOpaqueFast;
    public final GlProgram<ChunkShaderInterface> fwdOpaqueTrans;
    public final GlProgram<ChunkShaderInterface> fwdWaterFast;
    public final GlProgram<ChunkShaderInterface> fwdWaterTrans;
    public final GlProgram<ChunkShaderInterface> v3Opaque;
    public final GlProgram<ChunkShaderInterface> v3OpaqueFast;
    public final GlProgram<ChunkShaderInterface> v3Water;
    public final GlProgram<ChunkShaderInterface> v3WaterFast;

    public BloodProgramSet(GlProgram<ChunkShaderInterface> gbuffer, GlProgram<ChunkShaderInterface> shadow,
                           GlProgram<ChunkShaderInterface> water,
                           GlProgram<ChunkShaderInterface> fwdOpaqueFast,
                           GlProgram<ChunkShaderInterface> fwdOpaqueTrans,
                           GlProgram<ChunkShaderInterface> fwdWaterFast,
                           GlProgram<ChunkShaderInterface> fwdWaterTrans,
                           GlProgram<ChunkShaderInterface> v3Opaque,
                           GlProgram<ChunkShaderInterface> v3OpaqueFast,
                           GlProgram<ChunkShaderInterface> v3Water,
                           GlProgram<ChunkShaderInterface> v3WaterFast) {
        this.gbuffer = gbuffer;
        this.shadow = shadow;
        this.water = water;
        this.fwdOpaqueFast = fwdOpaqueFast;
        this.fwdOpaqueTrans = fwdOpaqueTrans;
        this.fwdWaterFast = fwdWaterFast;
        this.fwdWaterTrans = fwdWaterTrans;
        this.v3Opaque = v3Opaque;
        this.v3OpaqueFast = v3OpaqueFast;
        this.v3Water = v3Water;
        this.v3WaterFast = v3WaterFast;
    }

    public void delete() {
        if (gbuffer != null) gbuffer.delete();
        if (shadow != null) shadow.delete();
        if (water != null) water.delete();
        if (fwdOpaqueFast != null) fwdOpaqueFast.delete();
        if (fwdOpaqueTrans != null) fwdOpaqueTrans.delete();
        if (fwdWaterFast != null) fwdWaterFast.delete();
        if (fwdWaterTrans != null) fwdWaterTrans.delete();
        if (v3Opaque != null) v3Opaque.delete();
        if (v3OpaqueFast != null && v3OpaqueFast != v3Opaque) v3OpaqueFast.delete();
        if (v3Water != null) v3Water.delete();
        if (v3WaterFast != null && v3WaterFast != v3Water) v3WaterFast.delete();
    }
}
