package io.github.extendedheight.mixins.early.guard;

import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import io.github.extendedheight.core.gen.TerrainPool;

/** G5, сторож потоков (только с маркером): рабочий поток рельефа не должен трогать World */
@Mixin(World.class)
public abstract class MixinWorldThreadGuard {

    private static void eh$guard(String what) {
        if (TerrainPool.isWorkerThread()) {
            throw new IllegalStateException(
                "World." + what + " called from a terrain worker thread: IParallelTerrain must not use the World");
        }
    }

    @Inject(method = "getBlock", at = @At("HEAD"), require = 1)
    private void eh$guardGetBlock(int x, int y, int z, CallbackInfoReturnable<?> cir) {
        eh$guard("getBlock");
    }

    @Inject(method = "setBlock(IIILnet/minecraft/block/Block;II)Z", at = @At("HEAD"), require = 1)
    private void eh$guardSetBlock(int x, int y, int z, net.minecraft.block.Block block, int meta, int flags,
        CallbackInfoReturnable<Boolean> cir) {
        eh$guard("setBlock");
    }

    @Inject(method = "getChunkFromChunkCoords", at = @At("HEAD"), require = 1)
    private void eh$guardGetChunk(int x, int z, CallbackInfoReturnable<?> cir) {
        eh$guard("getChunkFromChunkCoords");
    }

    @Inject(method = "getBlockMetadata", at = @At("HEAD"), require = 1)
    private void eh$guardGetMeta(int x, int y, int z, CallbackInfoReturnable<Integer> cir) {
        eh$guard("getBlockMetadata");
    }
}
