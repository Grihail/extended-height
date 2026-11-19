package io.github.extendedheight.core.cubic;

import java.util.List;

import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/** Вход из миксинов: параметры Object, чтобы ванильные пути не грузили классы core/cubic; C5 — сервер и клиент */
public final class CubicHooks {

    private CubicHooks() {}

    // ---- мир ----

    public static Object createWorld(World world, int yLimitLog2) {
        return new CubicWorld(world, yLimitLog2);
    }

    /** C5: кубический мир клиента */
    public static Object createClientWorld(World world, int yLimitLog2, int serverVertical) {
        return new ClientCubicWorld(world, yLimitLog2, serverVertical);
    }

    public static void tick(Object cw) {
        ((CubicWorld) cw).tick();
    }

    public static void close(Object cw) {
        ((CubicWorld) cw).close();
    }

    /** Смерть в пустоте: 64 блока ниже предела Y */
    public static double voidY(Object cw) {
        int min = cw instanceof CubicWorld ? ((CubicWorld) cw).minCubeY : ((ClientCubicWorld) cw).minCubeY;
        return min * 16.0D - 64.0D;
    }

    public static boolean isCubeLoaded(Object cw, int cx, int cy, int cz) {
        if (cw instanceof ClientCubicWorld) {
            ClientCubicWorld c = (ClientCubicWorld) cw;
            return c.isValidCubeY(cy) && c.peekCube(cx, cy, cz) != null;
        }
        CubicWorld w = (CubicWorld) cw;
        return w.isValidCubeY(cy) && w.peekCube(cx, cy, cz) != null;
    }

    /** Колонка (cx, cz) и кубы minY…maxY в ней загружены */
    public static boolean cubesLoaded(Object cw, int cx, int cz, int minY, int maxY) {
        if (cw instanceof ClientCubicWorld) {
            return ((ClientCubicWorld) cw).cubesLoaded(cx, minY >> 4, cz, cx, maxY >> 4, cz);
        }
        return ((CubicWorld) cw).cubesLoaded(cx, minY >> 4, cz, cx, maxY >> 4, cz);
    }

    /** Колонка загружена (столкновения: ваниль проверяет блок на y = 64) */
    public static boolean columnLoaded(Object cw, int x, int z) {
        if (cw instanceof ClientCubicWorld) {
            return ((ClientCubicWorld) cw).peekColumn(x >> 4, z >> 4) != null;
        }
        return ((CubicWorld) cw).peekColumn(x >> 4, z >> 4) != null;
    }

    /** Сервер: y над верхним непрозрачным блоком столбика (точно в загруженном кубе); MIN_VALUE — ванильный путь */
    public static int topSolid(Object cw, int x, int z) {
        if (!(cw instanceof CubicWorld)) {
            return Integer.MIN_VALUE;
        }
        CubicWorld w = (CubicWorld) cw;
        CubicColumn col = w.column(x >> 4, z >> 4);
        int t = col == null ? CubicLight.NONE : w.light.topY(col, x & 15, z & 15);
        return t == CubicLight.NONE ? Integer.MIN_VALUE : t + 1;
    }

    /** Блок для столкновений: сервер — без подгрузки, клиент — как getBlock (у клиента подгрузки нет) */
    public static Block collisionBlock(Object cw, World w, int x, int y, int z) {
        if (cw instanceof ClientCubicWorld) {
            return w.getBlock(x, y, z);
        }
        CubicWorld cwld = (CubicWorld) cw;
        if (!cwld.isValidCubeY(y >> 4)) {
            return net.minecraft.init.Blocks.air;
        }
        Cube c = cwld.peekCube(x >> 4, y >> 4, z >> 4);
        ExtendedBlockStorage ebs = c == null ? null : c.storage();
        return ebs == null ? net.minecraft.init.Blocks.air : ebs.getBlockByExtId(x & 15, y & 15, z & 15);
    }

    public static boolean canUpdateEntity(Object cw, Entity e) {
        if (cw instanceof ClientCubicWorld) {
            return ((ClientCubicWorld) cw).canUpdateEntity(e);
        }
        return ((CubicWorld) cw).canUpdateEntity(e);
    }

    /** C5, клиент: кубы 3×3×3 вокруг точки пришли */
    public static boolean aroundLoaded(Object cw, double x, double y, double z) {
        return !(cw instanceof ClientCubicWorld) || ((ClientCubicWorld) cw).aroundLoaded(x, y, z);
    }

    // ---- колонки ----

