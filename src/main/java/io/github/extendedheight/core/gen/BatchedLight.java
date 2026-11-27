package io.github.extendedheight.core.gen;

import java.util.HashMap;
import java.util.Map;

import net.minecraft.block.Block;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.core.EhConfig;

/**
 * G3 (точечно): свет светящихся блоков при заселении света чанка (func_150809_p) одним многоисточниковым BFS вместо
 * пошагового пересчёта на каждый блок; правило — World.computeLightValue для блочного света, только увеличение
 */
public final class BatchedLight {

    /** Вложенность func_150809_p в потоке: источники копятся до выхода из внешнего вызова */
    private static final ThreadLocal<BatchedLight> CURRENT = new ThreadLocal<>();

    private final World world;
    private final HeightRange range;
    private int depth;
    /** Очередь BFS: упакованные x, y, z; растёт при необходимости */
    private int[] queue = new int[4096 * 3];
    private int head, tail;
    private final Map<Long, Chunk> chunks = new HashMap<>();
    private int sources;
    /** Клетки-промежутки первого цикла func_150811_f (тень под навесом): небесный свет собирается здесь */
    private int[] gaps = new int[1024 * 3];
    private int gapCount;
    /** Кэш проверки «соседи в радиусе 17 загружены» по колонке: от y она не зависит */
    private final Map<Long, Boolean> nearLoaded = new HashMap<>();

    private BatchedLight(World world, HeightRange range) {
        this.world = world;
        this.range = range;
    }

    public static boolean enabled() {
        return EhConfig.batchedEmitterLight;
    }

    /** Начало func_150809_p расширенного чанка */
    public static void begin(World world) {
        BatchedLight cur = CURRENT.get();
        if (cur == null) {
            cur = new BatchedLight(world, ExtendedHeight.getRange(world));
            CURRENT.set(cur);
        }
        cur.depth++;
    }

    /** Конец func_150809_p: у внешнего вызова — один BFS по всем накопленным источникам */
    public static void end() {
        BatchedLight cur = CURRENT.get();
        if (cur == null) {
            return;
        }
        if (--cur.depth == 0) {
            CURRENT.remove();
            cur.flush();
        }
    }

    /** Собирается ли пакет света этого мира в текущем потоке */
    public static boolean active(World world) {
        BatchedLight cur = CURRENT.get();
        return cur != null && cur.world == world;
    }

    /** Светящийся блок из второго цикла func_150811_f; false — пакет не собирается, звать ванильный пересчёт */
    public static boolean add(World world, int x, int y, int z) {
        BatchedLight cur = CURRENT.get();
        if (cur == null || cur.world != world) {
            return false;
        }
        cur.seed(x, y, z);
        return true;
    }

    /**
     * Промежуток первого цикла func_150811_f: -1 — пакет не собирается (звать ванильный пересчёт), 0 — нет соседей в
     * радиусе 17 (как отказ func_147451_t), 1 — клетка собрана
     */
    public static int gap(World world, int x, int y, int z) {
        BatchedLight cur = CURRENT.get();
        if (cur == null || cur.world != world) {
            return -1;
        }
        long key = ChunkCoordIntPair.chunkXZ2Int(x, z);
        Boolean ok = cur.nearLoaded.get(key);
        if (ok == null) {
            // Как doChunksNearChunkExist(x, y, z, 17): по y коробка всегда пересекает диапазон мира
            ok = world.checkChunksExist(x - 17, y - 17, z - 17, x + 17, y + 17, z + 17);
            cur.nearLoaded.put(key, ok);
        }
        if (!ok) {
            return 0;
        }
        if (cur.gapCount * 3 + 3 > cur.gaps.length) {
            int[] g = new int[cur.gaps.length * 2];
            System.arraycopy(cur.gaps, 0, g, 0, cur.gapCount * 3);
            cur.gaps = g;
        }
        cur.gaps[cur.gapCount * 3] = x;
        cur.gaps[cur.gapCount * 3 + 1] = y;
        cur.gaps[cur.gapCount * 3 + 2] = z;
        cur.gapCount++;
        return 1;
    }

    // ---- BFS ----

    private Chunk chunk(int x, int z) {
        long key = ChunkCoordIntPair.chunkXZ2Int(x >> 4, z >> 4);
        Chunk c = chunks.get(key);
        if (c == null && !chunks.containsKey(key)) {
            // Только загруженные: свет не должен грузить и генерировать чанки
            c = world.getChunkProvider()
                .chunkExists(x >> 4, z >> 4) ? world.getChunkFromChunkCoords(x >> 4, z >> 4) : null;
            chunks.put(key, c);
        }
        return c;
    }

    private void push(int x, int y, int z) {
        if (tail + 3 > queue.length) {
            if (head > 0) {
                System.arraycopy(queue, head, queue, 0, tail - head);
                tail -= head;
                head = 0;
            }
            if (tail + 3 > queue.length) {
                int[] q = new int[queue.length * 2];
                System.arraycopy(queue, 0, q, 0, tail);
                queue = q;
            }
        }
        queue[tail++] = x;
        queue[tail++] = y;
        queue[tail++] = z;
    }

