package io.github.extendedheight.core;

import java.util.HashMap;
import java.util.Map;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.EmptyChunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.api.HeightRange;

/** Небо после смены высоты столбца (relightBlock): один BFS гашения и роста вместо 5 × высота updateLightByType */
public final class ColumnSkyRelight {

    /** Очереди переиспользуются в потоке (сервер и клиент) */
    private static final ThreadLocal<ColumnSkyRelight> CURRENT = ThreadLocal.withInitial(ColumnSkyRelight::new);

    private static final int[] DX = { 1, -1, 0, 0, 0, 0 };
    private static final int[] DY = { 0, 0, 1, -1, 0, 0 };
    private static final int[] DZ = { 0, 0, 0, 0, 1, -1 };

    private World world;
    private HeightRange range;
    /** Убывание: x, y, z, прежний уровень */
    private int[] dec = new int[4096 * 4];
    private int decHead, decTail;
    /** Рост: x, y, z */
    private int[] inc = new int[4096 * 3];
    private int incHead, incTail;
    private final Map<Long, Chunk> chunks = new HashMap<>();
    private long lastKey = Long.MIN_VALUE;
    private Chunk lastChunk;
    /** Коробка изменённых клеток для перерисовки */
    private int minX, minY, minZ, maxX, maxY, maxZ;
    private boolean changed;

    private ColumnSkyRelight() {}

    /** Столбец x, z сменил высоту old -> new (карта высот уже новая): клетки между ними потеряли или получили небо */
    public static void relight(World world, HeightRange range, Chunk self, int x, int z, int oldHeight, int newHeight) {
        ColumnSkyRelight r = CURRENT.get();
        if (r.world != null) {
            r = new ColumnSkyRelight(); // вложенный вызов из перерисовки или чужого кода: свои очереди
        }
        r.world = world;
        r.range = range;
        try {
            r.run(self, x, z, oldHeight, newHeight);
        } finally {
            r.world = null;
            r.chunks.clear();
            r.lastKey = Long.MIN_VALUE;
            r.lastChunk = null;
        }
    }

    private void run(Chunk self, int x, int z, int oldHeight, int newHeight) {
        decHead = decTail = incHead = incTail = 0;
        changed = false;
        int lx = x & 15, lz = z & 15;
        lastKey = ChunkCoordIntPair.chunkXZ2Int(x >> 4, z >> 4);
        lastChunk = self;
        chunks.put(lastKey, self);
        if (newHeight > oldHeight) {
            // Столбец затенён: клетки [old, new) были небом (15), их свет и всё, что от него зависело, гасится
            for (int y = Math.max(oldHeight, range.minY); y < newHeight && y <= range.maxY; y++) {
                set(self, lx, y, lz, x, z, 0);
                pushDec(x, y, z, 15);
            }
            decrease();
        } else {
            // Столбец открыт: клетки [new, old) теперь небо
            for (int y = Math.max(newHeight, range.minY); y < oldHeight && y <= range.maxY; y++) {
                if (get(self, lx, y, lz) < 15) {
                    set(self, lx, y, lz, x, z, 15);
                }
                pushInc(x, y, z);
            }
        }
        increase();
        if (changed) {
            world.markBlockRangeForRenderUpdate(minX, minY, minZ, maxX, maxY, maxZ);
        }
    }

    /** Гасит соседей, чей свет мог прийти от погашенной клетки; независимые идут источниками в рост */
    private void decrease() {
        while (decHead < decTail) {
            int x = dec[decHead++], y = dec[decHead++], z = dec[decHead++], level = dec[decHead++];
            for (int d = 0; d < 6; d++) {
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                if (ny < range.minY || ny > range.maxY) {
                    continue;
                }
                Chunk nc = chunk(nx, nz);
                if (nc == null) {
                    continue;
                }
                int lx = nx & 15, lz = nz & 15;
                if (nc.canBlockSeeTheSky(lx, ny, lz)) {
                    pushInc(nx, ny, nz);
                    continue;
                }
                int cur = get(nc, lx, ny, lz);
                if (cur == 0) {
                    continue;
                }
                if (cur < level) {
                    set(nc, lx, ny, lz, nx, nz, 0);
                    pushDec(nx, ny, nz, cur);
                } else {
                    pushInc(nx, ny, nz);
                }
            }
        }
    }

    /** Рост по правилу computeLightValue (Sky): сосед получает уровень минус свою непрозрачность */
    private void increase() {
        while (incHead < incTail) {
            int x = inc[incHead++], y = inc[incHead++], z = inc[incHead++];
            Chunk c = chunk(x, z);
            int v = get(c, x & 15, y, z & 15);
            if (v <= 1) {
                continue;
            }
            for (int d = 0; d < 6; d++) {
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                if (ny < range.minY || ny > range.maxY) {
                    continue;
                }
                Chunk nc = chunk(nx, nz);
                if (nc == null) {
                    continue;
                }
                int lx = nx & 15, lz = nz & 15;
                if (nc.canBlockSeeTheSky(lx, ny, lz)) {
                    continue;
                }
                int cur = get(nc, lx, ny, lz);
                if (cur >= v - 1) {
                    continue;
                }
                int opacity = opacity(nc, lx, ny, lz, nx, nz);
                if (opacity >= 15) {
                    continue;
                }
                int candidate = v - opacity;
                if (candidate > cur) {
                    set(nc, lx, ny, lz, nx, nz, candidate);
                    pushInc(nx, ny, nz);
                }
            }
        }
    }

