package io.github.extendedheight.mixins.early.client;

import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.GLAllocation;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.RenderList;
import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.renderer.culling.ICamera;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.MathHelper;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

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
import io.github.extendedheight.client.CubeRebuild;
import io.github.extendedheight.client.RenderStats;
import io.github.extendedheight.client.SkyFog;
import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.IRendererWait;
import io.github.extendedheight.core.RenderDistanceLimit;
import io.github.extendedheight.core.cubic.CubicHooks;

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
    @Shadow
    private RenderList[] allRenderLists;

    /** Кубический мир: группы списков по 1024 и по Y — до 2×2×2, ванильных 4 мало */
    @Inject(method = "renderSortedRenderers", at = @At("HEAD"), require = 0, allow = 1)
    private void eh$moreRenderLists(int from, int to, int pass, double partialTicks,
        CallbackInfoReturnable<Integer> cir) {
        if (allRenderLists.length < 8 && eh$cubic() != null) {
            RenderList[] lists = Arrays.copyOf(allRenderLists, 8);
            for (int i = allRenderLists.length; i < lists.length; i++) {
                lists[i] = new RenderList();
            }
            allRenderLists = lists;
        }
    }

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

    /** C5: кубический мир клиента (ClientCubicWorld) или null */
    @Unique
    private Object eh$cubic() {
        return theWorld == null ? null : ((ICubicWorld) theWorld).eh$cubic();
    }

    /** Мир с окном рендера по высоте: расширенный или кубический */
    @Unique
    private boolean eh$tall() {
        return theWorld != null && (!eh$range().isVanilla() || eh$cubic() != null);
    }

    /** Сколько ближайших кандидатов отбирается за проход очереди */
    @Unique
    private static final int EH_REBUILD_PICK = 48;
    /** Вне пирамиды видимости: ключ сдвигается за все видимые (квадрат расстояния не больше ~60 000) */
    @Unique
    private static final float EH_OUT_OF_VIEW_OFFSET = 1.0e7F;
    /** Ближе этого (квадрат, 1,5 секции) рендерер собирается как видимый: камера рядом, поворот мгновенный */
    @Unique
    private static final float EH_NEAR_SQ = 24.0F * 24.0F;

    @Unique
    private final WorldRenderer[] eh$pick = new WorldRenderer[EH_REBUILD_PICK];
    @Unique
    private final float[] eh$pickKey = new float[EH_REBUILD_PICK];

    /** Пересборка по бюджету времени: ближние и видимые первыми, без ванильной сборки всех ближних за один кадр */
    @Inject(method = "updateRenderers", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void eh$updateRenderers(EntityLivingBase viewer, boolean force, CallbackInfoReturnable<Boolean> cir) {
        eh$updateStart = 0;
        if (force || !eh$tall()) {
            return;
        }
        RenderStats.updateCalls++;
        long start = System.nanoTime();
        if (RenderStats.VANILLA_REBUILDS) {
            eh$updateStart = start;
            return;
        }
        boolean empty = eh$rebuildWithBudget(viewer);
        // Один проход за кадр: ванильный цикл «собирать до срока кадра» при ограничении FPS съедал весь кадр
        cir.setReturnValue(RenderStats.OLD_REBUILD ? empty : true);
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

    /** Прошлый вызов (раз в кадр), сглаженный кадр, нс, и номер кадра */
    @Unique
    private long eh$lastCall;
    @Unique
    private long eh$frameNanos = 8_000_000L;
    @Unique
    private int eh$frame;

    /** Сколько ждать соседний чанк перед сборкой секции без него, нс */
    @Unique
    private static final long EH_NEIGHBOR_WAIT_NS = 1_000_000_000L;
    /**
     * По столбцу окна (x mod ширина, z mod глубина): кадр проверки, ждёт ли, его чанк и начало ожидания (0 — не ждёт)
     */
    @Unique
    private int[] eh$colFrame = new int[0];
    @Unique
    private boolean[] eh$colWait = new boolean[0];
    @Unique
    private long[] eh$colKey = new long[0];
    @Unique
    private long[] eh$colSince = new long[0];
    @Unique
    private int eh$pcx, eh$pcz;
    @Unique
    private long eh$now;

    /** Бюджет — четверть сглаженного кадра, от 0,5 до 4 мс */
    @Unique
    private long eh$budget(long start) {
        if (eh$lastCall != 0) {
            eh$frameNanos += (Math.min(start - eh$lastCall, 100_000_000L) - eh$frameNanos) / 16;
        }
        eh$lastCall = start;
        return Math.max(500_000L, Math.min(4_000_000L, eh$frameNanos / 4));
    }

    @Unique
    @SuppressWarnings("unchecked")
    private boolean eh$rebuildWithBudget(EntityLivingBase viewer) {
        long start = System.nanoTime();
        long budget = eh$budget(start);
        eh$frame++;
        int cols = renderChunksWide * renderChunksDeep;
        if (eh$colFrame.length < cols) {
            eh$colFrame = new int[cols];
            eh$colWait = new boolean[cols];
            eh$colKey = new long[cols];
            eh$colSince = new long[cols];
        }
        eh$pcx = MathHelper.floor_double(viewer.posX) >> 4;
        eh$pcz = MathHelper.floor_double(viewer.posZ) >> 4;
        eh$pcy = MathHelper.floor_double(viewer.posY) >> 4;
        eh$frameCubic = eh$cubic();
        eh$frameV = eh$frameCubic == null ? 0 : eh$cubicV();
        eh$now = start;
        eh$emptyChecks = 0;
        if (eh$frameCubic != eh$lastCubic) {
            eh$lastCubic = eh$frameCubic;
            CubeRebuild.reset();
        }
        if (eh$frameCubic != null) {
            // C6: собранные без соседа рядом с камерой — заново, дальние пометки забываются
            CubeRebuild.onCamera(theWorld, eh$frameCubic, eh$pcx, eh$pcy, eh$pcz, renderDistanceChunks, eh$frameV);
        }
        List<WorldRenderer> queue = worldRenderersToUpdate;
        boolean timeLeft = true;
        boolean first = true;
        while (timeLeft) {
            long scan0 = System.nanoTime();
            int picked = eh$pickNearest(queue, viewer);
            CubeRebuild.scanNanos += System.nanoTime() - scan0;
            CubeRebuild.queueSum += queue.size();
            if (picked == 0) {
                if (eh$frameCubic != null) {
                    // C5: рендереры незагруженных кубов сняты с очереди
                    queue.removeIf(r -> r == null || !r.needsUpdate);
                }
                break;
            }
            for (int i = 0; i < picked; i++) {
                if (!first && System.nanoTime() - start > budget) {
                    timeLeft = false;
                    break;
                }
                WorldRenderer renderer = eh$pick[i];
                first = false;
                long b0 = System.nanoTime();
                renderer.updateRenderer(viewer);
                CubeRebuild.buildNanos += System.nanoTime() - b0;
                CubeRebuild.builds++;
                renderer.needsUpdate = false;
                if (eh$frameCubic != null) {
                    CubeRebuild.onBuilt(eh$frameCubic, renderer.posX >> 4, renderer.posY >> 4, renderer.posZ >> 4);
                }
            }
            // Собранные и пустые места убираются из очереди
            int w = 0;
            for (int r = 0, size = queue.size(); r < size; r++) {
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

    /** Столбец ждёт соседний по стороне чанк внутри дальности (не дольше секунды); раз в кадр на столбец */
    @Unique
    private boolean eh$columnWaits(int cx, int cz) {
        int slot = Math.floorMod(cz, renderChunksDeep) * renderChunksWide + Math.floorMod(cx, renderChunksWide);
        if (eh$colFrame[slot] == eh$frame) {
            return eh$colWait[slot];
        }
        eh$colFrame[slot] = eh$frame;
        long key = (long) cx << 32 | cz & 0xFFFFFFFFL;
        if (eh$colKey[slot] != key) {
            eh$colKey[slot] = key;
            eh$colSince[slot] = 0;
        }
        int reach = renderDistanceChunks;
        boolean missing = false;
        for (int d = 0; d < 4 && !missing; d++) {
            int nx = cx + (d == 0 ? 1 : d == 1 ? -1 : 0), nz = cz + (d == 2 ? 1 : d == 3 ? -1 : 0);
            missing = Math.max(Math.abs(nx - eh$pcx), Math.abs(nz - eh$pcz)) <= reach
                && theWorld.getChunkFromChunkCoords(nx, nz)
                    .isEmpty();
        }
        if (!missing) {
            eh$colSince[slot] = 0;
        } else if (eh$colSince[slot] == 0) {
            eh$colSince[slot] = eh$now;
        }
        boolean wait = missing && eh$now - eh$colSince[slot] < EH_NEIGHBOR_WAIT_NS;
        if (wait) {
            RenderStats.deferred++;
        }
        eh$colWait[slot] = wait;
        return wait;
    }

    /** C5: ближе этого (квадрат, 32 блока) рендерер куба не ждёт соседей */
    @Unique
    private static final float EH_NO_WAIT_SQ = 32.0F * 32.0F;

    /** C6: кубический мир прошлого кадра: сменился — пометки сборки сбрасываются */
    @Unique
    private Object eh$lastCubic;

    /** C5: кубический мир этого кадра пересборки, вертикальная дальность и куб камеры */
    @Unique
    private Object eh$frameCubic;
    @Unique
    private int eh$frameV, eh$pcy;

    /** C5: соседний по грани куб внутри дальности ещё не пришёл — ждём не дольше секунды (как соседний чанк) */
    @Unique
    private boolean eh$cubeWaits(WorldRenderer r, int cx, int cy, int cz) {
        boolean missing = false;
        for (int d = 0; d < 6 && !missing; d++) {
            int nx = cx + (d == 0 ? 1 : d == 1 ? -1 : 0);
            int ny = cy + (d == 2 ? 1 : d == 3 ? -1 : 0);
            int nz = cz + (d == 4 ? 1 : d == 5 ? -1 : 0);
            missing = Math.max(Math.abs(nx - eh$pcx), Math.abs(nz - eh$pcz)) <= renderDistanceChunks
                && Math.abs(ny - eh$pcy) <= eh$frameV
                && CubicHooks.clientCube(eh$frameCubic, nx, ny, nz) == 0;
        }
        // C7: начало ожидания — поле рендерера (общая карта чистилась при 8192 ждущих и ожидание не кончалось)
        IRendererWait w = (IRendererWait) r;
        if (!missing) {
            w.eh$setWaitSince(0);
            return false;
        }
        long since = w.eh$waitSince();
        if (since == 0) {
            w.eh$setWaitSince(eh$now);
            since = eh$now;
        }
        boolean wait = eh$now - since < EH_NEIGHBOR_WAIT_NS;
        if (wait) {
            RenderStats.deferred++;
        } else {
            w.eh$setWaitSince(0);
        }
        return wait;
    }

    /** Через столько кадров проверка кубов рендерера повторяется (сдвиг рендерера сбрасывает её сразу) */
    @Unique
    private static final int EH_RECHECK_FRAMES = 8;

    /** Проверок «геометрии нет» за кадр не больше: первый кадр после входа не застывает */
    @Unique
    private static final int EH_EMPTY_CHECKS = 1000;
    @Unique
    private int eh$emptyChecks;

    /** Рендерер куба без геометрии помечается собранным пустым (как после ванильной сборки) */
    @Unique
    private boolean eh$emptyNow(WorldRenderer r, IRendererWait w, int cx, int cy, int cz) {
        if (RenderStats.OLD_REBUILD || w.eh$emptyCheck() != 0
            || !r.tileEntityRenderers.isEmpty()
            || eh$emptyChecks >= EH_EMPTY_CHECKS
            || cx == eh$pcx && cy == eh$pcy && cz == eh$pcz) {
            return false;
        }
        eh$emptyChecks++;
        int result = CubeRebuild.noGeometry(eh$frameCubic, cx, cy, cz);
        if (result == 0) {
            // Не все соседи пришли: проверка позже
            return false;
        }
        w.eh$setEmptyCheck(result);
        if (result != 1) {
            return false;
        }
        w.eh$builtEmpty();
        w.eh$setWaitSince(0);
        CubeRebuild.onBuilt(eh$frameCubic, cx, cy, cz);
        return true;
    }

    /** Ближайшие по ключу рендереры очереди в eh$pick: сначала видимые по расстоянию, потом остальные */
    @Unique
    private int eh$pickNearest(List<WorldRenderer> queue, EntityLivingBase viewer) {
        int count = 0;
        for (int r = 0, n = queue.size(); r < n; r++) {
            WorldRenderer renderer = queue.get(r);
            if (renderer == null || !renderer.needsUpdate) {
                continue;
            }
            // Соседний чанк ещё не пришёл: собрали бы сейчас и ещё раз после него
            if (!RenderStats.OLD_REBUILD && eh$columnWaits(renderer.posX >> 4, renderer.posZ >> 4)) {
                continue;
            }
            if (eh$frameCubic != null) {
                // Проверка кубов — раз в несколько кадров на рендерер: обход очереди в тысячи рендереров был дороже
                // сборки
                IRendererWait w = (IRendererWait) renderer;
                int checked = w.eh$checkFrame();
                if (checked >= 0 && eh$frame - checked < EH_RECHECK_FRAMES) {
                    if (w.eh$checkWait()) {
                        continue;
                    }
                } else {
                    // C5: куб не пришёл — «не загружено», не воздух: не рисуем и не собираем
                    int cx = renderer.posX >> 4, cy = renderer.posY >> 4, cz = renderer.posZ >> 4;
                    if (CubicHooks.clientCube(eh$frameCubic, cx, cy, cz) == 0) {
                        renderer.setDontDraw();
                        renderer.needsUpdate = false;
                        w.eh$setWaitSince(0);
                        continue;
                    }
                    // Куб без геометрии (воздух, камень под камнем) — собран сразу, без ванильного прохода по блокам
                    if (eh$emptyNow(renderer, w, cx, cy, cz)) {
                        continue;
                    }
                    // Ближе 2 кубов соседей не ждём: дыра у камеры хуже лишней сборки
                    boolean wait = renderer.distanceToEntitySquared(viewer) > EH_NO_WAIT_SQ
                        && eh$cubeWaits(renderer, cx, cy, cz);
                    w.eh$setCheck(eh$frame, wait);
                    if (wait) {
                        continue;
                    }
                }
            }
            float key = renderer.distanceToEntitySquared(viewer);
            if (RenderStats.OLD_REBUILD) {
                key *= renderer.isInFrustum ? 1.0F : 4.0F;
            } else if (!renderer.isInFrustum && key > EH_NEAR_SQ) {
                key += EH_OUT_OF_VIEW_OFFSET;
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
    /** Кадр расширенного мира с камерой */
    @Unique
    private boolean eh$extendedFrame;
    @Unique
    private double eh$eyeX, eh$eyeY, eh$eyeZ;
    @Unique
    private float eh$fogFarSq;

    /** Перед проверкой видимости: можно ли в этом кадре не рисовать рендереры за туманом */
    @Inject(method = "clipRenderersByFrustum", at = @At("HEAD"), require = 1, allow = 1)
    private void eh$prepareFogCull(ICamera camera, float partialTicks, CallbackInfo ci) {
        eh$fogCull = false;
        eh$extendedFrame = eh$tall() && mc.renderViewEntity != null;
        if (!eh$extendedFrame) {
            return;
        }
        EntityLivingBase view = mc.renderViewEntity;
        eh$eyeX = view.lastTickPosX + (view.posX - view.lastTickPosX) * partialTicks;
        eh$eyeY = view.lastTickPosY + (view.posY - view.lastTickPosY) * partialTicks;
        eh$eyeZ = view.lastTickPosZ + (view.posZ - view.lastTickPosZ) * partialTicks;
        if (mc.gameSettings.renderDistanceChunks < 4 || RenderStats.VANILLA_SKY
            || !GLContext.getCapabilities().GL_NV_fog_distance) {
            return;
        }
        eh$fogUp = SkyFog.up() >= EH_FOG_CULL_SKY;
        eh$fogDown = SkyFog.down() >= EH_FOG_CULL_SKY;
        if (!eh$fogUp && !eh$fogDown) {
            return;
        }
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

    /** После проверки пирамиды: туман, видимость грязных пустых, счёт дыр для стенда */
    @Inject(method = "clipRenderersByFrustum", at = @At("TAIL"), require = 1, allow = 1)
    private void eh$afterClip(ICamera camera, float partialTicks, CallbackInfo ci) {
        if (!eh$extendedFrame) {
            return;
        }
        boolean viewFirst = !RenderStats.OLD_REBUILD;
        for (WorldRenderer r : worldRenderers) {
            if (viewFirst && r.needsUpdate && r.skipAllRenderPasses()) {
                // Собранный пустым ваниль больше не проверяет; пришёл чанк — порядок сборки должен знать видимость
                r.isInFrustum = !(eh$fogCull && eh$hiddenInFog(r))
                    && camera.isBoundingBoxInFrustum(r.rendererBoundingBox);
            } else if (eh$fogCull && r.isInFrustum && eh$hiddenInFog(r)) {
                // Видимые с прошлых проверок, но уже ушедшие за туман, тоже не рисуются
                r.isInFrustum = false;
            }
        }
        if (RenderStats.trackHoles) {
            eh$countHoles(camera);
        }
    }

    /** Стенд: дыры — непустые секции в пирамиде (своя проверка), у которых ещё нет собранной геометрии */
    @Unique
    private void eh$countHoles(ICamera camera) {
        HeightRange range = eh$range();
        Object cubic = eh$cubic();
        EntityLivingBase view = mc.renderViewEntity;
        float far = renderDistanceChunks * 16.0F;
        int holes = 0;
        float nearest = Float.MAX_VALUE;
        for (WorldRenderer r : worldRenderers) {
            if (!r.needsUpdate || !r.skipRenderPass[0] || !r.skipRenderPass[1]) {
                continue;
            }
            float d = (float) Math.sqrt(r.distanceToEntitySquared(view));
            if (d > far || !camera.isBoundingBoxInFrustum(r.rendererBoundingBox)) {
                continue;
            }
            if (cubic != null) {
                // C5: дыра — пришедший непустой куб без геометрии
                if (CubicHooks.clientCube(cubic, r.posX >> 4, r.posY >> 4, r.posZ >> 4) == 2) {
                    holes++;
                    nearest = Math.min(nearest, d);
                }
                continue;
            }
            Chunk c = theWorld.getChunkFromChunkCoords(r.posX >> 4, r.posZ >> 4);
            ExtendedBlockStorage[] storage = c.getBlockStorageArray();
            int index = range.sectionIndex(r.posY);
            if (index < 0 || index >= storage.length || storage[index] == null || storage[index].isEmpty()) {
                continue;
            }
            holes++;
            nearest = Math.min(nearest, d);
        }
        RenderStats.holes = holes;
        RenderStats.nearestHole = holes == 0 ? -1 : nearest;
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
        return RenderDistanceLimit.clamp(eh$tall(), settings.renderDistanceChunks);
    }

    /** C5: вертикальная дальность кубического мира — не больше дальности сервера */
    @Unique
    private int eh$cubicV() {
        return Math.max(1, Math.min(renderDistanceChunks, CubicHooks.clientVertical(eh$cubic())));
    }

    /** Рядов в окне: 2 * дальность + 1, не меньше ванильных 16 и не больше секций мира; кубы — 2V + 1 */
    @Unique
    private int eh$windowTall(int renderDistance) {
        if (eh$cubic() != null) {
            return Math.min(EH_MAX_TALL, 2 * eh$cubicV() + 1);
        }
        return Math.min(eh$range().sectionCount(), Math.max(16, 2 * renderDistance + 1));
    }

    /** C5: первая секция окна рендера по высоте (для отсечения пометок вне окна) */
    @Unique
    private int eh$windowBase;

    @Inject(method = "loadRenderers", at = @At("HEAD"), require = 1, allow = 1)
    private void eh$ensureCapacity(CallbackInfo ci) {
        // Блок списков — под самое высокое окно, чтобы смена дальности не выделяла заново
        int tall = eh$cubic() != null ? EH_MAX_TALL : Math.min(eh$range().sectionCount(), EH_MAX_TALL);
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
        renderChunksTall = !eh$tall() ? value : eh$windowTall(renderDistanceChunks);
    }

    /** new WorldRenderer(..., row * 16, ...): ряды начинаются с minY */
    @Redirect(
        method = "loadRenderers",
        at = @At(value = "NEW", target = "net/minecraft/client/renderer/WorldRenderer"),
        require = 1,
        allow = 1)
    private WorldRenderer eh$newRenderer(World world, List tileEntities, int x, int y, int z, int glList) {
        return new WorldRenderer(world, tileEntities, x, y + (eh$cubic() != null ? 0 : eh$range().minY), z, glList);
    }

    /** Как в ванили по x и z; по высоте — окно вокруг секции камеры, прижатое к границам мира */
    @Inject(method = "markRenderersForNewPosition", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    @SuppressWarnings("unchecked")
    private void eh$markRenderersForNewPosition(int x, int y, int z, CallbackInfo ci) {
        HeightRange range = eh$range();
        Object cubic = eh$cubic();
        if (range.isVanilla() && cubic == null) {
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
        if (cubic != null) {
            // C5: окно не прижимается к границам — только к пределу Y кубического мира
            base = Math.max(CubicHooks.minCubeY(cubic), Math.min(base, CubicHooks.maxCubeYExcl(cubic) - tall));
        } else {
            base = Math.max(range.minSection(), Math.min(base, range.maxSection() - tall + 1));
        }
        eh$windowBase = base;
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
        Object cubic = eh$cubic();
        if (range.isVanilla() && cubic == null || worldRenderers == null) {
            return;
        }
        ci.cancel();
        int bx1 = MathHelper.bucketInt(x1, 16);
        int bz1 = MathHelper.bucketInt(z1, 16);
        int bx2 = MathHelper.bucketInt(x2, 16);
        int bz2 = MathHelper.bucketInt(z2, 16);
        int s1, s2;
        if (cubic != null) {
            // C5: только секции окна рендера (диапазон пометки бывает огромным)
            s1 = Math.max(MathHelper.bucketInt(y1, 16), eh$windowBase);
            s2 = Math.min(MathHelper.bucketInt(y2, 16), eh$windowBase + renderChunksTall - 1);
        } else {
            s1 = Math.max(MathHelper.bucketInt(y1, 16), range.minSection());
            s2 = Math.min(MathHelper.bucketInt(y2, 16), range.maxSection());
        }
        // Стенд: столбец целиком — пришёл чанк, иначе — изменение блока или света
        boolean column = y2 - y1 > 64;
        if (column) {
            RenderStats.markColumn++;
        } else {
            RenderStats.markSmall++;
        }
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
                        if (column) {
                            RenderStats.dirtyColumn++;
                        } else {
                            RenderStats.dirtySmall++;
                        }
                    }
                }
            }
        }
    }
}
