package io.github.extendedheight.mixins.early.cubic;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import net.minecraft.world.WorldServer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Очереди запланированных тиков: запись и снятие тиков одного куба (индекс по кубам — C6) */
@Mixin(WorldServer.class)
public interface WorldServerTicksAccessor {

    @Accessor("pendingTickListEntriesTreeSet")
    TreeSet eh$tickTree();

    @Accessor("pendingTickListEntriesHashSet")
    Set eh$tickSet();

    @Accessor("pendingTickListEntriesThisTick")
    List eh$ticksThisTick();
}
