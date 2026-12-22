package com.bloodstream.v2.mixin;

import com.bloodstream.v2.BlockMaterialCache;
import com.bloodstream.v2.BloodstreamV2State;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Packs the 5-bit Bloodstream material id into Sodium's unused material bits (bits 3..7)
 * and moves Sodium's {@code v.ao} into the top alpha byte of {@code v.color} (leaving RGB
 * un-multiplied for v4 {@code separateAo}), keeping the 20-byte CompactChunkVertex stride unchanged.
 */
@Mixin(value = net.caffeinemc.mods.sodium.client.render.chunk.vertex.builder.ChunkMeshBufferBuilder.class, remap = false)
public abstract class MixinChunkMeshBufferBuilder {
    @Inject(
            method = "push([Lnet/caffeinemc/mods/sodium/client/render/chunk/vertex/format/ChunkVertexEncoder$Vertex;I)V",
            at = @At("HEAD"))
    private void bloodstream$separateAo(ChunkVertexEncoder.Vertex[] vertices, int materialBits, CallbackInfo ci) {
        if (!BloodstreamV2State.v2Installed || vertices == null) return;
        for (int i = 0; i < vertices.length; i++) {
            ChunkVertexEncoder.Vertex v = vertices[i];
            if (v == null) continue;
            int aoByte = Math.max(0, Math.min(255, Math.round(v.ao * 255.0f)));
            v.color = (v.color & 0x00FFFFFF) | (aoByte << 24);
            v.ao = 1.0f;
        }
    }

    @ModifyVariable(
            method = "push([Lnet/caffeinemc/mods/sodium/client/render/chunk/vertex/format/ChunkVertexEncoder$Vertex;I)V",
            at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private int bloodstream$packMatId(int materialBits) {
        int matId = BlockMaterialCache.getCurrent() & 0x1F;
        return (materialBits & 0x07) | (matId << 3);
    }
}
