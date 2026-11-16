package io.github.extendedheight.mixins.early.profile;

import net.minecraft.block.Block;
import net.minecraft.world.chunk.Chunk;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import io.github.extendedheight.core.GenProfiler;
import io.github.extendedheight.core.GenProfiler.Stage;

/** Профайлер: тик света чанка и пересчёт столбца; отменяемые модом методы мерятся по местам вызова */
@Mixin(value = Chunk.class, priority = 2000)
public abstract class MixinProfileChunk {

    private static final String LIGHT = "Lnet/minecraft/world/chunk/Chunk;func_150809_p()V";
    private static final String RELIGHT = "Lnet/minecraft/world/chunk/Chunk;relightBlock(III)V";

    @Inject(method = "func_150804_b", at = @At("HEAD"), require = 0)
    private void eh$profTickHead(boolean skipRecheck, CallbackInfo ci) {
        GenProfiler.enter(Stage.LIGHT_TICK);
    }

    @Inject(method = "func_150804_b", at = @At("RETURN"), require = 0)
    private void eh$profTickReturn(boolean skipRecheck, CallbackInfo ci) {
        GenProfiler.exit(Stage.LIGHT_TICK);
    }

    @Inject(method = "func_150804_b", at = @At(value = "INVOKE", target = LIGHT), require = 0)
    private void eh$profTickLightBefore(boolean skipRecheck, CallbackInfo ci) {
        GenProfiler.enter(Stage.LIGHT_POPULATE_TICK);
    }

    @Inject(method = "func_150804_b", at = @At(value = "INVOKE", target = LIGHT, shift = At.Shift.AFTER), require = 0)
    private void eh$profTickLightAfter(boolean skipRecheck, CallbackInfo ci) {
        GenProfiler.exit(Stage.LIGHT_POPULATE_TICK);
    }

    @Inject(method = "func_150807_a", at = @At(value = "INVOKE", target = RELIGHT), require = 0)
    private void eh$profRelightBefore(int x, int y, int z, Block block, int meta, CallbackInfoReturnable<Boolean> cir) {
        GenProfiler.enter(Stage.RELIGHT_COLUMN);
    }

    @Inject(method = "func_150807_a", at = @At(value = "INVOKE", target = RELIGHT, shift = At.Shift.AFTER), require = 0)
    private void eh$profRelightAfter(int x, int y, int z, Block block, int meta, CallbackInfoReturnable<Boolean> cir) {
        GenProfiler.exit(Stage.RELIGHT_COLUMN);
    }
}
