package io.github.extendedheight.mixins.early;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.ChunkCache;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Constant.Condition;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.core.ICubeCache;
import io.github.extendedheight.core.ICubicChunk;
import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.YBounds;
import io.github.extendedheight.core.cubic.CubicHooks;

/** ChunkCache (2.15): границы y 0/256/255 — по диапазону мира; кубический сервер — без подгрузки (C6) */
@Mixin(ChunkCache.class)
public abstract class MixinChunkCache implements ICubeCache {

    @Unique
    protected int eh$minY = 0;
    @Unique
    protected int eh$maxY = 255;
    /** C6: кэш сервера кубического мира — весь Y без подгрузки */
    @Unique
    private boolean eh$cubicServer;
    /** C6, клиент кубического мира: хранилища кубов области (x, z, y) и её начало и размеры в кубах */
    @Unique
    private ExtendedBlockStorage[] eh$cubes;
    @Unique
    private int eh$cx0, eh$cy0, eh$cz0, eh$nx, eh$ny, eh$nz;

    @Inject(method = "<init>", at = @At("RETURN"), require = 1, allow = 1)
    private void eh$captureRange(World world, int x1, int y1, int z1, int x2, int y2, int z2, int border,
        CallbackInfo ci) {
        if (world != null) {
            if (YBounds.isCubic(world)) {
                // Кубический мир: весь Y; на сервере (C6) — только загруженные кубы, без подгрузки
                eh$minY = YBounds.minY(world);
                eh$maxY = YBounds.maxYExcl(world) - 1;
                eh$cubicServer = !world.isRemote;
                if (world.isRemote) {
                    eh$collectCubes(
                        world,
                        x1 - border,
                        y1 - border,
                        z1 - border,
                        x2 + border,
                        y2 + border,
                        z2 + border);
                }
                return;
            }
            HeightRange range = ExtendedHeight.getRange(world);
            eh$minY = range.minY;
            eh$maxY = range.maxY;
        }
    }

    /** getBlock: y >= 0 && y < 256; getBlockMetadata: if (y < 0) return 0; — первая проверка нуля */
    @ModifyConstant(
        method = { "getBlock", "getBlockMetadata" },
        constant = @Constant(intValue = 0, ordinal = 0, expandZeroConditions = Condition.LESS_THAN_ZERO),
        require = 2,
        allow = 2)
    private int eh$minY(int zero) {
        return eh$minY;
    }

    @ModifyConstant(
        method = { "getBlock", "getBlockMetadata" },
        constant = @Constant(intValue = 256),
        require = 2,
        allow = 2)
    private int eh$maxYExcl(int value) {
        return eh$maxY + 1;
    }

    /** C6, клиент: хранилища кубов области одним массивом — сборка рендерера без поиска колонки и куба на блок */
    @Unique
    private void eh$collectCubes(World world, int x0, int y0, int z0, int x1, int y1, int z1) {
        Object cubic = ((ICubicWorld) world).eh$cubic();
        eh$cx0 = x0 >> 4;
        eh$cy0 = y0 >> 4;
        eh$cz0 = z0 >> 4;
        eh$nx = (x1 >> 4) - eh$cx0 + 1;
        eh$ny = (y1 >> 4) - eh$cy0 + 1;
        eh$nz = (z1 >> 4) - eh$cz0 + 1;
        if (eh$nx * eh$ny * eh$nz > 64) {
            // Большой кэш (не рендерер): прежний путь
            return;
        }
        ExtendedBlockStorage[] a = new ExtendedBlockStorage[eh$nx * eh$ny * eh$nz];
        for (int x = 0; x < eh$nx; x++) {
            for (int z = 0; z < eh$nz; z++) {
                for (int y = 0; y < eh$ny; y++) {
                    a[(x * eh$nz + z) * eh$ny + y] = CubicHooks
                        .clientStorage(cubic, eh$cx0 + x, eh$cy0 + y, eh$cz0 + z);
                }
            }
        }
        eh$cubes = a;
    }

    @Override
    public ExtendedBlockStorage eh$storageAt(int x, int y, int z) {
        ExtendedBlockStorage[] a = eh$cubes;
        if (a == null) {
            return OUTSIDE;
        }
        int ix = (x >> 4) - eh$cx0, iy = (y >> 4) - eh$cy0, iz = (z >> 4) - eh$cz0;
        if (ix < 0 || iy < 0 || iz < 0 || ix >= eh$nx || iy >= eh$ny || iz >= eh$nz) {
            return OUTSIDE;
        }
        return a[(ix * eh$nz + iz) * eh$ny + iy];
    }

    /** C6: блок кэша сервера кубического мира — без подгрузки; незагруженный куб непроходим */
    @Redirect(
        method = "getBlock",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/chunk/Chunk;getBlock(III)Lnet/minecraft/block/Block;"),
        require = 1,
        allow = 1)
    private Block eh$cacheBlock(Chunk chunk, int x, int y, int z) {
        if (eh$cubes != null) {
            // Клиент: x и z здесь местные, y реальный — куб по колонке кэша
            ExtendedBlockStorage ebs = eh$storageAt((chunk.xPosition << 4) + x, y, (chunk.zPosition << 4) + z);
            if (ebs != OUTSIDE) {
                return ebs == null ? Blocks.air : ebs.getBlockByExtId(x, y & 15, z);
            }
        }
        Object col = eh$cubicServer ? ((ICubicChunk) chunk).eh$cubic() : null;
        return col == null ? chunk.getBlock(x, y, z) : CubicHooks.cacheBlock(col, x, y, z);
    }

    /** C6: meta кэша сервера кубического мира — без подгрузки */
    @Redirect(
        method = "getBlockMetadata",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/chunk/Chunk;getBlockMetadata(III)I"),
        require = 1,
        allow = 1)
    private int eh$cacheMeta(Chunk chunk, int x, int y, int z) {
        if (eh$cubes != null) {
            ExtendedBlockStorage ebs = eh$storageAt((chunk.xPosition << 4) + x, y, (chunk.zPosition << 4) + z);
            if (ebs != OUTSIDE) {
                return ebs == null ? 0 : ebs.getExtBlockMetadata(x, y & 15, z);
            }
        }
        Object col = eh$cubicServer ? ((ICubicChunk) chunk).eh$cubic() : null;
        return col == null ? chunk.getBlockMetadata(x, y, z) : CubicHooks.cacheMeta(col, x, y, z);
    }

    /** C6: тайл кэша сервера кубического мира — только в загруженном кубе */
    @Redirect(
        method = "getTileEntity",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/chunk/Chunk;func_150806_e(III)Lnet/minecraft/tileentity/TileEntity;"),
        require = 1,
        allow = 1)
    private TileEntity eh$cacheTile(Chunk chunk, int x, int y, int z) {
        Object col = eh$cubicServer ? ((ICubicChunk) chunk).eh$cubic() : null;
        return col != null && !CubicHooks.cacheCubeLoaded(col, y) ? null : chunk.func_150806_e(x, y, z);
    }
}
