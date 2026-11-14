package com.github.noamm9.mixin;

import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Upstream's copy also has an `invokeCreate` invoker for its depth-test glow feature, which this fork does not carry.
@Mixin(RenderType.class)
public interface IRenderType {
    @Accessor("state")
    RenderSetup getState();
}
