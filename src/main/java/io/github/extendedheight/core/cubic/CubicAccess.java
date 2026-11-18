package io.github.extendedheight.core.cubic;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.core.ICubicWorld;

/** Доступ к кубам: LOAD (getBlock подгружает с диска), PEEK (без диска) и режим потока noLoad */
public final class CubicAccess {

    /** Глубина вложенных noLoad потока */
    private static final ThreadLocal<int[]> NO_LOAD = ThreadLocal.withInitial(() -> new int[1]);

    private CubicAccess() {}

    /** Включить «без подгрузки» для потока: getBlock в незагруженном кубе даёт воздух */
    public static void beginNoLoad() {
        NO_LOAD.get()[0]++;
    }

    public static void endNoLoad() {
        int[] d = NO_LOAD.get();
        if (d[0] > 0) {
            d[0]--;
        }
    }

    public static boolean isNoLoad() {
        return NO_LOAD.get()[0] > 0;
    }

    static CubicWorld of(World world) {
        Object cw = ((ICubicWorld) world).eh$cubic();
        return (CubicWorld) cw;
    }

    public static boolean isCubeLoaded(World world, int cx, int cy, int cz) {
        return of(world).peekCube(cx, cy, cz) != null;
    }

    public static Block peekBlock(World world, int x, int y, int z) {
        Cube c = of(world).peekCube(x >> 4, y >> 4, z >> 4);
        ExtendedBlockStorage ebs = c == null ? null : c.storage();
        return ebs == null ? Blocks.air : ebs.getBlockByExtId(x & 15, y & 15, z & 15);
    }

    public static int peekMeta(World world, int x, int y, int z) {
        Cube c = of(world).peekCube(x >> 4, y >> 4, z >> 4);
        ExtendedBlockStorage ebs = c == null ? null : c.storage();
        return ebs == null ? 0 : ebs.getExtBlockMetadata(x & 15, y & 15, z & 15);
    }

    /** Явная подгрузка с диска без генерации; false — куб не сгенерирован */
    public static boolean loadCube(World world, int cx, int cy, int cz) {
        CubicWorld cw = of(world);
        return cw.loadCube(cx, cy, cz) != null;
    }
}
