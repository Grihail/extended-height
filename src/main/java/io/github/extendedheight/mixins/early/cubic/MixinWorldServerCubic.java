package io.github.extendedheight.mixins.early.cubic;

import java.util.TreeSet;

import net.minecraft.world.NextTickListEntry;
import net.minecraft.world.SpawnerAnimals;
import net.minecraft.world.WorldServer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.sugar.Local;

import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.SpawnTiming;
import io.github.extendedheight.core.cubic.CubicHooks;

/** Кубический мир: случайные тики, погода и спавн по кубам (C6), индекс тиков по кубам; закрытие файлов кубов */
@Mixin(WorldServer.class)
public abstract class MixinWorldServerCubic {

    private static final String SPAWN = "Lnet/minecraft/world/SpawnerAnimals;findChunksForSpawning(Lnet/minecraft/world/WorldServer;ZZZ)I";

    /** C6: случайные тики и погода — по загруженным кубам около игроков, высота — по индексу поверхности */
    @Inject(method = "func_147456_g", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void eh$cubicBlockTicks(CallbackInfo ci) {
        Object cubic = ((ICubicWorld) this).eh$cubic();
        if (cubic != null) {
            ((WorldActiveInvoker) this).eh$setActiveChunks();
            CubicHooks.tickBlocks(cubic);
            ci.cancel();
        }
    }

    /** C6: спавн мобов — по загруженным кубам около игрока по высоте */
    @Redirect(method = "tick", at = @At(value = "INVOKE", target = SPAWN), require = 1, allow = 1)
    private int eh$cubicSpawn(SpawnerAnimals spawner, WorldServer world, boolean hostile, boolean peaceful,
        boolean animals) {
        Object cubic = ((ICubicWorld) this).eh$cubic();
        long t0 = System.nanoTime();
        int n = cubic == null ? spawner.findChunksForSpawning(world, hostile, peaceful, animals)
            : CubicHooks.spawnMobs(cubic, hostile, peaceful, animals);
        // Время прохода — стенду (ваниль и кубический путь)
        SpawnTiming.add(System.nanoTime() - t0);
        return n;
    }

    /** C6: тик встал в очередь — в индекс по кубам */
    @Redirect(
        method = { "scheduleBlockUpdateWithPriority", "func_147446_b" },
        at = @At(value = "INVOKE", target = "Ljava/util/TreeSet;add(Ljava/lang/Object;)Z", remap = false),
        require = 2,
        allow = 2)
    private boolean eh$tickAdded(TreeSet tree, Object entry) {
        boolean added = tree.add(entry);
        Object cubic = ((ICubicWorld) this).eh$cubic();
        if (added && cubic != null) {
            CubicHooks.tickAdded(cubic, (NextTickListEntry) entry);
        }
        return added;
    }

    /** C6: тик снят с очереди для исполнения — из индекса */
    @Redirect(
        method = "tickUpdates",
        at = @At(value = "INVOKE", target = "Ljava/util/TreeSet;remove(Ljava/lang/Object;)Z", remap = false),
        require = 1,
        allow = 1)
    private boolean eh$tickRemoved(TreeSet tree, Object entry) {
        boolean removed = tree.remove(entry);
        Object cubic = ((ICubicWorld) this).eh$cubic();
        if (removed && cubic != null) {
            CubicHooks.tickRemoved(cubic, (NextTickListEntry) entry);
        }
        return removed;
    }

    /** C6: тик у края загруженного ждёт в очереди, а не тянет соседние кубы с диска */
    @Redirect(
        method = "tickUpdates",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/WorldServer;checkChunksExist(IIIIII)Z"),
        require = 1,
        allow = 1)
    private boolean eh$tickCubesReady(WorldServer self, int x0, int y0, int z0, int x1, int y1, int z1,
        @Local NextTickListEntry entry) {
        Object cubic = ((ICubicWorld) this).eh$cubic();
        return cubic == null ? self.checkChunksExist(x0, y0, z0, x1, y1, z1) : CubicHooks.tickReady(cubic, entry);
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
