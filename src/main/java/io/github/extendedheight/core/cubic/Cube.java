package io.github.extendedheight.core.cubic;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.core.SectionBlocks;

/** Куб 16×16×16 без связи с миром: хранилище, флаги, маски столбиков и сырые NBT-списки */
public final class Cube {

    /** Бит грани света: -x, +x, -y, +y, -z, +z */
    public static final int EDGE_ALL = 0x3F;

    public final int cx;
    public final int cy;
    public final int cz;

    /** null — пустой куб без массивов */
    private ExtendedBlockStorage storage;
    private CubeState state = CubeState.ABSENT;

    /** Столбик (x, z) — бит z * 16 + x: есть непрозрачный блок */
    private final long[] opaque = new long[4];
    /** Столбик (x, z): есть хоть один не-воздух */
    private final long[] nonAir = new long[4];

    public boolean dirty;
    public int lightEdges;
    public boolean skyStale;
    public long inhabitedTime;

    /** Сырые списки до C2: сущности, тайлы, тики, данные модов */
    public NBTTagList entities;
    public NBTTagList tileEntities;
    public NBTTagList tileTicks;
    public NBTTagCompound mods;

    /** Живые сущности, пока куб в мире; этот же список стоит в окне колонки */
    public final List<Entity> entityList = new ArrayList<>(0);
    /** Блоки менялись: маски столбиков пересчитать перед записью */
    public boolean masksStale;
    /** C4: светящиеся клетки (пары индекс, свечение); null — не считались */
    public int[] lightEmitters;
    /** C4: соседи 3×3×3, которых не было при расчёте света (бит — номер в области) */
    public int lightMissing;
    /** C4: куб в очереди пересвета */
    public boolean lightQueued;
    /** C4: пересвет ждёт соседей, которые ещё в конвейере; сколько раз уже ждал */
    public boolean lightWaiting;
    public int lightDefers;
    /** C4: пересвет по правке блока — без ожидания */
    public boolean lightUrgent;
    /** C6: метка тика случайных тиков */
    public int tickStamp;

    public Cube(int cx, int cy, int cz) {
        this.cx = cx;
        this.cy = cy;
        this.cz = cz;
    }

    public CubePos pos() {
        return new CubePos(cx, cy, cz);
    }

    public ExtendedBlockStorage storage() {
        return storage;
    }

    /** Ставит хранилище и пересчитывает маски */
    public void setStorage(ExtendedBlockStorage storage) {
        if (storage != null && storage.getYLocation() != cy << 4) {
            throw new IllegalArgumentException("Storage yBase " + storage.getYLocation() + " does not match " + pos());
        }
        this.storage = storage;
        recalcMasks();
    }

    /** C5, клиент: хранилище из пакета без пересчёта масок (индекс поверхности клиенту не нужен) */
    public void setClientStorage(ExtendedBlockStorage storage) {
        this.storage = storage;
    }

    /** Хранилище для записи; создаёт пустое при необходимости */
    public ExtendedBlockStorage storageForWrite(boolean hasSky) {
        if (storage == null) {
            storage = new ExtendedBlockStorage(cy << 4, hasSky);
        }
        return storage;
    }

    public CubeState state() {
        return state;
    }

    public void setState(CubeState state) {
        this.state = state;
    }

    /** Нет блоков: хранилища нет или в нём только воздух */
    public boolean isEmpty() {
        return storage == null || storage.isEmpty();
    }

    /** Можно хранить без данных: нет хранилища и списков */
    public boolean isTrivial() {
        return storage == null && isEmptyList(entities)
            && isEmptyList(tileEntities)
            && isEmptyList(tileTicks)
            && (mods == null || mods.hasNoTags())
            && lightEdges == 0
            && !skyStale
            && inhabitedTime == 0;
    }

    private static boolean isEmptyList(NBTTagList list) {
        return list == null || list.tagCount() == 0;
    }

    public long[] opaqueMask() {
        return opaque;
    }

    public long[] nonAirMask() {
        return nonAir;
    }

    public boolean isOpaqueColumn(int x, int z) {
        int i = (z << 4) | x;
        return (opaque[i >> 6] >>> (i & 63) & 1) != 0;
    }

    public boolean isNonAirColumn(int x, int z) {
        int i = (z << 4) | x;
        return (nonAir[i >> 6] >>> (i & 63) & 1) != 0;
    }

    /** Пересчёт обеих масок по хранилищу */
    public void recalcMasks() {
        SafeFill.fill(opaque, 0);
        SafeFill.fill(nonAir, 0);
        if (storage == null || storage.isEmpty()) {
            return;
        }
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                recalcColumn(x, z);
            }
        }
    }

    /** Пересчёт одного столбика: до 16 проверок */
    public void recalcColumn(int x, int z) {
        int i = (z << 4) | x;
        long bit = 1L << (i & 63);
        opaque[i >> 6] &= ~bit;
        nonAir[i >> 6] &= ~bit;
        if (storage == null) {
            return;
        }
        byte[] lsb = SectionBlocks.lsb(storage);
        NibbleArray msb = SectionBlocks.msb(storage);
        boolean wide = SectionBlocks.isWide(storage);
        boolean anyOpaque = false, anyBlock = false;
        for (int y = 15; y >= 0 && !anyOpaque; y--) {
            int idx = y << 8 | z << 4 | x;
            int id = lsb[idx] & 0xFF;
            if (msb != null) {
                id = wide ? SectionBlocks.id(storage, idx) : id | msb.get(x, y, z) << 8;
            }
            if (id == 0) {
                continue;
            }
            Block block = Block.getBlockById(id);
            if (block.getMaterial() == Material.air) {
                continue;
            }
            anyBlock = true;
            if (block.getLightOpacity() > 0) {
                anyOpaque = true;
            }
        }
        if (anyBlock) {
            nonAir[i >> 6] |= bit;
        }
        if (anyOpaque) {
            opaque[i >> 6] |= bit;
        }
    }

    /** C5: байт массивов хранилища (блоки, meta, свет, Add) — оценка памяти данных */
    public static long storageBytes(ExtendedBlockStorage ebs) {
        if (ebs == null) {
            return 0;
        }
        long n = 4096 + 2048 + 2048;
        if (ebs.getSkylightArray() != null) {
            n += 2048;
        }
        if (SectionBlocks.msb(ebs) != null) {
            n += 2048;
        }
        for (int k = 0; k < SectionBlocks.WIDE_PARTS && SectionBlocks.isWide(ebs); k++) {
            if (SectionBlocks.widePart(ebs, k) != null) {
                n += SectionBlocks.widePartLength(k);
            }
        }
        return n;
    }

    @Override
    public String toString() {
        return "Cube[" + cx + ", " + cy + ", " + cz + ", " + state + (storage == null ? ", empty" : "") + "]";
    }
}
