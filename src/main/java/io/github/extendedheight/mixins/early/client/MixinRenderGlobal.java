package io.github.extendedheight.mixins.early.client;

import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.GLAllocation;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.renderer.culling.ICamera;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.MathHelper;
import net.minecraft.world.World;

import org.lwjgl.opengl.ARBOcclusionQuery;
import org.lwjgl.opengl.GLContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.client.RenderStats;
import io.github.extendedheight.client.SkyFog;
import io.github.extendedheight.core.RenderDistanceLimit;

/**
 * Рендер-чанки расширенного мира: по высоте — скользящее окно 2 * дальность + 1 рядов вокруг камеры (как ванильная
 * сетка по x и z); секция s живёт в ряду s mod высота окна. Дальше тумана секции не видны, а перебор всех 128 рядов
 * стоил кадра. Для высокого окна один раз выделяется больший блок списков.
 */
@Mixin(RenderGlobal.class)
public abstract class MixinRenderGlobal {

    /** Ширина/глубина, под которую выделяет конструктор (дальность 16 -> 33, плюс один) */
    @Unique
    private static final int EH_MAX_WIDE = 34;

    @Shadow
    private WorldClient theWorld;
    @Shadow
    private Minecraft mc;
    @Shadow
    private WorldRenderer[] worldRenderers;
    @Shadow
    private List worldRenderersToUpdate;
    @Shadow
    private int renderDistanceChunks;
    @Shadow
    private int renderChunksWide;
    @Shadow
    private int renderChunksTall;
    @Shadow
    private int renderChunksDeep;
    @Shadow
    private int glRenderListBase;
    @Shadow
    private boolean occlusionEnabled;
    @Shadow
    private IntBuffer glOcclusionQueryBase;
    @Shadow
    private int minBlockX;
    @Shadow
    private int minBlockY;
    @Shadow
    private int minBlockZ;
    @Shadow
    private int maxBlockX;
    @Shadow
    private int maxBlockY;
    @Shadow
    private int maxBlockZ;

    /** Дальность 16 -> окно 33 ряда */
    @Unique
    private static final int EH_MAX_TALL = 33;

    /** Сколько рядов рендереров вмещает текущий блок списков/запросов */
    @Unique
    private int eh$allocatedTall = 16;

    @Unique
    private HeightRange eh$range() {
        return theWorld == null ? HeightRange.VANILLA : ExtendedHeight.getRange((World) theWorld);
    }

    /** Наибольший бюджет пересборки рендер-чанков за кадр, нс (первый в очереди собирается всегда) */
    @Unique
    private static final long EH_REBUILD_BUDGET_NS = 4_000_000L;
    /** Наименьший бюджет пересборки за кадр, нс */
    @Unique
    private static final long EH_REBUILD_BUDGET_MIN_NS = 500_000L;

    /** Прошлый вызов updateRenderers и сглаженный промежуток между вызовами (≈ кадр), нс */
    @Unique
    private long eh$lastUpdateCall;
    @Unique
    private long eh$frameNanos = 8_000_000L;
    /** Сколько ближайших кандидатов отбирается за проход очереди */
    @Unique
    private static final int EH_REBUILD_PICK = 48;
    /** Вне пирамиды видимости рендерер считается во столько раз дальше (по квадрату расстояния) */
    @Unique
    private static final float EH_OUT_OF_VIEW_FACTOR = 4.0F;

    @Unique
    private final WorldRenderer[] eh$pick = new WorldRenderer[EH_REBUILD_PICK];
    @Unique
    private final float[] eh$pickKey = new float[EH_REBUILD_PICK];

