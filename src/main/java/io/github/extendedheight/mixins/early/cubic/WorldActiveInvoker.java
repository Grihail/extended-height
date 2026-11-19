package io.github.extendedheight.mixins.early.cubic;

import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** C6: ванильный список активных колонок (activeChunkSet) для кубических тиков */
@Mixin(World.class)
public interface WorldActiveInvoker {

    @Invoker("setActivePlayerChunksAndCheckLight")
    void eh$setActiveChunks();
}
