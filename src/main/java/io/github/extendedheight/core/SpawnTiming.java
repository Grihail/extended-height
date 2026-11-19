package io.github.extendedheight.core;

/** C6: время спавна мобов за тик (ваниль и кубический путь) для стенда */
public final class SpawnTiming {

    private SpawnTiming() {}

    public static volatile long passes, nanos, maxNanos, over5;

    /** Один проход спавна занял dt нс */
    public static void add(long dt) {
        passes++;
        nanos += dt;
        if (dt > maxNanos) {
            maxNanos = dt;
        }
        if (dt > 5_000_000L) {
            over5++;
        }
    }

    /** Стенд: новый отрезок */
    public static void reset() {
        passes = 0;
        nanos = 0;
        maxNanos = 0;
        over5 = 0;
    }
}
