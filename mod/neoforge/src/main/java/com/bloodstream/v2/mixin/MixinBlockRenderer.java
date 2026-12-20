package com.bloodstream.v2.mixin;

import com.bloodstream.v2.BlockMaterialCache;
import com.bloodstream.v2.BloodstreamV2State;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Sets the current 5-bit material id while Sodium emits a block model's quads, so
 * MixinChunkMeshBufferBuilder packs it into Sodium's unused vertex material bits.
 */
@Mixin(value = net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer.class, remap = false)
public abstract class MixinBlockRenderer {
    @Inject(method = "renderModel(Lnet/minecraft/client/resources/model/BakedModel;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;)V", at = @At("HEAD"))
    private void bloodstream$setMat(BakedModel model, BlockState state, BlockPos pos, BlockPos origin, CallbackInfo ci) {
        BlockMaterialCache.setCurrent(BlockMaterialCache.get(state.getBlock()));
    }

    @Inject(method = "renderModel(Lnet/minecraft/client/resources/model/BakedModel;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;)V", at = @At("RETURN"))
    private void bloodstream$clearMat(BakedModel model, BlockState state, BlockPos pos, BlockPos origin, CallbackInfo ci) {
        BlockMaterialCache.reset();
        if (BloodstreamV2State.v2Installed) {
            BlockPos p = pos != null ? pos : origin;
            if (p != null) BloodstreamV2State.markShadowDirtyNear(p.getX(), p.getZ());
        }
    }
}
