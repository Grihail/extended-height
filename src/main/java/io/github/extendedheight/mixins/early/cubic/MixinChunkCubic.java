package io.github.extendedheight.mixins.early.cubic;

import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import io.github.extendedheight.core.ICubicChunk;
import io.github.extendedheight.core.cubic.CubicHooks;

/** Колонка кубического мира: выгрузка кубов вместе с колонкой; ванильные populate и пересвет столбца не зовутся */
@Mixin(Chunk.class)
public abstract class MixinChunkCubic {

    /** Чужой populate окна идёт из тика кубов (C3), а не из колонки */
    @Inject(method = "populateChunk", at = @At("HEAD"), cancellable = true, require = 0, allow = 1)
    private void eh$noPopulate(IChunkProvider a, IChunkProvider b, int x, int z, CallbackInfo ci) {
        if (((ICubicChunk) this).eh$cubic() != null) {
            ci.cancel();
        }
    }

    /** Пересвет неба по столбцу колонки: в кубическом мире его делает CubicLight по кубам (C4) */
    @Inject(method = "propagateSkylightOcclusion", at = @At("HEAD"), cancellable = true, require = 0, allow = 1)
    private void eh$noSkylightOcclusion(int x, int z, CallbackInfo ci) {
        if (((ICubicChunk) this).eh$cubic() != null) {
            ci.cancel();
        }
    }

    /** C4: небо — по верху столбика кубического мира (индекс и подсказка), а не по окну heightMap 0…256 */
    @Inject(method = "canBlockSeeTheSky", at = @At("HEAD"), cancellable = true, require = 0, allow = 1)
    private void eh$canSeeSky(int x, int y, int z, CallbackInfoReturnable<Boolean> cir) {
        Object cubic = ((ICubicChunk) this).eh$cubic();
        if (cubic != null) {
            cir.setReturnValue(CubicHooks.canSeeSky(cubic, x, y, z));
        }
    }

    /** C4: свет клетки куба без хранилища — небо по верху столбика (ваниль считает такую клетку небом) */
    @Inject(method = "getBlockLightValue", at = @At("HEAD"), cancellable = true, require = 0, allow = 1)
    private void eh$blockLightValue(int x, int y, int z, int subtracted, CallbackInfoReturnable<Integer> cir) {
        Object cubic = ((ICubicChunk) this).eh$cubic();
        if (cubic != null) {
            int v = CubicHooks.blockLightValue(cubic, x, y, z, subtracted);
            if (v >= 0) {
                cir.setReturnValue(v);
            }
        }
    }

    /** C5, клиент: высота осадков по верху неба колонки и загруженному кубу (окно 0…255 пустило бы дождь в пещеры) */
    @Inject(method = "getPrecipitationHeight", at = @At("HEAD"), cancellable = true, require = 0, allow = 1)
    private void eh$precipitation(int x, int z, CallbackInfoReturnable<Integer> cir) {
        Object cubic = ((ICubicChunk) this).eh$cubic();
        if (cubic != null) {
            int v = CubicHooks.precipitationHeight(cubic, x, z);
            if (v != Integer.MIN_VALUE) {
                cir.setReturnValue(v);
            }
        }
    }

    /** Чужой populate: поверхность вне 0…255 — 0, как пустая колонка (иначе стройка в камне) */
    @Inject(method = "getHeightValue", at = @At("RETURN"), cancellable = true, require = 0, allow = 1)
    private void eh$windowHeight(int x, int z, CallbackInfoReturnable<Integer> cir) {
        Object cubic = ((ICubicChunk) this).eh$cubic();
        if (cubic != null) {
            int v = cir.getReturnValueI();
            int w = CubicHooks.windowHeight(cubic, x, z, v);
            if (w != v) {
                cir.setReturnValue(w);
            }
        }
    }

    /** Перед ванильной выгрузкой колонки: кубы записываются, их сущности и тайлы снимаются с мира */
    @Inject(method = "onChunkUnload", at = @At("HEAD"), require = 0, allow = 1)
    private void eh$unloadCubes(CallbackInfo ci) {
        Object cubic = ((ICubicChunk) this).eh$cubic();
        if (cubic != null) {
            CubicHooks.unloadColumn(cubic);
        }
    }
}
