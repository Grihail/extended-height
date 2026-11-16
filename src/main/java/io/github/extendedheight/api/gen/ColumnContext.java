package io.github.extendedheight.api.gen;

import net.minecraft.world.biome.BiomeGenBase;

import io.github.extendedheight.api.ExtendedChunkPrimer;
import io.github.extendedheight.api.HeightRange;

/** Колонка для {@link IParallelTerrain#generateColumn}. <b>Экспериментальное API</b> (G5). */
public final class ColumnContext {

    private final long seed;
    private final int cx, cz;
    private final HeightRange range;
    private final ExtendedChunkPrimer primer;
    private int minSection, maxSection;

    public ColumnContext(long seed, int cx, int cz, HeightRange range, ExtendedChunkPrimer primer) {
        this.seed = seed;
        this.cx = cx;
        this.cz = cz;
        this.range = range;
        this.primer = primer;
        this.minSection = range.minSection();
        this.maxSection = range.maxSection();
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

    public HeightRange range() {
        return range;
    }

    /** Биом столбца (x, z) колонки, локальные 0…15 */
    public void setBiome(int x, int z, BiomeGenBase biome) {
        primer.setBiome(x, z, biome);
    }

    /** Секции вне [minSy, maxSy] — воздух: generateSection для них не зовётся; пустой диапазон — вся колонка воздух */
    public void setSectionRange(int minSy, int maxSy) {
        this.minSection = Math.max(minSy, range.minSection());
        this.maxSection = Math.min(maxSy, range.maxSection());
    }

    public int minSection() {
        return minSection;
    }

    public int maxSection() {
        return maxSection;
    }
}
