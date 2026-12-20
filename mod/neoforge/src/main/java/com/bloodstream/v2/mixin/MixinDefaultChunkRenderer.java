package com.bloodstream.v2.mixin;

import com.bloodstream.v2.BloodstreamV2State;
import net.caffeinemc.mods.sodium.client.model.quad.properties.ModelQuadFacing;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * During the shadow phase, disable per-section face culling so side/back faces cast shadows.
 */
@Mixin(value = net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer.class, remap = false)
public abstract class MixinDefaultChunkRenderer {
    @Inject(method = "getVisibleFaces(IIIIII)I", at = @At("HEAD"), cancellable = true)
    private static void bloodstream$allFacesInShadow(int camX, int camY, int camZ, int originX, int originY, int originZ,
                                                    CallbackInfoReturnable<Integer> cir) {
        if (BloodstreamV2State.isShadowPass()) cir.setReturnValue(ModelQuadFacing.ALL);
    }
}
