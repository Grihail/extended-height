package io.github.extendedheight.mixins.early.client;

import net.minecraft.world.ChunkCache;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Constant.Condition;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.Redirect;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.core.ICubeCache;
import io.github.extendedheight.core.YBounds;

/** Клиентские методы ChunkCache для яркости: нули 0, 1, 2 заменены, return 0 (ординал 3) остаётся */
@Mixin(ChunkCache.class)
public abstract class MixinChunkCacheClient {

    @Shadow
    private World worldObj;

    /** Пределы мира: диапазон фиксированного режима или предел кубического (C5) */
    @ModifyConstant(
        method = { "getSkyBlockTypeBrightness", "getSpecialBlockBrightness" },
        constant = { @Constant(intValue = 0, ordinal = 0, expandZeroConditions = Condition.LESS_THAN_ZERO),
            @Constant(intValue = 0, ordinal = 1, expandZeroConditions = Condition.LESS_THAN_ZERO),
            @Constant(intValue = 0, ordinal = 2, expandZeroConditions = Condition.LESS_THAN_ZERO) },
        require = 6,
        allow = 6)
    private int eh$minY(int zero) {
        return YBounds.minY(worldObj);
    }

    @ModifyConstant(
        method = { "getSkyBlockTypeBrightness", "getSpecialBlockBrightness" },
        constant = @Constant(intValue = 256),
        require = 4,
        allow = 4)
    private int eh$maxYExcl(int value) {
        return YBounds.maxYExcl(worldObj);
    }

    /** Высота для чужих: диапазон мира (кубический мир — окно 256) */
    @ModifyConstant(method = "getHeight", constant = @Constant(intValue = 256), require = 1, allow = 1)
    private int eh$height(int value) {
        return ExtendedHeight.getMaxY(worldObj) + 1;
    }

    @ModifyConstant(
        method = { "getSkyBlockTypeBrightness", "getSpecialBlockBrightness" },
        constant = @Constant(intValue = 255),
        require = 2,
        allow = 2)
    private int eh$maxY(int value) {
        return YBounds.maxYExcl(worldObj) - 1;
    }

    /** C6: свет кубического мира — прямо из хранилища куба области; куб без хранилища — прежний путь колонки */
    @Redirect(
        method = { "getSkyBlockTypeBrightness", "getSpecialBlockBrightness" },
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/chunk/Chunk;getSavedLightValue(Lnet/minecraft/world/EnumSkyBlock;III)I"),
        require = 2,
        allow = 2)
    private int eh$fastLight(Chunk chunk, EnumSkyBlock type, int x, int y, int z) {
        ExtendedBlockStorage ebs = ((ICubeCache) this)
            .eh$storageAt((chunk.xPosition << 4) + x, y, (chunk.zPosition << 4) + z);
        if (ebs != null && ebs != ICubeCache.OUTSIDE) {
            if (type == EnumSkyBlock.Block) {
                return ebs.getExtBlocklightValue(x, y & 15, z);
            }
            if (ebs.getSkylightArray() != null) {
                return ebs.getExtSkylightValue(x, y & 15, z);
            }
        }
        return chunk.getSavedLightValue(type, x, y, z);
    }

    /** Яркость кубического мира — из снимка области рендерера; вне снимка — ванильный путь */
    @Redirect(
        method = "getLightBrightnessForSkyBlocks",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/ChunkCache;getSkyBlockTypeBrightness(Lnet/minecraft/world/EnumSkyBlock;III)I"),
        require = 0)
    private int eh$cubeLight(ChunkCache self, EnumSkyBlock type, int x, int y, int z) {
        ICubeCache cache = (ICubeCache) this;
        int i = cache.eh$snapIndex(x, y, z);
        if (i < 0) {
            return self.getSkyBlockTypeBrightness(type, x, y, z);
        }
        // Не снятое сразу (соседи, пустой куб) — ванильным путём один раз на точку
        short[] light = cache.eh$snapLight();
        int v = light[i];
        if (v == 0) {
            v = 0x100 | self.getSkyBlockTypeBrightness(EnumSkyBlock.Sky, x, y, z) << 4
                | self.getSkyBlockTypeBrightness(EnumSkyBlock.Block, x, y, z);
            light[i] = (short) v;
        }
        return type == EnumSkyBlock.Sky ? v >> 4 & 15 : v & 15;
    }

    /** Биом столбца кубического мира — из кэша области, без поиска колонки на каждый вызов */
    @Redirect(
        method = "getBiomeGenForCoords",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/World;getBiomeGenForCoords(II)Lnet/minecraft/world/biome/BiomeGenBase;"),
        require = 0)
    private BiomeGenBase eh$cubeBiome(World world, int x, int z) {
        BiomeGenBase b = ((ICubeCache) this).eh$biomeAt(x, z);
        return b != null ? b : world.getBiomeGenForCoords(x, z);
    }
}
