package io.github.extendedheight.mixins.early.cubic;

import java.util.Random;

import net.minecraft.world.World;
import net.minecraft.world.chunk.IChunkProvider;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import cpw.mods.fml.common.IWorldGenerator;
import cpw.mods.fml.common.registry.GameRegistry;
import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.cubic.CubicHooks;

/** Чужой populate окна кубического мира: исключение одного IWorldGenerator не роняет сервер */
@Mixin(value = GameRegistry.class, remap = false)
public abstract class MixinGameRegistryCubic {

    /** Только в populate окна: исключение генератора — в лог и счётчик, остальные идут дальше */
    @WrapOperation(
        method = "generateWorld",
        at = @At(
            value = "INVOKE",
            target = "Lcpw/mods/fml/common/IWorldGenerator;generate(Ljava/util/Random;IILnet/minecraft/world/World;Lnet/minecraft/world/chunk/IChunkProvider;Lnet/minecraft/world/chunk/IChunkProvider;)V"),
        require = 0,
        allow = 1)
    private static void eh$safeGenerator(IWorldGenerator gen, Random rand, int cx, int cz, World world,
        IChunkProvider generator, IChunkProvider provider, Operation<Void> op) {
        Object cubic = ((ICubicWorld) world).eh$cubic();
        if (cubic == null || !CubicHooks.populatingWindow(cubic)) {
            op.call(gen, rand, cx, cz, world, generator, provider);
            return;
        }
        try {
            op.call(gen, rand, cx, cz, world, generator, provider);
        } catch (RuntimeException | LinkageError e) {
            CubicHooks.populateFailed(cubic, gen, e);
        }
    }
}
