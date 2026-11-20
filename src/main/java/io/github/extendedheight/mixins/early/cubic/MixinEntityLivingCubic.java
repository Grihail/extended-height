package io.github.extendedheight.mixins.early.cubic;

import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.MathHelper;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.cubic.CubicHooks;

/** C6: ваниль на клиенте спрашивает блок на y = 0 («чанк загружен?») — в кубическом мире куб самой сущности */
@Mixin(EntityLivingBase.class)
public abstract class MixinEntityLivingCubic {

    /** Стенд: прежнее поведение C5 (-Dextendedheight.c5Gravity=true) — для замера «было» */
    @Unique
    private static final boolean EH_OLD = Boolean.getBoolean("extendedheight.c5Gravity");

    /** Иначе вдали от y = 0 гравитация заменялась падением 0,1 блока за тик и прыжок гас */
    @Redirect(
        method = "moveEntityWithHeading",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;blockExists(III)Z"),
        require = 0,
        allow = 1)
    private boolean eh$ownCubeLoaded(World world, int x, int y, int z) {
        Object cubic = ((ICubicWorld) world).eh$cubic();
        if (cubic == null || EH_OLD) {
            return world.blockExists(x, y, z);
        }
        EntityLivingBase self = (EntityLivingBase) (Object) this;
        return CubicHooks.isCubeLoaded(
            cubic,
            MathHelper.floor_double(self.posX) >> 4,
            MathHelper.floor_double(self.posY) >> 4,
            MathHelper.floor_double(self.posZ) >> 4);
    }
}
