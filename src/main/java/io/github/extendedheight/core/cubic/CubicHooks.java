package io.github.extendedheight.core.cubic;

import java.util.List;

import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/** Вход из миксинов: параметры Object, чтобы ванильные пути не грузили классы core/cubic */
public final class CubicHooks {

    private CubicHooks() {}

    // ---- мир ----

    public static Object createWorld(World world, int yLimitLog2) {
        return new CubicWorld(world, yLimitLog2);
    }

    public static void tick(Object cw) {
        ((CubicWorld) cw).tick();
    }

    public static void close(Object cw) {
        ((CubicWorld) cw).close();
    }

    /** Смерть в пустоте: 64 блока ниже предела Y */
    public static double voidY(Object cw) {
        return ((CubicWorld) cw).minCubeY * 16.0D - 64.0D;
    }

    public static boolean isCubeLoaded(Object cw, int cx, int cy, int cz) {
        CubicWorld w = (CubicWorld) cw;
        return w.isValidCubeY(cy) && w.peekCube(cx, cy, cz) != null;
    }

    /** Колонка (cx, cz) и кубы minY…maxY в ней загружены */
    public static boolean cubesLoaded(Object cw, int cx, int cz, int minY, int maxY) {
        return ((CubicWorld) cw).cubesLoaded(cx, minY >> 4, cz, cx, maxY >> 4, cz);
    }

    public static boolean canUpdateEntity(Object cw, Entity e) {
        return ((CubicWorld) cw).canUpdateEntity(e);
    }

    // ---- колонки ----

    public static Object attachColumn(Object cw, Chunk chunk) {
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
        c.world.unloadColumnCubes(c);
    }

    // ---- блоки и свет ----

    public static ExtendedBlockStorage sectionRead(Object col, int cy) {
        CubicColumn c = (CubicColumn) col;
        return c.world.sectionRead(c, cy);
    }

    public static ExtendedBlockStorage sectionWrite(Object col, int cy) {
        CubicColumn c = (CubicColumn) col;
        return c.world.sectionWrite(c, cy);
    }

    public static ExtendedBlockStorage sectionPeek(Object col, int cy) {
        Cube c = ((CubicColumn) col).get(cy);
        return c == null ? null : c.storage();
    }

    public static boolean prepareSetBlock(Object col, int x, int y, int z, Block block) {
        CubicColumn c = (CubicColumn) col;
        return c.world.prepareSetBlock(c, x, y, z, block);
    }

    /** После func_150807_a колонки: свет по изменённой клетке */
    public static void afterSetBlock(Object col, int x, int y, int z) {
        CubicColumn c = (CubicColumn) col;
        c.world.afterSetBlock(c, x, y, z);
    }

    public static boolean prepareLight(Object col, int y) {
        CubicColumn c = (CubicColumn) col;
        return c.world.prepareLight(c, y);
    }

    /** canBlockSeeTheSky колонки: по верху столбика кубического мира, а не по окну heightMap */
    public static boolean canSeeSky(Object col, int x, int y, int z) {
        CubicColumn c = (CubicColumn) col;
        return c.world.light.isSky(c, x, y, z);
    }

    /** getBlockLightValue колонки для куба без хранилища: небо по верху столбика; -1 — ванильный путь */
    public static int blockLightValue(Object col, int x, int y, int z, int subtracted) {
        CubicColumn c = (CubicColumn) col;
        Cube cube = c.get(y >> 4);
        if (cube != null && cube.storage() != null) {
            return -1;
        }
        if (!c.world.hasSky || !c.world.light.isSky(c, x, y, z)) {
            return 0;
        }
        return Math.max(0, 15 - subtracted);
    }

    /** World.updateLightByType в кубическом мире: только проверка клетки по правилу, пересвет — кубами */
    public static void checkLight(Object cw, EnumSkyBlock type, int x, int y, int z) {
        CubicWorld w = (CubicWorld) cw;
        if (w.isValidCubeY(y >> 4)) {
            w.light.check(type, x, y, z);
        }
    }

    // ---- сущности ----

    public static void addEntity(Object col, Entity e) {
        CubicColumn c = (CubicColumn) col;
        c.world.addEntity(c, e);
    }

    public static void removeEntity(Object col, Entity e, int cy) {
        CubicColumn c = (CubicColumn) col;
        c.world.removeEntity(c, e, cy);
    }

    public static List entityList(Object col, int cy) {
        CubicColumn c = (CubicColumn) col;
        return c.world.entityList(c, cy);
    }

    /** Секция AABB-запроса: без зажима в 0…15, только в пределах Y мира */
    public static int clampCubeY(Object col, int cy) {
        CubicWorld w = ((CubicColumn) col).world;
        return Math.max(w.minCubeY, Math.min(w.maxCubeYExcl - 1, cy));
    }

    // ---- режим без подгрузки ----

    public static void beginNoLoad() {
        CubicAccess.beginNoLoad();
    }

    public static void endNoLoad() {
        CubicAccess.endNoLoad();
    }
}
