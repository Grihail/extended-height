package io.github.extendedheight.api;

import java.util.Arrays;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.api.gen.SectionWriter;
import io.github.extendedheight.core.EhConfig;
import io.github.extendedheight.core.gen.ColumnSkylight;

/** Сборщик одного чанка расширенного мира по реальным y; одноразовый, не потокобезопасный */
public final class ExtendedChunkPrimer {

    private final HeightRange range;
    private final boolean sky;
    private final ExtendedBlockStorage[] sections;
    private final byte[] biomes = new byte[256];
    /** Секции, куда писал SectionWriter: счётчики блоков пересчитываются при сборке */
    private final boolean[] dirty;
    private final SectionWriter[] writers;
    private boolean consumed;
    /** prepare(): секции готовы, свет и карта высот посчитаны */
    private boolean prepared;
    private int[] preparedHeight;
    private int preparedHeightMin;

    /** Праймер для чанков этого мира (его диапазон; небесный свет, если у мира есть небо) */
    public ExtendedChunkPrimer(World world) {
        this(ExtendedHeight.getRange(world), !world.provider.hasNoSky);
    }

    public ExtendedChunkPrimer(HeightRange range, boolean sky) {
        this.range = range;
        this.sky = sky;
        this.sections = new ExtendedBlockStorage[range.sectionCount()];
        this.dirty = new boolean[sections.length];
        this.writers = new SectionWriter[sections.length];
        Arrays.fill(biomes, (byte) -1); // ваниль: «ещё не задан», его заполнит world chunk manager
    }

    public HeightRange range() {
        return range;
    }

    /** Ставит блок; y вне диапазона игнорируется, воздух без секции ничего не выделяет */
    public void setBlock(int x, int y, int z, Block block, int meta) {
        checkWritable();
        if (!range.contains(y)) {
            return;
        }
        int index = range.sectionIndex(y);
        ExtendedBlockStorage ebs = sections[index];
        if (ebs == null) {
            if (block == Blocks.air) {
                return;
            }
            ebs = sections[index] = new ExtendedBlockStorage(y >> 4 << 4, sky);
        }
        ebs.func_150818_a(x & 15, y & 15, z & 15, block);
        ebs.setExtBlockMetadata(x & 15, y & 15, z & 15, meta & 15);
    }

    public void setBlock(int x, int y, int z, Block block) {
        setBlock(x, y, z, block, 0);
    }

    /** Воздух вне диапазона и там, где ничего не ставили */
    public Block getBlock(int x, int y, int z) {
        if (!range.contains(y)) {
            return Blocks.air;
        }
        ExtendedBlockStorage ebs = sections[range.sectionIndex(y)];
        return ebs == null ? Blocks.air : ebs.getBlockByExtId(x & 15, y & 15, z & 15);
    }

    public int getMeta(int x, int y, int z) {
        if (!range.contains(y)) {
            return 0;
        }
        ExtendedBlockStorage ebs = sections[range.sectionIndex(y)];
        return ebs == null ? 0 : ebs.getExtBlockMetadata(x & 15, y & 15, z & 15);
    }

    /**
     * Писатель прямо в секцию sy (y >> 4) этого праймера; один объект на секцию.
     * <b>Экспериментальное API</b> (G4, версия API 1.1.0). Можно смешивать с setBlock.
     */
    public SectionWriter section(int sy) {
        int index = sy - range.minSection();
        if (index < 0 || index >= sections.length) {
            throw new IllegalArgumentException("Section " + sy + " is outside " + range);
        }
        SectionWriter w = writers[index];
        if (w == null) {
            w = writers[index] = new Writer(index, sy);
        }
        return w;
    }

    /** Внутреннее для библиотеки (G6): массив секций без копии; генераторам не нужен */
    public ExtendedBlockStorage[] rawSections() {
        return sections;
    }

