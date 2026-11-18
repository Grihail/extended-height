package io.github.extendedheight.api.gen;

import net.minecraft.world.biome.BiomeGenBase;

/** Колонка для {@link ICubicGenerator#generateColumn}. <b>Экспериментальное API</b> (кубический мир, C2). */
public final class CubicColumnContext {

    private final long seed;
    private final int cx, cz;
    private final byte[] biomes;

    public CubicColumnContext(long seed, int cx, int cz, byte[] biomes) {
        this.seed = seed;
        this.cx = cx;
        this.cz = cz;
        this.biomes = biomes;
    }

    public long seed() {
        return seed;
    }

    public int cx() {
        return cx;
    }

    public int cz() {
        return cz;
    }

    /** Биом столбика (x, z), локальные 0…15 */
    public void setBiome(int x, int z, BiomeGenBase biome) {
        biomes[z << 4 | x] = (byte) (biome.biomeID & 255);
    }
}
