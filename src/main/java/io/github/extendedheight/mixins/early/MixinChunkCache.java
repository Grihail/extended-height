package io.github.extendedheight.mixins.early;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.ChunkCache;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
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
import io.github.extendedheight.core.BlockById;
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
                    if (eh$cubes != null) {
                        eh$snapshot(world, x1, y1, z1, x2, y2, z2);
                    }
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
        BlockById.forWorld(world);
        eh$world = world;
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

    /** Снимок области кэша без рамки (рендерер — 19³): блоки, meta и свет плоскими массивами, сразу при создании */
    @Unique
    private int eh$sx0, eh$sy0, eh$sz0, eh$sw, eh$sh, eh$sd;
    @Unique
    private Block[] eh$snapBlocks;
    @Unique
    private byte[] eh$snapMeta;
    @Unique
    private short[] eh$snapLight;

    @Unique
    private void eh$snapshot(World world, int x1, int y1, int z1, int x2, int y2, int z2) {
        int w = x2 - x1 + 1, h = y2 - y1 + 1, d = z2 - z1 + 1;
        if (w <= 0 || h <= 0 || d <= 0 || w * h * d > 8192) {
            return;
        }
        int n = w * h * d;
        Block[] blocks = new Block[n];
        byte[] meta = new byte[n];
        short[] light = new short[n];
        boolean sky = !world.provider.hasNoSky;
        int i = 0;
        for (int y = y1; y <= y2; y++) {
            for (int z = z1; z <= z2; z++) {
                for (int x = x1; x <= x2; x++, i++) {
                    ExtendedBlockStorage ebs = eh$storageAt(x, y, z);
                    if (ebs == null || ebs == OUTSIDE) {
                        blocks[i] = Blocks.air;
                        continue;
                    }
                    int lx = x & 15, ly = y & 15, lz = z & 15;
                    Block b = BlockById.get(ebs, lx, ly, lz);
                    blocks[i] = b;
                    meta[i] = (byte) ebs.getExtBlockMetadata(lx, ly, lz);
                    // Свет без соседей читается сразу; остальное (0) — ванильным путём при первом вопросе
                    if (sky && ebs.getSkylightArray() != null && !b.getUseNeighborBrightness()) {
                        light[i] = (short) (0x100 | ebs.getExtSkylightValue(lx, ly, lz) << 4
                            | ebs.getExtBlocklightValue(lx, ly, lz));
                    }
                }
            }
        }
        eh$sx0 = x1;
        eh$sy0 = y1;
        eh$sz0 = z1;
        eh$sw = w;
        eh$sh = h;
        eh$sd = d;
        eh$snapBlocks = blocks;
        eh$snapMeta = meta;
        eh$snapLight = light;
    }

    @Override
    public int eh$snapIndex(int x, int y, int z) {
        int ix = x - eh$sx0, iy = y - eh$sy0, iz = z - eh$sz0;
        if (ix < 0 || iy < 0 || iz < 0 || ix >= eh$sw || iy >= eh$sh || iz >= eh$sd) {
            return -1;
        }
        return (iy * eh$sd + iz) * eh$sw + ix;
    }

    @Override
    public short[] eh$snapLight() {
        return eh$snapLight;
    }

    /** Мир и биомы столбцов области (лениво): цвет травы и листвы спрашивает 9 столбцов на блок */
    @Unique
    private World eh$world;
    @Unique
    private BiomeGenBase[] eh$biomes;

    @Override
    public BiomeGenBase eh$biomeAt(int x, int z) {
        if (eh$cubes == null) {
            return null;
        }
        int ix = x - (eh$cx0 << 4), iz = z - (eh$cz0 << 4), w = eh$nx << 4;
        if (ix < 0 || iz < 0 || ix >= w || iz >= eh$nz << 4) {
            return null;
        }
        BiomeGenBase[] b = eh$biomes;
        if (b == null) {
            eh$biomes = b = new BiomeGenBase[w * (eh$nz << 4)];
        }
        int i = iz * w + ix;
        BiomeGenBase biome = b[i];
        if (biome == null) {
            b[i] = biome = eh$world.getBiomeGenForCoords(x, z);
        }
        return biome;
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
            int wx = (chunk.xPosition << 4) + x, wz = (chunk.zPosition << 4) + z;
            int i = eh$snapIndex(wx, y, wz);
            if (i >= 0) {
                return eh$snapBlocks[i];
            }
            ExtendedBlockStorage ebs = eh$storageAt(wx, y, wz);
            if (ebs != OUTSIDE) {
                return ebs == null ? Blocks.air : BlockById.get(ebs, x, y & 15, z);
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
            int wx = (chunk.xPosition << 4) + x, wz = (chunk.zPosition << 4) + z;
            int i = eh$snapIndex(wx, y, wz);
            if (i >= 0) {
                return eh$snapMeta[i];
            }
            ExtendedBlockStorage ebs = eh$storageAt(wx, y, wz);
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
