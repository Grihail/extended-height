package io.github.extendedheight.mixins.early.cubic;

import net.minecraft.world.WorldServer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.cubic.CubicHooks;

/** Кубический мир: погода, случайные тики и спавн без подгрузки кубов; закрытие файлов кубов */
@Mixin(WorldServer.class)
public abstract class MixinWorldServerCubic {

    private static final String SPAWN = "Lnet/minecraft/world/SpawnerAnimals;findChunksForSpawning(Lnet/minecraft/world/WorldServer;ZZZ)I";

    @Inject(method = "func_147456_g", at = @At("HEAD"), require = 1, allow = 1)
    private void eh$weatherNoLoadBegin(CallbackInfo ci) {
        if (((ICubicWorld) this).eh$cubic() != null) {
            CubicHooks.beginNoLoad();
        }
    }

    @Inject(method = "func_147456_g", at = @At("RETURN"), require = 1)
    private void eh$weatherNoLoadEnd(CallbackInfo ci) {
        if (((ICubicWorld) this).eh$cubic() != null) {
            CubicHooks.endNoLoad();
        }
    }

    @Inject(method = "tick", at = @At(value = "INVOKE", target = SPAWN), require = 1, allow = 1)
    private void eh$spawnNoLoadBegin(CallbackInfo ci) {
        if (((ICubicWorld) this).eh$cubic() != null) {
            CubicHooks.beginNoLoad();
        }
    }

    @Inject(method = "tick", at = @At(value = "INVOKE", target = SPAWN, shift = At.Shift.AFTER), require = 1, allow = 1)
    private void eh$spawnNoLoadEnd(CallbackInfo ci) {
        if (((ICubicWorld) this).eh$cubic() != null) {
            CubicHooks.endNoLoad();
        }
    }

    /** Сохранение мира закончено (остановка или выгрузка измерения): очередь записи и файлы кубов закрываются */
    @Inject(method = "flush", at = @At("HEAD"), require = 1, allow = 1)
    private void eh$closeCubes(CallbackInfo ci) {
        Object cubic = ((ICubicWorld) this).eh$cubic();
        if (cubic != null) {
            CubicHooks.close(cubic);
        }
    }
}
