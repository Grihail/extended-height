package io.github.extendedheight.mixins.early.cubic;

import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.sugar.Local;

import io.github.extendedheight.core.ICubicChunk;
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
        require = 0,
        allow = 1)
    private boolean eh$blockCubeExists(World self, int cx, int cz, @Local(argsOnly = true, ordinal = 1) int y) {
        Object cubic = ((ICubicWorld) self).eh$cubic();
        return cubic == null ? chunkExists(cx, cz) : CubicHooks.isCubeLoaded(cubic, cx, y >> 4, cz);
    }

    /** checkChunksExist: загружены ли все кубы колонки в диапазоне y */
    @Redirect(
        method = "checkChunksExist",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;chunkExists(II)Z"),
        require = 0,
        allow = 1)
    private boolean eh$columnCubesExist(World self, int cx, int cz, @Local(argsOnly = true, ordinal = 1) int minY,
        @Local(argsOnly = true, ordinal = 4) int maxY) {
        Object cubic = ((ICubicWorld) self).eh$cubic();
        return cubic == null ? chunkExists(cx, cz) : CubicHooks.cubesLoaded(cubic, cx, cz, minY, maxY);
    }

    /** C4: ванильный пересвет клетки на сервере не работает — проверка по правилу; клиент (C5) — ванильный путь */
    @Inject(method = "updateLightByType", at = @At("HEAD"), cancellable = true, require = 0, allow = 1)
    private void eh$cubeLight(EnumSkyBlock type, int x, int y, int z, CallbackInfoReturnable<Boolean> cir) {
        Object cubic = ((ICubicWorld) this).eh$cubic();
        if (cubic != null && CubicHooks.checkLight(cubic, type, x, y, z)) {
            cir.setReturnValue(true);
        }
    }

    /** C5: столкновения — ваниль смотрит блок на y = 64; в кубическом мире достаточно колонки */
    @Redirect(
        method = { "getCollidingBoundingBoxes", "func_147461_a" },
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;blockExists(III)Z"),
        require = 0,
        allow = 2)
    private boolean eh$collisionColumn(World self, int x, int y, int z) {
        Object cubic = ((ICubicWorld) self).eh$cubic();
        return cubic == null ? self.blockExists(x, y, z) : CubicHooks.columnLoaded(cubic, x, z);
    }

    /** C5: блок для столкновений на сервере — без подгрузки с диска (незагруженное — воздух) */
    @Redirect(
        method = { "getCollidingBoundingBoxes", "func_147461_a" },
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;getBlock(III)Lnet/minecraft/block/Block;"),
        require = 0,
        allow = 2)
    private Block eh$collisionBlock(World self, int x, int y, int z) {
        Object cubic = ((ICubicWorld) self).eh$cubic();
        return cubic == null ? self.getBlock(x, y, z) : CubicHooks.collisionBlock(cubic, self, x, y, z);
    }

    /** C5: поверхность для спавна игрока на сервере — по верху неба колонки (окно 0…255 дало бы y = -1) */
    @Inject(method = "getTopSolidOrLiquidBlock", at = @At("HEAD"), cancellable = true, require = 0, allow = 1)
    private void eh$topSolid(int x, int z, CallbackInfoReturnable<Integer> cir) {
        Object cubic = ((ICubicWorld) this).eh$cubic();
        if (cubic != null) {
            int y = CubicHooks.topSolid(cubic, x, z);
            if (y != Integer.MIN_VALUE) {
                cir.setReturnValue(y);
            }
        }
    }

    /** C6: изменение блока уходит игрокам и в колонке без чужого populate окна (куб решает сам, кому слать) */
    @Redirect(
        method = "markAndNotifyBlock",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/chunk/Chunk;func_150802_k()Z", remap = true),
        remap = false,
        require = 0,
        allow = 1)
    private boolean eh$cubeSendable(Chunk chunk) {
        return ((ICubicChunk) chunk).eh$cubic() != null || chunk.func_150802_k();
    }

    /** C6: то же для смены meta */
    @Redirect(
        method = "setBlockMetadataWithNotify",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/chunk/Chunk;func_150802_k()Z"),
        require = 0,
        allow = 1)
    private boolean eh$cubeSendableMeta(Chunk chunk) {
        return ((ICubicChunk) chunk).eh$cubic() != null || chunk.func_150802_k();
    }

    /** C6: соседу в незагруженном кубе обновление не шлётся — его не тянем с диска (как воздух) */
    @Redirect(
        method = "notifyBlockOfNeighborChange",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;getBlock(III)Lnet/minecraft/block/Block;"),
        require = 0,
        allow = 1)
    private Block eh$neighborNoLoad(World self, int x, int y, int z) {
        Object cubic = ((ICubicWorld) self).eh$cubic();
        return cubic == null ? self.getBlock(x, y, z) : CubicHooks.collisionBlock(cubic, self, x, y, z);
    }

    /** C6: биом точки — ваниль спрашивает блок на y = 0 («колонка загружена?»); в кубическом мире — колонку */
    @Redirect(
        method = "getBiomeGenForCoordsBody",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;blockExists(III)Z"),
        require = 0,
        allow = 1)
    private boolean eh$biomeColumn(World self, int x, int y, int z) {
        Object cubic = ((ICubicWorld) self).eh$cubic();
        return cubic == null ? self.blockExists(x, y, z) : CubicHooks.columnLoaded(cubic, x, z);
    }

    /** C6: сущность встаёт в список куба, только если куб готов; иначе ждёт (без синхронной генерации) */
    @Redirect(
        method = "updateEntityWithOptionalForce",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;chunkExists(II)Z", ordinal = 1),
        require = 0,
        allow = 1)
    private boolean eh$entityCubeReady(World self, int cx, int cz, @Local(argsOnly = true) Entity entity) {
        Object cubic = ((ICubicWorld) self).eh$cubic();
        return cubic == null ? chunkExists(cx, cz) : CubicHooks.entityCubeReady(cubic, entity, false);
    }

    /** C6: спавн (не принудительный) — только в загруженный или записанный куб */
    @Redirect(
        method = "spawnEntityInWorld",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;chunkExists(II)Z"),
        require = 0,
        allow = 1)
    private boolean eh$spawnCubeReady(World self, int cx, int cz, @Local(argsOnly = true) Entity entity) {
        Object cubic = ((ICubicWorld) self).eh$cubic();
        return cubic == null ? chunkExists(cx, cz) : CubicHooks.entityCubeReady(cubic, entity, true);
    }

    /** Ваниль проверяет чанки ±32 на y = 0; в кубическом мире — кубы ±1 вокруг сущности */
    @Redirect(
        method = "updateEntityWithOptionalForce",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;checkChunksExist(IIIIII)Z"),
        require = 0,
        allow = 1)
    private boolean eh$entityCubesExist(World self, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
        @Local(argsOnly = true) Entity entity) {
        Object cubic = ((ICubicWorld) self).eh$cubic();
        return cubic == null ? checkChunksExist(minX, minY, minZ, maxX, maxY, maxZ)
            : CubicHooks.canUpdateEntity(cubic, entity);
    }
}
