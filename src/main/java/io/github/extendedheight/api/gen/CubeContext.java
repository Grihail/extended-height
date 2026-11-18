package io.github.extendedheight.api.gen;

/** Один куб 16³ для {@link ICubicGenerator#generateCube}. <b>Экспериментальное API</b> (кубический мир, C2). */
public final class CubeContext {

    private final long seed;
    private final int cx, cy, cz;
    private final SectionWriter writer;

    public CubeContext(long seed, int cx, int cy, int cz, SectionWriter writer) {
        this.seed = seed;
        this.cx = cx;
        this.cy = cy;
        this.cz = cz;
        this.writer = writer;
    }

    public long seed() {
        return seed;
    }

    public int cx() {
        return cx;
    }

    /** Номер куба по высоте: y >> 4, без пределов, кроме предела мира */
    public int cy() {
        return cy;
    }

    public int cz() {
        return cz;
    }

    /** Запись в этот куб, локальные координаты 0…15 */
    public SectionWriter writer() {
        return writer;
    }
}
