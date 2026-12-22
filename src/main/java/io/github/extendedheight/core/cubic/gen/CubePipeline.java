package io.github.extendedheight.core.cubic.gen;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.api.gen.CubeContext;
import io.github.extendedheight.api.gen.CubeHint;
import io.github.extendedheight.api.gen.CubeRegion;
import io.github.extendedheight.api.gen.CubicColumnContext;
import io.github.extendedheight.api.gen.ICubicGenerator;
import io.github.extendedheight.core.SectionBlocks;
import io.github.extendedheight.core.cubic.CubePos;
import io.github.extendedheight.core.cubic.CubeWriter;
import io.github.extendedheight.core.cubic.SafeFill;
import io.github.extendedheight.core.gen.BlockTables;
import io.github.extendedheight.core.gen.TerrainPool;
import io.github.extendedheight.core.gen.ViewOrder;

/** C3: рельеф и украшение окнами 2×2×2 в 8 классах Грея; C4: свет L по снимкам 27 соседей; граф — главный поток */
public final class CubePipeline {

    /** Верх неба колонок для света (C4): 256 номеров кубов, NONE — открыт; null — колонки нет; любой поток */
    public interface SkyView {

        int[] tops(int cx, int cz);
    }

    /** Нет верха: столбик открыт до неба */
    public static final int NONE = Integer.MIN_VALUE;
    /** Стенд: подсказки поверхности не учитываются (несгенерированное — воздух) */
    public static volatile boolean benchIgnoreHints;

    /** Верх несгенерированной колонки по подсказке: куб подсказки (не выше пустой зоны) или NONE */
    public static int[] hintTops(CubicColumnContext ctx) {
        int[] t = new int[256];
        SafeFill.fill(t, NONE);
        if (ctx == null || benchIgnoreHints) {
            return t;
        }
        int ea = ctx.emptyAbove(), eb = ctx.emptyBelow();
        int last = ea == Integer.MAX_VALUE ? Integer.MAX_VALUE : Math.floorDiv(ea, 16) + (ea % 16 == 0 ? 0 : 1) - 1;
        for (int i = 0; i < 256; i++) {
            int h = ctx.surfaceHint(i & 15, i >> 4);
            if (h == CubicColumnContext.NO_HINT) {
                continue;
            }
            int hc = Math.min(h >> 4, last);
            if (eb != Integer.MIN_VALUE && ((long) hc << 4) + 16 <= eb) {
                continue;
            }
            t[i] = hc;
        }
        return t;
    }

    /** Высота отрезка рельефа для стенда (-Dextendedheight.cubeSegment); 0 — как просит генератор */
    private static final int SEGMENT_OVERRIDE = Integer.getInteger("extendedheight.cubeSegment", 0);

    /** Высота отрезка рельефа: свойство JVM или terrainSegment генератора, 1…16 */
    public static int segmentFor(ICubicGenerator g) {
        int s = SEGMENT_OVERRIDE > 0 ? SEGMENT_OVERRIDE : g.terrainSegment();
        return Math.max(1, Math.min(16, s));
    }

    /** Запас рельефа вокруг украшенного куба: по горизонтали и по вертикали */
    public static final int REACH_H = 4, REACH_V = 2;
    /** Ранг класса окна по чётности (x | z << 1 | y << 2): порядок Грея 000, 100, 110, 010, 011, 001, 101, 111 */
    static final int[] RANK = { 0, 1, 3, 2, 5, 6, 4, 7 };
    /** Меток выданных кубов и отпущенных отрезков не больше: дальше граф начинается заново (≈ 70 байт на метку) */
    public static volatile int maxMarkers = 65536;
    /** Колонок в кэше подсказок не больше: дальше кэш чистится */
    private static final int MAX_COLUMNS = 8192;

    final long seed;
    final ICubicGenerator gen;
    final int segment;
    /** У мира есть небо */
    final boolean sky;
    /** Верх неба колонок мира; null — только по подсказкам */
    final SkyView skyView;
    /** Декораторы чужих модов по порядку; пусто — мир как без них */
    final CubeDecorators.Entry[] decorators;
    /** Область света потока */
    private static final ThreadLocal<CubeLight.Region> REGION = ThreadLocal.withInitial(CubeLight.Region::new);
    private Graph graph;
    /** Запрос упёрся в отпущенный рельеф или выданный куб: нужен новый граф */
    private boolean needsReset;
    /** Вызовов maintain после прошлого сброса по запросу */
    private int sinceReset = Integer.MAX_VALUE;
    /** Сброс по отказанным запросам не чаще раза в столько вызовов maintain */
    private static final int RESET_EVERY = 20;
    /** Подсказки и биомы колонок: чистая функция генератора */
    private final ConcurrentHashMap<Long, ColumnInfo> columns = new ConcurrentHashMap<>();
    /** Точки интереса: шестёрки (x, y, z в блоках, направление x, y, z); пишет главный поток */
    private volatile double[] focus = new double[0];
    /** Куб, который ждёт главный поток: его окрестность первой */
    private volatile CubePos urgent;

    // ---- счётчики ----
    public final AtomicLong terrainJobs = new AtomicLong(), terrainCubes = new AtomicLong(),
        terrainAir = new AtomicLong(), terrainNanos = new AtomicLong();
    public final AtomicLong windowJobs = new AtomicLong(), windowSkipped = new AtomicLong(),
        windowNanos = new AtomicLong();
    public final AtomicLong delivered = new AtomicLong(), trivial = new AtomicLong(), isolated = new AtomicLong(),
        resets = new AtomicLong(), refused = new AtomicLong(), trims = new AtomicLong(), failed = new AtomicLong(),
        waits = new AtomicLong(), waitNanos = new AtomicLong(), verified = new AtomicLong(),
        verifyMismatches = new AtomicLong();
    /** C4: задачи света и снимки блоков для света */
    public final AtomicLong lightJobs = new AtomicLong(), lightNanos = new AtomicLong(), snapNanos = new AtomicLong();
    /** Вызовы декораторов чужих модов и их исключения */
    public final AtomicLong decoCalls = new AtomicLong(), decoErrors = new AtomicLong();

