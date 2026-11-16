package io.github.extendedheight.api.gen;

import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import io.github.extendedheight.api.ExtendedChunkPrimer;
import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.core.gen.TerrainPool;

/** Сборка чанков {@link IParallelTerrain}. <b>Экспериментальное API</b> (G5, версия API 1.1.0). */
public final class ParallelTerrain {

    private ParallelTerrain() {}

    /**
     * Чанк колонки (cx, cz): готовый из пула потоков или посчитанный тем же кодом синхронно. Главный поток.
     * Вызывайте из своего {@code provideChunk}.
     */
    public static Chunk provideChunk(World world, IParallelTerrain terrain, int cx, int cz) {
        return TerrainPool.provide(world, terrain, cx, cz);
    }

    /** Колонка понадобится скоро: начать считать в пуле (если он включён). Главный поток */
    public static void prefetch(World world, IParallelTerrain terrain, int cx, int cz) {
        TerrainPool.prefetch(world, terrain, cx, cz);
    }

    /** Колонка целиком, синхронно, без World: генерирует секции и готовит свет (ExtendedChunkPrimer.prepare) */
    public static ExtendedChunkPrimer computeColumn(long seed, HeightRange range, boolean sky, IParallelTerrain terrain,
        int cx, int cz) {
        return TerrainPool.compute(seed, range, sky, terrain, cx, cz);
    }
}
