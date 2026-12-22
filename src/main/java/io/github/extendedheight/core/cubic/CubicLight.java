package io.github.extendedheight.core.cubic;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.block.Block;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.api.gen.CubicColumnContext;
import io.github.extendedheight.core.SectionBlocks;
import io.github.extendedheight.core.cubic.gen.CubeLight;
import io.github.extendedheight.core.cubic.gen.CubePipeline;
import io.github.extendedheight.core.cubic.io.CubicStorage;
import io.github.extendedheight.core.gen.BlockTables;

/** C4: свет кубического мира — верх неба колонок, пересвет кубов по 3×3×3, долги выгруженных; главный поток */
public final class CubicLight implements CubePipeline.SkyView {

    static final int NONE = SurfaceIndex.NONE;
    /** Бюджет пересвета за тик */
    private static final long BUDGET_NANOS = 4_000_000L;
    /** Расстояние, на которое доходит свет */
    private static final int REACH = 15;

    final CubicWorld w;
    /** Верх неба колонок для рабочих потоков: неизменяемые массивы */
    private final ConcurrentHashMap<Long, int[]> published = new ConcurrentHashMap<>();
    /** Колонки, которых точно нет на диске (не грузим их ради долгов и сверки) */
    private final Set<Long> absent = new HashSet<>();
    private final ArrayDeque<Cube> queue = new ArrayDeque<>();
    /** Кубы, ждущие соседей из конвейера */
    private final java.util.List<Cube> waiting = new java.util.ArrayList<>();
    /** Сколько раз куб может ждать соседей (проверка раз в секунду) */
    private static final int MAX_DEFERS = 5;
    private int ticks;
    private final CubeLight.Region region = new CubeLight.Region();
    private final CubicColumn[] cols = new CubicColumn[9];
    /** Старые id блоков вложенных setBlock: (x, y, z, id) */
    private int[] stack = new int[64];
    private int depth;

    // ---- счётчики (главный поток) ----
    public long relights, relightNanos, queued, skyEvents, edits, debtsSet, debtRelights, checkRelights,
        validateRelights, missingRelights, edgeRelights, deferred;

    CubicLight(CubicWorld w) {
        this.w = w;
    }

    // ---- подсказки и верх неба ----

    /** Подсказки генератора колонки (чистая функция генератора) или null */
    private CubicColumnContext hints(int cx, int cz) {
        CubePipeline p = w.pipeline();
        return p == null ? null : p.columnHints(cx, cz);
    }

    private int[] hintCubes(CubicColumn col) {
        if (col.hintCubes == null) {
            col.hintCubes = CubePipeline.hintTops(hints(col.cx, col.cz));
        }
        return col.hintCubes;
    }

    /** Верхний несгенерированный куб под подсказкой (земля, которую ещё не сгенерировали) или NONE */
    private int ungenTop(CubicColumn col, int i) {
        int hc = hintCubes(col)[i];
        if (hc == NONE) {
            return NONE;
        }
        int m = col.generated.highestMissingAtOrBelow(hc);
        return m < w.minCubeY ? NONE : m;
    }

    /** Верх неба по столбикам в кубах: max(верх непрозрачного по индексу, верх несгенерированной земли) */
    int[] tops(CubicColumn col) {
        if (col.skyTop == null) {
            int[] t = new int[256];
            for (int i = 0; i < 256; i++) {
                t[i] = Math.max(col.surface.topCube(i & 15, i >> 4), ungenTop(col, i));
            }
            col.skyTop = t;
            published.put(key(col.cx, col.cz), t);
        }
        return col.skyTop;
    }

    private static long key(int cx, int cz) {
        // C7: перемешанный ключ — у chunkXZ2Int хеш Long равен x ^ z
        return ChunkCoordIntPair.chunkXZ2Int(cx, cz) * 0x9E3779B97F4A7C15L;
    }

    /** Рабочие потоки: верх неба колонки мира или null — колонки нет (конвейер берёт подсказку) */
    @Override
    public int[] tops(int cx, int cz) {
        return published.get(key(cx, cz));
    }

