package io.github.extendedheight.api.gen;

import net.minecraft.world.World;

/** Генератор кубического мира, <b>экспериментальное API</b>: чистые функции, кроме onCubeAssembled — рабочие потоки */
public interface ICubicGenerator {

    /** Колонка: биомы и подсказки (пусто выше/ниже, поверхность); зовётся в главном и в рабочих потоках */
    default void generateColumn(CubicColumnContext ctx) {}

    /** Дёшево, без генерации: куб точно пуст, точно сплошной или неизвестно */
    default CubeHint hint(long seed, int cx, int cy, int cz) {
        return CubeHint.UNKNOWN;
    }

    /** Один куб 16³; воздух писать не нужно */
    void generateCube(CubeContext ctx);

    /** C3: соседние по Y кубы колонки, cy по возрастанию, один поток; кубов с подсказкой AIR в отрезке нет */
    default void generateCubes(CubeContext[] cubes) {
        for (CubeContext c : cubes) {
            generateCube(c);
        }
    }

    /**
     * C3: высота отрезка рельефа в кубах для generateCubes (1…16); отрезки выровнены, лишнее по краям тоже считается
     */
    default int terrainSegment() {
        return 1;
    }

    /** C3: окно украшения 2×2×2 куба; порядок окон задаёт библиотека; зовётся, только если в окне есть блоки */
    default void decorate(CubeRegion region) {}

    /** Главный поток: куб собран и ещё не вставлен в мир */
    default void onCubeAssembled(World world, int cx, int cy, int cz) {}
}
