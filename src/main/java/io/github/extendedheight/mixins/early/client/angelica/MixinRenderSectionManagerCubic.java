package io.github.extendedheight.mixins.early.client.angelica;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import io.github.extendedheight.core.ICubicSections;

/** Кубический мир: колонка целиком секциями не добавляется (цикл по всему пределу Y), секции дают кубы */
@Mixin(targets = "org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager", remap = false)
public abstract class MixinRenderSectionManagerCubic {

    @Inject(method = "onChunkAdded", at = @At("HEAD"), cancellable = true, require = 0)
    private void eh$cubicChunkAdded(int x, int z, CallbackInfo ci) {
        if (eh$cubic()) {
            ci.cancel();
        }
    }

    @Inject(method = "onChunkRemoved", at = @At("HEAD"), cancellable = true, require = 0)
    private void eh$cubicChunkRemoved(int x, int z, CallbackInfo ci) {
        if (eh$cubic()) {
            ci.cancel();
        }
    }

    private boolean eh$cubic() {
        Object self = this;
        return self instanceof ICubicSections && ((ICubicSections) self).eh$cubicSections();
    }
}
