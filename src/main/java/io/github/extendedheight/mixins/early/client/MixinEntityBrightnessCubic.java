package io.github.extendedheight.mixins.early.client;

import net.minecraft.entity.Entity;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.cubic.CubicHooks;

/** C6, клиент: яркость сущности при рисовании — колонка, а не блок на y = 0 (иначе мобы вдали от 0 чёрные) */
@Mixin(Entity.class)
public abstract class MixinEntityBrightnessCubic {

    @Redirect(
        method = "getBrightnessForRender",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;blockExists(III)Z"),
        require = 1,
        allow = 1)
    private boolean eh$columnLoaded(World world, int x, int y, int z) {
        Object cubic = ((ICubicWorld) world).eh$cubic();
        return cubic == null ? world.blockExists(x, y, z) : CubicHooks.columnLoaded(cubic, x, z);
    }
}
