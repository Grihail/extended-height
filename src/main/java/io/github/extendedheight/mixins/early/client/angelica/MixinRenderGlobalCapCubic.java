package io.github.extendedheight.mixins.early.client.angelica;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.MathHelper;

import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.gtnewhorizons.angelica.rendering.celeritas.api.IrisShaderProviderHolder;

import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.cubic.CubicHooks;

/** C7, Angelica с шейдерами: тёмная крышка у низа окна — небо шейдерпака не видно сквозь щели */
@Mixin(value = RenderGlobal.class, priority = 1100)
public abstract class MixinRenderGlobalCapCubic {

    @Shadow
    private Minecraft mc;

    /** Нижний пришедший слой кубов (кэш на несколько кадров) */
    @Unique
    private int eh$capLayer = Integer.MAX_VALUE;
    @Unique
    private int eh$capFrames;

    /** После сплошного слоя ландшафта (проход 0): плоскость у низа окна, как обычная геометрия для шейдера */
    @Inject(method = "sortAndRender", at = @At("RETURN"), require = 0)
    private void eh$cubicCap(EntityLivingBase view, int pass, double partialTicks,
        CallbackInfoReturnable<Integer> cir) {
        if (pass != 0 || view == null || mc.theWorld == null || !IrisShaderProviderHolder.isActive()) {
            return;
        }
        Object cubic = ((ICubicWorld) mc.theWorld).eh$cubic();
        if (cubic == null) {
            return;
        }
        int radius = mc.gameSettings.renderDistanceChunks + 1;
        int pcx = MathHelper.floor_double(view.posX) >> 4, pcz = MathHelper.floor_double(view.posZ) >> 4;
        if (--eh$capFrames <= 0) {
            eh$capLayer = CubicHooks.clientLowestLayer(cubic, pcx, pcz, radius);
            eh$capFrames = 10;
        }
        int pcy = MathHelper.floor_double(view.posY) >> 4;
        if (eh$capLayer == Integer.MAX_VALUE || eh$capLayer >= pcy) {
            return;
        }
        // Низ нижнего нарисованного ряда, но не глубже окна: дальше шейдерпак красит всё в цвет неба
        int layer = Math.max(eh$capLayer + 1, pcy - CubicHooks.clientVertical(cubic) + 1);
        double y = (layer << 4) - 0.05D - RenderManager.renderPosY;
        // Втрое шире дальности: край плоскости уходит в туман, щели за ним тоже закрыты
        double r = radius * 48.0D;
        double x0 = -r, x1 = r, z0 = -r, z1 = r;
        boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_CULL_FACE);
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        t.setColorOpaque_I(0x000000);
        t.setBrightness(0);
        t.setNormal(0.0F, 1.0F, 0.0F);
        t.addVertex(x1, y, z1);
        t.addVertex(x1, y, z0);
        t.addVertex(x0, y, z0);
        t.addVertex(x0, y, z1);
        t.draw();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        if (cull) {
            GL11.glEnable(GL11.GL_CULL_FACE);
        }
        capsDrawn++;
    }

    /** Стенд: сколько кадров нарисована крышка */
    @Unique
    private static long capsDrawn;
}
