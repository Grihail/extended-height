package io.github.extendedheight.mixins.early.client.angelica;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.entity.EntityLivingBase;

import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.gtnewhorizons.angelica.rendering.celeritas.api.IrisShaderProviderHolder;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;

import io.github.extendedheight.client.RenderStats;
import io.github.extendedheight.client.SkyFog;
import io.github.extendedheight.core.YBounds;

/** Angelica без шейдеров, кубический мир: небо за краем пришедших кубов уходит в цвет тумана (SkyFog, как в C5) */
@Mixin(RenderGlobal.class)
public abstract class MixinRenderGlobalSkyCubic {

    @Shadow
    private WorldClient theWorld;
    @Shadow
    private Minecraft mc;

    /** Конец тумана неба этого кадра; NaN — правка не идёт */
    @Unique
    private float eh$cubicSkyFogEnd = Float.NaN;

    /** Перед плоскостью неба: доли тумана и конец тумана сверху */
    @Inject(
        method = "renderSky",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/WorldClient;getSkyColor(Lnet/minecraft/entity/Entity;F)Lnet/minecraft/util/Vec3;"),
        require = 0)
    private void eh$cubicSkyUp(float partialTicks, CallbackInfo ci) {
        eh$cubicSkyFogEnd = Float.NaN;
        EntityLivingBase view = mc.renderViewEntity;
        if (theWorld == null || view == null
            || RenderStats.VANILLA_SKY
            || !YBounds.isCubic(theWorld)
            || IrisShaderProviderHolder.isActive()) {
            return;
        }
        SkyFog.update(theWorld, view.posX, view.posY, view.posZ, mc.gameSettings.renderDistanceChunks);
        eh$cubicSkyFogEnd = GL11.glGetFloat(GL11.GL_FOG_END);
        if (SkyFog.up() > 0) {
            GL11.glFogf(GL11.GL_FOG_END, SkyFog.fogEnd(eh$cubicSkyFogEnd, SkyFog.up()));
        }
    }

    /** Солнце, луна и звёзды гаснут в тумане сверху, как в дождь */
    @ModifyExpressionValue(
        method = "renderSky",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/WorldClient;getRainStrength(F)F"),
        require = 0)
    private float eh$cubicSkyRain(float rain) {
        if (Float.isNaN(eh$cubicSkyFogEnd)) {
            return rain;
        }
        return 1.0F - (1.0F - rain) * (1.0F - SkyFog.up());
    }

    /** Перед тёмной полусферой: конец тумана по доле снизу */
    @Inject(
        method = "renderSky",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/WorldClient;getHorizon()D"),
        require = 0)
    private void eh$cubicSkyDown(float partialTicks, CallbackInfo ci) {
        if (!Float.isNaN(eh$cubicSkyFogEnd)) {
            GL11.glFogf(GL11.GL_FOG_END, SkyFog.fogEnd(eh$cubicSkyFogEnd, SkyFog.down()));
        }
    }
}