    public CubePipeline(long seed, ICubicGenerator gen, int segment) {
        this(seed, gen, segment, true, null);
    }

    public CubePipeline(long seed, ICubicGenerator gen, int segment, boolean sky, SkyView skyView) {
        this(seed, gen, segment, sky, skyView, CubeDecorators.NONE);
    }

    public CubePipeline(long seed, ICubicGenerator gen, int segment, boolean sky, SkyView skyView,
        CubeDecorators.Entry[] decorators) {
        this.seed = seed;
        this.gen = gen;
        this.segment = Math.max(1, segment);
        this.sky = sky;
        this.skyView = skyView;
        this.decorators = decorators.clone();
        this.graph = new Graph();
    }

    /** Верх неба колонки для задачи света: мир или подсказка */
    int[] tops(int cx, int cz) {
        int[] t = skyView == null ? null : skyView.tops(cx, cz);
        return t != null ? t : hintTops(column(cx, cz).ctx);
    }

    public ICubicGenerator gen() {
        return gen;
    }

    // ---- ключи и классы ----

    static int rank(int wx, int wy, int wz) {
        return RANK[(wx & 1) | (wz & 1) << 1 | (wy & 1) << 2];
    }

    private CubePos segKey(int cx, int cy, int cz) {
        return new CubePos(cx, Math.floorDiv(cy, segment), cz);
    }

    // ---- колонки и подсказки ----

    /** Колонка генератора: контекст с подсказками и её биомы */
    static final class ColumnInfo {

        final CubicColumnContext ctx;
        final short[] biomes;

        ColumnInfo(CubicColumnContext ctx, short[] biomes) {
            this.ctx = ctx;
            this.biomes = biomes;
        }
    }

    /** Подсказки и биомы колонки (любой поток) */
    ColumnInfo column(int cx, int cz) {
        // Перемешанный ключ: у chunkXZ2Int хеш Long — x ^ z
        long k = ChunkCoordIntPair.chunkXZ2Int(cx, cz) * 0x9E3779B97F4A7C15L;
        ColumnInfo c = columns.get(k);
        if (c == null) {
            short[] b = new short[256];
            SafeFill.fill(b, (short) -1);
            CubicColumnContext ctx = new CubicColumnContext(seed, cx, cz, b);
            gen.generateColumn(ctx);
            c = new ColumnInfo(ctx, b);
            ColumnInfo prev = columns.putIfAbsent(k, c);
            if (prev != null) {
                c = prev;
            }
        }
        return c;
    }

    /** Подсказки колонки для мира (поверхность, пустые зоны) */
    public CubicColumnContext columnHints(int cx, int cz) {
        return column(cx, cz).ctx;
    }

    /** Куб пуст по подсказкам: пустая зона колонки или hint = AIR */
    boolean isAir(int cx, int cy, int cz) {
        return column(cx, cz).ctx.isEmptyCube(cy) || gen.hint(seed, cx, cy, cz) == CubeHint.AIR;
    }

