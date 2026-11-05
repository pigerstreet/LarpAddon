package com.github.noamm9.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.font.FontManager;
import net.minecraft.client.multiplayer.ProfileKeyPairManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Minecraft.class)
public interface IMinecraft {
    // used to bypass mods like no chat reports from
    // hooking the getter and returning EMPTY_KEY_MANAGER
    @Accessor("profileKeyPairManager")
    ProfileKeyPairManager getKeyPair();

    @Accessor("fontManager")
    FontManager getFontManager();

    // Leap Menu's Instant Open uses the held item at the press instead of the next tick
    @Invoker("startUseItem")
    void la$startUseItem();
}