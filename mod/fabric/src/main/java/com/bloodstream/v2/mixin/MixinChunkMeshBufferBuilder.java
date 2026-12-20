package com.bloodstream.v2.mixin;

import com.bloodstream.v2.BlockMaterialCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Packs the 5-bit Bloodstream material id into Sodium's unused material bits (bits 3..7),
 * keeping the 20-byte CompactChunkVertex stride unchanged.
 */
@Mixin(value = net.caffeinemc.mods.sodium.client.render.chunk.vertex.builder.ChunkMeshBufferBuilder.class, remap = false)
public abstract class MixinChunkMeshBufferBuilder {
    @ModifyVariable(
            method = "push([Lnet/caffeinemc/mods/sodium/client/render/chunk/vertex/format/ChunkVertexEncoder$Vertex;I)V",
            at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private int bloodstream$packMatId(int materialBits) {
        int matId = BlockMaterialCache.getCurrent() & 0x1F;
        return (materialBits & 0x07) | (matId << 3);
    }
}
