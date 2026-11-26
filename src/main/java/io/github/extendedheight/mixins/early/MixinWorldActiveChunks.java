package io.github.extendedheight.mixins.early;

import java.util.Set;

import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.gen.ChunkProviderServer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.gen.IParallelDecorator;
import io.github.extendedheight.api.gen.IParallelTerrain;
import io.github.extendedheight.core.EhConfig;

/**
 * Тикаются только загруженные чанки (как в 26.3). 1.7.10 строит набор тикаемых чанков радиусом дальности прорисовки, и
 * тик мира ({@code WorldServer.func_147456_g}) тянет каждый через {@code getChunkFromChunkCoords}: незагруженный
 * генерируется тут же, мимо очереди чанков игрока (PlayerChunkQueue), — при обзоре 32 это 65×65 чанков подряд в главном
 * потоке. В мирах с параллельным генератором чанки, которых ещё нет в мире, из набора убираются: они придут через
 * очередь и будут тикаться, когда вставлены.
 */
@Mixin(World.class)
public abstract class MixinWorldActiveChunks {

    @Shadow
    protected Set<ChunkCoordIntPair> activeChunkSet;

    @Inject(method = "setActivePlayerChunksAndCheckLight", at = @At("TAIL"), require = 1, allow = 1)
    private void eh$onlyLoaded(CallbackInfo ci) {
        if (!EhConfig.asyncPlayerChunks || !((Object) this instanceof WorldServer)) {
            return;
        }
        WorldServer world = (WorldServer) (Object) this;
        ChunkProviderServer provider = world.theChunkProviderServer;
        if (provider == null || !(provider.currentChunkProvider instanceof IParallelTerrain)
            || provider.currentChunkProvider instanceof IParallelDecorator || !ExtendedHeight.isExtended(world)) {
            return;
        }
        if (eh$cannotRemove) {
            return;
        }
        // по одному через remove(Object): моды подменяют набор, и его итератор не всегда умеет удалять
        java.util.List<ChunkCoordIntPair> absent = new java.util.ArrayList<>();
        for (ChunkCoordIntPair c : activeChunkSet) {
            if (!provider.chunkExists(c.chunkXPos, c.chunkZPos)) {
                absent.add(c);
            }
        }
        try {
            for (ChunkCoordIntPair c : absent) {
                activeChunkSet.remove(c);
            }
        } catch (UnsupportedOperationException e) {
            eh$cannotRemove = true;
            io.github.extendedheight.ExtendedHeightMod.LOG.warn(
                "The world's ticked chunks ({}) cannot be filtered: chunks not loaded yet are ticked as in vanilla",
                activeChunkSet.getClass().getName());
        }
    }

    @org.spongepowered.asm.mixin.Unique
    private static boolean eh$cannotRemove;
}
