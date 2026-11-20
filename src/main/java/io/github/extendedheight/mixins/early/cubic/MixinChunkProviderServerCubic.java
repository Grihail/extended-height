package io.github.extendedheight.mixins.early.cubic;

import java.io.IOException;

import net.minecraft.world.MinecraftException;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import net.minecraft.world.chunk.storage.IChunkLoader;
import net.minecraft.world.gen.ChunkProviderServer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.cubic.CubicHooks;

/** Кубический мир: колонки читаются и пишутся через eh-cubic/ вместо region/; тик загрузки и выгрузки кубов */
@Mixin(ChunkProviderServer.class)
public abstract class MixinChunkProviderServerCubic {

    @Shadow
    public WorldServer worldObj;

    /** Чтение колонки: запись eh-cubic/columns или null (тогда колонка создаётся генератором) */
    @Redirect(
        method = "safeLoadChunk",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/chunk/storage/IChunkLoader;loadChunk(Lnet/minecraft/world/World;II)Lnet/minecraft/world/chunk/Chunk;"),
        require = 0,
        allow = 1)
    private Chunk eh$loadColumn(IChunkLoader loader, World world, int x, int z) throws IOException {
        Object cubic = ((ICubicWorld) worldObj).eh$cubic();
        return cubic == null ? loader.loadChunk(world, x, z) : CubicHooks.loadColumn(cubic, x, z);
    }

    /** Запись колонки и её изменённых кубов */
    @Redirect(
        method = "safeSaveChunk",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/chunk/storage/IChunkLoader;saveChunk(Lnet/minecraft/world/World;Lnet/minecraft/world/chunk/Chunk;)V"),
        require = 0,
        allow = 1)
    private void eh$saveColumn(IChunkLoader loader, World world, Chunk chunk) throws MinecraftException, IOException {
        Object cubic = ((ICubicWorld) worldObj).eh$cubic();
        if (cubic == null) {
            loader.saveChunk(world, chunk);
        } else {
            CubicHooks.saveColumn(cubic, chunk);
        }
    }

    /** Ванильные «доп. данные» чанка в кубическом мире не пишутся: всё в записи колонки */
    @Redirect(
        method = "safeSaveExtraChunkData",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/chunk/storage/IChunkLoader;saveExtraChunkData(Lnet/minecraft/world/World;Lnet/minecraft/world/chunk/Chunk;)V"),
        require = 0,
        allow = 1)
    private void eh$saveExtra(IChunkLoader loader, World world, Chunk chunk) {
        if (((ICubicWorld) worldObj).eh$cubic() == null) {
            loader.saveExtraChunkData(world, chunk);
        }
    }

    /** Проверка Anvil создала бы region/*.mca: в кубическом мире асинхронной загрузки Forge нет */
    @Redirect(
        method = "loadChunk(IILjava/lang/Runnable;)Lnet/minecraft/world/chunk/Chunk;",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/chunk/storage/AnvilChunkLoader;chunkExists(Lnet/minecraft/world/World;II)Z",
            remap = false),
        remap = false,
        require = 0,
        allow = 1)
    private boolean eh$noAnvilCheck(AnvilChunkLoader loader, World world, int x, int z) {
        return ((ICubicWorld) worldObj).eh$cubic() == null && loader.chunkExists(world, x, z);
    }

    /** Populate окна кубического мира: исключение генератора мира — в лог и счётчик, а не краш */
    @WrapOperation(
        method = "populate",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/chunk/IChunkProvider;populate(Lnet/minecraft/world/chunk/IChunkProvider;II)V"),
        require = 0,
        allow = 1)
    private void eh$safeGenPopulate(IChunkProvider gen, IChunkProvider provider, int x, int z, Operation<Void> op) {
        Object cubic = ((ICubicWorld) worldObj).eh$cubic();
        if (cubic == null || !CubicHooks.populatingWindow(cubic)) {
            op.call(gen, provider, x, z);
            return;
        }
        try {
            op.call(gen, provider, x, z);
        } catch (RuntimeException | LinkageError e) {
            CubicHooks.populateFailed(cubic, gen, e);
        }
    }

    /** Каждый тик: коробка вокруг игроков и выгрузка дальних кубов, затем ванильная выгрузка колонок */
    @Inject(method = "unloadQueuedChunks", at = @At("HEAD"), require = 0, allow = 1)
    private void eh$tickCubes(CallbackInfoReturnable<Boolean> cir) {
        Object cubic = ((ICubicWorld) worldObj).eh$cubic();
        if (cubic != null) {
            CubicHooks.tick(cubic);
        }
    }
}
