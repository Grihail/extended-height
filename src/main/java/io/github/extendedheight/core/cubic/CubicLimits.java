package io.github.extendedheight.core.cubic;

/** Пределы кубического мира по Y и координаты файлов областей */
public final class CubicLimits {

    /** Предел Y по умолчанию и наибольший: |y| ≤ 2^25 ≈ 33,5 млн (менять здесь) */
    public static final int Y_LIMIT_LOG2 = 25;
    /** Наименьший допустимый предел: ±256 блоков */
    public static final int MIN_Y_LIMIT_LOG2 = 8;

    /** Нижний допустимый y (включительно) при пределе по умолчанию */
    public static final int MIN_Y = minY(Y_LIMIT_LOG2);
    /** Верхний допустимый y (не включительно) при пределе по умолчанию */
    public static final int MAX_Y_EXCL = maxYExcl(Y_LIMIT_LOG2);

    /** Кубов в области по каждой оси */
    public static final int CUBE_REGION_SHIFT = 4;
    /** Колонок в области по x и z */
    public static final int COLUMN_REGION_SHIFT = 5;

    private CubicLimits() {}

    public static boolean isValidLog2(int log2) {
        return log2 >= MIN_Y_LIMIT_LOG2 && log2 <= Y_LIMIT_LOG2;
    }

    public static int minY(int log2) {
        return -(1 << log2);
    }

    public static int maxYExcl(int log2) {
        return 1 << log2;
    }

    public static int minCubeY(int log2) {
        return minY(log2) >> 4;
    }

    public static int maxCubeYExcl(int log2) {
        return maxYExcl(log2) >> 4;
    }

    public static boolean isValidY(int y) {
        return y >= MIN_Y && y < MAX_Y_EXCL;
    }

    public static boolean isValidCubeY(int cy) {
        return isValidCubeY(cy, Y_LIMIT_LOG2);
    }

    public static boolean isValidCubeY(int cy, int log2) {
        return cy >= minCubeY(log2) && cy < maxCubeYExcl(log2);
    }

    /** Отказ за пределом: исключение с координатой */
    public static void checkCubeY(int cy, int log2) {
        if (!isValidCubeY(cy, log2)) {
            throw new IllegalArgumentException(
                "Cube Y " + cy + " is outside the cubic world limit ±2^" + log2 + " blocks");
        }
    }

    /** Координата области кубов */
    public static int cubeRegion(int c) {
        return c >> CUBE_REGION_SHIFT;
    }

    /** Номер куба внутри области 0..15 */
    public static int cubeLocal(int c) {
        return c & ((1 << CUBE_REGION_SHIFT) - 1);
    }

    /** Координата области колонок */
    public static int columnRegion(int c) {
        return c >> COLUMN_REGION_SHIFT;
    }

    /** Номер колонки внутри области 0..31 */
    public static int columnLocal(int c) {
        return c & ((1 << COLUMN_REGION_SHIFT) - 1);
    }
}
