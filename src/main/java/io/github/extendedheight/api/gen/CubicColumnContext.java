package io.github.extendedheight.api.gen;

import net.minecraft.world.biome.BiomeGenBase;

import io.github.extendedheight.core.SectionBlocks;

/** Колонка для {@link ICubicGenerator#generateColumn}. <b>Экспериментальное API</b> (кубический мир, C2–C3). */
public final class CubicColumnContext {

    /** Подсказки поверхности нет */
    public static final int NO_HINT = Integer.MIN_VALUE;

    private final long seed;
    private final int cx, cz;
    /** Одно из двух: биомы байтами, как у ванили, или в виде чанка (EndlessIDs — id больше 255) */
    private final byte[] biomes;
    private final short[] wideBiomes;
    private int emptyAbove = Integer.MAX_VALUE, emptyBelow = Integer.MIN_VALUE;
    private int[] surfaceHint;

    public CubicColumnContext(long seed, int cx, int cz, byte[] biomes) {
        this.seed = seed;
        this.cx = cx;
        this.cz = cz;
        this.biomes = biomes;
        this.wideBiomes = null;
    }

    /** Биомы в виде, в котором их хранит чанк; −1 — не задан */
    public CubicColumnContext(long seed, int cx, int cz, short[] biomes) {
        this.seed = seed;
        this.cx = cx;
        this.cz = cz;
        this.biomes = null;
        this.wideBiomes = biomes;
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
        if (wideBiomes != null) {
            wideBiomes[z << 4 | x] = SectionBlocks.packBiome(biome.biomeID);
        } else {
            biomes[z << 4 | x] = (byte) (biome.biomeID & 255);
        }
    }

    /** C3: блоки y ≥ этого — только воздух; кубы целиком выше не генерируются */
    public void setEmptyAbove(int y) {
        emptyAbove = y;
    }

    /** C3: блоки y &lt; этого — только воздух; кубы целиком ниже не генерируются */
    public void setEmptyBelow(int y) {
        emptyBelow = y;
    }

    /** C3: в столбике (x, z) выше y только прозрачное; C4: несгенерированный куб не выше y свет считает землёй */
    public void setSurfaceHint(int x, int z, int y) {
        if (surfaceHint == null) {
            surfaceHint = new int[256];
            java.util.Arrays.fill(surfaceHint, NO_HINT);
        }
        surfaceHint[z << 4 | x] = y;
    }

    public int emptyAbove() {
        return emptyAbove;
    }

    public int emptyBelow() {
        return emptyBelow;
    }

    /** Подсказка поверхности столбика или {@link #NO_HINT} */
    public int surfaceHint(int x, int z) {
        return surfaceHint == null ? NO_HINT : surfaceHint[z << 4 | x];
    }

    /** Куб целиком в пустой зоне колонки */
    public boolean isEmptyCube(int cy) {
        return cy << 4 >= emptyAbove || (cy << 4) + 16 <= emptyBelow;
    }
}
