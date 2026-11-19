package io.github.extendedheight.core;

import net.minecraft.world.World;

import io.github.extendedheight.api.ExtendedHeight;

/** Пределы y мира для клиентских миксинов: диапазон фиксированного режима или предел кубического мира */
public final class YBounds {

    private YBounds() {}

    /** Мир кубический (сервер или клиент) */
    public static boolean isCubic(World world) {
        return world != null && ((ICubicWorld) world).eh$cubic() != null;
    }

    /** Мир расширенный (фиксированный диапазон) или кубический */
    public static boolean isTall(World world) {
        return world != null && (ExtendedHeight.isExtended(world) || isCubic(world));
    }

    /** Нижний допустимый y: у ванильного и фиксированного — диапазон, у кубического — предел мира */
    public static int minY(World world) {
        return ((ICubicWorld) world).eh$yMin();
    }

    /** Верхний допустимый y (не включительно) */
    public static int maxYExcl(World world) {
        return ((ICubicWorld) world).eh$yMaxExcl();
    }
}
