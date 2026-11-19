package io.github.extendedheight.mixins.early.client.angelica;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ActiveRenderInfo;
import net.minecraft.client.renderer.EntityRenderer;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.potion.Potion;
import net.minecraft.util.Vec3;

import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.gtnewhorizons.angelica.rendering.celeritas.api.IrisShaderProviderHolder;

import io.github.extendedheight.client.RenderStats;
import io.github.extendedheight.client.SkyFog;
import io.github.extendedheight.core.YBounds;

/** Angelica без шейдеров, кубический мир: цвет тумана по взгляду, как MixinEntityRendererFogTint в C5 */
@Mixin(value = EntityRenderer.class, priority = 900)
public abstract class MixinEntityRendererFogCubic {

    /** Насколько туман подходит к цвету неба при доле тумана неба 1 */
    @Unique
    private static final float EH_SKY_TINT = 0.85F;
    /** Затемнение тумана при взгляде вниз в обрезанную глубину */
    @Unique
    private static final float EH_DOWN_DARK = 0.8F;
    /** Затемнение тумана без небесного света у глаза: 1 — чёрный */
    @Unique
    private static final float EH_CAVE_DARK = 1.0F;

    @Shadow
    private Minecraft mc;
    @Shadow
    private float fogColorRed;
    @Shadow
    private float fogColorGreen;
    @Shadow
    private float fogColorBlue;

    /** Раньше записи цвета Angelica (приоритет 900): правка, затем фон кадра тем же цветом */
    @Inject(method = "updateFogColor", at = @At("RETURN"), require = 0)
    private void eh$cubicFog(float partialTicks, CallbackInfo ci) {
        EntityLivingBase view = mc.renderViewEntity;
        if (mc.theWorld == null || view == null
            || RenderStats.VANILLA_SKY
            || !YBounds.isCubic(mc.theWorld)
            || IrisShaderProviderHolder.isActive()) {
            return;
        }
        float up = SkyFog.up(), down = SkyFog.down();
        if ((up <= 0 && down <= 0) || view.isPotionActive(Potion.blindness)) {
            return;
        }
        // В воде и лаве у тумана свой цвет
        Block block = ActiveRenderInfo.getBlockAtEntityViewpoint(mc.theWorld, view, partialTicks);
        Material m = block.getMaterial();
        if (m == Material.water || m == Material.lava) {
            return;
        }
        float pitch = view.prevRotationPitch + (view.rotationPitch - view.prevRotationPitch) * partialTicks;
        float lookUp = eh$smooth(-pitch / 50.0F);
        float lookDown = eh$smooth((pitch - 5.0F) / 55.0F);
        float tint = up * lookUp * EH_SKY_TINT;
        if (tint > 0) {
            Vec3 sky = mc.theWorld.getSkyColor(view, partialTicks);
            fogColorRed += ((float) sky.xCoord - fogColorRed) * tint;
            fogColorGreen += ((float) sky.yCoord - fogColorGreen) * tint;
            fogColorBlue += ((float) sky.zCoord - fogColorBlue) * tint;
        }
        float cave = up * (1.0F - SkyFog.skyLight()) * EH_CAVE_DARK;
        float dark = 1.0F - (1.0F - down * lookDown * EH_DOWN_DARK) * (1.0F - cave);
        fogColorRed *= 1.0F - dark;
        fogColorGreen *= 1.0F - dark;
        fogColorBlue *= 1.0F - dark;
        GL11.glClearColor(fogColorRed, fogColorGreen, fogColorBlue, 0.0F);
    }

    /** Плавная ступень 0..1 */
    @Unique
    private static float eh$smooth(float x) {
        x = x < 0 ? 0 : (x > 1 ? 1 : x);
        return x * x * (3 - 2 * x);
    }
}
