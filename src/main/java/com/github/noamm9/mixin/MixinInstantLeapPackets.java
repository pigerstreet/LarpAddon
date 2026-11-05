package com.github.noamm9.mixin;

import com.github.noamm9.features.impl.dungeon.InstantLeap;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Leap Menu's Instant Open: the real menu opening and its heads arriving, so a held pick is clicked at once ({@link InstantLeap}). */
@Mixin(ClientPacketListener.class)
public class MixinInstantLeapPackets {
    @Inject(method = "handleOpenScreen", at = @At("RETURN"), require = 0)
    private void la$opened(ClientboundOpenScreenPacket packet, CallbackInfo ci) {
        try { InstantLeap.onOpened(); } catch (Throwable ignored) { }
    }

    @Inject(method = "handleContainerContent", at = @At("RETURN"), require = 0)
    private void la$contents(ClientboundContainerSetContentPacket packet, CallbackInfo ci) {
        try { InstantLeap.onContents(); } catch (Throwable ignored) { }
    }

    @Inject(method = "handleContainerSetSlot", at = @At("RETURN"), require = 0)
    private void la$slot(ClientboundContainerSetSlotPacket packet, CallbackInfo ci) {
        try { InstantLeap.onContents(); } catch (Throwable ignored) { }
    }
}
