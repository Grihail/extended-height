package io.github.extendedheight.mixins.early.profile;

import net.minecraft.block.Block;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import io.github.extendedheight.core.GenProfiler;
import io.github.extendedheight.core.GenProfiler.Stage;

/** Профайлер: setBlock и пошаговый свет мира */
@Mixin(value = World.class, priority = 2000)
public abstract class MixinProfileWorld {

    @Inject(method = "setBlock(IIILnet/minecraft/block/Block;II)Z", at = @At("HEAD"), require = 0)
    private void eh$profSetHead(int x, int y, int z, Block block, int meta, int flags,
        CallbackInfoReturnable<Boolean> cir) {
        GenProfiler.enter(Stage.SET_BLOCK);
    }

    @Inject(method = "setBlock(IIILnet/minecraft/block/Block;II)Z", at = @At("RETURN"), require = 0)
    private void eh$profSetReturn(int x, int y, int z, Block block, int meta, int flags,
        CallbackInfoReturnable<Boolean> cir) {
        GenProfiler.exit(Stage.SET_BLOCK);
    }

    @Inject(method = "updateLightByType", at = @At("HEAD"), require = 0)
    private void eh$profLightHead(EnumSkyBlock type, int x, int y, int z, CallbackInfoReturnable<Boolean> cir) {
        GenProfiler.enter(Stage.LIGHT_BFS);
    }

    @Inject(method = "updateLightByType", at = @At("RETURN"), require = 0)
    private void eh$profLightReturn(EnumSkyBlock type, int x, int y, int z, CallbackInfoReturnable<Boolean> cir) {
        GenProfiler.exit(Stage.LIGHT_BFS);
    }
}
