package io.github.extendedheight.api.gen;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.WorldType;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.core.CubicRegistry;
import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.YBounds;

/** Кубические миры: весь Y для своего кода, чужие видят 0…255; <b>экспериментальное API</b> (C2) */
public final class CubicWorlds {

    /** Экспериментальное (API 1.1): режим мира */
    public enum Mode {
        /** Ванильная высота 0…255 */
        VANILLA,
        /** Фиксированный расширенный диапазон (ExtendedHeight.getRange) */
        FIXED,
        /** Кубический мир: весь Y до предела ±2^25 */
        CUBIC
    }

    private CubicWorlds() {}

    /** Экспериментальное (API 1.1): режим мира, сервер и клиент */
    public static Mode mode(World world) {
        if (isCubic(world)) {
            return Mode.CUBIC;
        }
        return ExtendedHeight.isExtended(world) ? Mode.FIXED : Mode.VANILLA;
    }

    /** Экспериментальное (API 1.1): настоящий нижний y мира; у кубического — предел, а не окно 0…255 */
    public static int minY(World world) {
        return YBounds.minY(world);
    }

    /** Экспериментальное (API 1.1): настоящий верхний y мира (включительно); у кубического — предел */
    public static int maxY(World world) {
        return YBounds.maxYExcl(world) - 1;
    }

    /** Запросить кубический режим для измерения; звать до создания измерения (pre-init/init) */
    public static void registerCubic(int dimensionId) {
        CubicRegistry.register(dimensionId);
    }

    /** Экспериментальное (C5): верхний мир (измерение 0) миров этого типа — кубический; звать в pre-init */
    public static void registerCubic(WorldType worldType) {
        CubicRegistry.register(worldType);
    }

    /** Мир кубический: сервер и, с C5, клиент */
    public static boolean isCubic(World world) {
        return world instanceof ICubicWorld && ((ICubicWorld) world).eh$cubic() != null;
    }

    /** Куб загружен; без подгрузки и генерации */
    public static boolean isCubeLoaded(World world, int cx, int cy, int cz) {
        return isCubic(world) && io.github.extendedheight.core.cubic.CubicAccess.isCubeLoaded(world, cx, cy, cz);
    }

    /** Блок без подгрузки: незагруженное — воздух */
    public static Block peekBlock(World world, int x, int y, int z) {
        if (!isCubic(world)) {
            return world.blockExists(x, y, z) ? world.getBlock(x, y, z) : Blocks.air;
        }
        return io.github.extendedheight.core.cubic.CubicAccess.peekBlock(world, x, y, z);
    }

    /** Meta без подгрузки: незагруженное — 0 */
    public static int peekMeta(World world, int x, int y, int z) {
        if (!isCubic(world)) {
            return world.blockExists(x, y, z) ? world.getBlockMetadata(x, y, z) : 0;
        }
        return io.github.extendedheight.core.cubic.CubicAccess.peekMeta(world, x, y, z);
    }

    /** Явная синхронная подгрузка куба с диска, главный поток; false — куб не сгенерирован */
    public static boolean loadCube(World world, int cx, int cy, int cz) {
        return isCubic(world) && io.github.extendedheight.core.cubic.CubicAccess.loadCube(world, cx, cy, cz);
    }

    /** Экспериментальное (C6): держать куб тикетом Forge; колонка тоже в тикете, в некубическом мире — она целиком */
    public static void forceCube(net.minecraftforge.common.ForgeChunkManager.Ticket ticket, int cx, int cy, int cz) {
        io.github.extendedheight.core.cubic.CubicTickets.forceCube(ticket, cx, cy, cz);
    }

    /** Экспериментальное (C6): отпустить куб; колонка уходит из тикета, если её кубов в нём не осталось */
    public static void unforceCube(net.minecraftforge.common.ForgeChunkManager.Ticket ticket, int cx, int cy, int cz) {
        io.github.extendedheight.core.cubic.CubicTickets.unforceCube(ticket, cx, cy, cz);
    }

    /** Экспериментальное (C6): y над верхним непрозрачным блоком столбика без подгрузки; MIN_VALUE — неизвестно */
    public static int surfaceTop(World world, int x, int z) {
        return isCubic(world) ? io.github.extendedheight.core.cubic.CubicAccess.surfaceTop(world, x, z)
            : Integer.MIN_VALUE;
    }
}
