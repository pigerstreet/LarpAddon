package com.github.noamm9.mixin;

import com.github.noamm9.interfaces.ITranslucentEntity;
import com.github.noamm9.utils.render.TranslucentEntity;
import com.github.noamm9.utils.render.world.NoammRenderTypes;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.feature.CustomFeatureRenderer;
import net.minecraft.client.renderer.feature.phase.SimpleFeatureRenderPhase;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.util.ARGB;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 26.2 has no OIT pipelines, so blended custom geometry lands in the translucent phase and
 * see-through blocks (glass, leaves, ...) draw over it. Route our render types into later phases.
 */
@Mixin(SubmitNodeCollection.class)
public class MixinSubmitNodeCollection {
    @Shadow @Final public SimpleFeatureRenderPhase afterTerrain;
    @Shadow @Final public SimpleFeatureRenderPhase alwaysOnTop;

    @Inject(method = "submitCustomGeometry", at = @At("HEAD"), cancellable = true)
    private void routeNoammRenderTypes(PoseStack poseStack, RenderType renderType, SubmitNodeCollector.CustomGeometryRenderer customGeometryRenderer, CallbackInfo ci) {
        SimpleFeatureRenderPhase phase;
        if (NoammRenderTypes.alwaysOnTopTypes.contains(renderType)) phase = alwaysOnTop;
        else if (NoammRenderTypes.afterTerrainTypes.contains(renderType)) phase = afterTerrain;
        else return;

        phase.submit(new CustomFeatureRenderer.Submit(poseStack.last().copy(), renderType, customGeometryRenderer));
        ci.cancel();
    }

    // PlayerOpacity (upstream 809592e9): fade models and items drawn for a translucent entity
    @Inject(method = "submitModel", at = @At("HEAD"), cancellable = true)
    private void hideTranslucentGlint(CallbackInfo ci, @Local(argsOnly = true) RenderType renderType) {
        if (TranslucentEntity.isActive() && TranslucentEntity.isGlint(renderType)) ci.cancel();
    }

    @ModifyVariable(method = "submitModel", at = @At("HEAD"), argsOnly = true)
    private RenderType translucentModelRenderType(RenderType renderType) {
        if (! TranslucentEntity.isActive()) return renderType;
        return TranslucentEntity.translucent(renderType);
    }

    @ModifyVariable(method = "submitModel", at = @At("HEAD"), argsOnly = true, ordinal = 2)
    private int translucentModelColor(int tintedColor) {
        if (! TranslucentEntity.isActive()) return tintedColor;
        return ARGB.multiplyAlpha(tintedColor, TranslucentEntity.opacity);
    }

    @ModifyExpressionValue(method = "submitItem", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack$Pose;copy()Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"))
    private PoseStack.Pose tagTranslucentItem(PoseStack.Pose pose) {
        if (TranslucentEntity.isActive()) ((ITranslucentEntity) (Object) pose).noammaddons$setOpacity(TranslucentEntity.opacity);
        return pose;
    }
}
