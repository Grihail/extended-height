package io.github.extendedheight.mixins.early.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.entity.EntityLivingBase;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GLContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.client.RenderStats;
import io.github.extendedheight.client.SkyFog;
import io.github.extendedheight.core.RenderDistanceLimit;

/** Небо расширенного мира: за обрезанным окном рендера ландшафтом небо уходит в цвет тумана (SkyFog) */
@Mixin(RenderGlobal.class)
public abstract class MixinRenderGlobalSky {

    @Shadow
    private WorldClient theWorld;
    @Shadow
    private Minecraft mc;

    /** Конец тумана неба из setupFog(-1) этого кадра; NaN — мир ванильный */
    @Unique
    private float eh$skyFogEnd = Float.NaN;

    /** Перед плоскостью неба: конец тумана по доле сверху */
    @Inject(
        method = "renderSky",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/WorldClient;getSkyColor(Lnet/minecraft/entity/Entity;F)Lnet/minecraft/util/Vec3;"),
        require = 1,
        allow = 1)
    private void eh$skyUp(float partialTicks, CallbackInfo ci) {
        eh$skyFogEnd = Float.NaN;
        EntityLivingBase view = mc.renderViewEntity;
        if (theWorld == null || view == null || RenderStats.VANILLA_SKY || !ExtendedHeight.isExtended(theWorld)) {
            return;
        }
        int distance = RenderDistanceLimit.clamp(true, mc.gameSettings.renderDistanceChunks);
        SkyFog.update(theWorld, view.posX, view.posY, view.posZ, distance);
        eh$skyFogEnd = GL11.glGetFloat(GL11.GL_FOG_END);
        if (SkyFog.up() > 0) {
            GL11.glFogf(GL11.GL_FOG_END, SkyFog.fogEnd(eh$skyFogEnd, SkyFog.up()));
        }
    }

    /** Солнце, луна и звёзды гаснут в тумане сверху, как в дождь */
    @Redirect(
        method = "renderSky",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/WorldClient;getRainStrength(F)F"),
        require = 1,
        allow = 1)
    private float eh$skyRain(WorldClient world, float partialTicks) {
        float rain = world.getRainStrength(partialTicks);
        if (Float.isNaN(eh$skyFogEnd)) {
            return rain;
        }
        return 1.0F - (1.0F - rain) * (1.0F - SkyFog.up());
    }

    /** Перед тёмной полусферой под горизонтом: конец тумана по доле снизу */
    @Inject(
        method = "renderSky",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/WorldClient;getHorizon()D"),
        require = 1,
        allow = 1)
    private void eh$skyDown(float partialTicks, CallbackInfo ci) {
        if (!Float.isNaN(eh$skyFogEnd)) {
            GL11.glFogf(GL11.GL_FOG_END, SkyFog.fogEnd(eh$skyFogEnd, SkyFog.down()));
        }
    }

    /** Облака целиком дальше конца тумана по высоте не рисуются (их сборка — заметная часть кадра) */
    @Inject(method = "renderClouds", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void eh$skipFarClouds(float partialTicks, CallbackInfo ci) {
        EntityLivingBase view = mc.renderViewEntity;
        if (theWorld == null || view == null || RenderStats.VANILLA_SKY || !ExtendedHeight.isExtended(theWorld)) {
            return;
        }
        double eye = view.lastTickPosY + (view.posY - view.lastTickPosY) * partialTicks;
        double bottom = theWorld.provider.getCloudHeight(), top = bottom + 4;
        double dy = eye < bottom ? bottom - eye : (eye > top ? eye - top : 0);
        float far = RenderDistanceLimit.clamp(true, mc.gameSettings.renderDistanceChunks) * 16.0F;
        // Туман по глубине (без NV) у краёв кадра слабее: запас вдвое
        float limit = GLContext.getCapabilities().GL_NV_fog_distance ? far + 8 : far * 2;
        if (dy > limit) {
            ci.cancel();
        }
    }
}
