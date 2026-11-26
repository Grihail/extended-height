package io.github.extendedheight.api.gen;

/** Украшение чужого кубического мира по всей высоте, <b>экспериментальное API</b>; правила — api-guide.md */
public interface ICubicDecorator {

    /** Мир подходит: зовётся раз при создании конвейера измерения, главный поток */
    default boolean appliesTo(int dimension, ICubicGenerator generator) {
        return true;
    }

    /** Нижняя граница y середины окна; читается при регистрации */
    default int minY() {
        return Integer.MIN_VALUE;
    }

    /** Верхняя граница y середины окна; читается при регистрации */
    default int maxY() {
        return Integer.MAX_VALUE;
    }

    /** Порядок в окне: меньше — раньше, при равенстве — по id; читается при регистрации */
    default int priority() {
        return 0;
    }

    /** Звать и для окон без блоков в своём диапазоне y; небо там перестаёт быть бесплатным */
    default boolean emptyWindows() {
        return false;
    }

    /** Окно 2×2×2 куба после украшения генератора, рабочий поток: без World, только region */
    void decorate(CubeRegion region);
}
