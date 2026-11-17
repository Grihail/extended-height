package io.github.extendedheight.mixins.early.profile;

import net.minecraft.world.WorldServer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import io.github.extendedheight.core.GenProfiler;
import io.github.extendedheight.core.GenProfiler.Stage;

/** Профайлер: обход активных чанков сервера и случайные тики блоков в нём */
@Mixin(value = WorldServer.class, priority = 2000)
public abstract class MixinProfileWorldServer {

    private static final String UPDATE_TICK = "Lnet/minecraft/block/Block;updateTick(Lnet/minecraft/world/World;IIILjava/util/Random;)V";

    @Inject(method = "func_147456_g", at = @At("HEAD"), require = 0)
    private void eh$profTicksHead(CallbackInfo ci) {
        GenProfiler.enter(Stage.CHUNK_TICKS);
    }

    @Inject(method = "func_147456_g", at = @At("RETURN"), require = 0)
    private void eh$profTicksReturn(CallbackInfo ci) {
        GenProfiler.exit(Stage.CHUNK_TICKS);
    }

    @Inject(method = "func_147456_g", at = @At(value = "INVOKE", target = UPDATE_TICK), require = 0)
    private void eh$profRandomHead(CallbackInfo ci) {
        GenProfiler.enter(Stage.RANDOM_TICK);
    }

    @Inject(
        method = "func_147456_g",
        at = @At(value = "INVOKE", target = UPDATE_TICK, shift = At.Shift.AFTER),
        require = 0)
    private void eh$profRandomReturn(CallbackInfo ci) {
        GenProfiler.exit(Stage.RANDOM_TICK);
    }
}