    /** Источник: значение по правилу computeLightValue от излучения, если оно выше текущего */
    private void seed(int x, int y, int z) {
        Chunk c = chunk(x, z);
        if (c == null) {
            return;
        }
        Block b = c.getBlock(x & 15, y, z & 15);
        int emission = b.getLightValue(world, x, y, z);
        int current = c.getSavedLightValue(EnumSkyBlock.Block, x & 15, y, z & 15);
        int value = Math.max(emission, current);
        if (emission > current) {
            c.setLightValue(EnumSkyBlock.Block, x & 15, y, z & 15, emission);
        }
        if (value > 1) {
            sources++;
            push(x, y, z);
        }
    }

    private static final int[][] DIRS = { { 1, 0, 0 }, { -1, 0, 0 }, { 0, 1, 0 }, { 0, -1, 0 }, { 0, 0, 1 },
        { 0, 0, -1 } };

    private void flush() {
        flushBlock();
        flushSky();
    }

    private void flushBlock() {
        while (head < tail) {
            int x = queue[head++], y = queue[head++], z = queue[head++];
            Chunk c = chunk(x, z);
            int v = c.getSavedLightValue(EnumSkyBlock.Block, x & 15, y, z & 15);
            if (v <= 1) {
                continue;
            }
            for (int[] d : DIRS) {
                int nx = x + d[0], ny = y + d[1], nz = z + d[2];
                if (ny < range.minY || ny > range.maxY) {
                    continue;
                }
                Chunk nc = chunk(nx, nz);
                if (nc == null) {
                    continue;
                }
                int cur = nc.getSavedLightValue(EnumSkyBlock.Block, nx & 15, ny, nz & 15);
                if (cur >= v - 1) {
                    continue;
                }
                Block nb = nc.getBlock(nx & 15, ny, nz & 15);
                int emission = nb.getLightValue(world, nx, ny, nz);
                // computeLightValue: непрозрачный источник пропускает как прозрачность 1, полностью непрозрачное — 0
                int opacity = nb.getLightOpacity(world, nx, ny, nz);
                if (opacity >= 15 && emission > 0) {
                    opacity = 1;
                }
                if (opacity < 1) {
                    opacity = 1;
                }
                if (opacity >= 15 || emission >= 14) {
                    continue;
                }
                int candidate = v - opacity;
                if (candidate > cur) {
                    nc.setLightValue(EnumSkyBlock.Block, nx & 15, ny, nz & 15, candidate);
                    push(nx, ny, nz);
                }
            }
        }
    }

    /** Небесный свет промежутков: значение по правилу computeLightValue (Sky) от соседей, затем рост соседей */
    private void flushSky() {
        head = 0;
        tail = 0;
        for (int i = 0; i < gapCount; i++) {
            int x = gaps[i * 3], y = gaps[i * 3 + 1], z = gaps[i * 3 + 2];
            Chunk c = chunk(x, z);
            if (c == null) {
                continue;
            }
            int v = skyValue(c, x, y, z);
            if (v > c.getSavedLightValue(EnumSkyBlock.Sky, x & 15, y, z & 15)) {
                c.setLightValue(EnumSkyBlock.Sky, x & 15, y, z & 15, v);
                push(x, y, z);
            }
        }
        while (head < tail) {
            int x = queue[head++], y = queue[head++], z = queue[head++];
            Chunk c = chunk(x, z);
            int v = c.getSavedLightValue(EnumSkyBlock.Sky, x & 15, y, z & 15);
            if (v <= 1) {
                continue;
            }
            for (int[] d : DIRS) {
                int nx = x + d[0], ny = y + d[1], nz = z + d[2];
                if (ny < range.minY || ny > range.maxY) {
                    continue;
                }
                Chunk nc = chunk(nx, nz);
                if (nc == null || nc.canBlockSeeTheSky(nx & 15, ny, nz & 15)) {
                    continue;
                }
                int cur = nc.getSavedLightValue(EnumSkyBlock.Sky, nx & 15, ny, nz & 15);
                if (cur >= v - 1) {
                    continue;
                }
                int opacity = opacity(nc.getBlock(nx & 15, ny, nz & 15), nx, ny, nz);
                if (opacity >= 15) {
                    continue;
                }
                int candidate = v - opacity;
                if (candidate > cur) {
                    nc.setLightValue(EnumSkyBlock.Sky, nx & 15, ny, nz & 15, candidate);
                    push(nx, ny, nz);
                }
            }
        }
    }

    /** Непрозрачность по computeLightValue: у светящегося блока непрозрачность 15 считается за 1 (и для неба) */
    private int opacity(Block b, int x, int y, int z) {
        int opacity = b.getLightOpacity(world, x, y, z);
        if (opacity >= 15 && b.getLightValue(world, x, y, z) > 0) {
            opacity = 1;
        }
        return Math.max(1, opacity);
    }

    /** computeLightValue для неба: 15 под открытым небом, иначе лучший сосед минус непрозрачность */
    private int skyValue(Chunk c, int x, int y, int z) {
        if (c.canBlockSeeTheSky(x & 15, y, z & 15)) {
            return 15;
        }
        int opacity = opacity(c.getBlock(x & 15, y, z & 15), x, y, z);
        if (opacity >= 15) {
            return 0;
        }
        int best = 0;
        for (int[] d : DIRS) {
            int nx = x + d[0], ny = y + d[1], nz = z + d[2];
            if (ny < range.minY || ny > range.maxY) {
                continue;
            }
            Chunk nc = chunk(nx, nz);
            if (nc != null) {
                best = Math.max(best, nc.getSavedLightValue(EnumSkyBlock.Sky, nx & 15, ny, nz & 15));
            }
        }
        return Math.max(0, best - opacity);
    }
}
