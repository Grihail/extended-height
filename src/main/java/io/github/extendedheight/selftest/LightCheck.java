package io.github.extendedheight.selftest;

import java.util.List;

import net.minecraft.block.Block;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import io.github.extendedheight.api.HeightRange;

/** Проверка света чанков по правилу World.computeLightValue: клетки ниже правила (недосвет) и выше (пересвет) */
final class LightCheck {

    private static final int[][] DIRS = { { 1, 0, 0 }, { -1, 0, 0 }, { 0, 1, 0 }, { 0, -1, 0 }, { 0, 0, 1 },
        { 0, 0, -1 } };

    /** {небо ниже, небо выше, блок ниже, блок выше, проверено клеток} по освещённым чанкам списка */
    static long[] run(World world, HeightRange range, List<Chunk> chunks) {
        long[] r = new long[5];
        for (Chunk c : chunks) {
            if (!c.isLightPopulated) {
                continue;
            }
            int x0 = c.xPosition << 4, z0 = c.zPosition << 4;
            for (int lx = 0; lx < 16; lx++) {
                for (int lz = 0; lz < 16; lz++) {
                    for (int y = range.minY; y <= range.maxY; y++) {
                        int x = x0 + lx, z = z0 + lz;
                        Block b = c.getBlock(lx, y, lz);
                        int opacity = b.getLightOpacity(world, x, y, z);
                        int emission = b.getLightValue(world, x, y, z);
                        int sky = rule(
                            world,
                            range,
                            x,
                            y,
                            z,
                            EnumSkyBlock.Sky,
                            c.canBlockSeeTheSky(lx, y, lz),
                            emission,
                            opacity);
                        int block = rule(world, range, x, y, z, EnumSkyBlock.Block, false, emission, opacity);
                        int storedSky = c.getSavedLightValue(EnumSkyBlock.Sky, lx, y, lz);
                        int storedBlock = c.getSavedLightValue(EnumSkyBlock.Block, lx, y, lz);
                        r[0] += storedSky < sky ? 1 : 0;
                        r[1] += storedSky > sky ? 1 : 0;
                        r[2] += storedBlock < block ? 1 : 0;
                        r[3] += storedBlock > block ? 1 : 0;
                        r[4]++;
                    }
                }
            }
        }
        return r;
    }

    /** Значение клетки по правилу computeLightValue; излучение блока меняет непрозрачность и для неба */
    private static int rule(World world, HeightRange range, int x, int y, int z, EnumSkyBlock type, boolean seesSky,
        int emission, int opacity) {
        if (type == EnumSkyBlock.Sky && seesSky) {
            return 15;
        }
        int own = type == EnumSkyBlock.Sky ? 0 : emission;
        if (opacity >= 15 && emission > 0) {
            opacity = 1;
        }
        if (opacity < 1) {
            opacity = 1;
        }
        if (opacity >= 15) {
            return 0;
        }
        if (own >= 14) {
            return own;
        }
        int best = own;
        for (int[] d : DIRS) {
            int ny = y + d[1];
            if (ny < range.minY || ny > range.maxY) {
                continue;
            }
            best = Math.max(best, world.getSavedLightValue(type, x + d[0], ny, z + d[2]) - opacity);
        }
        return best;
    }
}
