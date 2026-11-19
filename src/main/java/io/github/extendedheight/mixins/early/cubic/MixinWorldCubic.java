package io.github.extendedheight.mixins.early.cubic;

import net.minecraft.entity.Entity;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.sugar.Local;

import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.cubic.CubicHooks;

/** Кубический мир: «есть ли блок/чанки» — по загруженным кубам; обновление сущности — по кубам вокруг неё */
@Mixin(World.class)
public abstract class MixinWorldCubic {

    @Shadow
    protected abstract boolean chunkExists(int cx, int cz);

    @Shadow
    public abstract boolean checkChunksExist(int minX, int minY, int minZ, int maxX, int maxY, int maxZ);

    /** blockExists: загружен ли куб точки */
    @Redirect(
        method = "blockExists",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;chunkExists(II)Z"),
        require = 1,
        allow = 1)
    private boolean eh$blockCubeExists(World self, int cx, int cz, @Local(argsOnly = true, ordinal = 1) int y) {
        Object cubic = ((ICubicWorld) self).eh$cubic();
        return cubic == null ? chunkExists(cx, cz) : CubicHooks.isCubeLoaded(cubic, cx, y >> 4, cz);
    }

    /** checkChunksExist: загружены ли все кубы колонки в диапазоне y */
    @Redirect(
        method = "checkChunksExist",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;chunkExists(II)Z"),
        require = 1,
        allow = 1)
    private boolean eh$columnCubesExist(World self, int cx, int cz, @Local(argsOnly = true, ordinal = 1) int minY,
        @Local(argsOnly = true, ordinal = 4) int maxY) {
        Object cubic = ((ICubicWorld) self).eh$cubic();
        return cubic == null ? chunkExists(cx, cz) : CubicHooks.cubesLoaded(cubic, cx, cz, minY, maxY);
    }

    /** C4: ванильный пересвет клетки в кубическом мире не работает — проверка по правилу, пересвет — кубами */
    @Inject(method = "updateLightByType", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void eh$cubeLight(EnumSkyBlock type, int x, int y, int z, CallbackInfoReturnable<Boolean> cir) {
        Object cubic = ((ICubicWorld) this).eh$cubic();
        if (cubic != null) {
            CubicHooks.checkLight(cubic, type, x, y, z);
            cir.setReturnValue(true);
        }
    }

    /** Ваниль проверяет чанки ±32 на y = 0; в кубическом мире — кубы ±1 вокруг сущности */
    @Redirect(
        method = "updateEntityWithOptionalForce",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;checkChunksExist(IIIIII)Z"),
        require = 1,
        allow = 1)
    private boolean eh$entityCubesExist(World self, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
        @Local(argsOnly = true) Entity entity) {
        Object cubic = ((ICubicWorld) self).eh$cubic();
        return cubic == null ? checkChunksExist(minX, minY, minZ, maxX, maxY, maxZ)
            : CubicHooks.canUpdateEntity(cubic, entity);
    }
}
