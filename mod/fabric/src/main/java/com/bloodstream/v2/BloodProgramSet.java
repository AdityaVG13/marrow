package com.bloodstream.v2;

import net.caffeinemc.mods.sodium.client.gl.shader.GlProgram;
import net.caffeinemc.mods.sodium.client.render.chunk.shader.ChunkShaderInterface;

/** Cached Sodium chunk shader programs (deferred gbuffer/shadow/water + forward fast/trans). */
public final class BloodProgramSet {
    public final GlProgram<ChunkShaderInterface> gbuffer;
    public final GlProgram<ChunkShaderInterface> shadow;
    public final GlProgram<ChunkShaderInterface> water;
    public final GlProgram<ChunkShaderInterface> fwdOpaqueFast;
    public final GlProgram<ChunkShaderInterface> fwdOpaqueTrans;
    public final GlProgram<ChunkShaderInterface> fwdWaterFast;
    public final GlProgram<ChunkShaderInterface> fwdWaterTrans;

    public BloodProgramSet(GlProgram<ChunkShaderInterface> gbuffer, GlProgram<ChunkShaderInterface> shadow,
                           GlProgram<ChunkShaderInterface> water,
                           GlProgram<ChunkShaderInterface> fwdOpaqueFast,
                           GlProgram<ChunkShaderInterface> fwdOpaqueTrans,
                           GlProgram<ChunkShaderInterface> fwdWaterFast,
                           GlProgram<ChunkShaderInterface> fwdWaterTrans) {
        this.gbuffer = gbuffer;
        this.shadow = shadow;
        this.water = water;
        this.fwdOpaqueFast = fwdOpaqueFast;
        this.fwdOpaqueTrans = fwdOpaqueTrans;
        this.fwdWaterFast = fwdWaterFast;
        this.fwdWaterTrans = fwdWaterTrans;
    }

    public void delete() {
        if (gbuffer != null) gbuffer.delete();
        if (shadow != null) shadow.delete();
        if (water != null) water.delete();
        if (fwdOpaqueFast != null) fwdOpaqueFast.delete();
        if (fwdOpaqueTrans != null) fwdOpaqueTrans.delete();
        if (fwdWaterFast != null) fwdWaterFast.delete();
        if (fwdWaterTrans != null) fwdWaterTrans.delete();
    }
}