    public static Object attachColumn(Object cw, Chunk chunk) {
        if (cw instanceof ClientCubicWorld) {
            return ((ClientCubicWorld) cw).attach(chunk);
        }
        return ((CubicWorld) cw).attach(chunk);
    }

    public static Chunk generateColumn(Object cw, int cx, int cz) {
        return ((CubicWorld) cw).generateColumn(cx, cz);
    }

    public static Chunk loadColumn(Object cw, int cx, int cz) {
        return ((CubicWorld) cw).loadColumn(cx, cz);
    }

    public static void saveColumn(Object cw, Chunk chunk) {
        ((CubicWorld) cw).saveColumn(chunk);
    }

    public static void unloadColumn(Object col) {
        CubicColumn c = (CubicColumn) col;
        if (c.client != null) {
            c.client.unloadColumn(c);
            return;
        }
        c.world.unloadColumnCubes(c);
    }

    // ---- блоки и свет ----

    public static ExtendedBlockStorage sectionRead(Object col, int cy) {
        CubicColumn c = (CubicColumn) col;
        return c.client != null ? c.client.sectionRead(c, cy) : c.world.sectionRead(c, cy);
    }

    public static ExtendedBlockStorage sectionWrite(Object col, int cy) {
        CubicColumn c = (CubicColumn) col;
        return c.client != null ? c.client.sectionRead(c, cy) : c.world.sectionWrite(c, cy);
    }

    public static ExtendedBlockStorage sectionPeek(Object col, int cy) {
        Cube c = ((CubicColumn) col).get(cy);
        return c == null ? null : c.storage();
    }

    public static boolean prepareSetBlock(Object col, int x, int y, int z, Block block) {
        CubicColumn c = (CubicColumn) col;
        if (c.client != null) {
            return c.client.prepareSetBlock(c, y, block);
        }
        return c.world.prepareSetBlock(c, x, y, z, block);
    }

    /** После func_150807_a колонки: свет по изменённой клетке (сервер) */
    public static void afterSetBlock(Object col, int x, int y, int z) {
        CubicColumn c = (CubicColumn) col;
        if (c.client == null) {
            c.world.afterSetBlock(c, x, y, z);
        }
    }

    public static boolean prepareLight(Object col, int y) {
        CubicColumn c = (CubicColumn) col;
        return c.client != null ? c.client.prepareLight(c, y) : c.world.prepareLight(c, y);
    }

    /** canBlockSeeTheSky колонки: по верху столбика кубического мира, а не по окну heightMap */
    public static boolean canSeeSky(Object col, int x, int y, int z) {
        CubicColumn c = (CubicColumn) col;
        return c.client != null ? c.client.isSky(c, x, y, z) : c.world.light.isSky(c, x, y, z);
    }

    /** getBlockLightValue колонки для куба без хранилища: небо по верху столбика; -1 — ванильный путь */
    public static int blockLightValue(Object col, int x, int y, int z, int subtracted) {
        CubicColumn c = (CubicColumn) col;
        Cube cube = c.get(y >> 4);
        if (cube != null && cube.storage() != null) {
            return -1;
        }
        boolean sky = c.client != null ? c.client.hasSky && c.client.isSky(c, x, y, z)
            : c.world.hasSky && c.world.light.isSky(c, x, y, z);
        return sky ? Math.max(0, 15 - subtracted) : 0;
    }

    /** C5, клиент: высота осадков столбика; Integer.MIN_VALUE — серверная колонка (ванильный путь) */
    public static int precipitationHeight(Object col, int x, int z) {
        CubicColumn c = (CubicColumn) col;
        return c.client == null ? Integer.MIN_VALUE : c.client.precipitationHeight(c, x & 15, z & 15);
    }

    /** World.updateLightByType: сервер — проверка клетки по правилу (true); клиент — ванильный путь (false) */
    public static boolean checkLight(Object cw, EnumSkyBlock type, int x, int y, int z) {
        if (!(cw instanceof CubicWorld)) {
            return false;
        }
        CubicWorld w = (CubicWorld) cw;
        if (w.isValidCubeY(y >> 4)) {
            w.light.check(type, x, y, z);
        }
        return true;
    }

    // ---- сущности ----

    public static void addEntity(Object col, Entity e) {
        CubicColumn c = (CubicColumn) col;
        if (c.client != null) {
            c.client.addEntity(c, e);
            return;
        }
        c.world.addEntity(c, e);
    }

    public static void removeEntity(Object col, Entity e, int cy) {
        CubicColumn c = (CubicColumn) col;
        if (c.client != null) {
            c.client.removeEntity(c, e, cy);
            return;
        }
        c.world.removeEntity(c, e, cy);
    }

