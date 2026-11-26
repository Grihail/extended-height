package io.github.extendedheight.core;

import net.minecraft.block.Block;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/** Блок по id хранилища через плоскую таблицу вместо реестра FML; таблица своя на каждый мир */
public final class BlockById {

    private static Block[] table = new Block[4096];
    private static Object owner;

    private BlockById() {}

    /** Новый мир — новая таблица (id блоков могли переназначиться при входе) */
    public static void forWorld(Object world) {
        if (world != owner) {
            owner = world;
            table = new Block[4096];
        }
    }

    /** Блок хранилища в точке (x, y, z внутри куба) */
    public static Block get(ExtendedBlockStorage ebs, int x, int y, int z) {
        int i = y << 8 | z << 4 | x;
        int id = ebs.getBlockLSBArray()[i] & 255;
        NibbleArray msb = ebs.getBlockMSBArray();
        if (msb != null) {
            id |= msb.get(x, y, z) << 8;
        }
        Block[] t = table;
        Block b = t[id];
        if (b == null) {
            t[id] = b = Block.getBlockById(id);
        }
        return b;
    }
}
