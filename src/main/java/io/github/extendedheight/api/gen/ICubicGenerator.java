package io.github.extendedheight.api.gen;

import net.minecraft.world.World;

/**
 * Генератор кубического мира (кубы 16³ без пределов по Y); <b>экспериментальное API</b>, C2: чистые функции от сида и
 * координат
 */
public interface ICubicGenerator {

    /** Колонка: биомы; зовётся при создании колонки */
    default void generateColumn(CubicColumnContext ctx) {}

    /** Дёшево, без генерации: куб точно пуст, точно сплошной или неизвестно */
    default CubeHint hint(long seed, int cx, int cy, int cz) {
        return CubeHint.UNKNOWN;
    }

    /** Один куб 16³; воздух писать не нужно */
    void generateCube(CubeContext ctx);

    /** Главный поток: куб собран и ещё не вставлен в мир */
    default void onCubeAssembled(World world, int cx, int cy, int cz) {}
}
