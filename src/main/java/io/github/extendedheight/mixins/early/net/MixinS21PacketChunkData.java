package io.github.extendedheight.mixins.early.net;

import net.minecraft.network.play.server.S21PacketChunkData;
import net.minecraft.world.chunk.Chunk;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.core.ChunkApi;
import io.github.extendedheight.net.IVanillaChunkPacket;

/** Ванильный S21 для чанка расширенного мира запоминает чанк; замена — в MixinNetworkManager */
// Приоритет выше 1000: func_149269_a переписывает ChunkAPI
@Mixin(value = S21PacketChunkData.class, priority = 1100)
public abstract class MixinS21PacketChunkData implements IVanillaChunkPacket {

    @Unique
    private Chunk eh$chunk;
    @Unique
    private int eh$flags;
    @Unique
    private boolean eh$full;

    @Inject(method = "<init>(Lnet/minecraft/world/chunk/Chunk;ZI)V", at = @At("RETURN"), require = 1, allow = 1)
    private void eh$remember(Chunk chunk, boolean full, int flags, CallbackInfo ci) {
        if (chunk != null && ExtendedHeight.isExtended(chunk.worldObj)) {
            this.eh$chunk = chunk;
            this.eh$flags = flags;
            this.eh$full = full;
        }
    }

    /** Данные всё равно заменит расширенный пакет, а буфер ChunkAPI рассчитан на 16 секций */
    @Inject(
        method = "func_149269_a(Lnet/minecraft/world/chunk/Chunk;ZI)Lnet/minecraft/network/play/server/S21PacketChunkData$Extracted;",
        at = @At("HEAD"),
        cancellable = true,
        require = 1,
        allow = 1)
    private static void eh$skipChunkApi(Chunk chunk, boolean full, int flags,
        CallbackInfoReturnable<S21PacketChunkData.Extracted> cir) {
        if (ChunkApi.active() && ExtendedHeight.isExtended(chunk.worldObj)) {
            if (full) {
                chunk.sendUpdates = true;
            }
            S21PacketChunkData.Extracted empty = new S21PacketChunkData.Extracted();
            empty.field_150282_a = new byte[0];
            cir.setReturnValue(empty);
        }
    }

    @Override
    public Chunk eh$getChunk() {
        return this.eh$chunk;
    }

    @Override
    public int eh$getFlags() {
        return this.eh$flags;
    }

    @Override
    public boolean eh$isFull() {
        return this.eh$full;
    }
}
