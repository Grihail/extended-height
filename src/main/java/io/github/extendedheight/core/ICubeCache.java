package io.github.extendedheight.core;

import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/** C6: ChunkCache клиента кубического мира — хранилища кубов области массивом (сборка рендерера) */
public interface ICubeCache {

    /** Ответ «точка вне области кэша»: идти прежним путём колонки */
    ExtendedBlockStorage OUTSIDE = new ExtendedBlockStorage(0, false);

    /** Хранилище куба точки, null — нет блоков или куб не пришёл, OUTSIDE — не в области или кэша кубов нет */
    ExtendedBlockStorage eh$storageAt(int x, int y, int z);

    /** Индекс точки в снимке области (рендерер); -1 — вне снимка или снимка нет */
    int eh$snapIndex(int x, int y, int z);

    /** Свет снимка по индексу: 0 — не считан, иначе 0x100 | небо << 4 | блоки */
    short[] eh$snapLight();

    /** Биом столбца из кэша области; null — кэша кубов нет или точка вне области */
    BiomeGenBase eh$biomeAt(int x, int z);
}