    /** Колонки нет в мире: верх по подсказке, как у конвейера (всё несгенерировано) */
    private int[] fallbackTops(int cx, int cz) {
        return CubePipeline.hintTops(hints(cx, cz));
    }

    /** Колонка готова (загружена или создана): верх неба считается и публикуется */
    void columnReady(CubicColumn col) {
        col.skyTop = null;
        col.hintCubes = null;
        col.topValid = false;
        absent.remove(key(col.cx, col.cz));
        tops(col);
    }

    void columnUnloaded(CubicColumn col) {
        published.remove(key(col.cx, col.cz));
    }

    /** Стенд: подсказки включили или выключили — верх неба всех колонок заново */
    public void rebuildTops() {
        for (Object o : w.world.theChunkProviderServer.loadedChunks) {
            CubicColumn col = (CubicColumn) ((io.github.extendedheight.core.ICubicChunk) o).eh$cubic();
            if (col != null) {
                col.hintCubes = null;
                col.skyTop = null;
                col.topValid = false;
                tops(col);
            }
        }
    }

    /** Пересчёт верха неба; изменения — события неба для соседних кубов (кроме except) */
    private void recomputeTops(CubicColumn col, Cube except) {
        int[] old = tops(col);
        int[] nu = new int[256];
        int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
        for (int i = 0; i < 256; i++) {
            nu[i] = Math.max(col.surface.topCube(i & 15, i >> 4), ungenTop(col, i));
            int a = old[i], b = nu[i];
            if (a != b) {
                // Куб c зависит от верха выше c + 1: меняется у c от min - 1 до max - 2
                int mn = Math.min(a, b), mx = Math.max(a, b);
                lo = Math.min(lo, mn == NONE ? Integer.MIN_VALUE : mn - 1);
                hi = Math.max(hi, mx - 2);
            }
        }
        if (lo == Integer.MAX_VALUE) {
            return;
        }
        col.skyTop = nu;
        col.topValid = false;
        published.put(key(col.cx, col.cz), nu);
        if (lo <= hi) {
            skyEvents++;
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    touchColumn(col.cx + dx, col.cz + dz, lo, hi, Integer.MAX_VALUE, Integer.MIN_VALUE, except, false);
                }
            }
        }
    }

    /** Наименьший верх неба колонки: куб ниже него верх не меняет */
    private static int minTop(int[] t) {
        int m = Integer.MAX_VALUE;
        for (int v : t) {
            m = Math.min(m, v);
        }
        return m;
    }

    /** Точный верх непрозрачного (y) столбика или NONE; внутри незагруженного куба — его верх */
    int topY(CubicColumn col, int x, int z) {
        if (!col.topValid) {
            int[] t = tops(col);
            int[] opacity = BlockTables.opacityTable();
            for (int i = 0; i < 256; i++) {
                int tc = t[i];
                int y = tc == NONE ? NONE : (tc << 4) + 15;
                if (tc != NONE && col.surface.topCube(i & 15, i >> 4) == tc) {
                    Cube c = col.get(tc);
                    ExtendedBlockStorage ebs = c == null ? null : c.storage();
                    if (ebs != null) {
                        y = scanDown(ebs, opacity, i, 15);
                        if (y == NONE) {
                            y = (tc << 4) + 15;
                        }
                    }
                }
                col.topY[i] = y;
            }
            col.topValid = true;
        }
        return col.topY[z << 4 | x];
    }

    /** Верхний непрозрачный y столбика i в хранилище не выше строки from или NONE */
    private static int scanDown(ExtendedBlockStorage ebs, int[] opacity, int i, int from) {
        byte[] lsb = SectionBlocks.lsb(ebs);
        NibbleArray m = SectionBlocks.msb(ebs);
        boolean wide = SectionBlocks.isWide(ebs);
        for (int y = from; y >= 0; y--) {
            int idx = y << 8 | i;
            int id = lsb[idx] & 255;
            if (m != null) {
                id = wide ? SectionBlocks.id(ebs, idx) : id | m.get(i & 15, y, i >> 4) << 8;
            }
            if (opacity[id] > 0) {
                return ebs.getYLocation() + y;
            }
        }
        return NONE;
    }

    /** Небо ли клетка: выше верха столбика */
    public boolean isSky(CubicColumn col, int x, int y, int z) {
        int t = topY(col, x & 15, z & 15);
        return t == NONE || y > t;
    }

    /** Свет нового хранилища пустого куба — как без хранилища: небо 15 выше верха, иначе 0 */
    void fillDefault(CubicColumn col, Cube cube) {
        ExtendedBlockStorage ebs = cube.storage();
        if (ebs == null || !w.hasSky || ebs.getSkylightArray() == null) {
            return;
        }
        byte[] sky = ebs.getSkylightArray().data;
        int base = cube.cy << 4;
        for (int i = 0; i < 4096; i++) {
            int t = topY(col, i & 15, i >> 4 & 15);
            if (t == NONE || base + (i >> 8) > t) {
                sky[i >> 1] |= (byte) ((i & 1) == 0 ? 0x0F : 0xF0);
            }
        }
    }

    // ---- вставка, выгрузка, колонки ----

    /** Перед вставкой куба: колонки 3×3 вокруг — в мире, если они есть на диске */
    void ensureColumns(int cx, int cz) {
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                columnIfExists(cx + dx, cz + dz);
            }
        }
    }

    /** Загруженная колонка; с диска, если она там есть; иначе null (новые колонки не создаются) */
    private CubicColumn columnIfExists(int cx, int cz) {
        CubicColumn c = w.peekColumn(cx, cz);
        if (c != null) {
            return c;
        }
        long k = key(cx, cz);
        if (absent.contains(k)) {
            return null;
        }
        if (w.storage()
            .readColumn(cx, cz).status == CubicStorage.Status.ABSENT) {
            if (absent.size() > 65536) {
                absent.clear();
            }
            absent.add(k);
            return null;
        }
        return w.column(cx, cz);
    }

    /** Закрытость неба над областью куба по текущему миру (колонки вне мира — по подсказке) */
    long[] blockedAbove(int cx, int cy, int cz) {
        long[] bits = new long[36];
        if (!w.hasSky) {
            return bits;
        }
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                CubicColumn c = w.peekColumn(cx + dx, cz + dz);
                int[] t = c != null ? tops(c) : fallbackTops(cx + dx, cz + dz);
                CubeLight.fillBlocked(bits, t, dx, dz, cy);
            }
        }
        return bits;
    }

    /** Вставлен куб: сверка света конвейера, долги, «сгенерирован», верх неба, ждавшие его соседи */
    void inserted(CubicColumn col, Cube cube, long[] skyBits, boolean generated) {
        boolean relight = false;
        if (col.lightDebts.remove(cube.cy)) {
            relight = true;
            debtRelights++;
        }
        if (cube.lightEdges != 0) {
            relight = true;
            edgeRelights++;
        }
        if (skyBits != null && !Arrays.equals(skyBits, blockedAbove(cube.cx, cube.cy, cube.cz))) {
            relight = true;
            validateRelights++;
        }
        boolean genChanged = col.generated.add(cube.cy, cube.cy);
        if (generated || genChanged) {
            int[] t = tops(col);
            if (cube.cy >= minTop(t)) {
                recomputeTops(col, cube);
            }
        }
        if (relight) {
            enqueue(cube);
        }
        // Соседи, посчитанные без этого куба
        for (int k = 0; k < 27; k++) {
            if (k == 13) {
                continue;
            }
            int dx = k % 3 - 1, dz = k / 3 % 3 - 1, dy = k / 9 - 1;
            Cube n = w.peekCube(cube.cx + dx, cube.cy + dy, cube.cz + dz);
            if (n != null && (n.lightMissing & 1 << (26 - k)) != 0) {
                missingRelights++;
                enqueue(n);
            }
        }
    }

    /** Куб уходит из мира: недосчитанный свет считается сейчас (с тем, что загружено) */
    void unloading(Cube cube) {
        if (cube.lightQueued || cube.lightWaiting) {
            cube.lightQueued = false;
            cube.lightWaiting = false;
            relight(cube);
        }
    }

    // ---- очередь ----

    void enqueue(Cube c) {
        c.lightWaiting = false;
        if (!c.lightQueued) {
            c.lightQueued = true;
            queue.add(c);
            queued++;
        }
    }

    /** Пересвет по правке блока: без ожидания соседей */
    private void enqueueUrgent(Cube c) {
        c.lightUrgent = true;
        enqueue(c);
    }

    public int queueSize() {
        return queue.size() + waiting.size();
    }

    /** Пересвет из очереди до срока (0 — всё, без ожидания соседей) */
    public void process(long deadline) {
        while (!queue.isEmpty()) {
            if (deadline != 0 && System.nanoTime() > deadline) {
                return;
            }
            Cube c = queue.poll();
            if (!c.lightQueued) {
                continue;
            }
            c.lightQueued = false;
            if (c.state() != CubeState.LOADED) {
                continue;
            }
            if (deadline != 0 && !c.lightUrgent && c.lightDefers < MAX_DEFERS && awaitNeighbours(c)) {
                continue;
            }
            c.lightUrgent = false;
            c.lightDefers = 0;
            relight(c);
        }
    }

    /** Недостающие соседи уже в конвейере: куб ждёт их вставки (бит в lightMissing) */
    private boolean awaitNeighbours(Cube c) {
        CubePipeline p = w.pipelineIfCreated();
        if (p == null) {
            return false;
        }
        int mask = 0;
        for (int k = 0; k < 27; k++) {
            if (k == 13) {
                continue;
            }
            int x = c.cx + k % 3 - 1, y = c.cy + k / 9 - 1, z = c.cz + k / 3 % 3 - 1;
            if (w.isValidCubeY(y) && w.peekCube(x, y, z) == null && p.status(x, y, z) != 0) {
                mask |= 1 << k;
            }
        }
        if (mask == 0) {
            return false;
        }
        c.lightMissing |= mask;
        c.lightWaiting = true;
        waiting.add(c);
        deferred++;
        return true;
    }

    void tick() {
        if (++ticks % 20 == 0 && !waiting.isEmpty()) {
            // Ждущие соседей — снова в очередь: сосед мог уйти из конвейера
            for (Cube c : waiting) {
                if (c.lightWaiting && c.state() == CubeState.LOADED) {
                    c.lightDefers++;
                    enqueue(c);
                }
            }
            waiting.clear();
        }
        process(System.nanoTime() + BUDGET_NANOS);
    }

    /** Стенд: досчитать всё, включая ждущих соседей */
    public void flush() {
        for (Cube c : waiting) {
            if (c.lightWaiting && c.state() == CubeState.LOADED) {
                enqueue(c);
            }
        }
        waiting.clear();
        process(0);
    }

    // ---- пересвет куба ----

    private int[] emitters(Cube c) {
        if (c.lightEmitters == null) {
            c.lightEmitters = CubeLight.emitters(c.storage());
        }
        return c.lightEmitters;
    }

    /** Маска закрытия неба незагруженного куба: по индексу; несгенерированный под подсказкой — земля */
    private long[] missingMask(CubicColumn col, int cy) {
        if (!w.isValidCubeY(cy)) {
            return null;
        }
        long[] m = col.surface.opaqueAt(cy);
        if (m != null) {
            return m;
        }
        if (col.generated.contains(cy)) {
            return null;
        }
        int[] h = hintCubes(col);
        long[] out = null;
        for (int i = 0; i < 256; i++) {
            if (h[i] != NONE && cy <= h[i]) {
                if (out == null) {
                    out = new long[4];
                }
                out[i >> 6] |= 1L << (i & 63);
            }
        }
        return out;
    }

    /** Свет куба по окрестности 3×3×3 мира; незагруженные соседи — стены, куб помнит их */
    public void relight(Cube cube) {
        long t0 = System.nanoTime();
        CubicColumn col = w.peekColumn(cube.cx, cube.cz);
        if (col == null) {
            return;
        }
        CubeLight.Region r = region;
        r.reset();
        r.sky = w.hasSky;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                cols[(dz + 1) * 3 + dx + 1] = w.peekColumn(cube.cx + dx, cube.cz + dz);
            }
        }
        for (int k = 0; k < 27; k++) {
            int dx = k % 3 - 1, dz = k / 3 % 3 - 1, dy = k / 9 - 1;
            CubicColumn c = cols[(dz + 1) * 3 + dx + 1];
            int cy = cube.cy + dy;
            Cube n = c == null ? null : c.get(cy);
            if (n != null) {
                r.set(k, n.storage(), emitters(n), n.opaqueMask());
            } else {
                r.setMissing(k, c == null ? CubeLight.FULL : missingMask(c, cy));
            }
        }
        if (w.hasSky) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    CubicColumn c = cols[(dz + 1) * 3 + dx + 1];
                    if (c != null) {
                        r.blockAbove(tops(c), dx, dz, cube.cy);
                    } else {
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                r.blockAbove((dx + 1) * 16 + x, (dz + 1) * 16 + z);
                            }
                        }
                    }
                }
            }
        }
        CubeLight.Out out = new CubeLight.Out();
        CubeLight.compute(r, out);
        apply(col, cube, out.block, w.hasSky ? out.skyl : null, out.blockZero && out.skyDefault);
        cube.lightMissing = r.missingMask;
        int edges = r.missingMask != 0 ? Cube.EDGE_ALL : 0;
        if (cube.lightEdges != edges) {
            cube.lightEdges = edges;
            cube.dirty = true;
        }
        col.lightDebts.remove(cube.cy);
        SafeFill.fill(cols, null);
        relights++;
        relightNanos += System.nanoTime() - t0;
    }

    /** Свет в хранилище куба; пустому кубу хранилище создаётся, только если свет не как по умолчанию */
    void apply(CubicColumn col, Cube cube, byte[] block, byte[] sky, boolean isDefault) {
        ExtendedBlockStorage ebs = cube.storage();
        if (ebs == null) {
            if (isDefault) {
                return;
            }
            cube.storageForWrite(w.hasSky);
            col.updateWindow(cube.cy);
            ebs = cube.storage();
        }
        boolean changed = false;
        NibbleArray bl = ebs.getBlocklightArray();
        if (bl == null) {
            ebs.setBlocklightArray(new NibbleArray(block.clone(), 4));
            changed = true;
        } else if (!Arrays.equals(bl.data, block)) {
            System.arraycopy(block, 0, bl.data, 0, 2048);
            changed = true;
        }
        if (sky != null) {
            NibbleArray sl = ebs.getSkylightArray();
            if (sl == null) {
                ebs.setSkylightArray(new NibbleArray(sky.clone(), 4));
                changed = true;
            } else if (!Arrays.equals(sl.data, sky)) {
                System.arraycopy(sky, 0, sl.data, 0, 2048);
                changed = true;
            }
        }
        if (changed) {
            cube.dirty = true;
            // C5: свет изменился — игрокам, у которых этот куб есть, он уйдёт заново
            w.players.cubeChanged(cube);
        }
    }

    // ---- правки блоков ----

    /** Перед setBlock колонки: старый id клетки */
    void beforeSet(Cube cube, int x, int y, int z) {
        if (depth > 32) {
            // Вложенные вызовы не дошли до конца (исключение): стек заново
            depth = 0;
        }
        ExtendedBlockStorage ebs = cube.storage();
        int id = ebs == null ? 0 : BlockTables.blockId(ebs, (y & 15) << 8 | z << 4 | x);
        if (depth * 4 + 4 > stack.length) {
            stack = Arrays.copyOf(stack, stack.length * 2);
        }
        int at = depth++ * 4;
        stack[at] = x;
        stack[at + 1] = y;
        stack[at + 2] = z;
        stack[at + 3] = id;
    }

    /** После setBlock колонки: если свойства света клетки изменились — маски, верх неба, пересвет и долги */
    void afterSet(CubicColumn col, int x, int y, int z) {
        if (depth == 0) {
            return;
        }
        int at = --depth * 4;
        if (stack[at] != x || stack[at + 1] != y || stack[at + 2] != z) {
            depth = 0;
            return;
        }
        int oldId = stack[at + 3];
        int cy = y >> 4;
        Cube cube = col.get(cy);
        if (cube == null) {
            return;
        }
        ExtendedBlockStorage ebs = cube.storage();
        int newId = ebs == null ? 0 : BlockTables.blockId(ebs, (y & 15) << 8 | z << 4 | x);
        if (newId == oldId) {
            return;
        }
        int[] op = BlockTables.opacityTable(), em = BlockTables.emissionTable();
        byte[] eff = BlockTables.effTable();
        boolean opaqueChanged = op[oldId] > 0 != op[newId] > 0;
        if (!opaqueChanged && eff[oldId] == eff[newId] && em[oldId] == em[newId]) {
            return;
        }
        edits++;
        if (em[oldId] != em[newId]) {
            cube.lightEmitters = null;
        }
        int wx = (col.cx << 4) + x, wz = (col.cz << 4) + z;
        int lo = y, hi = y;
        if (opaqueChanged) {
            int i = z << 4 | x;
            int tcOld = tops(col)[i];
            cube.recalcColumn(x, z);
            col.surface.setCube(cy, cube.opaqueMask(), cube.nonAirMask());
            col.topValid = false;
            int tcNew = Math.max(col.surface.topCube(x, z), ungenTop(col, i));
            if (tcNew != tcOld) {
                int[] nu = col.skyTop.clone();
                nu[i] = tcNew;
                col.skyTop = nu;
                published.put(key(col.cx, col.cz), nu);
            }
            if (tcOld <= cy || tcNew <= cy) {
                // Правка в верхнем кубе столбика или выше: небо клеток между старым и новым верхом
                int newTop = topY(col, x, z);
                int oldTop;
                if (op[newId] > 0) {
                    oldTop = newTop == y ? topBelow(col, x, y, z) : newTop;
                } else {
                    oldTop = newTop == NONE || newTop < y ? y : newTop;
                }
                if (oldTop != newTop) {
                    lo = Math.min(lo, (newTop == NONE ? Integer.MIN_VALUE : Math.min(oldTop, newTop) + 1));
                    if (oldTop == NONE) {
                        lo = Integer.MIN_VALUE;
                    }
                    hi = Math.max(hi, Math.max(oldTop, newTop));
                }
            }
        }
        touchCells(wx, lo, hi, wz, cy, null);
    }

    /** Верх непрозрачного столбика ниже y (без клетки y) */
    private int topBelow(CubicColumn col, int x, int y, int z) {
        int i = z << 4 | x;
        int[] opacity = BlockTables.opacityTable();
        int cy = y >> 4;
        int best = NONE;
        Cube c = col.get(cy);
        if (c != null && c.storage() != null && (y & 15) > 0) {
            best = scanDown(c.storage(), opacity, i, (y & 15) - 1);
        }
        if (best == NONE) {
            int b = col.surface.nextBelow(x, z, cy);
            if (b != NONE) {
                Cube bc = col.get(b);
                best = bc != null && bc.storage() != null ? scanDown(bc.storage(), opacity, i, 15) : NONE;
                if (best == NONE) {
                    best = (b << 4) + 15;
                }
            }
        }
        int u = ungenTop(col, i);
        if (u != NONE && (u << 4) + 15 > best) {
            best = (u << 4) + 15;
        }
        return best;
    }

    /** Клетки (x, lo…hi, z) изменили свет: кубы в 15 блоках — в очередь, выгруженным — долг */
    private void touchCells(int x, int lo, int hi, int z, int nearCy, Cube except) {
        int ccx = x >> 4, ccz = z >> 4;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                int cx = ccx + dx, cz = ccz + dz;
                int gx = Math.max(0, Math.max((cx << 4) - x, x - ((cx << 4) + 15)));
                int gz = Math.max(0, Math.max((cz << 4) - z, z - ((cz << 4) + 15)));
                int room = REACH - gx - gz;
                if (room < 0) {
                    continue;
                }
                int cyLo = lo == Integer.MIN_VALUE ? Integer.MIN_VALUE : (lo - room) >> 4;
                int cyHi = (hi + room) >> 4;
                touchColumn(cx, cz, cyLo, cyHi, nearCy - 1, nearCy + 1, except, true);
            }
        }
    }

    /** Кубы колонки с cy в [lo, hi]: загруженные — в очередь; долги — в [nearLo, nearHi] всем, иначе сгенерированным */
    private void touchColumn(int cx, int cz, int lo, int hi, int nearLo, int nearHi, Cube except, boolean urgent) {
        boolean near = Math.max(lo, nearLo) <= Math.min(hi, nearHi);
        CubicColumn c = w.peekColumn(cx, cz);
        if (c == null) {
            // Рядом с правкой долг нужен и кубу, который ещё в конвейере: колонка создаётся
            c = near ? w.column(cx, cz) : columnIfExists(cx, cz);
            if (c == null) {
                return;
            }
        }
        for (Cube cube : c.cubeList()) {
            if (cube != except && cube.cy >= lo && cube.cy <= hi) {
                if (urgent) {
                    enqueueUrgent(cube);
                } else {
                    enqueue(cube);
                }
            }
        }
        boolean added = c.lightDebts.addIntersection(c.generated, lo, hi);
        if (near) {
            added |= c.lightDebts.add(Math.max(lo, nearLo), Math.min(hi, nearHi));
        }
        if (except != null && c == w.peekColumn(except.cx, except.cz)) {
            c.lightDebts.remove(except.cy);
        }
        if (added) {
            debtsSet++;
            c.chunk.isModified = true;
        }
    }

    // ---- проверка клетки (вместо ванильного updateLightByType) ----

    /** Свет клетки не по правилу — её куб в очередь; соседи за краем загруженного — без проверки */
    void check(EnumSkyBlock type, int x, int y, int z) {
        Cube c = w.peekCube(x >> 4, y >> 4, z >> 4);
        if (c == null || c.lightQueued) {
            return;
        }
        if (type == EnumSkyBlock.Sky && !w.hasSky) {
            return;
        }
        int[][] d = { { 1, 0, 0 }, { -1, 0, 0 }, { 0, 1, 0 }, { 0, -1, 0 }, { 0, 0, 1 }, { 0, 0, -1 } };
        for (int[] o : d) {
            if (w.peekCube((x + o[0]) >> 4, (y + o[1]) >> 4, (z + o[2]) >> 4) == null) {
                return;
            }
        }
        int stored = w.world.getSavedLightValue(type, x, y, z);
        if (stored != rule(type, x, y, z)) {
            checkRelights++;
            enqueue(c);
        }
    }

    /** Значение клетки по правилу World.computeLightValue над сохранённым светом соседей */
    public int rule(EnumSkyBlock type, int x, int y, int z) {
        CubicColumn col = w.peekColumn(x >> 4, z >> 4);
        if (type == EnumSkyBlock.Sky && col != null && isSky(col, x, y, z)) {
            return 15;
        }
        Block b = w.world.getBlock(x, y, z);
        int emission = b.getLightValue(w.world, x, y, z);
        int own = type == EnumSkyBlock.Sky ? 0 : emission;
        int opacity = b.getLightOpacity(w.world, x, y, z);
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
        best = Math.max(best, w.world.getSavedLightValue(type, x + 1, y, z) - opacity);
        best = Math.max(best, w.world.getSavedLightValue(type, x - 1, y, z) - opacity);
        best = Math.max(best, w.world.getSavedLightValue(type, x, y + 1, z) - opacity);
        best = Math.max(best, w.world.getSavedLightValue(type, x, y - 1, z) - opacity);
        best = Math.max(best, w.world.getSavedLightValue(type, x, y, z + 1) - opacity);
        best = Math.max(best, w.world.getSavedLightValue(type, x, y, z - 1) - opacity);
        return best;
    }

    public String stats() {
        return "relights " + relights
            + String.format(java.util.Locale.ROOT, " (%.3f ms each)", relights == 0 ? 0 : relightNanos / 1e6 / relights)
            + ", queued "
            + queued
            + ", queue "
            + queue.size()
            + ", skyEvents "
            + skyEvents
            + ", edits "
            + edits
            + ", debtsSet "
            + debtsSet
            + ", debtRelights "
            + debtRelights
            + ", validateRelights "
            + validateRelights
            + ", missingRelights "
            + missingRelights
            + ", edgeRelights "
            + edgeRelights
            + ", checkRelights "
            + checkRelights
            + ", deferred "
            + deferred;
    }
}