    // ---- доступ к чанкам и секциям ----

    private Chunk chunk(int x, int z) {
        long key = ChunkCoordIntPair.chunkXZ2Int(x >> 4, z >> 4);
        if (key == lastKey) {
            return lastChunk;
        }
        Chunk c = chunks.get(key);
        if (c == null && !chunks.containsKey(key)) {
            // Только загруженные: свет не грузит и не генерирует чанки
            c = world.getChunkProvider()
                .chunkExists(x >> 4, z >> 4) ? world.getChunkFromChunkCoords(x >> 4, z >> 4) : null;
            if (c instanceof EmptyChunk) {
                c = null; // клиент: chunkExists всегда true, незагруженный — общая заглушка, в неё не пишем
            }
            chunks.put(key, c);
        }
        lastKey = key;
        lastChunk = c;
        return c;
    }

    private ExtendedBlockStorage section(Chunk c, int y) {
        int index = range.sectionIndex(y);
        ExtendedBlockStorage[] arr = c.getBlockStorageArray();
        return index >= 0 && index < arr.length ? arr[index] : null;
    }

    /** Как getSavedLightValue(Sky): без секции — 15 под небом, иначе 0 */
    private int get(Chunk c, int lx, int y, int lz) {
        ExtendedBlockStorage s = section(c, y);
        if (s == null) {
            return c.canBlockSeeTheSky(lx, y, lz) ? 15 : 0;
        }
        return s.getExtSkylightValue(lx, y & 15, lz);
    }

    private void set(Chunk c, int lx, int y, int lz, int x, int z, int value) {
        int index = range.sectionIndex(y);
        ExtendedBlockStorage[] arr = c.getBlockStorageArray();
        if (index < 0 || index >= arr.length) {
            return;
        }
        ExtendedBlockStorage s = arr[index];
        if (s == null) {
            // Пустая секция читается по карте высот: то же значение не требует секции
            if (value == (c.canBlockSeeTheSky(lx, y, lz) ? 15 : 0)) {
                return;
            }
            s = newSection(c, arr, index, y);
        }
        s.setExtSkylightValue(lx, y & 15, lz, value);
        c.isModified = true;
        if (!changed) {
            changed = true;
            minX = maxX = x;
            minY = maxY = y;
            minZ = maxZ = z;
        } else {
            if (x < minX) minX = x;
            if (x > maxX) maxX = x;
            if (y < minY) minY = y;
            if (y > maxY) maxY = y;
            if (z < minZ) minZ = z;
            if (z > maxZ) maxZ = z;
        }
    }

    /** Новая секция воздуха: небо по карте высот, как читалась пустая (без generateSkylightMap всего чанка) */
    private static ExtendedBlockStorage newSection(Chunk c, ExtendedBlockStorage[] arr, int index, int y) {
        int base = y >> 4 << 4;
        ExtendedBlockStorage s = new ExtendedBlockStorage(base, true);
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int from = c.heightMap[lz << 4 | lx] - base;
                for (int ly = Math.max(0, from); ly < 16; ly++) {
                    s.setExtSkylightValue(lx, ly, lz, 15);
                }
            }
        }
        arr[index] = s;
        return s;
    }

    /** Непрозрачность по computeLightValue: не меньше 1, у светящегося блока 15 считается за 1 */
    private int opacity(Chunk c, int lx, int y, int lz, int x, int z) {
        ExtendedBlockStorage s = section(c, y);
        if (s == null) {
            return 1;
        }
        Block b = s.getBlockByExtId(lx, y & 15, lz);
        if (b == Blocks.air) {
            return 1;
        }
        int opacity = b.getLightOpacity(world, x, y, z);
        if (opacity >= 15 && b.getLightValue(world, x, y, z) > 0) {
            opacity = 1;
        }
        return Math.max(1, opacity);
    }

    // ---- очереди ----

    private void pushDec(int x, int y, int z, int level) {
        if (decTail + 4 > dec.length) {
            if (decHead > 0) {
                System.arraycopy(dec, decHead, dec, 0, decTail - decHead);
                decTail -= decHead;
                decHead = 0;
            }
            if (decTail + 4 > dec.length) {
                int[] q = new int[dec.length * 2];
                System.arraycopy(dec, 0, q, 0, decTail);
                dec = q;
            }
        }
        dec[decTail++] = x;
        dec[decTail++] = y;
        dec[decTail++] = z;
        dec[decTail++] = level;
    }

    private void pushInc(int x, int y, int z) {
        if (incTail + 3 > inc.length) {
            if (incHead > 0) {
                System.arraycopy(inc, incHead, inc, 0, incTail - incHead);
                incTail -= incHead;
                incHead = 0;
            }
            if (incTail + 3 > inc.length) {
                int[] q = new int[inc.length * 2];
                System.arraycopy(inc, 0, q, 0, incTail);
                inc = q;
            }
        }
        inc[incTail++] = x;
        inc[incTail++] = y;
        inc[incTail++] = z;
    }
}
