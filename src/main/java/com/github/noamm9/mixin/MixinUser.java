package com.github.noamm9.mixin;

import com.github.noamm9.features.impl.general.Nick;
import net.minecraft.client.User;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(User.class)
public class MixinUser {
    // fork: the Nick setting stands in for the account name while a world is loaded
    @Inject(method = "getName", at = @At("RETURN"), cancellable = true)
    private void la$nick(CallbackInfoReturnable<String> cir) {
        String nick = Nick.override(cir.getReturnValue());
        if (nick != null) cir.setReturnValue(nick);
    }
}