    /** Пересборка по бюджету времени: ближние и видимые первыми, без ванильной сборки всех ближних за один кадр */
    @Inject(method = "updateRenderers", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void eh$updateRenderers(EntityLivingBase viewer, boolean force, CallbackInfoReturnable<Boolean> cir) {
        eh$updateStart = 0;
        if (force || theWorld == null || eh$range().isVanilla()) {
            return;
        }
        long start = System.nanoTime();
        if (RenderStats.VANILLA_REBUILDS) {
            eh$updateStart = start;
            return;
        }
        cir.setReturnValue(eh$rebuildWithBudget(viewer));
        RenderStats.rebuildNanos += System.nanoTime() - start;
    }

    /** Начало ванильного updateRenderers для замера; 0 — не меряется */
    @Unique
    private long eh$updateStart;

    @Inject(method = "updateRenderers", at = @At("RETURN"), require = 1, allow = 1)
    private void eh$updateRenderersEnd(EntityLivingBase viewer, boolean force, CallbackInfoReturnable<Boolean> cir) {
        if (eh$updateStart != 0) {
            RenderStats.rebuildNanos += System.nanoTime() - eh$updateStart;
            eh$updateStart = 0;
        }
    }

    @Unique
    @SuppressWarnings("unchecked")
    private boolean eh$rebuildWithBudget(EntityLivingBase viewer) {
        long start = System.nanoTime();
        // Бюджет — четверть среднего кадра, от 0,5 до 4 мс: пересборка занимает не больше четверти кадра
        if (eh$lastUpdateCall != 0) {
            long interval = Math.min(start - eh$lastUpdateCall, 100_000_000L);
            eh$frameNanos += (interval - eh$frameNanos) / 16;
        }
        eh$lastUpdateCall = start;
        long budget = Math.max(EH_REBUILD_BUDGET_MIN_NS, Math.min(EH_REBUILD_BUDGET_NS, eh$frameNanos / 4));
        List<WorldRenderer> queue = worldRenderersToUpdate;
        boolean timeLeft = true;
        boolean first = true;
        while (timeLeft) {
            int picked = eh$pickNearest(queue, viewer);
            if (picked == 0) {
                break;
            }
            for (int i = 0; i < picked; i++) {
                if (!first && System.nanoTime() - start > budget) {
                    timeLeft = false;
                    break;
                }
                first = false;
                WorldRenderer renderer = eh$pick[i];
                renderer.updateRenderer(viewer);
                renderer.needsUpdate = false;
            }
            // Собранные и пустые места убираются из очереди
            int w = 0;
            for (int r = 0, n = queue.size(); r < n; r++) {
                WorldRenderer renderer = queue.get(r);
                if (renderer != null && renderer.needsUpdate) {
                    queue.set(w++, renderer);
                }
            }
            for (int r = queue.size() - 1; r >= w; r--) {
                queue.remove(r);
            }
        }
        Arrays.fill(eh$pick, null);
        return queue.isEmpty();
    }

    /** Ближайшие по ключу расстояние^2 (вне видимости — дальше) рендереры очереди в eh$pick, по возрастанию */
    @Unique
    private int eh$pickNearest(List<WorldRenderer> queue, EntityLivingBase viewer) {
        int count = 0;
        for (int r = 0, n = queue.size(); r < n; r++) {
            WorldRenderer renderer = queue.get(r);
            if (renderer == null || !renderer.needsUpdate) {
                continue;
            }
            float key = renderer.distanceToEntitySquared(viewer);
            if (!renderer.isInFrustum) {
                key *= EH_OUT_OF_VIEW_FACTOR;
            }
            if (count == EH_REBUILD_PICK && key >= eh$pickKey[count - 1]) {
                continue;
            }
            int i = count < EH_REBUILD_PICK ? count++ : count - 1;
            while (i > 0 && eh$pickKey[i - 1] > key) {
                eh$pick[i] = eh$pick[i - 1];
                eh$pickKey[i] = eh$pickKey[i - 1];
                i--;
            }
            eh$pick[i] = renderer;
            eh$pickKey[i] = key;
        }
        return count;
    }

    /** Запас к концу тумана при отсечении, блоков */
    @Unique
    private static final float EH_FOG_CULL_MARGIN = 2.0F;
    /** Доля тумана неба, с которой небо за рендерером считается цветом тумана */
    @Unique
    private static final float EH_FOG_CULL_SKY = 0.99F;

    /** Отсечение в тумане в этом кадре: включено, небо сверху/снизу цвета тумана, глаз, квадрат дальности */
    @Unique
    private boolean eh$fogCull, eh$fogUp, eh$fogDown;
    @Unique
    private double eh$eyeX, eh$eyeY, eh$eyeZ;
    @Unique
    private float eh$fogFarSq;

    /** Перед проверкой видимости: можно ли в этом кадре не рисовать рендереры за туманом */
    @Inject(method = "clipRenderersByFrustum", at = @At("HEAD"), require = 1, allow = 1)
    private void eh$prepareFogCull(ICamera camera, float partialTicks, CallbackInfo ci) {
        eh$fogCull = false;
        if (theWorld == null || eh$range().isVanilla()
            || mc.renderViewEntity == null
            || mc.gameSettings.renderDistanceChunks < 4
            || RenderStats.VANILLA_SKY
            || !GLContext.getCapabilities().GL_NV_fog_distance) {
            return;
        }
        eh$fogUp = SkyFog.up() >= EH_FOG_CULL_SKY;
        eh$fogDown = SkyFog.down() >= EH_FOG_CULL_SKY;
        if (!eh$fogUp && !eh$fogDown) {
            return;
        }
        EntityLivingBase view = mc.renderViewEntity;
        eh$eyeX = view.lastTickPosX + (view.posX - view.lastTickPosX) * partialTicks;
        eh$eyeY = view.lastTickPosY + (view.posY - view.lastTickPosY) * partialTicks;
        eh$eyeZ = view.lastTickPosZ + (view.posZ - view.lastTickPosZ) * partialTicks;
        float far = renderDistanceChunks * 16.0F + EH_FOG_CULL_MARGIN;
        eh$fogFarSq = far * far;
        eh$fogCull = true;
    }

    /** Рендерер целиком за концом радиального тумана, и небо за ним цвета тумана: его не видно */
    @Unique
    private boolean eh$hiddenInFog(WorldRenderer r) {
        // Небо за рендерером: над глазом — сверху, под глазом — снизу, через уровень глаз — оба
        boolean above = r.posY > eh$eyeY;
        boolean below = r.posY + 16 < eh$eyeY;
        if (above ? !eh$fogUp : (below ? !eh$fogDown : !(eh$fogUp && eh$fogDown))) {
            return false;
        }
        double dx = Math.max(Math.max(r.posX - eh$eyeX, eh$eyeX - (r.posX + 16)), 0);
        double dy = Math.max(Math.max(r.posY - eh$eyeY, eh$eyeY - (r.posY + 16)), 0);
        double dz = Math.max(Math.max(r.posZ - eh$eyeZ, eh$eyeZ - (r.posZ + 16)), 0);
        return dx * dx + dy * dy + dz * dz > eh$fogFarSq;
    }

    /** Скрытые туманом не проверяются пирамидой видимости: дешевле и не рисуются */
    @Redirect(
        method = "clipRenderersByFrustum",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/WorldRenderer;updateInFrustum(Lnet/minecraft/client/renderer/culling/ICamera;)V"),
        require = 1,
        allow = 1)
    private void eh$updateInFrustum(WorldRenderer r, ICamera camera) {
        if (eh$fogCull && eh$hiddenInFog(r)) {
            r.isInFrustum = false;
            return;
        }
        r.updateInFrustum(camera);
    }

    /** Видимые с прошлых проверок, но уже ушедшие за туман, тоже не рисуются */
    @Inject(method = "clipRenderersByFrustum", at = @At("TAIL"), require = 1, allow = 1)
    private void eh$cullFogged(ICamera camera, float partialTicks, CallbackInfo ci) {
        if (!eh$fogCull) {
            return;
        }
        for (WorldRenderer r : worldRenderers) {
            if (r.isInFrustum && eh$hiddenInFog(r)) {
                r.isInFrustum = false;
            }
        }
    }

    /** Лимит дальности 16 в расширенном мире; loadRenderers и sortAndRender должны читать одно значение */
    @Redirect(
        method = { "loadRenderers", "sortAndRender" },
        at = @At(
            value = "FIELD",
            target = "Lnet/minecraft/client/settings/GameSettings;renderDistanceChunks:I",
            opcode = 180 /* GETFIELD */),
        require = 2,
        allow = 2)
    private int eh$limitRenderDistance(GameSettings settings) {
        return RenderDistanceLimit.clamp(theWorld != null && !eh$range().isVanilla(), settings.renderDistanceChunks);
    }

    /** Рядов в окне: 2 * дальность + 1, не меньше ванильных 16 и не больше секций мира */
    @Unique
    private int eh$windowTall(int renderDistance) {
        return Math.min(eh$range().sectionCount(), Math.max(16, 2 * renderDistance + 1));
    }

    @Inject(method = "loadRenderers", at = @At("HEAD"), require = 1, allow = 1)
    private void eh$ensureCapacity(CallbackInfo ci) {
        // Блок списков — под самое высокое окно, чтобы смена дальности не выделяла заново
        int tall = Math.min(eh$range().sectionCount(), EH_MAX_TALL);
        if (theWorld == null || tall <= eh$allocatedTall) {
            return;
        }
        int renderers = EH_MAX_WIDE * EH_MAX_WIDE * tall;
        glRenderListBase = GLAllocation.generateDisplayLists(renderers * 3);
        if (occlusionEnabled) {
            IntBuffer queries = GLAllocation.createDirectIntBuffer(renderers);
            queries.clear();
            queries.position(0);
            queries.limit(renderers);
            ARBOcclusionQuery.glGenQueriesARB(queries);
            glOcclusionQueryBase = queries;
        }
        eh$allocatedTall = tall;
    }

    @Redirect(
        method = "loadRenderers",
        at = @At(
            value = "FIELD",
            target = "Lnet/minecraft/client/renderer/RenderGlobal;renderChunksTall:I",
            opcode = 181 /* PUTFIELD */),
        require = 1,
        allow = 1)
    private void eh$setTall(RenderGlobal self, int value) {
        renderChunksTall = theWorld == null || eh$range().isVanilla() ? value : eh$windowTall(renderDistanceChunks);
    }

    /** new WorldRenderer(..., row * 16, ...): ряды начинаются с minY */
    @Redirect(
        method = "loadRenderers",
        at = @At(value = "NEW", target = "net/minecraft/client/renderer/WorldRenderer"),
        require = 1,
        allow = 1)
    private WorldRenderer eh$newRenderer(World world, List tileEntities, int x, int y, int z, int glList) {
        return new WorldRenderer(world, tileEntities, x, y + eh$range().minY, z, glList);
    }

    /** Как в ванили по x и z; по высоте — окно вокруг секции камеры, прижатое к границам мира */
    @Inject(method = "markRenderersForNewPosition", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    @SuppressWarnings("unchecked")
    private void eh$markRenderersForNewPosition(int x, int y, int z, CallbackInfo ci) {
        HeightRange range = eh$range();
        if (range.isVanilla()) {
            return;
        }
        ci.cancel();
        x -= 8;
        z -= 8;
        minBlockX = minBlockY = minBlockZ = Integer.MAX_VALUE;
        maxBlockX = maxBlockY = maxBlockZ = Integer.MIN_VALUE;
        int l = renderChunksWide * 16;
        int half = l / 2;
        int tall = renderChunksTall;
        int base = Math.floorDiv(y, 16) - tall / 2;
        base = Math.max(range.minSection(), Math.min(base, range.maxSection() - tall + 1));
        for (int j1 = 0; j1 < renderChunksWide; ++j1) {
            int k1 = j1 * 16;
            int l1 = k1 + half - x;
            if (l1 < 0) {
                l1 -= l - 1;
            }
            l1 /= l;
            k1 -= l1 * l;
            minBlockX = Math.min(minBlockX, k1);
            maxBlockX = Math.max(maxBlockX, k1);
            for (int i2 = 0; i2 < renderChunksDeep; ++i2) {
                int j2 = i2 * 16;
                int k2 = j2 + half - z;
                if (k2 < 0) {
                    k2 -= l - 1;
                }
                k2 /= l;
                j2 -= k2 * l;
                minBlockZ = Math.min(minBlockZ, j2);
                maxBlockZ = Math.max(maxBlockZ, j2);
                for (int row = 0; row < tall; ++row) {
                    int ry = (base + Math.floorMod(row - base, tall)) * 16;
                    minBlockY = Math.min(minBlockY, ry);
                    maxBlockY = Math.max(maxBlockY, ry);
                    WorldRenderer renderer = worldRenderers[(i2 * renderChunksTall + row) * renderChunksWide + j1];
                    boolean wasDirty = renderer.needsUpdate;
                    renderer.setPosition(k1, ry, j2);
                    if (!wasDirty && renderer.needsUpdate) {
                        worldRenderersToUpdate.add(renderer);
                    }
                }
            }
        }
    }

    /** Ряд = section mod высота окна; секции вне окна пропускаются (их соберут, когда окно до них дойдёт) */
    @Inject(method = "markBlocksForUpdate", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    @SuppressWarnings("unchecked")
    private void eh$markBlocksForUpdate(int x1, int y1, int z1, int x2, int y2, int z2, CallbackInfo ci) {
        HeightRange range = eh$range();
        if (range.isVanilla() || worldRenderers == null) {
            return;
        }
        ci.cancel();
        int bx1 = MathHelper.bucketInt(x1, 16);
        int bz1 = MathHelper.bucketInt(z1, 16);
        int bx2 = MathHelper.bucketInt(x2, 16);
        int bz2 = MathHelper.bucketInt(z2, 16);
        int s1 = Math.max(MathHelper.bucketInt(y1, 16), range.minSection());
        int s2 = Math.min(MathHelper.bucketInt(y2, 16), range.maxSection());
        for (int bx = bx1; bx <= bx2; ++bx) {
            int ix = Math.floorMod(bx, renderChunksWide);
            for (int section = s1; section <= s2; ++section) {
                int row = Math.floorMod(section, renderChunksTall);
                for (int bz = bz1; bz <= bz2; ++bz) {
                    int iz = Math.floorMod(bz, renderChunksDeep);
                    WorldRenderer renderer = worldRenderers[(iz * renderChunksTall + row) * renderChunksWide + ix];
                    if (renderer != null && renderer.posY == section << 4 && !renderer.needsUpdate) {
                        worldRenderersToUpdate.add(renderer);
                        renderer.markDirty();
                    }
                }
            }
        }
    }
}
