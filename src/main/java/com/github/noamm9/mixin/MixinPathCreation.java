package com.github.noamm9.mixin;

import com.github.noamm9.features.impl.misc.Tweaks;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ShovelItem;
import net.minecraft.world.item.context.UseOnContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// fork: upstream's source targets 26.3's BlockTransformer; on 26.2 the path is made in ShovelItem.useOn, right before its sound
@Mixin(ShovelItem.class)
public class MixinPathCreation {
    @Inject(method = "useOn", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;playSound(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/BlockPos;Lnet/minecraft/sounds/SoundEvent;Lnet/minecraft/sounds/SoundSource;FF)V"), cancellable = true)
    private void preventAotvPaths(UseOnContext context, CallbackInfoReturnable<InteractionResult> cir) {
        if (context.getLevel().isClientSide() && Tweaks.shouldPreventAotvPaths(context.getItemInHand())) {
            cir.setReturnValue(InteractionResult.SUCCESS);
        }
    }
}