    public static List entityList(Object col, int cy) {
        CubicColumn c = (CubicColumn) col;
        return c.client != null ? c.client.entityList(c, cy) : c.world.entityList(c, cy);
    }

    /** Секция AABB-запроса: без зажима в 0…15, только в пределах Y мира */
    public static int clampCubeY(Object col, int cy) {
        CubicColumn c = (CubicColumn) col;
        int min = c.client != null ? c.client.minCubeY : c.world.minCubeY;
        int max = c.client != null ? c.client.maxCubeYExcl : c.world.maxCubeYExcl;
        return Math.max(min, Math.min(max - 1, cy));
    }

    // ---- C5: клиент (рендер, туман) ----

    /** Куб клиента: 0 — не пришёл, 1 — пустой, 2 — с блоками */
    public static int clientCube(Object cw, int cx, int cy, int cz) {
        Cube c = ((ClientCubicWorld) cw).peekCube(cx, cy, cz);
        if (c == null) {
            return 0;
        }
        return c.storage() == null || c.storage()
            .isEmpty() ? 1 : 2;
    }

    public static int clientVertical(Object cw) {
        return ((ClientCubicWorld) cw).serverVertical;
    }

    public static int minCubeY(Object cw) {
        return cw instanceof ClientCubicWorld ? ((ClientCubicWorld) cw).minCubeY : ((CubicWorld) cw).minCubeY;
    }

    public static int maxCubeYExcl(Object cw) {
        return cw instanceof ClientCubicWorld ? ((ClientCubicWorld) cw).maxCubeYExcl : ((CubicWorld) cw).maxCubeYExcl;
    }

    /** C5, туман неба: {верх, низ, низ обрезан, верх обрезан} ландшафта по кубам и верху неба колонок */
    public static int[] clientTerrainSpan(Object cw, int pcx, int pcy, int pcz, int radius) {
        ClientCubicWorld c = (ClientCubicWorld) cw;
        int top = Integer.MIN_VALUE, bottom = Integer.MAX_VALUE;
        int loLayer = Integer.MAX_VALUE, hiLayer = Integer.MIN_VALUE;
        boolean loCut = false, hiCut = false;
        for (int x = pcx - radius; x <= pcx + radius; x++) {
            for (int z = pcz - radius; z <= pcz + radius; z++) {
                CubicColumn col = c.peekColumn(x, z);
                if (col == null) {
                    continue;
                }
                for (Cube cube : col.cubeList()) {
                    loLayer = Math.min(loLayer, cube.cy);
                    hiLayer = Math.max(hiLayer, cube.cy);
                    if (cube.storage() == null || cube.storage()
                        .isEmpty()) {
                        continue;
                    }
                    top = Math.max(top, (cube.cy << 4) + 16);
                    bottom = Math.min(bottom, cube.cy << 4);
                }
                int[] t = col.skyTop;
                if (t != null) {
                    for (int v : t) {
                        if (v != ClientCubicWorld.NONE) {
                            // Ландшафт есть не ниже верха неба столбика
                            top = Math.max(top, (v + 1) << 4);
                            bottom = Math.min(bottom, v << 4);
                        }
                    }
                }
            }
        }
        if (loLayer != Integer.MAX_VALUE) {
            // Ландшафт у края пришедшего слоя продолжается за ним
            if (bottom <= loLayer << 4) {
                bottom = Math.min(bottom, (loLayer - 1) << 4);
                loCut = true;
            }
            if (top >= (hiLayer << 4) + 16) {
                top = Math.max(top, (hiLayer + 2) << 4);
                hiCut = true;
            }
        }
        return new int[] { top, bottom, loCut ? 1 : 0, hiCut ? 1 : 0 };
    }

    // ---- C5: сеть сервера ----

    /** PlayerManager.markBlockForUpdate кубического мира: изменение уходит только тем, у кого есть куб */
    public static void markBlock(Object cw, int x, int y, int z) {
        ((CubicWorld) cw).players.markBlock(x, y, z);
    }

    /** PlayerManager.updatePlayerInstances: накопленные изменения блоков — игрокам */
    public static void flushBlockChanges(Object cw) {
        ((CubicWorld) cw).players.flushChanges();
    }

    // ---- режим без подгрузки ----

    public static void beginNoLoad() {
        CubicAccess.beginNoLoad();
    }

    public static void endNoLoad() {
        CubicAccess.endNoLoad();
    }
}
