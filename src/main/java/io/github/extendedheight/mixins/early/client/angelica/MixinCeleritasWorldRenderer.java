package io.github.extendedheight.mixins.early.client.angelica;

import net.minecraft.client.Minecraft;
import net.minecraft.world.World;

import org.embeddedt.embeddium.impl.render.terrain.SimpleWorldRenderer;
import org.embeddedt.embeddium.impl.render.viewport.Viewport;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.gtnewhorizons.angelica.rendering.celeritas.CeleritasWorldRenderer;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.client.angelica.AngelicaCubic;
import io.github.extendedheight.core.YBounds;

/** Место 2: пределы постройки для Celeritas (ваниль 0 и 256); в кубическом мире — предел Y и события кубов */
@Mixin(targets = "com.gtnewhorizons.angelica.rendering.celeritas.CeleritasWorldRenderer", remap = false)
public abstract class MixinCeleritasWorldRenderer {

    @Inject(method = "getMinimumBuildHeight", at = @At("HEAD"), cancellable = true, require = 1)
    private void eh$minimum(CallbackInfoReturnable<Integer> cir) {
        World cubic = eh$cubicWorld();
        if (cubic != null) {
            cir.setReturnValue(YBounds.minY(cubic));
            return;
        }
        HeightRange range = eh$range();
        if (!range.isVanilla()) {
            cir.setReturnValue(range.minY);
        }
    }

    @Inject(method = "getMaximumBuildHeight", at = @At("HEAD"), cancellable = true, require = 1)
    private void eh$maximum(CallbackInfoReturnable<Integer> cir) {
        World cubic = eh$cubicWorld();
        if (cubic != null) {
            cir.setReturnValue(YBounds.maxYExcl(cubic));
            return;
        }
        HeightRange range = eh$range();
        if (!range.isVanilla()) {
            cir.setReturnValue(range.maxYExclusive());
        }
    }

    /** Кубический мир: вместо колонок Angelica — кубы клиента */
    @Inject(method = "processChunkEvents", at = @At("HEAD"), cancellable = true, require = 0)
    private void eh$cubicEvents(CallbackInfo ci) {
        if (AngelicaCubic.processEvents(eh$self())) {
            ci.cancel();
        }
    }

    /** Новый менеджер секций: готовые кубы заново */
    @Inject(method = "initRenderer", at = @At("TAIL"), require = 0)
    private void eh$cubicInit(CallbackInfo ci) {
        AngelicaCubic.addAll(eh$self());
    }

    /** Стенд: дыры в кадре кубического мира */
    @Inject(method = "setupTerrain", at = @At("TAIL"), require = 0)
    private void eh$cubicHoles(Viewport viewport, SimpleWorldRenderer.CameraState cameraState, int frame,
        boolean spectator, boolean immediately, CallbackInfo ci) {
        AngelicaCubic.countHoles(eh$self(), viewport);
    }

    private CeleritasWorldRenderer eh$self() {
        return (CeleritasWorldRenderer) (Object) this;
    }

    /** Мир рендерера, если он кубический */
    private World eh$cubicWorld() {
        World world = eh$self().getWorld();
        return YBounds.isCubic(world) ? world : null;
    }

    private static HeightRange eh$range() {
        World world = Minecraft.getMinecraft().theWorld;
        return world == null ? HeightRange.VANILLA : ExtendedHeight.getRange(world);
    }
}