    /** Внутреннее для библиотеки (G6): массив биомов без копии (-1 — не задан) */
    public byte[] rawBiomes() {
        return biomes;
    }

    /** Биом столбца (x, z) чанка: ванильный массив Biomes */
    public void setBiome(int x, int z, BiomeGenBase biome) {
        checkWritable();
        biomes[(z & 15) << 4 | (x & 15)] = (byte) biome.biomeID;
    }

    /**
     * Готовит секции и первичный небесный свет без World: можно звать в рабочем потоке. После него запись запрещена,
     * toChunk только копирует готовое. <b>Экспериментальное API</b> (G5, версия API 1.1.0).
     */
    public void prepare() {
        check();
        if (prepared) {
            return;
        }
        finishSections();
        if (!range.isVanilla()) {
            // Карта высот нового расширенного чанка начинается с minY (MixinChunk)
            preparedHeight = new int[256];
            Arrays.fill(preparedHeight, range.minY);
            preparedHeightMin = ColumnSkylight.compute(sections, range, sky, preparedHeight);
        }
        prepared = true;
    }

    /** Секции готовы: счётчики блоков пересчитаны, опустевшие секции убраны */
    private void finishSections() {
        for (int i = 0; i < sections.length; i++) {
            ExtendedBlockStorage ebs = sections[i];
            if (ebs == null) {
                continue;
            }
            if (dirty[i]) {
                ebs.removeInvalidBlocks();
                dirty[i] = false;
            }
            // Опустевшая секция остаётся null, как в ванильных чанках
            if (ebs.isEmpty()) {
                sections[i] = null;
            }
        }
    }

    /** Собирает чанк: секции, биомы, затем generateSkylightMap(); диапазон мира должен совпадать */
    public Chunk toChunk(World world, int chunkX, int chunkZ) {
        check();
        HeightRange worldRange = ExtendedHeight.getRange(world);
        if (!worldRange.equals(range)) {
            throw new IllegalArgumentException(
                "Primer range " + range + " does not match the world range " + worldRange);
        }
        consumed = true;
        if (!prepared) {
            finishSections();
        }
        Chunk chunk = new Chunk(world, chunkX, chunkZ);
        ExtendedBlockStorage[] target = chunk.getBlockStorageArray();
        System.arraycopy(sections, 0, target, 0, sections.length);
        System.arraycopy(biomes, 0, chunk.getBiomeArray(), 0, biomes.length);
        boolean worldSky = !world.provider.hasNoSky;
        boolean lightReady = prepared && preparedHeight != null && sky == worldSky;
        if (EhConfig.primerPureLight && !range.isVanilla()) {
            if (lightReady) {
                System.arraycopy(preparedHeight, 0, chunk.heightMap, 0, 256);
                chunk.heightMapMinimum = preparedHeightMin;
            } else {
                clearSkyIfPrepared(target);
                // G4: тот же результат, что generateSkylightMap, без обхода через мир
                chunk.heightMapMinimum = ColumnSkylight.compute(target, range, worldSky, chunk.heightMap);
            }
            Arrays.fill(chunk.precipitationHeightMap, -999);
            chunk.isModified = true;
        } else {
            clearSkyIfPrepared(target);
            chunk.generateSkylightMap();
        }
        return chunk;
    }

    /** Свет, посчитанный в prepare, не годится (ключ или небо поменялись): стираем перед пересчётом */
    private void clearSkyIfPrepared(ExtendedBlockStorage[] target) {
        if (!prepared) {
            return;
        }
        for (ExtendedBlockStorage ebs : target) {
            if (ebs != null && ebs.getSkylightArray() != null) {
                Arrays.fill(ebs.getSkylightArray().data, (byte) 0);
            }
        }
    }

    /** Писатель секции: пишет в массивы ExtendedBlockStorage, счётчики — при сборке */
    private final class Writer implements SectionWriter {

