package io.github.extendedheight.mixins.early.client;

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
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.client.RenderStats;
import io.github.extendedheight.client.SkyFog;

/** Цвет тумана расширенного мира по взгляду: вверх — к цвету неба, вниз и под толщей ландшафта — темнее (SkyFog) */
@Mixin(EntityRenderer.class)
public abstract class MixinEntityRendererFogTint {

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

    /** partialTicks текущего updateFogColor для перенаправления glClearColor */
    @Unique
    private float eh$fogPartialTicks;

    @Inject(method = "updateFogColor", at = @At("HEAD"), require = 1, allow = 1)
    private void eh$fogStart(float partialTicks, CallbackInfo ci) {
        eh$fogPartialTicks = partialTicks;
    }

    /** glClearColor: сначала поправить цвет тумана, затем фон кадра тем же цветом (аргументы ваниль берёт до правки) */
    @Redirect(
        method = "updateFogColor",
        at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glClearColor(FFFF)V", remap = false),
        require = 1,
        allow = 1)
    private void eh$clearColor(float red, float green, float blue, float alpha) {
        if (eh$tintFog(eh$fogPartialTicks)) {
            GL11.glClearColor(fogColorRed, fogColorGreen, fogColorBlue, alpha);
        } else {
            GL11.glClearColor(red, green, blue, alpha);
        }
    }

    /** Туман и фон кадра — смесь тумана и неба по взгляду, небо в тумане рисуется тем же цветом; false — не менялся */
    @Unique
    private boolean eh$tintFog(float partialTicks) {
        EntityLivingBase view = mc.renderViewEntity;
        if (mc.theWorld == null || view == null || RenderStats.VANILLA_SKY || !ExtendedHeight.isExtended(mc.theWorld)) {
            return false;
        }
        float up = SkyFog.up(), down = SkyFog.down();
        if ((up <= 0 && down <= 0) || view.isPotionActive(Potion.blindness)) {
            return false;
        }
        // В воде и лаве у тумана свой цвет
        Block block = ActiveRenderInfo.getBlockAtEntityViewpoint(mc.theWorld, view, partialTicks);
        Material m = block.getMaterial();
        if (m == Material.water || m == Material.lava) {
            return false;
        }
        // Взгляд: -90 — в зенит, 90 — вниз; веса плавные, без скачков при повороте
        float pitch = view.prevRotationPitch + (view.rotationPitch - view.prevRotationPitch) * partialTicks;
        float lookUp = eh$smooth(-pitch / 50.0F);
        float lookDown = eh$smooth((pitch - 5.0F) / 55.0F);
        // Вверх, где небо за обрезанным ландшафтом в тумане, туман — цвета неба
        float tint = up * lookUp * EH_SKY_TINT;
        if (tint > 0) {
            Vec3 sky = mc.theWorld.getSkyColor(view, partialTicks);
            fogColorRed += ((float) sky.xCoord - fogColorRed) * tint;
            fogColorGreen += ((float) sky.yCoord - fogColorGreen) * tint;
            fogColorBlue += ((float) sky.zCoord - fogColorBlue) * tint;
        }
        // Темнее: взгляд вниз в обрезанную глубину и мало небесного света у глаза (под толщей) при любом взгляде
        float cave = up * (1.0F - SkyFog.skyLight()) * EH_CAVE_DARK;
        float dark = 1.0F - (1.0F - down * lookDown * EH_DOWN_DARK) * (1.0F - cave);
        fogColorRed *= 1.0F - dark;
        fogColorGreen *= 1.0F - dark;
        fogColorBlue *= 1.0F - dark;
        return true;
    }

    /** Плавная ступень 0..1 */
    @Unique
    private static float eh$smooth(float x) {
        x = x < 0 ? 0 : (x > 1 ? 1 : x);
        return x * x * (3 - 2 * x);
    }
}
