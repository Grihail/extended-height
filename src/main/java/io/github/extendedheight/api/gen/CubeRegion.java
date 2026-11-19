package io.github.extendedheight.api.gen;

import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.biome.BiomeGenBase;

/** Окно украшения 2×2×2 куба, мировые координаты; <b>экспериментальное API</b> (C3), см. generator-guide.md */
public interface CubeRegion {

    long seed();

    int cx();

    int cy();

    int cz();

    default int originX() {
        return (cx() << 4) + 8;
    }

    default int originY() {
        return (cy() << 4) + 8;
    }

    default int originZ() {
        return (cz() << 4) + 8;
    }

    /** Свой {@code Random} окна: сид зависит только от сида мира и {@code (cx, cy, cz)} */
    Random random();

    /** Точка внутри окна */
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

    /** Тайл по NBT с ключами {@code id, x, y, z}: создаётся в главном потоке при вставке куба */
    boolean addTileEntity(NBTTagCompound tag);

    /** Сущность по NBT ({@code id}, {@code Pos}): создаётся в главном потоке при вставке куба */
    boolean spawnEntity(NBTTagCompound tag);

    /** Запланированный тик блока через {@code delay} тиков после вставки куба; false — точка вне окна */
    boolean scheduleBlockUpdate(int x, int y, int z, Block block, int delay);
}
