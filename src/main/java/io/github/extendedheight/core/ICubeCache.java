package io.github.extendedheight.core;

import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/** C6: ChunkCache клиента кубического мира — хранилища кубов области массивом (сборка рендерера) */
public interface ICubeCache {

    /** Ответ «точка вне области кэша»: идти прежним путём колонки */
    ExtendedBlockStorage OUTSIDE = new ExtendedBlockStorage(0, false);

    /** Хранилище куба точки, null — нет блоков или куб не пришёл, OUTSIDE — не в области или кэша кубов нет */
    ExtendedBlockStorage eh$storageAt(int x, int y, int z);
}
