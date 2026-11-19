package io.github.extendedheight.api.gen;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.WorldType;

import io.github.extendedheight.core.CubicRegistry;
import io.github.extendedheight.core.ICubicWorld;

/** Кубические миры: весь Y для своего кода, чужие видят 0…255; <b>экспериментальное API</b> (C2) */
public final class CubicWorlds {

    private CubicWorlds() {}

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

    /** Экспериментальное (C6): держать куб загруженным тикетом Forge; колонка тоже встаёт в тикет */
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
