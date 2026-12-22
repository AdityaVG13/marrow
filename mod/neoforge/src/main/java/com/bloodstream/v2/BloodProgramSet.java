package com.bloodstream.v2;

import net.caffeinemc.mods.sodium.client.gl.shader.GlProgram;
import net.caffeinemc.mods.sodium.client.render.chunk.shader.ChunkShaderInterface;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/** Cached Sodium chunk shader programs (deferred gbuffer/shadow/water + forward + v3 HDR + v4 per-pack overrides). */
public final class BloodProgramSet {
    /** Per-pack v3/v4 Sodium chunk program overrides. Null fields mean "fall back to default shaders-v3". */
    public static final class PackV3Programs {
        public static final PackV3Programs EMPTY = new PackV3Programs(null, null, null, null);

        public final GlProgram<ChunkShaderInterface> v3Opaque;
        public final GlProgram<ChunkShaderInterface> v3OpaqueFast;
        public final GlProgram<ChunkShaderInterface> v3Water;
        public final GlProgram<ChunkShaderInterface> v3WaterFast;

        public PackV3Programs(GlProgram<ChunkShaderInterface> v3Opaque,
                              GlProgram<ChunkShaderInterface> v3OpaqueFast,
                              GlProgram<ChunkShaderInterface> v3Water,
                              GlProgram<ChunkShaderInterface> v3WaterFast) {
            this.v3Opaque = v3Opaque;
            this.v3OpaqueFast = v3OpaqueFast;
            this.v3Water = v3Water;
            this.v3WaterFast = v3WaterFast;
        }

        public void delete() {
            if (v3Opaque != null) v3Opaque.delete();
            if (v3OpaqueFast != null && v3OpaqueFast != v3Opaque) v3OpaqueFast.delete();
            if (v3Water != null) v3Water.delete();
            if (v3WaterFast != null && v3WaterFast != v3Water) v3WaterFast.delete();
        }
    }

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

    private final Map<String, PackV3Programs> packOverrides = new HashMap<>();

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

    /** Returns the cached per-pack override set for {@code slug}, compiling once via {@code builder} on first access. */
    public PackV3Programs getOrBuildPackOverride(String slug, Supplier<PackV3Programs> builder) {
        if (slug == null) return null;
        PackV3Programs existing = packOverrides.get(slug);
        if (existing != null) return existing == PackV3Programs.EMPTY ? null : existing;
        PackV3Programs built = builder.get();
        PackV3Programs stored = built != null ? built : PackV3Programs.EMPTY;
        packOverrides.put(slug, stored);
        return stored == PackV3Programs.EMPTY ? null : stored;
    }

    /** Deletes and clears all cached per-pack overrides while keeping base programs intact. */
    public void clearPackOverrides() {
        for (PackV3Programs ov : packOverrides.values()) {
            if (ov != null && ov != PackV3Programs.EMPTY) {
                try {
                    ov.delete();
                } catch (Throwable ignored) {
                    // best effort
                }
            }
        }
        packOverrides.clear();
    }

    public void delete() {
        clearPackOverrides();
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
