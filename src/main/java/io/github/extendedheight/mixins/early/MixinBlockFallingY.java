package io.github.extendedheight.mixins.early;

import net.minecraft.block.BlockFalling;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Constant.Condition;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.Redirect;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.YBounds;
import io.github.extendedheight.core.cubic.CubicHooks;

/** 8.4, падающие блоки: ванильные пределы y >= 0 и y > 0 становятся minY */
@Mixin(BlockFalling.class)
public abstract class MixinBlockFallingY {

    @ModifyConstant(
        method = "func_149830_m",
        constant = @Constant(intValue = 0, ordinal = 0, expandZeroConditions = Condition.GREATER_THAN_OR_EQUAL_TO_ZERO),
        require = 1,
        allow = 1)
    private int eh$canFallMinY(int zero, World world, int x, int y, int z) {
        return eh$minY(world);
    }

    @ModifyConstant(
        method = "func_149830_m",
        constant = { @Constant(intValue = 0, ordinal = 0, expandZeroConditions = Condition.GREATER_THAN_ZERO),
            @Constant(intValue = 0, ordinal = 1, expandZeroConditions = Condition.GREATER_THAN_ZERO) },
        require = 2,
        allow = 2)
    private int eh$instantFallMinY(int zero, World world, int x, int y, int z) {
        return eh$minY(world);
    }

    /** C6: кубический мир — предел Y мира, а не окно 0…255 */
    @Unique
    private static int eh$minY(World world) {
        return YBounds.isCubic(world) ? YBounds.minY(world) : ExtendedHeight.getMinY(world);
    }

    /** C6: в незагруженный куб блок не падает (ждёт), мгновенное падение не тянет кубы с диска */
    @Redirect(
        method = "func_149830_m",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/block/BlockFalling;func_149831_e(Lnet/minecraft/world/World;III)Z"),
        require = 2,
        allow = 2)
    private boolean eh$canFallLoaded(World world, int x, int y, int z) {
        Object cubic = ((ICubicWorld) world).eh$cubic();
        if (cubic != null && !CubicHooks.isCubeLoaded(cubic, x >> 4, y >> 4, z >> 4)) {
            return false;
        }
        return BlockFalling.func_149831_e(world, x, y, z);
    }
}
