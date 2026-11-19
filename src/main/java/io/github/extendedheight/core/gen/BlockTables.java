package io.github.extendedheight.core.gen;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/** Свойства блоков по id для рабочих потоков: без реестра и вызовов на каждый блок; сброс при остановке сервера */
public final class BlockTables {

    /** Признаки id: не воздух, случайный тик (как в removeInvalidBlocks) */
    static final int NON_AIR = 1, TICKS = 2;

    private static volatile BlockTables current;

    final Block[] blocks = new Block[4096];
    /** Сырая непрозрачность и свечение (без координат) */
    final int[] opacity = new int[4096], emission = new int[4096];
    /** Действующая непрозрачность по правилу computeLightValue, 1..15; 15 — свет не проходит */
    final byte[] eff = new byte[4096];
    final byte[] flags = new byte[4096];

    private BlockTables() {
        for (int id = 0; id < 4096; id++) {
            Block b = Block.getBlockById(id);
            blocks[id] = b;
            int op = b.getLightOpacity(), em = b.getLightValue();
            opacity[id] = op;
            emission[id] = em;
            eff[id] = (byte) (op >= 15 && em > 0 ? 1 : Math.max(1, Math.min(15, op)));
            if (b != Blocks.air) {
                flags[id] = (byte) (NON_AIR | (b.getTickRandomly() ? TICKS : 0));
            }
        }
    }

    static BlockTables get() {
        BlockTables t = current;
        if (t == null) {
            current = t = new BlockTables();
        }
        return t;
    }

    /** Остановка сервера: id блоков следующего мира могут быть другими */
    static void reset() {
        current = null;
    }

    /** Кубический конвейер (C3): блок по id без реестра */
    public static Block[] blocksById() {
        return get().blocks;
    }

    /** Кубический конвейер: id блока хранилища по индексу y << 8 | z << 4 | x */
    public static int blockId(ExtendedBlockStorage ebs, int i) {
        return id(ebs, i);
    }

    /** Свет кубов (C4): действующая непрозрачность по id, 1…15 (только чтение) */
    public static byte[] effTable() {
        return get().eff;
    }

    /** Свет кубов: сырая непрозрачность по id (только чтение) */
    public static int[] opacityTable() {
        return get().opacity;
    }

    /** Свет кубов: свечение по id (только чтение) */
    public static int[] emissionTable() {
        return get().emission;
    }

    /** id блока секции по индексу y << 8 | z << 4 | x */
    static int id(ExtendedBlockStorage ebs, int i) {
        int id = ebs.getBlockLSBArray()[i] & 255;
        NibbleArray msb = ebs.getBlockMSBArray();
        if (msb != null) {
            int nib = msb.data[i >> 1];
            id |= ((i & 1) == 0 ? nib & 15 : nib >> 4 & 15) << 8;
        }
        return id;
    }
}
