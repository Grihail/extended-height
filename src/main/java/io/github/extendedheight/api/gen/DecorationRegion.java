package io.github.extendedheight.api.gen;

import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.biome.BiomeGenBase;

import io.github.extendedheight.api.HeightRange;

/**
 * Окно украшения {@link IParallelDecorator}: блоки, meta и биомы куба 2×2×2 секции, начиная с секции
 * {@code (cx, sy, cz)}; мировые координаты. Запись вне окна (и вне диапазона высот) отбрасывается, чтение вне окна
 * даёт воздух. Свет считать не нужно: библиотека посчитает его после украшения.
 * <p>
 * <b>Экспериментальное API</b> (G6, версия API 1.1.0). Объект действует только во время вызова {@code decorate}.
 */
public interface DecorationRegion {

    long seed();

    int cx();

    int sy();

    int cz();

    HeightRange range();

    /** Начало середины окна, где ставятся фичи: {@code cx * 16 + 8} */
    default int originX() {
        return (cx() << 4) + 8;
    }

    default int originY() {
        return (sy() << 4) + 8;
    }

    default int originZ() {
        return (cz() << 4) + 8;
    }

    /** Свой {@code Random} окна: сид зависит только от сида мира и {@code (cx, sy, cz)} */
    Random random();

    /** Точка внутри окна и диапазона высот */
    boolean contains(int x, int y, int z);

    Block getBlock(int x, int y, int z);

    int getMeta(int x, int y, int z);

    default boolean isAir(int x, int y, int z) {
        return getBlock(x, y, z) == Blocks.air;
    }

    /** @return false — точка вне окна, ничего не записано */
    boolean setBlock(int x, int y, int z, Block block, int meta);

    default boolean setBlock(int x, int y, int z, Block block) {
        return setBlock(x, y, z, block, 0);
    }

    /** Биом столбца (x, z) окна; вне окна — null */
    BiomeGenBase getBiome(int x, int z);

    /**
     * Тайл по NBT с ключами {@code id, x, y, z}: создаётся в главном потоке при вставке чанка, если блок в этой точке
     * его поддерживает. Повторный тайл в той же точке заменяет прежний. @return false — точка вне окна
     */
    boolean addTileEntity(NBTTagCompound tag);

    /**
     * Сущность по NBT ({@code id}, {@code Pos}, как {@code Entity.writeToNBTOptional}): создаётся в главном потоке при
     * вставке чанка. @return false — позиция вне окна или NBT без {@code Pos}
     */
    boolean spawnEntity(NBTTagCompound tag);
}
