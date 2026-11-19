package io.github.extendedheight.mixins.early.cubic;

import net.minecraft.server.management.PlayerManager;
import net.minecraft.world.WorldServer;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.cubic.CubicHooks;

/** C5: изменения блоков кубического мира — по кубам (PlayerCubeMap), а не по колонкам PlayerInstance */
@Mixin(PlayerManager.class)
public abstract class MixinPlayerManagerCubic {

    @Shadow
    @Final
    private WorldServer theWorldServer;

    /** Изменение блока уходит только игрокам, у которых есть его куб */
    @Inject(method = "markBlockForUpdate", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void eh$markCube(int x, int y, int z, CallbackInfo ci) {
        Object cubic = ((ICubicWorld) theWorldServer).eh$cubic();
        if (cubic != null) {
            CubicHooks.markBlock(cubic, x, y, z);
            ci.cancel();
        }
    }

    /** Там же, где ваниль рассылает изменения колонок: накопленные изменения кубов */
    @Inject(method = "updatePlayerInstances", at = @At("HEAD"), require = 1, allow = 1)
    private void eh$flushCubes(CallbackInfo ci) {
        Object cubic = ((ICubicWorld) theWorldServer).eh$cubic();
        if (cubic != null) {
            CubicHooks.flushBlockChanges(cubic);
        }
    }
}
