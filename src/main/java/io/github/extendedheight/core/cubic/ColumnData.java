package io.github.extendedheight.core.cubic;

import net.minecraft.nbt.NBTTagCompound;

/** Данные колонки кубического мира для записи на диск (раздел 3.3); без связи с миром */
public final class ColumnData {

    public final int cx;
    public final int cz;
    /** 256 байт биомов, как у ванили */
    public byte[] biomes = new byte[256];
    public long inhabitedTime;
    public long lastUpdate;
    /** Окно 0…255 прошло чужой populate */
    public boolean populated;
    public SurfaceIndex surface = new SurfaceIndex();
    /** Долги света: сырой NBT до C4 */
    public NBTTagCompound pending;
    /** cy кубов с тайлами */
    public int[] tileCubes = new int[0];
    /** Ванильная форма Level для чужих модов (ChunkDataEvent) */
    public NBTTagCompound level;

    public ColumnData(int cx, int cz) {
        this.cx = cx;
        this.cz = cz;
    }
}
