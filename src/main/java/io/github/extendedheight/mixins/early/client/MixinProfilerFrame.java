package io.github.extendedheight.mixins.early.client;

import net.minecraft.client.Minecraft;
import net.minecraft.profiler.Profiler;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import io.github.extendedheight.client.RenderStats;

/** Замер кадра по разделам профайлера клиента (только с -Dextendedheight.frameProfile=true) */
@Mixin(Profiler.class)
public abstract class MixinProfilerFrame {

    @Inject(method = "startSection", at = @At("HEAD"), require = 1, allow = 1)
    private void eh$start(String name, CallbackInfo ci) {
        if (RenderStats.FRAME_PROFILE && eh$isClient()) {
            RenderStats.sectionStart(name);
        }
    }

    @Inject(method = "endSection", at = @At("HEAD"), require = 1, allow = 1)
    private void eh$end(CallbackInfo ci) {
        if (RenderStats.FRAME_PROFILE && eh$isClient()) {
            RenderStats.sectionEnd();
        }
    }

    @org.spongepowered.asm.mixin.Unique
    private boolean eh$isClient() {
        Minecraft mc = Minecraft.getMinecraft();
        return mc != null && (Object) this == mc.mcProfiler;
    }
}
