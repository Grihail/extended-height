package io.github.extendedheight.core.gen;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.core.SectionBlocks;

/** Свойства блоков по id для рабочих потоков: без реестра и вызовов на каждый блок; сброс при остановке сервера */
public final class BlockTables {

    /** Признаки id: не воздух, случайный тик (как в removeInvalidBlocks) */
    static final int NON_AIR = 1, TICKS = 2;

    private static volatile BlockTables current;

    final Block[] blocks;
    /** Сырая непрозрачность и свечение (без координат) */
    final int[] opacity, emission;
    /** Действующая непрозрачность по правилу computeLightValue, 1..15; 15 — свет не проходит */
    final byte[] eff;
    final byte[] flags;

    private BlockTables() {
        int size = size();
        blocks = new Block[size];
        opacity = new int[size];
        emission = new int[size];
        eff = new byte[size];
        flags = new byte[size];
        for (int id = 0; id < size; id++) {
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

    /** 4096 или, с EndlessIDs, по наибольшему id реестра */
    private static int size() {
        int size = 4096;
        if (SectionBlocks.extendedIds()) {
            for (Object b : Block.blockRegistry) {
                size = Math.max(size, Block.getIdFromBlock((Block) b) + 1);
            }
        }
        return size;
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
        return SectionBlocks.id(ebs, i);
    }
}
