package io.github.extendedheight.api.gen;

import net.minecraft.block.Block;

/**
 * Запись в одну секцию 16³ без вызова на блок через World.
 * <p>
 * <b>Экспериментальное API</b> (G4, версия API 1.1.0): может измениться до первого настоящего генератора на нём.
 * Координаты локальные, 0…15 по каждой оси; значения вне диапазона — неопределённое поведение. Не потокобезопасен:
 * один писатель — один поток. Воздух в ещё не выделенную секцию ничего не выделяет.
 */
public interface SectionWriter {

    /** Номер секции по вертикали: y >> 4 */
    int sectionY();

    /** Нижний y секции в мире: sectionY() << 4 */
    default int baseY() {
        return sectionY() << 4;
    }

    /** Ставит блок и meta (0…15) в локальные координаты секции */
    void set(int x, int y, int z, Block block, int meta);

    /** Ставит блок с meta 0 */
    default void set(int x, int y, int z, Block block) {
        set(x, y, z, block, 0);
    }

    /** Блок в локальных координатах; воздух, если секции нет */
    Block get(int x, int y, int z);

    /** Meta в локальных координатах; 0, если секции нет */
    int getMeta(int x, int y, int z);

    /** Заливает всю секцию одним блоком */
    void fill(Block block, int meta);

    /** Заливает слой y (локальный) одним блоком */
    void fillLayer(int y, Block block, int meta);

    /** Заливает столбик (x, z) от y0 до y1 включительно (локальные, y0 ≤ y1) */
    void fillColumn(int x, int z, int y0, int y1, Block block, int meta);

    /** Секция пуста: в ней только воздух или она не выделена */
    boolean isEmpty();

    /** Локальный y верхнего блока столбика (x, z) с непрозрачностью > 0 или -1, если такого нет */
    int topOpaque(int x, int z);
}
