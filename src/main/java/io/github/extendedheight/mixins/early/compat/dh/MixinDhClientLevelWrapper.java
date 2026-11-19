package io.github.extendedheight.mixins.early.compat.dh;

import net.minecraft.client.multiplayer.WorldClient;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.core.YBounds;

/** Клиентский уровень Distant Horizons: низ мира minY, высота — число блоков диапазона (как в DH для 1.18+) */
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.wrappers.world.ClientLevelWrapper", remap = false)
public abstract class MixinDhClientLevelWrapper {

    @Shadow
    @Final
    private WorldClient level;

    @Inject(method = "getMinHeight", at = @At("HEAD"), cancellable = true, require = 1)
    private void eh$minHeight(CallbackInfoReturnable<Integer> cir) {
        if (YBounds.isCubic(this.level)) {
            // C5: кубический мир для DH пустой
            cir.setReturnValue(0);
            return;
        }
        HeightRange range = ExtendedHeight.getRange(this.level);
        if (!range.isVanilla()) {
            cir.setReturnValue(range.minY);
        }
    }

    @Inject(method = "getMaxHeight", at = @At("HEAD"), cancellable = true, require = 1)
    private void eh$maxHeight(CallbackInfoReturnable<Integer> cir) {
        if (YBounds.isCubic(this.level)) {
            cir.setReturnValue(0);
            return;
        }
        HeightRange range = ExtendedHeight.getRange(this.level);
        if (!range.isVanilla()) {
            cir.setReturnValue(range.sectionCount() * 16);
        }
    }
}
