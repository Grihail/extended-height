package io.github.extendedheight.api.gen;

import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

/**
 * Рельеф, который библиотека считает в рабочих потоках, заранее и впереди игрока.
 * <p>
 * <b>Экспериментальное API</b> (G5, версия API 1.1.0). Реализует {@code IChunkProvider} расширенного мира. Сервер
 * собирает чанки такого генератора сам через {@link ParallelTerrain#provideChunk}; свой {@code provideChunk}
 * генератора должен делать то же самое (вызывать этот метод), чтобы другие пути давали тот же чанк.
 * <p>
 * <b>Контракт:</b> {@link #generateColumn} и {@link #generateSection} — чистые функции от сида и координат: без
 * {@code World}, без {@code world.rand}, без изменяемого общего состояния; можно звать из любого потока, одновременно
 * для разных колонок. Секция не зависит от того, посчитаны ли соседние. Тогда 1 поток, N потоков и синхронный путь
 * дают побитно одинаковые чанки.
 */
public interface IParallelTerrain {

    /** Колонка: биомы и, по желанию, диапазон непустых секций; зовётся до секций колонки, в рабочем потоке */
    default void generateColumn(ColumnContext ctx) {}

    /** Одна секция 16³ в рабочем потоке; воздух писать не нужно */
    void generateSection(SectionContext ctx);

    /** Главный поток, чанк собран и ещё не вставлен в мир: события Forge, вызовы других модов */
    default void onChunkAssembled(World world, Chunk chunk) {}
}
