package io.github.extendedheight.mixins.early;

import net.minecraft.util.LongHashMap;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import net.minecraft.world.chunk.storage.IChunkLoader;
import net.minecraft.world.gen.ChunkProviderServer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import io.github.extendedheight.core.gen.PlayerChunkQueue;

/**
 * Новый чанк, которого ждёт игрок (Forge: {@code loadChunk} с обратным вызовом), в мире с параллельным генератором не
 * генерируется тут же, а ставится в пул: вызов придёт, когда колонка готова ({@link PlayerChunkQueue}). Чанк с диска
 * Forge и так читает асинхронно.
 */
@Mixin(ChunkProviderServer.class)
public abstract class MixinChunkProviderServerPlayerChunks {

    @Shadow
    public LongHashMap loadedChunkHashMap;
    @Shadow
    public IChunkLoader currentChunkLoader;
    @Shadow
    public WorldServer worldObj;

    @Inject(
        method = "loadChunk(IILjava/lang/Runnable;)Lnet/minecraft/world/chunk/Chunk;",
        at = @At("HEAD"),
        cancellable = true,
        remap = false,
        require = 1,
        allow = 1)
    private void eh$deferNewPlayerChunk(int x, int z, Runnable callback, CallbackInfoReturnable<Chunk> cir) {
        if (callback == null || loadedChunkHashMap.containsItem(ChunkCoordIntPair.chunkXZ2Int(x, z))) {
            return;
        }
        if (currentChunkLoader instanceof AnvilChunkLoader && ((AnvilChunkLoader) currentChunkLoader).chunkExists(worldObj, x, z)) {
            return;
        }
        if (PlayerChunkQueue.defer((ChunkProviderServer) (Object) this, x, z, callback)) {
            cir.setReturnValue(null);
        }
    }
}
