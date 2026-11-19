package io.github.extendedheight.mixins.early.client.angelica;

import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;

import com.gtnewhorizons.angelica.compat.mojang.ChunkSectionPos;
import com.gtnewhorizons.angelica.rendering.celeritas.world.cloned.ClonedChunkSectionCache;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.client.angelica.AngelicaCubic;
import io.github.extendedheight.core.YBounds;
import io.github.extendedheight.core.cubic.ClientCubicWorld;

/** Места 5 и 6 и зажим y: индекс секции, пределы света, зажим чтения света; в кубическом мире — кубы и предел Y */
@Mixin(targets = "com.gtnewhorizons.angelica.rendering.celeritas.world.WorldSlice", remap = false)
public abstract class MixinWorldSlice {

    @Shadow
    private WorldClient world;

    /** Место 5: chunk.getBlockStorageArray()[origin.y], второе чтение origin.y */
    @ModifyExpressionValue(
        method = "prepare",
        at = @At(
            value = "FIELD",
            target = "Lcom/gtnewhorizons/angelica/compat/mojang/ChunkSectionPos;y:I",
            ordinal = 1),
        require = 1)
    private static int eh$storageIndex(int y, @Local(argsOnly = true) World world) {
        if (YBounds.isCubic(world)) {
            // Кубический мир: массив из одного куба (eh$cubicStorageArray)
            return 0;
        }
        return y - ExtendedHeight.getRange(world)
            .minSection();
    }

    /** Кубический мир: вместо окна 0…15 колонки — массив из хранилища куба origin (Redirect: проверка видит вызов) */
    @Redirect(
        method = "prepare",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/chunk/Chunk;getBlockStorageArray()[Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;",
            remap = true),
        require = 0)
    private static ExtendedBlockStorage[] eh$cubicStorageArray(Chunk chunk, World world, ChunkSectionPos origin,
        ClonedChunkSectionCache cache) {
        ClientCubicWorld cw = AngelicaCubic.cubic(world);
        if (cw == null) {
            return chunk.getBlockStorageArray();
        }
        return new ExtendedBlockStorage[] { AngelicaCubic.storage(cw, origin.x, origin.y, origin.z) };
    }

    /** Зажим y в 0..255 для чтения света (CompatMathHelper.clampHeight) */
    @Redirect(
        method = "getLightLevel",
        at = @At(
            value = "INVOKE",
            target = "Lcom/gtnewhorizons/angelica/compat/mojang/CompatMathHelper;clampHeight(I)I"),
        require = 1)
    private int eh$clampHeight(int y) {
        if (YBounds.isCubic(this.world)) {
            // Чтение уже внутри объёма среза: зажимать нечего
            return y;
        }
        HeightRange range = ExtendedHeight.getRange(this.world);
        return range.isVanilla() ? Math.max(0, Math.min(255, y)) : Math.max(range.minY, Math.min(range.maxY, y));
    }

    // Место 6: пределы света (ваниль 0 и 256) в двух читающих их методах

    @ModifyVariable(method = "func_72802_i", at = @At("STORE"), index = 5, require = 1)
    private int eh$minHeightBrightness(int minHeight) {
        return eh$min(minHeight);
    }

    @ModifyVariable(method = "func_72802_i", at = @At("STORE"), index = 6, require = 1)
    private int eh$maxHeightBrightness(int maxHeight) {
        return eh$max(maxHeight);
    }

    @ModifyVariable(method = "getRawSkyLight", at = @At("STORE"), index = 4, require = 1)
    private int eh$minHeightRawSky(int minHeight) {
        return eh$min(minHeight);
    }

    @ModifyVariable(method = "getRawSkyLight", at = @At("STORE"), index = 5, require = 1)
    private int eh$maxHeightRawSky(int maxHeight) {
        return eh$max(maxHeight);
    }

    private int eh$min(int original) {
        if (YBounds.isCubic(this.world)) {
            return YBounds.minY(this.world);
        }
        HeightRange range = ExtendedHeight.getRange(this.world);
        return range.isVanilla() ? original : range.minY;
    }

    private int eh$max(int original) {
        if (YBounds.isCubic(this.world)) {
            return YBounds.maxYExcl(this.world);
        }
        HeightRange range = ExtendedHeight.getRange(this.world);
        return range.isVanilla() ? original : range.maxYExclusive();
    }
}
