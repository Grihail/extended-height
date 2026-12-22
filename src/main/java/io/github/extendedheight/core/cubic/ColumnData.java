package io.github.extendedheight.core.cubic;

import net.minecraft.nbt.NBTTagCompound;

/** Данные колонки кубического мира для записи на диск (раздел 3.3); без связи с миром */
public final class ColumnData {

    public final int cx;
    public final int cz;
    /** 256 биомов в виде SectionBlocks: −1 — не задан */
    public short[] biomes = new short[256];
    public long inhabitedTime;
    public long lastUpdate;
    /** Окно 0…255 прошло чужой populate */
    public boolean populated;
    public SurfaceIndex surface = new SurfaceIndex();
    /** Долги света (Debt — пары cy) и прочие ключи */
    public NBTTagCompound pending;
    /** C4: сгенерированные кубы колонки — пары cy от, до */
    public int[] generated = new int[0];
    /** cy кубов с тайлами */
    public int[] tileCubes = new int[0];
    /** Ванильная форма Level для чужих модов (ChunkDataEvent) */
    public NBTTagCompound level;

    public ColumnData(int cx, int cz) {
        this.cx = cx;
        this.cz = cz;
    }
}
