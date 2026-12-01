package com.github.noamm9.mixin;

import com.github.noamm9.init.DataDownloader;
import net.minecraft.client.main.Main;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Main.class)
public class MixinMain {
    @Inject(method = "main", at = @At("HEAD"), remap = false)
    private static void onGameLaunch(String[] args, CallbackInfo ci) {
        // fork: daemon, and DataDownloader now guards its own body. A non-daemon thread with an infinite HTTP timeout
        // kept javaw alive after the window closed when the API stalled
        Thread downloader = new Thread(DataDownloader::downloadData, "noammaddons-data-download");
        downloader.setDaemon(true);
        downloader.start();
    }
}