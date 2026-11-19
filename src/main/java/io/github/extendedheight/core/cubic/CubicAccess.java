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
        return cw instanceof CubicWorld ? (CubicWorld) cw : null;
    }

    /** Загруженный куб сервера или пришедший куб клиента (C5) */
    static Cube peek(World world, int cx, int cy, int cz) {
        Object cw = ((ICubicWorld) world).eh$cubic();
        if (cw instanceof ClientCubicWorld) {
            return ((ClientCubicWorld) cw).peekCube(cx, cy, cz);
        }
        return ((CubicWorld) cw).peekCube(cx, cy, cz);
    }

    public static boolean isCubeLoaded(World world, int cx, int cy, int cz) {
        return peek(world, cx, cy, cz) != null;
    }

    public static Block peekBlock(World world, int x, int y, int z) {
        Cube c = peek(world, x >> 4, y >> 4, z >> 4);
        ExtendedBlockStorage ebs = c == null ? null : c.storage();
        return ebs == null ? Blocks.air : ebs.getBlockByExtId(x & 15, y & 15, z & 15);
    }

    public static int peekMeta(World world, int x, int y, int z) {
        Cube c = peek(world, x >> 4, y >> 4, z >> 4);
        ExtendedBlockStorage ebs = c == null ? null : c.storage();
        return ebs == null ? 0 : ebs.getExtBlockMetadata(x & 15, y & 15, z & 15);
    }

    /** Явная подгрузка с диска без генерации; false — куб не сгенерирован (на клиенте — не пришёл) */
    public static boolean loadCube(World world, int cx, int cy, int cz) {
        CubicWorld cw = of(world);
        return cw == null ? isCubeLoaded(world, cx, cy, cz) : cw.loadCube(cx, cy, cz) != null;
    }

    /** C6: верх непрозрачного столбика сервера по индексу (+1); колонка не загружена — MIN_VALUE */
    public static int surfaceTop(World world, int x, int z) {
        CubicWorld cw = of(world);
        CubicColumn col = cw == null ? null : cw.peekColumn(x >> 4, z >> 4);
        if (col == null) {
            return Integer.MIN_VALUE;
        }
        int t = cw.light.topY(col, x & 15, z & 15);
        return t == SurfaceIndex.NONE ? Integer.MIN_VALUE : t + 1;
    }
}
