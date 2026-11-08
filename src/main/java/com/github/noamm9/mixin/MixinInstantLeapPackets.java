package com.github.noamm9.mixin;

import com.github.noamm9.features.impl.dungeon.InstantLeap;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundContainerClosePacket;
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

    /** A late close for an earlier menu (Hypixel answers a close a moment after it) must not shut the leap menu or its stand-in. */
    @Inject(method = "handleContainerClose", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;clientSideCloseContainer()V"), cancellable = true, require = 0)
    private void la$strayClose(ClientboundContainerClosePacket packet, CallbackInfo ci) {
        try { if (InstantLeap.isStrayClose(packet.getContainerId())) ci.cancel(); } catch (Throwable ignored) { }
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
