package io.github.extendedheight.api.gen;

/** Дешёвая подсказка о кубе без генерации. <b>Экспериментальное API</b> (кубический мир, C2). */
public enum CubeHint {
    /** Куб точно пуст: generateCube не зовётся */
    AIR,
    /** Куб целиком непрозрачен (пригодится свету, этап C4) */
    OPAQUE_FULL,
    /** Неизвестно: зовётся generateCube */
    UNKNOWN
}
