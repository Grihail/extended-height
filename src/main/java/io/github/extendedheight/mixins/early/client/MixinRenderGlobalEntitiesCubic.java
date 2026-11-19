package io.github.extendedheight.mixins.early.client;

import net.minecraft.client.renderer.RenderGlobal;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.cubic.CubicHooks;

/** C6, клиент: сущность рисуется, если загружена её колонка, а не блок на y = 0 (иначе мобы вдали от 0 невидимы) */
@Mixin(RenderGlobal.class)
public abstract class MixinRenderGlobalEntitiesCubic {

    @Redirect(
        method = "renderEntities",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/WorldClient;blockExists(III)Z"),
        require = 1,
        allow = 1)
    private boolean eh$columnLoaded(net.minecraft.client.multiplayer.WorldClient world, int x, int y, int z) {
        Object cubic = ((ICubicWorld) world).eh$cubic();
        return cubic == null ? world.blockExists(x, y, z) : CubicHooks.columnLoaded(cubic, x, z);
    }
}
