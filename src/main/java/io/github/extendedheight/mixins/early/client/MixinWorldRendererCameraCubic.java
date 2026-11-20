package io.github.extendedheight.mixins.early.client;

import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import io.github.extendedheight.client.RenderStats;
import io.github.extendedheight.core.ICubicWorld;

/** Кубический мир: Y секции в списке — остаток от 1024, сдвиг группы минус камера считается в double */
@Mixin(WorldRenderer.class)
public abstract class MixinWorldRendererCameraCubic {

    @Shadow
    public World worldObj;

    @Shadow
    public int posYClip;

    /** Ваниль кладёт полный Y во float списка: на |y| ~ 10⁶ шаг float 0,06 блока — щели и дрожь */
    @Redirect(
        method = "setPosition",
        at = @At(value = "FIELD", target = "Lnet/minecraft/client/renderer/WorldRenderer;posYClip:I", opcode = 181 /*
                                                                                                                    * PUTFIELD
                                                                                                                    */),
        require = 0,
        allow = 1)
    private void eh$clipY(WorldRenderer self, int y) {
        boolean cubic = worldObj instanceof ICubicWorld && ((ICubicWorld) worldObj).eh$cubic() != null;
        posYClip = cubic && !RenderStats.cubicVanillaClip ? y & 1023 : y;
    }
}
