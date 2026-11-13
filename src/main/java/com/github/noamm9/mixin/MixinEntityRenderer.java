package com.github.noamm9.mixin;

import com.github.noamm9.features.impl.visual.PlayerOpacity;
import com.github.noamm9.interfaces.ITranslucentEntity;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// fork: upstream re-adds this mixin with more hooks than the fork takes: the DepthTestGlow tag is held (needs the
// game), and the fork draws nametags through MixinAvatarRenderer since b94fb5a4.
@Mixin(EntityRenderer.class)
public abstract class MixinEntityRenderer {
    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void setTranslucentOpacity(Entity entity, EntityRenderState state, float partialTicks, CallbackInfo ci) {
        ((ITranslucentEntity) state).noammaddons$setOpacity(PlayerOpacity.getOpacity(entity));
    }

    //#if CHEAT
    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void moveToZeroPingPosition(Entity entity, EntityRenderState state, float partialTicks, CallbackInfo ci) {
        com.github.noamm9.features.impl.misc.ZeroPingCamera.renderStateHook(entity, state);
    }
    //#endif
}
