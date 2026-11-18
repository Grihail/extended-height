package io.github.extendedheight.mixins.early;

import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Счётчики секции без обхода всех блоков: их считает задача света по таблицам id */
@Mixin(ExtendedBlockStorage.class)
public interface ExtendedBlockStorageAccessor {

    @Accessor("blockRefCount")
    void eh$setBlockRefCount(int count);

    @Accessor("tickRefCount")
    void eh$setTickRefCount(int count);
}
