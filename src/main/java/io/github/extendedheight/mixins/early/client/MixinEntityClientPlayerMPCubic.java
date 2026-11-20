package io.github.extendedheight.mixins.early.client;

import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.cubic.CubicHooks;

/** C5: пока кубы 3×3×3 вокруг игрока не пришли, он не двигается и не падает; положение серверу уходит */
@Mixin(EntityClientPlayerMP.class)
public abstract class MixinEntityClientPlayerMPCubic {

    @Shadow
    public abstract void sendMotionUpdates();

    @Inject(method = "onUpdate", at = @At("HEAD"), cancellable = true, require = 0, allow = 1)
    private void eh$waitForCubes(CallbackInfo ci) {
        EntityClientPlayerMP self = (EntityClientPlayerMP) (Object) this;
        Object cubic = self.worldObj == null ? null : ((ICubicWorld) self.worldObj).eh$cubic();
        if (cubic != null && !CubicHooks.aroundLoaded(cubic, self.posX, self.posY, self.posZ)) {
            // «Не загружено» — не воздух: без физики, но сервер знает, где игрок (телепорт, стенд)
            sendMotionUpdates();
            ci.cancel();
        }
    }

    /** Ванильная проверка блока на y = 0: в кубическом мире её заменяет проверка выше */
    @Redirect(
        method = "onUpdate",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;blockExists(III)Z"),
        require = 0,
        allow = 1)
    private boolean eh$columnOnly(World world, int x, int y, int z) {
        return ((ICubicWorld) world).eh$cubic() != null || world.blockExists(x, y, z);
    }
}