        private final int index;
        private final int sy;
        /** Последний записанный блок и его id: реестр не спрашиваем на каждый вызов */
        private Block lastBlock;
        private int lastId;

        Writer(int index, int sy) {
            this.index = index;
            this.sy = sy;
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
            return sy;
        }

        /** Секция для записи блока; null — воздух в невыделенную секцию не пишем */
        private ExtendedBlockStorage target(Block block) {
            checkWritable();
            ExtendedBlockStorage ebs = sections[index];
            if (ebs == null) {
                if (block == Blocks.air) {
                    return null;
                }
                ebs = sections[index] = new ExtendedBlockStorage(sy << 4, sky);
            }
            dirty[index] = true;
            return ebs;
        }

        @Override
        public void set(int x, int y, int z, Block block, int meta) {
            ExtendedBlockStorage ebs = target(block);
            if (ebs != null) {
                put(ebs, x, y, z, idOf(block), meta);
            }
        }

        private void put(ExtendedBlockStorage ebs, int x, int y, int z, int id, int meta) {
            ebs.getBlockLSBArray()[y << 8 | z << 4 | x] = (byte) id;
            NibbleArray msb = ebs.getBlockMSBArray();
            // Как func_150818_a: старшие биты выделяются только для id > 255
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
            ExtendedBlockStorage ebs = sections[index];
            return ebs == null ? Blocks.air : ColumnSkylight.blockAt(ebs, x, y, z);
        }

        @Override
        public int getMeta(int x, int y, int z) {
            ExtendedBlockStorage ebs = sections[index];
            return ebs == null ? 0 : ebs.getExtBlockMetadata(x, y, z);
        }

        @Override
        public void fill(Block block, int meta) {
            fillRange(block, meta, 0, 4096);
        }

        @Override
        public void fillLayer(int y, Block block, int meta) {
            fillRange(block, meta, y << 8, (y << 8) + 256);
        }

        /** Заливка индексов [from, to), границы чётные */
        private void fillRange(Block block, int meta, int from, int to) {
            ExtendedBlockStorage ebs = target(block);
            if (ebs == null) {
                return;
            }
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
            ExtendedBlockStorage ebs = target(block);
            if (ebs == null) {
                return;
            }
            int id = idOf(block);
            if (id > 255 || ebs.getBlockMSBArray() != null) {
                for (int y = y0; y <= y1; y++) {
                    put(ebs, x, y, z, id, meta);
                }
                return;
            }
            // Частый случай: прямо в массивы, без вызова на блок
            byte[] lsb = ebs.getBlockLSBArray(), md = ebs.getMetadataArray().data;
            int m = meta & 15, shift = (x & 1) << 2, keep = 0xF0 >> shift;
            for (int y = y0; y <= y1; y++) {
                int i = y << 8 | z << 4 | x;
                lsb[i] = (byte) id;
                md[i >> 1] = (byte) (md[i >> 1] & keep | m << shift);
            }
        }

        @Override
        public boolean isEmpty() {
            ExtendedBlockStorage ebs = sections[index];
            if (ebs == null) {
                return true;
            }
            if (dirty[index]) {
                ebs.removeInvalidBlocks();
                dirty[index] = false;
            }
            return ebs.isEmpty();
        }

        @Override
        public int topOpaque(int x, int z) {
            ExtendedBlockStorage ebs = sections[index];
            if (ebs == null) {
                return -1;
            }
            for (int y = 15; y >= 0; y--) {
                if (ColumnSkylight.blockAt(ebs, x, y, z)
                    .getLightOpacity() > 0) {
                    return y;
                }
            }
            return -1;
        }
    }

    private void check() {
        if (consumed) {
            throw new IllegalStateException("This primer has already built its chunk");
        }
    }

    /** Запись: только до prepare и toChunk */
    private void checkWritable() {
        check();
        if (prepared) {
            throw new IllegalStateException("This primer is prepared; it can only build its chunk");
        }
    }
}
