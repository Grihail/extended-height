package io.github.extendedheight.core.cubic;

import net.minecraft.world.ChunkCoordIntPair;

/** Неизменяемые координаты куба */
public final class CubePos {

    public final int cx;
    public final int cy;
    public final int cz;

    public CubePos(int cx, int cy, int cz) {
        this.cx = cx;
        this.cy = cy;
        this.cz = cz;
    }

    /** Куб, содержащий блок */
    public static CubePos ofBlock(int x, int y, int z) {
        return new CubePos(x >> 4, y >> 4, z >> 4);
    }

    /** Ключ колонки, как у ванили */
    public long columnKey() {
        return ChunkCoordIntPair.chunkXZ2Int(cx, cz);
    }

    /** y нижнего блока куба */
    public int minBlockY() {
        return cy << 4;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof CubePos)) return false;
        CubePos p = (CubePos) o;
        return cx == p.cx && cy == p.cy && cz == p.cz;
    }

    @Override
    public int hashCode() {
        int h = cx * 0x9E3779B1;
        h = (h ^ (h >>> 16)) + cy * 0x85EBCA77;
        h = (h ^ (h >>> 13)) + cz * 0xC2B2AE3D;
        return h ^ (h >>> 16);
    }

    @Override
    public String toString() {
        return "cube[" + cx + ", " + cy + ", " + cz + "]";
    }
}
