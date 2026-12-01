package com.github.noamm9.mixin;

import com.github.noamm9.event.EventBus;
import com.github.noamm9.event.impl.CheckEntityRenderEvent;
import com.github.noamm9.features.impl.visual.RenderOptimizer;
import com.github.noamm9.interfaces.ITranslucentEntity;
import com.github.noamm9.utils.render.DepthTestGlow;
import com.github.noamm9.utils.render.TranslucentEntity;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.Entity;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EntityRenderDispatcher.class)
public class MixinEntityRenderDispatcher {
    @Inject(method = "shouldRender", at = @At("RETURN"), cancellable = true)
        //~ if <26.3 ', float partialTicks, CallbackInfoReturnable' -> ', CallbackInfoReturnable'
    private <T extends Entity> void onShouldRender(T entity, Frustum culler, double camX, double camY, double camZ, float partialTicks, CallbackInfoReturnable<Boolean> cir) {
        if (! cir.getReturnValue()) return;
        // fork: allocated an event per rendered entity per frame before finding out nothing was listening.
        // All three CheckEntityRenderEvent listeners belong to features that ship disabled.
        if (! EventBus.hasListeners(CheckEntityRenderEvent.class)) return;
        if (EventBus.post(new CheckEntityRenderEvent(entity))) {
            cir.setReturnValue(false);
        }
    }


    @Inject(method = "shouldRender", at = @At("RETURN"), cancellable = true, order = 999)
        //~ if <26.3 ', float partialTicks, CallbackInfoReturnable' -> ', CallbackInfoReturnable'
    private <T extends Entity> void forceRenderZeroPing(T entity, Frustum culler, double camX, double camY, double camZ, float partialTicks, CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValue()) return;
        if (com.github.noamm9.features.impl.misc.ZeroPingCamera.shouldForceRender(entity)) cir.setReturnValue(true);
    }

    @WrapOperation(method = "submit", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/SubmitNodeCollector;submitFlame(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lorg/joml/Quaternionf;)V"))
    public void redirectDisplayFireAnimation(SubmitNodeCollector instance, PoseStack poseStack, EntityRenderState entityRenderState, Quaternionf quaternionf, Operation<Void> original) {
        if (RenderOptimizer.INSTANCE.enabled && RenderOptimizer.getHideFireOnEntities().getValue()) return;
        original.call(instance, poseStack, entityRenderState, quaternionf);
    }

    @WrapMethod(method = "submit")
    private void beginDepthTestedGlow(EntityRenderState renderState, CameraRenderState camera, double x, double y, double z, PoseStack poseStack, SubmitNodeCollector submitNodeCollector, Operation<Void> original) {
        DepthTestGlow.active = DepthTestGlow.isTagged(renderState.outlineColor);
        // fork: finally so a throw inside the wrapped submit cannot leave the flag on for every later outline lookup
        try {
            original.call(renderState, camera, x, y, z, poseStack, submitNodeCollector);
        } finally {
            DepthTestGlow.active = false;
        }
    }

    // fork: finally so a throw inside the wrapped submit cannot leave every
    // later entity translucent
    @WrapMethod(method = "submit")
    private void beginTranslucentEntity(EntityRenderState renderState, CameraRenderState camera, double x, double y, double z, PoseStack poseStack, SubmitNodeCollector submitNodeCollector, Operation<Void> original) {
        TranslucentEntity.opacity = ((ITranslucentEntity) renderState).noammaddons$getOpacity();
        try {
            original.call(renderState, camera, x, y, z, poseStack, submitNodeCollector);
        } finally {
            TranslucentEntity.opacity = 1f;
        }
    }
}