package io.github.extendedheight.mixins.early.cubic;

import net.minecraft.entity.Entity;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.cubic.CubicHooks;

/** C6: яркость сущности — ваниль спрашивает блок на y = 0; в кубическом мире достаточно колонки */
@Mixin(Entity.class)
public abstract class MixinEntityCubic {

    @Shadow
    public World worldObj;

    /** C7, предел Y сверху: игрок — назад на границу, прочие сущности удаляются (снизу — смерть в пустоте) */
    @Inject(method = "onEntityUpdate", at = @At("HEAD"), require = 0, allow = 1)
    private void eh$yLimit(CallbackInfo ci) {
        World w = worldObj;
        if (w == null || w.isRemote) {
            return;
        }
        Object cubic = ((ICubicWorld) w).eh$cubic();
        if (cubic != null) {
            CubicHooks.enforceTopLimit(cubic, (Entity) (Object) this);
        }
    }

    @Redirect(
        method = "getBrightness",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;blockExists(III)Z"),
        require = 0,
        allow = 1)
    private boolean eh$columnLoaded(World world, int x, int y, int z) {
        Object cubic = ((ICubicWorld) world).eh$cubic();
        return cubic == null ? world.blockExists(x, y, z) : CubicHooks.columnLoaded(cubic, x, z);
    }
}
