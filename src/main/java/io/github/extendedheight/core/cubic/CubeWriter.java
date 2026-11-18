package io.github.extendedheight.core.cubic;

import java.util.Arrays;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.api.gen.SectionWriter;

/** Запись в один куб: копия ExtendedChunkPrimer.Writer над одним хранилищем, без праймера колонки */
public final class CubeWriter implements SectionWriter {

    private final ExtendedBlockStorage ebs;
    private final int cy;
    private Block lastBlock;
    private int lastId;
    private boolean dirty;

    public CubeWriter(ExtendedBlockStorage ebs) {
        this.ebs = ebs;
        this.cy = ebs.getYLocation() >> 4;
    }

    private int idOf(Block block) {
        if (block != lastBlock) {
            lastId = Block.getIdFromBlock(block);
            lastBlock = block;
        }
        return lastId;
    }

    @Override
    public int sectionY() {
        return cy;
    }

    @Override
    public void set(int x, int y, int z, Block block, int meta) {
        dirty = true;
        put(x, y, z, idOf(block), meta);
    }

    private void put(int x, int y, int z, int id, int meta) {
        ebs.getBlockLSBArray()[y << 8 | z << 4 | x] = (byte) id;
        NibbleArray msb = ebs.getBlockMSBArray();
        if (id > 255) {
            if (msb == null) {
                msb = new NibbleArray(4096, 4);
                ebs.setBlockMSBArray(msb);
            }
            msb.set(x, y, z, id >> 8 & 15);
        } else if (msb != null) {
            msb.set(x, y, z, 0);
        }
        ebs.getMetadataArray()
            .set(x, y, z, meta & 15);
    }

    @Override
    public Block get(int x, int y, int z) {
        return ebs.getBlockByExtId(x, y, z);
    }

    @Override
    public int getMeta(int x, int y, int z) {
        return ebs.getExtBlockMetadata(x, y, z);
    }

    @Override
    public void fill(Block block, int meta) {
        fillRange(block, meta, 0, 4096);
    }

    @Override
    public void fillLayer(int y, Block block, int meta) {
        fillRange(block, meta, y << 8, (y << 8) + 256);
    }

    private void fillRange(Block block, int meta, int from, int to) {
        dirty = true;
        int id = idOf(block);
        Arrays.fill(ebs.getBlockLSBArray(), from, to, (byte) id);
        NibbleArray msb = ebs.getBlockMSBArray();
        if (id > 255 && msb == null) {
            msb = new NibbleArray(4096, 4);
            ebs.setBlockMSBArray(msb);
        }
        if (msb != null) {
            int hi = id > 255 ? id >> 8 & 15 : 0;
            Arrays.fill(msb.data, from >> 1, to >> 1, (byte) (hi | hi << 4));
        }
        int m = meta & 15;
        Arrays.fill(ebs.getMetadataArray().data, from >> 1, to >> 1, (byte) (m | m << 4));
    }

    @Override
    public void fillColumn(int x, int z, int y0, int y1, Block block, int meta) {
        dirty = true;
        int id = idOf(block);
        if (id > 255 || ebs.getBlockMSBArray() != null) {
            for (int y = y0; y <= y1; y++) {
                put(x, y, z, id, meta);
            }
            return;
        }
        // Частый случай: прямо в массивы
        byte[] lsb = ebs.getBlockLSBArray(), md = ebs.getMetadataArray().data;
        int m = meta & 15, shift = (x & 1) << 2, keep = 0xF0 >> shift;
        for (int y = y0; y <= y1; y++) {
            int i = y << 8 | z << 4 | x;
            lsb[i] = (byte) id;
            md[i >> 1] = (byte) (md[i >> 1] & keep | m << shift);
        }
    }

    /** Пересчёт счётчиков хранилища после прямой записи в массивы */
    public void finish() {
        if (dirty) {
            ebs.removeInvalidBlocks();
            dirty = false;
        }
    }

    @Override
    public boolean isEmpty() {
        finish();
        return ebs.isEmpty();
    }

    @Override
    public int topOpaque(int x, int z) {
        for (int y = 15; y >= 0; y--) {
            Block b = ebs.getBlockByExtId(x, y, z);
            if (b != Blocks.air && b.getLightOpacity() > 0) {
                return y;
            }
        }
        return -1;
    }
}
