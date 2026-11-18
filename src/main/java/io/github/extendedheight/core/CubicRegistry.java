package io.github.extendedheight.core;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraftforge.common.DimensionManager;

import io.github.extendedheight.ExtendedHeightMod;

/** Измерения, для которых запрошен кубический режим (api/gen/CubicWorlds.registerCubic); без классов core/cubic */
public final class CubicRegistry {

    private static final Set<Integer> DIMENSIONS = ConcurrentHashMap.newKeySet();

    private CubicRegistry() {}

    public static void register(int dim) {
        DIMENSIONS.add(dim);
        if (DimensionManager.getWorld(dim) != null) {
            ExtendedHeightMod.LOG.warn(
                "Cubic mode for dimension {} registered after the dimension was loaded; register in pre-init",
                dim);
        }
    }

    public static boolean isRequested(int dim) {
        return DIMENSIONS.contains(dim);
    }
}
