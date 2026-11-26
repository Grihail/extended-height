package io.github.extendedheight.mixins.early;

import net.minecraft.world.World;
import net.minecraftforge.common.chunkio.ChunkIOExecutor;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import io.github.extendedheight.core.gen.PlayerChunkQueue;

/** Игрок ушёл, не дождавшись чанка: Forge снимает свою загрузку с диска, здесь — и ожидание колонки из пула */
@Mixin(value = ChunkIOExecutor.class, remap = false)
public abstract class MixinChunkIOExecutorDrop {

    @Inject(method = "dropQueuedChunkLoad", at = @At("HEAD"), require = 1, allow = 1)
    private static void eh$dropPlayerChunk(World world, int x, int z, Runnable callback, CallbackInfo ci) {
        PlayerChunkQueue.drop(world, x, z, callback);
    }
}
