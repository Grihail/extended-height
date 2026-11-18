package io.github.extendedheight.mixins.early.cubic;

import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import io.github.extendedheight.core.ICubicChunk;
import io.github.extendedheight.core.cubic.CubicHooks;

/** Колонка кубического мира: выгрузка кубов вместе с колонкой; ванильные populate и пересвет столбца не зовутся */
@Mixin(Chunk.class)
public abstract class MixinChunkCubic {

    /** Чужой populate окна — этап C3; сейчас колонка его не проходит */
    @Inject(method = "populateChunk", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void eh$noPopulate(IChunkProvider a, IChunkProvider b, int x, int z, CallbackInfo ci) {
        if (((ICubicChunk) this).eh$cubic() != null) {
            ci.cancel();
        }
    }

    /** Пересвет неба по столбцу колонки — этап C4 */
    @Inject(method = "propagateSkylightOcclusion", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void eh$noSkylightOcclusion(int x, int z, CallbackInfo ci) {
        if (((ICubicChunk) this).eh$cubic() != null) {
            ci.cancel();
        }
    }

    /** Перед ванильной выгрузкой колонки: кубы записываются, их сущности и тайлы снимаются с мира */
    @Inject(method = "onChunkUnload", at = @At("HEAD"), require = 1, allow = 1)
    private void eh$unloadCubes(CallbackInfo ci) {
        Object cubic = ((ICubicChunk) this).eh$cubic();
        if (cubic != null) {
            CubicHooks.unloadColumn(cubic);
        }
    }
}
