package io.github.extendedheight.core;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.world.WorldType;
import net.minecraftforge.common.DimensionManager;

import io.github.extendedheight.ExtendedHeightMod;

/** Измерения и типы миров, для которых запрошен кубический режим (api/gen/CubicWorlds); без классов core/cubic */
public final class CubicRegistry {

    private static final Set<Integer> DIMENSIONS = ConcurrentHashMap.newKeySet();
    /** C5: типы миров — кубический верхний мир (измерение 0) */
    private static final Set<WorldType> WORLD_TYPES = ConcurrentHashMap.newKeySet();

    private CubicRegistry() {}

    public static void register(int dim) {
        DIMENSIONS.add(dim);
        if (DimensionManager.getWorld(dim) != null) {
            ExtendedHeightMod.LOG.warn(
                "Cubic mode for dimension {} registered after the dimension was loaded; register in pre-init",
                dim);
        }
    }

    public static void register(WorldType type) {
        WORLD_TYPES.add(type);
    }

    public static boolean isRequested(int dim) {
        return DIMENSIONS.contains(dim);
    }

    /** Верхний мир этого типа просит кубический режим */
    public static boolean isRequested(WorldType type) {
        return type != null && WORLD_TYPES.contains(type);
    }
}