    /** Весь рельеф, от которого зависит куб (±4 по горизонтали, ±2 по вертикали), пуст: куб пуст без графа */
    boolean trivialEmpty(int cx, int cy, int cz) {
        if (!isAir(cx, cy, cz) || emptyWindowsNear(cy)) {
            return false;
        }
        for (int dy = -REACH_V; dy <= REACH_V; dy++) {
            for (int dx = -REACH_H; dx <= REACH_H; dx++) {
                for (int dz = -REACH_H; dz <= REACH_H; dz++) {
                    if (!isAir(cx + dx, cy + dy, cz + dz)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** Декоратор пустых окон достаёт до куба: окна wy = cy − 2 … cy + 1 (один шаг по y в порядке классов) */
    private boolean emptyWindowsNear(int cy) {
        for (CubeDecorators.Entry e : decorators) {
            if (e.emptyWindows) {
                for (int wy = cy - REACH_V; wy <= cy + 1; wy++) {
                    if (e.covers(wy)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Окно без блоков зовёт декоратор пустых окон */
    private boolean emptyWindowsAt(int wy) {
        for (CubeDecorators.Entry e : decorators) {
            if (e.emptyWindows && e.covers(wy)) {
                return true;
            }
        }
        return false;
    }

    // ---- главный поток ----

    /** Точки интереса для приоритета и чистки: шестёрки (x, y, z, dx, dy, dz) */
    public void setFocus(double[] f) {
        focus = f;
    }

    /** 0 — неизвестен, 1 — в работе, 2 — готов */
    public synchronized int status(int cx, int cy, int cz) {
        CubePos k = new CubePos(cx, cy, cz);
        CompletableFuture<Ready> f = graph.lit.get(k);
        if (f == null) {
            f = graph.carried.get(k);
        }
        return f == null ? 0 : f.isDone() ? 2 : 1;
    }

    /** Куб понадобится: поставить в граф (без ожидания) */
    public synchronized void request(int cx, int cy, int cz) {
        try {
            graph.l(cx, cy, cz);
        } catch (NeedsIsolated e) {
            // Рельеф отпущен или куб выдан: куб ждёт новый граф (сброс в maintain), его закажут снова
            refused.incrementAndGet();
            needsReset = true;
        }
    }

    /** Готовый куб или null (не готов или неизвестен); забранный куб из графа уходит */
    public Ready take(int cx, int cy, int cz) {
        CompletableFuture<Ready> f;
        synchronized (this) {
            CubePos k = new CubePos(cx, cy, cz);
            f = graph.lit.get(k);
            if (f == null) {
                f = graph.carried.get(k);
            }
            if (f == null || !f.isDone()) {
                return null;
            }
        }
        return finish(cx, cy, cz, f);
    }

    /** Куб нужен сейчас: поставить с высшим приоритетом и дождаться (запасной путь главного потока) */
    public Ready provide(int cx, int cy, int cz) {
        CompletableFuture<Ready> f;
        synchronized (this) {
            urgent = new CubePos(cx, cy, cz);
            try {
                f = graph.l(cx, cy, cz);
            } catch (NeedsIsolated e) {
                f = null;
            }
        }
        if (f == null) {
            urgent = null;
            return isolated(cx, cy, cz);
        }
        if (!f.isDone()) {
            long t0 = System.nanoTime();
            waits.incrementAndGet();
            try {
                f.join();
            } catch (CompletionException | CancellationException ignored) {
                // Обработает finish
            }
            waitNanos.addAndGet(System.nanoTime() - t0);
        }
        urgent = null;
        return finish(cx, cy, cz, f);
    }

    /** Забрать результат: сбой — отдельным графом; выданный куб уходит из графа */
    private Ready finish(int cx, int cy, int cz, CompletableFuture<Ready> f) {
        Ready r;
        try {
            r = f.join();
        } catch (CompletionException | CancellationException e) {
            failed.incrementAndGet();
            io.github.extendedheight.ExtendedHeightMod.LOG.error(
                "Cube pipeline failed for cube {},{},{}; computing it separately",
                cx,
                cy,
                cz,
                e.getCause() != null ? e.getCause() : e);
            synchronized (this) {
                graph.drop(new CubePos(cx, cy, cz));
            }
            return isolated(cx, cy, cz);
        }
        synchronized (this) {
            graph.consume(r);
        }
        delivered.incrementAndGet();
        return r;
    }

    /** Куб отдельным графом с нуля (ждём здесь); в общем графе он считается выданным */
    private Ready isolated(int cx, int cy, int cz) {
        isolated.incrementAndGet();
        Ready r = compute(cx, cy, cz);
        synchronized (this) {
            graph.consume(r);
        }
        delivered.incrementAndGet();
        return r;
    }

    /** Куб отдельным графом с нуля: тот же результат, что у общего */
    public Ready compute(int cx, int cy, int cz) {
        Graph g = new Graph();
        CompletableFuture<Ready> f;
        synchronized (this) {
            f = g.l(cx, cy, cz);
        }
        return f.join();
    }

    /** Сверка: куб из общего графа против отдельного графа; true — совпали */
    public boolean verify(Ready r) {
        Ready other = compute(r.cx, r.cy, r.cz);
        verified.incrementAndGet();
        boolean same = sameBlocks(r.ebs, other.ebs);
        if (!same) {
            verifyMismatches.incrementAndGet();
        }
        return same;
    }

    private static boolean sameBlocks(ExtendedBlockStorage a, ExtendedBlockStorage b) {
        boolean ea = a == null || a.isEmpty(), eb = b == null || b.isEmpty();
        if (ea || eb) {
            return ea == eb;
        }
        if (!java.util.Arrays.equals(SectionBlocks.lsb(a), SectionBlocks.lsb(b))
            || !java.util.Arrays.equals(SectionBlocks.meta(a).data, SectionBlocks.meta(b).data)) {
            return false;
        }
        for (int k = 0; k < SectionBlocks.WIDE_PARTS; k++) {
            if (!sameOrZero(SectionBlocks.widePart(a, k), SectionBlocks.widePart(b, k))) {
                return false;
            }
        }
        NibbleArray na = SectionBlocks.msb(a), nb = SectionBlocks.msb(b);
        return sameOrZero(na == null ? null : na.data, nb == null ? null : nb.data);
    }

    /** Массивы совпадают; отсутствующий равен нулевому */
    private static boolean sameOrZero(byte[] ma, byte[] mb) {
        return ma == null || mb == null ? isZero(ma) && isZero(mb) : java.util.Arrays.equals(ma, mb);
    }

    private static boolean isZero(byte[] a) {
        if (a != null) {
            for (byte v : a) {
                if (v != 0) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Обслуживание (главный поток): чистка дальнего (по просьбе, при переполнении), сброс графа при переполнении */
    public synchronized void maintain(int keepH, int keepV, int budget, boolean pressure, boolean trimNow) {
        if (columns.size() > MAX_COLUMNS) {
            columns.clear();
        }
        int w = graph.weight();
        if (w > budget || pressure || trimNow) {
            trims.incrementAndGet();
            graph.trim(keepH, keepV);
            w = graph.weight();
        }
        if (sinceReset < Integer.MAX_VALUE) {
            sinceReset++;
        }
        boolean refusedReset = needsReset && sinceReset >= RESET_EVERY;
        if (w > 2 * budget || pressure && w > budget
            || graph.consumed.size() + graph.released.size() > maxMarkers
            || refusedReset) {
            if (refusedReset) {
                sinceReset = 0;
            }
            needsReset = false;
            resets.incrementAndGet();
            Graph next = new Graph();
            next.inherit(graph);
            graph = next;
        }
    }

    /** Остановка: задачи графов отменяются */
    public synchronized void cancel() {
        graph.cancel();
    }

    /** Граф сначала (стенд): прежний отменяется */
    public synchronized void resetForBench() {
        cancel();
        graph = new Graph();
        needsReset = false;
        columns.clear();
    }

    public synchronized int weight() {
        return graph.weight();
    }

    /** Память рельефа и готовых кубов графа, байт (оценка по массивам) */
    public synchronized long heldBytes() {
        return graph.heldBytes();
    }

    public synchronized String stats() {
        return String.format(
            Locale.ROOT,
            "terrain_jobs=%d terrain_cubes=%d air=%d (%.4f ms/cube) windows=%d skipped=%d (%.4f ms/window) "
                + "light=%d (%.4f ms/cube, snapshots %.4f ms/cube) "
                + "delivered=%d trivial=%d isolated=%d refused=%d waits=%d wait_ms=%.1f resets=%d trims=%d failed=%d "
                + "verified=%d verify_mismatches=%d held: segs=%d windows=%d cubes=%d consumed=%d released=%d "
                + "decorated=%d inputs=%d",
            terrainJobs.get(),
            terrainCubes.get(),
            terrainAir.get(),
            per(terrainNanos, terrainCubes.get() - terrainAir.get()),
            windowJobs.get(),
            windowSkipped.get(),
            per(windowNanos, windowJobs.get()),
            lightJobs.get(),
            per(lightNanos, lightJobs.get()),
            per(snapNanos, lightJobs.get()),
            delivered.get(),
            trivial.get(),
            isolated.get(),
            refused.get(),
            waits.get(),
            waitNanos.get() / 1e6,
            resets.get(),
            trims.get(),
            failed.get(),
            verified.get(),
            verifyMismatches.get(),
            graph.t.size(),
            graph.d.size(),
            graph.lit.size() + graph.carried.size(),
            graph.consumed.size(),
            graph.released.size(),
            graph.c.size(),
            graph.inputs.size())
            + (decorators.length == 0 ? ""
                : " decorators=" + decorators.length
                    + " deco_calls="
                    + decoCalls.get()
                    + " deco_errors="
                    + decoErrors.get());
    }

    private static double per(AtomicLong nanos, long n) {
        return n <= 0 ? 0 : nanos.get() / 1e6 / n;
    }

    // ---- исполнение задач ----

    /** Приоритет задачи у куба: 0 — у ожидаемого, иначе взвешенное расстояние до ближайшей точки интереса */
    int priority(int cx, int cy, int cz) {
        CubePos u = urgent;
        if (u != null && Math.abs(u.cx - cx) <= REACH_H + 1
            && Math.abs(u.cz - cz) <= REACH_H + 1
            && Math.abs(u.cy - cy) <= REACH_V + 1) {
            return 0;
        }
        double[] f = focus;
        if (f.length < 6) {
            return 1000;
        }
        double best = Double.MAX_VALUE;
        boolean window = inWindow(cy);
        for (int i = 0; i + 5 < f.length; i += 6) {
            // Окно 0…15 с опорой рельефа: приоритет его ближайшего к точке куба (populate ждёт всё окно)
            int y = window ? windowY(f[i + 1]) : cy;
            best = Math.min(best, ViewOrder.score3d(f[i], f[i + 1], f[i + 2], f[i + 3], f[i + 4], f[i + 5], cx, y, cz));
        }
        return (int) Math.min(best * 4, 1 << 22) + 1;
    }

    /** Куб окна 0…15 или его опоры рельефа снизу и сверху */
    private static boolean inWindow(int cy) {
        return cy >= -REACH_V - 1 && cy <= 15 + REACH_V + 1;
    }

    /** Ближайший к высоте (блоки) куб окна 0…15 */
    private static int windowY(double y) {
        return Math.max(0, Math.min(15, (int) Math.floor(y) >> 4));
    }

    /** Исполнитель задачи у куба: пул с приоритетом или здесь же (пул выключен) */
    private Executor at(int cx, int cy, int cz) {
        return r -> {
            if (!TerrainPool.submit(r, priority(cx, cy, cz))) {
                r.run();
            }
        };
    }

    // ---- данные ----

    /** Куб в работе и готовый куб: хранилище (без света), свет отдельно, тайлы, сущности, тики */
    public static final class Ready {

        public final int cx, cy, cz;
        /** null — пуст; массивов света нет (их добавляет вставка) */
        public ExtendedBlockStorage ebs;
        CubeWriter writer;
        /** Пустой по подсказкам без графа */
        final boolean trivial;
        Map<Integer, NBTTagCompound> tiles;
        List<NBTTagCompound> entities;
        List<NBTTagCompound> ticks;
        /** C4: блоки для света соседей — копия, снятая после украшения */
        CubeLight.Snap snap;
        /** C4: свет куба (полубайты, ванильный порядок); skyLight null — мир без неба */
        public byte[] blockLight, skyLight;
        /** Свет как у куба без хранилища: блочный 0, небо 15 только у неба */
        public boolean lightDefault;
        /** Закрытость неба над областью, с которой считался свет (сверка при вставке) */
        public long[] skyBits;

        /** Светящиеся клетки (пары индекс, свечение) или null */
        public int[] emitters() {
            return snap == null ? null : snap.emitters;
        }

        Ready(int cx, int cy, int cz, boolean trivial) {
            this.cx = cx;
            this.cy = cy;
            this.cz = cz;
            this.trivial = trivial;
        }

        boolean isEmpty() {
            return ebs == null || ebs.isEmpty();
        }

        /** Хранилище для записи окна: создаётся пустое без света */
        CubeWriter writer() {
            if (writer == null) {
                if (ebs == null) {
                    ebs = new ExtendedBlockStorage(cy << 4, false);
                    ebs.setBlocklightArray(null);
                }
                writer = new CubeWriter(ebs);
            }
            return writer;
        }

        public NBTTagList tileList() {
            return toList(tiles == null ? null : tiles.values());
        }

        public NBTTagList entityList() {
            return toList(entities);
        }

        public NBTTagList tickList() {
            return toList(ticks);
        }

        private static NBTTagList toList(java.util.Collection<NBTTagCompound> c) {
            if (c == null || c.isEmpty()) {
                return null;
            }
            NBTTagList l = new NBTTagList();
            for (NBTTagCompound t : c) {
                l.appendTag(t);
            }
            return l;
        }
    }

    /** Отрезок рельефа: кубы cy0 … cy0 + n − 1 колонки */
    static final class Seg {

        final Ready[] cubes;
        final int cy0;

        Seg(int cy0, int n) {
            this.cy0 = cy0;
            this.cubes = new Ready[n];
        }

        Ready cube(int cy) {
            return cubes[cy - cy0];
        }
    }

    /** Граф не может посчитать куб: нужный рельеф отпущен или куб уже выдан */
    static final class NeedsIsolated extends RuntimeException {

        static final NeedsIsolated INSTANCE = new NeedsIsolated();

        private NeedsIsolated() {
            super(null, null, false, false);
        }
    }

    // ---- граф ----

    final class Graph {

        /** Отрезки рельефа (cx, номер отрезка, cz) */
        final Map<CubePos, CompletableFuture<Seg>> t = new HashMap<>();
        /** Окна по углу (wx, wy, wz) */
        final Map<CubePos, CompletableFuture<Void>> d = new HashMap<>();
        /** Украшенные кубы (со снимком блоков для света) */
        final Map<CubePos, CompletableFuture<Ready>> c = new HashMap<>();
        /** Запрошенные кубы: освещённые, готовые к выдаче */
        final Map<CubePos, CompletableFuture<Ready>> lit = new HashMap<>();
        /** Кубы из прошлого графа: его задачи их досчитают */
        final Map<CubePos, CompletableFuture<Ready>> carried = new HashMap<>();
        /** Выданные кубы и отпущенные отрезки: окна над ними больше не строятся */
        final Set<CubePos> consumed = new HashSet<>(), released = new HashSet<>();
        /** Снимки блоков выданных кубов: их ждёт свет соседей */
        final Map<CubePos, CubeLight.Snap> inputs = new HashMap<>();

        Graph previous;
        volatile boolean cancelled;

        int weight() {
            // Как в C3: рельеф и запрошенные кубы; украшенные соседи — те же объекты, что в отрезках рельефа
            return t.size() * segment + lit.size()
                + carried.size()
                + inputs.size() / 2
                + (d.size() + consumed.size() + released.size()) / 16;
        }

        void cancel() {
            cancelled = true;
            if (previous != null) {
                previous.cancel();
            }
        }

        /** Сброс: запрошенные кубы прошлого графа переходят сюда; прошлые графы отменяются, когда их кубы готовы */
        void inherit(Graph old) {
            carried.putAll(old.carried);
            carried.putAll(old.lit);
            // Снимки выданных кубов годны и для нового графа
            inputs.putAll(old.inputs);
            previous = old;
            old.t.clear();
            old.d.clear();
            old.c.clear();
            old.lit.clear();
            old.carried.clear();
            old.consumed.clear();
            old.released.clear();
            old.inputs.clear();
        }

        /** Отрезок рельефа */
        CompletableFuture<Seg> t(int cx, int cy, int cz) {
            CubePos k = segKey(cx, cy, cz);
            CompletableFuture<Seg> f = t.get(k);
            if (f == null) {
                if (released.contains(k)) {
                    throw NeedsIsolated.INSTANCE;
                }
                int cy0 = k.cy * segment;
                f = CompletableFuture.supplyAsync(() -> terrain(cx, cy0, cz), at(cx, cy0 + segment / 2, cz));
                t.put(k, f);
            }
            return f;
        }

        /** Окно (wx…wx+1, wy…wy+1, wz…wz+1): ждёт рельеф и пересекающиеся окна младших классов */
        CompletableFuture<Void> d(int wx, int wy, int wz) {
            CubePos k = new CubePos(wx, wy, wz);
            CompletableFuture<Void> f = d.get(k);
            if (f != null) {
                return f;
            }
            List<CompletableFuture<?>> deps = new ArrayList<>(24);
            @SuppressWarnings("unchecked")
            CompletableFuture<Seg>[] segs = new CompletableFuture[8];
            for (int i = 0; i < 8; i++) {
                int x = wx + (i & 1), z = wz + (i >> 1 & 1), y = wy + (i >> 2);
                if (consumed.contains(new CubePos(x, y, z))) {
                    throw NeedsIsolated.INSTANCE;
                }
                segs[i] = t(x, y, z);
                if (!deps.contains(segs[i])) {
                    deps.add(segs[i]);
                }
            }
            int r = rank(wx, wy, wz);
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        if ((dx | dy | dz) != 0 && rank(wx + dx, wy + dy, wz + dz) < r) {
                            deps.add(d(wx + dx, wy + dy, wz + dz));
                        }
                    }
                }
            }
            f = CompletableFuture.allOf(deps.toArray(new CompletableFuture<?>[0]))
                .thenRunAsync(() -> decorate(wx, wy, wz, segs), at(wx, wy, wz));
            d.put(k, f);
            return f;
        }

        /** Украшенный куб: все 8 окон над ним; затем снимок его блоков для света */
        CompletableFuture<Ready> c(int cx, int cy, int cz) {
            CubePos k = new CubePos(cx, cy, cz);
            CompletableFuture<Ready> f = c.get(k);
            if (f != null) {
                return f;
            }
            if (consumed.contains(k)) {
                throw NeedsIsolated.INSTANCE;
            }
            if (trivialEmpty(cx, cy, cz)) {
                trivial.incrementAndGet();
                Ready r = new Ready(cx, cy, cz, true);
                r.snap = CubeLight.Snap.EMPTY;
                f = CompletableFuture.completedFuture(r);
                c.put(k, f);
                return f;
            }
            List<CompletableFuture<?>> deps = new ArrayList<>(9);
            for (int i = 0; i < 8; i++) {
                deps.add(d(cx - 1 + (i & 1), cy - 1 + (i >> 2), cz - 1 + (i >> 1 & 1)));
            }
            CompletableFuture<Seg> s = t(cx, cy, cz);
            deps.add(s);
            f = CompletableFuture.allOf(deps.toArray(new CompletableFuture<?>[0]))
                .thenApplyAsync(
                    v -> snapshot(
                        s.join()
                            .cube(cy)),
                    at(cx, cy, cz));
            c.put(k, f);
            return f;
        }

        /** Освещённый куб: ждёт снимки 27 украшенных кубов вокруг (выданные — из inputs) */
        CompletableFuture<Ready> l(int cx, int cy, int cz) {
            CubePos k = new CubePos(cx, cy, cz);
            CompletableFuture<Ready> f = lit.get(k);
            if (f == null) {
                f = carried.get(k);
            }
            if (f != null) {
                return f;
            }
            if (consumed.contains(k)) {
                throw NeedsIsolated.INSTANCE;
            }
            CompletableFuture<Ready> center = c(cx, cy, cz);
            @SuppressWarnings("unchecked")
            CompletableFuture<CubeLight.Snap>[] snaps = new CompletableFuture[27];
            for (int i = 0; i < 27; i++) {
                int dx = i % 3 - 1, dz = i / 3 % 3 - 1, dy = i / 9 - 1;
                CompletableFuture<Ready> n;
                if (i == 13) {
                    n = center;
                } else {
                    CubeLight.Snap s = inputs.get(new CubePos(cx + dx, cy + dy, cz + dz));
                    if (s != null) {
                        snaps[i] = CompletableFuture.completedFuture(s);
                        continue;
                    }
                    n = c(cx + dx, cy + dy, cz + dz);
                }
                snaps[i] = n.thenApply(r -> r.snap);
            }
            f = CompletableFuture.allOf(snaps)
                .thenApplyAsync(v -> light(center.join(), snaps), at(cx, cy, cz));
            lit.put(k, f);
            return f;
        }

        /** Сбойный куб: забыть запрос */
        void drop(CubePos k) {
            lit.remove(k);
            c.remove(k);
            carried.remove(k);
        }

        /** Куб выдан: из графа уходят он, окна и отрезок; снимок блоков остаётся свету соседей */
        void consume(Ready r) {
            CubePos k = new CubePos(r.cx, r.cy, r.cz);
            lit.remove(k);
            carried.remove(k);
            if (r.trivial) {
                c.remove(k);
                return;
            }
            CubePos sk = segKey(r.cx, r.cy, r.cz);
            CompletableFuture<Seg> sf = t.get(sk);
            if (sf == null || !sf.isDone()
                || sf.isCompletedExceptionally()
                || sf.join()
                    .cube(r.cy) != r) {
                // Куб посчитан другим графом: своя копия рельефа здесь не выдана и остаётся годной для окон
                return;
            }
            consumed.add(k);
            c.remove(k);
            if (r.snap != null) {
                inputs.put(k, r.snap);
            }
            dropInputs(r.cx, r.cy, r.cz);
            Seg s = sf.join();
            // Хранилище ушло в мир: граф его больше не держит
            s.cubes[r.cy - s.cy0] = null;
            boolean all = true;
            for (int i = 0; i < s.cubes.length && all; i++) {
                all = consumed.contains(new CubePos(r.cx, s.cy0 + i, r.cz));
            }
            if (all) {
                t.remove(sk);
            }
            for (int i = 0; i < 8; i++) {
                int wx = r.cx - 1 + (i & 1), wy = r.cy - 1 + (i >> 2), wz = r.cz - 1 + (i >> 1 & 1);
                if (allConsumed(wx, wy, wz)) {
                    d.remove(new CubePos(wx, wy, wz));
                }
            }
        }

        /** Снимок не нужен, когда выданы все 26 соседей куба */
        private void dropInputs(int cx, int cy, int cz) {
            for (int i = 0; i < 27; i++) {
                CubePos m = new CubePos(cx + i % 3 - 1, cy + i / 9 - 1, cz + i / 3 % 3 - 1);
                if (!inputs.containsKey(m)) {
                    continue;
                }
                boolean all = true;
                for (int j = 0; j < 27 && all; j++) {
                    if (j != 13) {
                        all = consumed.contains(new CubePos(m.cx + j % 3 - 1, m.cy + j / 9 - 1, m.cz + j / 3 % 3 - 1));
                    }
                }
                if (all) {
                    inputs.remove(m);
                }
            }
        }

        private boolean allConsumed(int wx, int wy, int wz) {
            for (int i = 0; i < 8; i++) {
                if (!consumed.contains(new CubePos(wx + (i & 1), wy + (i >> 2), wz + (i >> 1 & 1)))) {
                    return false;
                }
            }
            return true;
        }

        private boolean consumedOrReleased(int wx, int wy, int wz) {
            for (int i = 0; i < 8; i++) {
                int x = wx + (i & 1), y = wy + (i >> 2), z = wz + (i >> 1 & 1);
                if (!consumed.contains(new CubePos(x, y, z)) && !released.contains(segKey(x, y, z))) {
                    return false;
                }
            }
            return true;
        }

        /** Отпустить рельеф и готовые кубы дальше keep от всех точек интереса */
        void trim(int keepH, int keepV) {
            double[] f = focus;
            Iterator<Map.Entry<CubePos, CompletableFuture<Seg>>> it = t.entrySet()
                .iterator();
            while (it.hasNext()) {
                Map.Entry<CubePos, CompletableFuture<Seg>> e = it.next();
                CubePos k = e.getKey();
                if (far(f, k.cx, k.cy * segment, k.cy * segment + segment - 1, k.cz, keepH, keepV)) {
                    it.remove();
                    released.add(k);
                }
            }
            c.entrySet()
                .removeIf(
                    e -> e.getValue()
                        .isDone() && far(f, e.getKey().cx, e.getKey().cy, e.getKey().cy, e.getKey().cz, keepH, keepV));
            lit.entrySet()
                .removeIf(
                    e -> e.getValue()
                        .isDone() && far(f, e.getKey().cx, e.getKey().cy, e.getKey().cy, e.getKey().cz, keepH, keepV));
            inputs.keySet()
                .removeIf(k -> far(f, k.cx, k.cy, k.cy, k.cz, keepH, keepV));
            carried.entrySet()
                .removeIf(
                    e -> e.getValue()
                        .isDone() && far(f, e.getKey().cx, e.getKey().cy, e.getKey().cy, e.getKey().cz, keepH, keepV));
            d.entrySet()
                .removeIf(
                    e -> e.getValue()
                        .isDone() && consumedOrReleased(e.getKey().cx, e.getKey().cy, e.getKey().cz));
            if (previous != null && carried.values()
                .stream()
                .allMatch(CompletableFuture::isDone)) {
                // Прошлые графы никому не нужны: их задачи больше не считаются
                previous.cancel();
                previous = null;
            }
        }

        private boolean far(double[] f, int cx, int cy0, int cy1, int cz, int keepH, int keepV) {
            if (cy1 >= -REACH_V - 1 && cy0 <= 15 + REACH_V + 1) {
                // Окно 0…15 держится целиком, пока точка рядом с любым его кубом
                cy0 = Math.min(cy0, 0);
                cy1 = Math.max(cy1, 15);
            }
            for (int i = 0; i + 5 < f.length; i += 6) {
                int fx = (int) Math.floor(f[i]) >> 4, fy = (int) Math.floor(f[i + 1]) >> 4,
                    fz = (int) Math.floor(f[i + 2]) >> 4;
                int dy = fy < cy0 ? cy0 - fy : fy > cy1 ? fy - cy1 : 0;
                if (Math.abs(fx - cx) <= keepH && Math.abs(fz - cz) <= keepH && dy <= keepV) {
                    return false;
                }
            }
            return true;
        }

        long heldBytes() {
            long n = 0;
            for (CompletableFuture<Seg> f : t.values()) {
                if (f.isDone() && !f.isCompletedExceptionally()) {
                    for (Ready r : f.join().cubes) {
                        n += bytes(r);
                    }
                }
            }
            for (Map<CubePos, CompletableFuture<Ready>> m : java.util.Arrays.asList(lit, carried)) {
                for (CompletableFuture<Ready> f : m.values()) {
                    // Готовые кубы, чей отрезок уже отпущен, держит только запрос
                    if (f.isDone() && !f.isCompletedExceptionally()) {
                        Ready r = f.join();
                        CompletableFuture<Seg> s = t.get(segKey(r.cx, r.cy, r.cz));
                        if (s == null) {
                            n += bytes(r);
                        }
                        n += r.blockLight == null ? 0 : 2 * (2048 + 16);
                    }
                }
            }
            for (CompletableFuture<Ready> f : c.values()) {
                if (f.isDone() && !f.isCompletedExceptionally()) {
                    n += snapBytes(f.join().snap);
                }
            }
            for (CubeLight.Snap s : inputs.values()) {
                n += snapBytes(s);
            }
            return n + (long) (d.size() + consumed.size() + released.size()) * 64;
        }

        private long bytes(Ready r) {
            if (r == null || r.ebs == null) {
                return r == null ? 0 : 64;
            }
            return 64 + 48 + 4096 + 2048 + 16 + (SectionBlocks.msb(r.ebs) == null ? 0 : 2048 + 16)
                + (SectionBlocks.isWide(r.ebs) ? 6144 : 0);
        }

        private long snapBytes(CubeLight.Snap s) {
            if (s == null || s.lsb == null) {
                return 0;
            }
            return 64 + 4096 + 16 + (s.msb == null ? 0 : 2048 + 16)
                + (s.wide == null ? 0 : 6144 + 8192)
                + s.emitters.length * 4L;
        }

        // ---- задачи (любой поток) ----

        private Seg terrain(int cx, int cy0, int cz) {
            if (cancelled) {
                throw new CancellationException();
            }
            TerrainPool.stressPoint();
            long t0 = System.nanoTime();
            Seg s = new Seg(cy0, segment);
            List<CubeContext> ctx = new ArrayList<>(segment);
            int air = 0;
            for (int i = 0; i < segment; i++) {
                int cy = cy0 + i;
                Ready r = new Ready(cx, cy, cz, false);
                s.cubes[i] = r;
                if (isAir(cx, cy, cz)) {
                    air++;
                    continue;
                }
                r.ebs = new ExtendedBlockStorage(cy << 4, false);
                r.writer = new CubeWriter(r.ebs);
                ctx.add(new CubeContext(seed, cx, cy, cz, r.writer));
            }
            if (!ctx.isEmpty()) {
                gen.generateCubes(ctx.toArray(new CubeContext[0]));
            }
            for (Ready r : s.cubes) {
                if (r.writer != null) {
                    r.writer.finish();
                    r.writer = null;
                    if (r.ebs.isEmpty()) {
                        r.ebs = null;
                    } else {
                        // Свет считается после украшения (C4): −2 КиБ на куб в работе
                        r.ebs.setBlocklightArray(null);
                    }
                }
            }
            terrainNanos.addAndGet(System.nanoTime() - t0);
            terrainJobs.incrementAndGet();
            terrainCubes.addAndGet(segment);
            terrainAir.addAndGet(air);
            return s;
        }

        /** Куб украшен (все окна над ним прошли): снимок блоков для света соседей */
        private Ready snapshot(Ready r) {
            if (cancelled) {
                throw new CancellationException();
            }
            if (r.snap == null) {
                long t0 = System.nanoTime();
                r.snap = CubeLight.Snap.copyOf(r.ebs);
                snapNanos.addAndGet(System.nanoTime() - t0);
            }
            return r;
        }

        /** Свет куба по снимкам 27 соседей и верху неба колонок мира */
        private Ready light(Ready center, CompletableFuture<CubeLight.Snap>[] snaps) {
            if (cancelled) {
                throw new CancellationException();
            }
            TerrainPool.stressPoint();
            long t0 = System.nanoTime();
            CubeLight.Region r = REGION.get();
            r.reset();
            r.sky = sky;
            for (int i = 0; i < 27; i++) {
                r.set(i, snaps[i].join());
            }
            if (sky) {
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        r.blockAbove(tops(center.cx + dx, center.cz + dz), dx, dz, center.cy);
                    }
                }
            }
            CubeLight.Out out = new CubeLight.Out();
            CubeLight.compute(r, out);
            center.skyBits = r.blockedAbove.clone();
            center.blockLight = out.block;
            center.skyLight = sky ? out.skyl : null;
            center.lightDefault = out.blockZero && out.skyDefault;
            lightNanos.addAndGet(System.nanoTime() - t0);
            lightJobs.incrementAndGet();
            return center;
        }

        private void decorate(int wx, int wy, int wz, CompletableFuture<Seg>[] segs) {
            if (cancelled) {
                throw new CancellationException();
            }
            Ready[] cubes = new Ready[8];
            boolean any = false;
            for (int i = 0; i < 8; i++) {
                cubes[i] = segs[i].join()
                    .cube(wy + (i >> 2));
                if (cubes[i] == null) {
                    // Куб уже выдан: окно над ним должно было пройти раньше
                    throw new IllegalStateException("window " + wx + "," + wy + "," + wz + " touches a delivered cube");
                }
                any |= !cubes[i].isEmpty();
            }
            if (!any && !emptyWindowsAt(wy)) {
                windowSkipped.incrementAndGet();
                return;
            }
            TerrainPool.stressPoint();
            long t0 = System.nanoTime();
            Region r = new Region(wx, wy, wz, cubes);
            if (any) {
                gen.decorate(r);
            }
            for (CubeDecorators.Entry e : decorators) {
                if ((any || e.emptyWindows) && e.covers(wy)) {
                    decorateWith(e, r);
                }
            }
            for (Ready c : cubes) {
                if (c.writer != null) {
                    c.writer.finish();
                    c.writer = null;
                }
            }
            windowNanos.addAndGet(System.nanoTime() - t0);
            windowJobs.incrementAndGet();
        }

        /** Декоратор чужого мода: свой Random окна; исключение — счётчик и журнал, окно идёт дальше */
        private void decorateWith(CubeDecorators.Entry e, Region r) {
            r.useSalt(e.salt);
            decoCalls.incrementAndGet();
            try {
                e.decorator.decorate(r);
            } catch (RuntimeException | LinkageError t) {
                decoErrors.incrementAndGet();
                CubeDecorators.failed(e, t);
            }
        }
    }

    // ---- окно украшения ----

    /** Окно 2×2×2 куба над кубами рельефа; читает массивы хранилищ напрямую */
    final class Region implements CubeRegion {

        private final int wx, wy, wz, x0, y0, z0;
        private final Ready[] cubes;
        private final Block[] blocks = BlockTables.blocksById();
        private final short[][] biomes = new short[4][];
        private Random random;
        /** Добавка к сиду Random: 0 — генератор мира, иначе от id декоратора */
        private long salt;

        Region(int wx, int wy, int wz, Ready[] cubes) {
            this.wx = wx;
            this.wy = wy;
            this.wz = wz;
            this.x0 = wx << 4;
            this.y0 = wy << 4;
            this.z0 = wz << 4;
            this.cubes = cubes;
        }

        @Override
        public long seed() {
            return seed;
        }

        @Override
        public int cx() {
            return wx;
        }

        @Override
        public int cy() {
            return wy;
        }

        @Override
        public int cz() {
            return wz;
        }

        /** Следующий random() — от этой добавки к сиду */
        void useSalt(long s) {
            salt = s;
            random = null;
        }

        @Override
        public Random random() {
            if (random == null) {
                long h = seed ^ salt ^ wx * 341873128712L ^ wy * 0x632BE59BD9B4E019L ^ wz * 132897987541L;
                // splitmix64: соседние окна получают несвязанные сиды
                h = (h ^ h >>> 30) * 0xBF58476D1CE4E5B9L;
                h = (h ^ h >>> 27) * 0x94D049BB133111EBL;
                random = new Random(h ^ h >>> 31);
            }
            return random;
        }

        @Override
        public boolean contains(int x, int y, int z) {
            return x - x0 >= 0 && x - x0 < 32 && y - y0 >= 0 && y - y0 < 32 && z - z0 >= 0 && z - z0 < 32;
        }

        private Ready cube(int x, int y, int z) {
            return cubes[(x - x0) >> 4 | ((z - z0) >> 4) << 1 | ((y - y0) >> 4) << 2];
        }

        @Override
        public Block getBlock(int x, int y, int z) {
            if (!contains(x, y, z)) {
                return Blocks.air;
            }
            ExtendedBlockStorage ebs = cube(x, y, z).ebs;
            return ebs == null ? Blocks.air
                : blocks[BlockTables.blockId(ebs, (y & 15) << 8 | (z & 15) << 4 | (x & 15))];
        }

        @Override
        public int getMeta(int x, int y, int z) {
            if (!contains(x, y, z)) {
                return 0;
            }
            ExtendedBlockStorage ebs = cube(x, y, z).ebs;
            return ebs == null ? 0 : ebs.getExtBlockMetadata(x & 15, y & 15, z & 15);
        }

        @Override
        public boolean setBlock(int x, int y, int z, Block block, int meta) {
            if (!contains(x, y, z)) {
                return false;
            }
            Ready c = cube(x, y, z);
            if (c.ebs == null && block == Blocks.air) {
                return true;
            }
            c.writer()
                .set(x & 15, y & 15, z & 15, block, meta);
            return true;
        }

        @Override
        public BiomeGenBase getBiome(int x, int z) {
            if (x - x0 < 0 || x - x0 >= 32 || z - z0 < 0 || z - z0 >= 32) {
                return null;
            }
            int i = (x - x0) >> 4 | ((z - z0) >> 4) << 1;
            short[] b = biomes[i];
            if (b == null) {
                b = biomes[i] = column(x >> 4, z >> 4).biomes;
            }
            int id = SectionBlocks.unpackBiome(b[(z & 15) << 4 | (x & 15)]);
            return id < 0 ? null : BiomeGenBase.getBiome(id);
        }

        @Override
        public boolean addTileEntity(NBTTagCompound tag) {
            int x = tag.getInteger("x"), y = tag.getInteger("y"), z = tag.getInteger("z");
            if (!contains(x, y, z)) {
                return false;
            }
            Ready c = cube(x, y, z);
            if (c.tiles == null) {
                c.tiles = new LinkedHashMap<>();
            }
            c.tiles.put((y & 15) << 8 | (z & 15) << 4 | (x & 15), (NBTTagCompound) tag.copy());
            return true;
        }

        @Override
        public boolean spawnEntity(NBTTagCompound tag) {
            NBTTagList pos = tag.getTagList("Pos", 6);
            if (pos.tagCount() != 3) {
                return false;
            }
            int x = (int) Math.floor(pos.func_150309_d(0)), y = (int) Math.floor(pos.func_150309_d(1)),
                z = (int) Math.floor(pos.func_150309_d(2));
            if (!contains(x, y, z)) {
                return false;
            }
            Ready c = cube(x, y, z);
            if (c.entities == null) {
                c.entities = new ArrayList<>();
            }
            c.entities.add((NBTTagCompound) tag.copy());
            return true;
        }

        @Override
        public boolean scheduleBlockUpdate(int x, int y, int z, Block block, int delay) {
            if (!contains(x, y, z)) {
                return false;
            }
            Ready c = cube(x, y, z);
            if (c.ticks == null) {
                c.ticks = new ArrayList<>();
            }
            NBTTagCompound t = new NBTTagCompound();
            t.setInteger("i", Block.getIdFromBlock(block));
            t.setInteger("x", x);
            t.setInteger("y", y);
            t.setInteger("z", z);
            t.setInteger("t", delay);
            t.setInteger("p", 0);
            c.ticks.add(t);
            return true;
        }
    }
}
