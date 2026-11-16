package io.github.extendedheight.api.gen;

import io.github.extendedheight.api.HeightRange;

/** Одна секция для {@link IParallelTerrain#generateSection}. <b>Экспериментальное API</b> (G5). */
public final class SectionContext {

    private final long seed;
    private final int cx, sy, cz;
    private final HeightRange range;
    private final SectionWriter writer;

    public SectionContext(long seed, int cx, int sy, int cz, HeightRange range, SectionWriter writer) {
        this.seed = seed;
        this.cx = cx;
        this.sy = sy;
        this.cz = cz;
        this.range = range;
        this.writer = writer;
    }

    public long seed() {
        return seed;
    }

    public int cx() {
        return cx;
    }

    /** Номер секции: y >> 4 */
    public int sy() {
        return sy;
    }

    public int cz() {
        return cz;
    }

    /** Диапазон высот мира */
    public HeightRange range() {
        return range;
    }

    /** Запись в эту секцию, локальные координаты 0…15 */
    public SectionWriter writer() {
        return writer;
    }
}
