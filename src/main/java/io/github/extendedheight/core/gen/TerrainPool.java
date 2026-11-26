package io.github.extendedheight.core.gen;

import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.ExtendedHeightMod;
import io.github.extendedheight.api.ExtendedChunkPrimer;
import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.api.gen.ColumnContext;
import io.github.extendedheight.api.gen.IParallelDecorator;
import io.github.extendedheight.api.gen.IParallelTerrain;
import io.github.extendedheight.api.gen.SectionContext;
import io.github.extendedheight.core.EhConfig;

/**
 * G5: пул потоков рельефа и кэш готовых колонок по (измерение, cx, cz). Главный поток ставит колонки заранее
 * (prefetch) и забирает готовые (provide); если колонки нет — считает тот же код синхронно.
 */
public final class TerrainPool {

    /** Свойство -Dextendedheight.terrainStressMs: случайная задержка рабочего потока (стресс-проверка) */
    private static final int STRESS_MS = Integer.getInteger("extendedheight.terrainStressMs", 0);

    private static final ConcurrentHashMap<Integer, ConcurrentHashMap<Long, Future<ExtendedChunkPrimer>>> CACHE = new ConcurrentHashMap<>();
    /** Порядок постановки: вытеснение старых колонок при переполнении */
    private static final ConcurrentLinkedQueue<long[]> ORDER = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger CACHED = new AtomicInteger();

    private static ThreadPoolExecutor executor;
    private static int executorThreads;

    // Счётчики: поставлено, готово к запросу, пришлось ждать, не было (синхронно), вытеснено
    private static final AtomicLong submitted = new AtomicLong(), ready = new AtomicLong(), waited = new AtomicLong(),
        missed = new AtomicLong(), evicted = new AtomicLong(), failed = new AtomicLong();
    private static final AtomicLong workerNanos = new AtomicLong(), waitNanos = new AtomicLong(),
        mainComputeNanos = new AtomicLong();
    private static final AtomicLong verified = new AtomicLong(), verifyMismatches = new AtomicLong();
    private static long provideCount;

    private TerrainPool() {}

    // ---- потоки ----

    /** Рабочий поток пула: по нему сторож потоков узнаёт чужое обращение к World */
    public static final class TerrainThread extends Thread {

        TerrainThread(Runnable r, int n) {
            super(r, "EH terrain #" + n);
            setDaemon(true);
            setPriority(Thread.MIN_PRIORITY);
        }
    }

    public static boolean isWorkerThread() {
        return Thread.currentThread() instanceof TerrainThread;
    }

    /** Число потоков из конфига: -1 — четверть ядер (от 1 до 4), 0 — пул выключен */
    public static int configuredThreads() {
        int n = EhConfig.terrainThreads;
        if (n < 0) {
            n = Math.max(
                1,
                Runtime.getRuntime()
                    .availableProcessors() / 4);
            n = Math.min(4, n);
        }
        return n;
    }

    private static synchronized ThreadPoolExecutor executor() {
        int n = configuredThreads();
        if (n <= 0) {
            return null;
        }
        if (executor == null || executorThreads != n) {
            if (executor != null) {
                executor.shutdownNow();
            }
            AtomicInteger counter = new AtomicInteger();
            ThreadPoolExecutor e = new PrioPool(n, r -> new TerrainThread(r, counter.incrementAndGet()));
            e.allowCoreThreadTimeOut(true);
            executor = e;
            executorThreads = n;
        }
        return executor;
    }

    /** Приоритет без игроков и для задач без колонки */
    private static final int DEFAULT_PRIORITY = 1000;
    /** Колонки игроков (x, z парами) — ближние задачи первыми; пишет главный поток */
    private static volatile int[] focus = new int[0];
    /** Игроки с направлением взгляда: четвёрки (x, z, dx, dz); пишет главный поток */
    private static volatile double[] view = new double[0];
    /** Колонка, которую ждёт главный поток: её окрестность первой */
    private static volatile long urgent = Long.MIN_VALUE;

    /** Пул с очередью по приоритету: меньше — раньше, при равных — по порядку постановки */
    static final class PrioPool extends ThreadPoolExecutor {

        PrioPool(int n, ThreadFactory factory) {
            super(n, n, 30, TimeUnit.SECONDS, new PriorityBlockingQueue<>(), factory);
        }

        @Override
        public void execute(Runnable r) {
            super.execute(r instanceof Task ? r : new Task(r, DEFAULT_PRIORITY));
        }
    }

    /** Задача с приоритетом в очереди пула */
    static final class Task implements Runnable, Comparable<Task> {

        private static final AtomicLong SEQ = new AtomicLong();
        private final Runnable r;
        private final long order;

        Task(Runnable r, int priority) {
            this.r = r;
            this.order = (long) priority << 40 | SEQ.getAndIncrement() & 0xFF_FFFF_FFFFL;
        }

        @Override
        public void run() {
            r.run();
        }

        @Override
        public int compareTo(Task o) {
            return Long.compare(order, o.order);
        }
    }

    /** Исполнитель задач колонки: приоритет считается при постановке (когда готовы зависимости) */
    static Executor near(ThreadPoolExecutor pool, int cx, int cz) {
        return r -> pool.execute(new Task(r, priority(cx, cz)));
    }

    /** 0 — у колонки, которую ждут; иначе расстояние до ближайшего игрока + 1 (с учётом взгляда — в четвертях) */
    static int priority(int cx, int cz) {
        long u = urgent;
        if (u != Long.MIN_VALUE && Math.max(Math.abs((int) (u >> 32) - cx), Math.abs((int) u - cz)) <= 2) {
            return 0;
        }
        double[] v = view;
        if (v.length >= 4) {
            // Впереди по взгляду раньше, сбоку и сзади позже
            double best = Double.MAX_VALUE;
            for (int i = 0; i + 3 < v.length; i += 4) {
                best = Math.min(best, ViewOrder.score(v[i], v[i + 1], v[i + 2], v[i + 3], cx, cz));
            }
            return (int) Math.min(best * 4, 1 << 22) + 1;
        }
        int[] f = focus;
        if (f.length == 0) {
            return DEFAULT_PRIORITY;
        }
        int best = Integer.MAX_VALUE;
        for (int i = 0; i + 1 < f.length; i += 2) {
            best = Math.min(best, Math.max(Math.abs(f[i] - cx), Math.abs(f[i + 1] - cz)));
        }
        return Math.min(best, 1 << 22) + 1;
    }

    /** Расстояние Чебышёва до ближайшего игрока в колонках; без игроков — бесконечно */
    static int focusDistance(int cx, int cz) {
        int[] f = focus;
        int best = Integer.MAX_VALUE;
        for (int i = 0; i + 1 < f.length; i += 2) {
            best = Math.min(best, Math.max(Math.abs(f[i] - cx), Math.abs(f[i + 1] - cz)));
        }
        return best;
    }

    /** Главный поток: колонки игроков */
    public static void setFocus(int[] columns) {
        focus = columns;
    }

    /** Главный поток: игроки для порядка по взгляду — четвёрки (x, z блока, направление x, z); пусто — без взгляда */
    public static void setView(double[] players) {
        view = EhConfig.viewFirst ? players : new double[0];
    }

    /** Главный поток ждёт колонку (или Long.MIN_VALUE — не ждёт) */
    static void setUrgent(long key) {
        urgent = key;
    }

    /** Пул для конвейера G6; null — пул выключен */
    static ThreadPoolExecutor executorOrNull() {
        return executor();
    }

    /** Кубический конвейер (C3): поставить задачу с приоритетом (меньше — раньше); false — пул выключен */
    public static boolean submit(Runnable r, int priority) {
        ThreadPoolExecutor e = executor();
        if (e == null) {
            return false;
        }
        e.execute(new Task(r, Math.max(0, priority)));
        return true;
    }

    /** Кубический конвейер: пул включён */
    public static boolean enabled() {
        return executor() != null;
    }

    /** Кубический конвейер: стресс-задержка рабочего потока */
    public static void stressPoint() {
        stress();
    }

    /** Задач в очереди пула (для стенда); 0 — пула нет */
    public static int queueSize() {
        ThreadPoolExecutor e = executor;
        return e == null ? 0
            : e.getQueue()
                .size();
    }

    /** Стресс-проверка: случайная задержка рабочего потока */
    static void stress() {
        if (STRESS_MS > 0 && isWorkerThread()) {
            try {
                Thread.sleep(new Random().nextInt(STRESS_MS + 1));
            } catch (InterruptedException e) {
                Thread.currentThread()
                    .interrupt();
            }
        }
    }

    /** Остановка сервера: пул и кэш очищаются */
    public static synchronized void shutdown() {
        DecoratePipeline.clear();
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        clear();
        BlockTables.reset();
    }

    /** Сбросить кэш (колонки в работе отменяются) */
    public static void clear() {
        for (ConcurrentHashMap<Long, Future<ExtendedChunkPrimer>> m : CACHE.values()) {
            for (Future<ExtendedChunkPrimer> f : m.values()) {
                f.cancel(false);
            }
        }
        CACHE.clear();
        ORDER.clear();
        CACHED.set(0);
    }

    // ---- главный поток ----

    private static long key(int cx, int cz) {
        return (long) cx << 32 | cz & 0xFFFFFFFFL;
    }

    /** Колонка понадобится скоро: поставить в пул, если он включён и колонки ещё нет */
    /** В кэше пула есть место ещё для одной колонки (поставить её, никого не вытесняя) */
    static boolean hasRoom() {
        return CACHED.get() < EhConfig.terrainCacheColumns;
    }

    /** Колонка в пуле: 0 — нет (не ставилась или вытеснена), 1 — ещё считается, 2 — готова. Главный поток */
    static int state(World world, int cx, int cz) {
        ConcurrentHashMap<Long, Future<ExtendedChunkPrimer>> m = CACHE.get(world.provider.dimensionId);
        Future<ExtendedChunkPrimer> f = m == null ? null : m.get(key(cx, cz));
        return f == null ? 0 : f.isDone() ? 2 : 1;
    }

    public static void prefetch(World world, IParallelTerrain terrain, int cx, int cz) {
        if (terrain instanceof IParallelDecorator) {
            DecoratePipeline.prefetch(world, (IParallelDecorator) terrain, cx, cz);
            return;
        }
        ThreadPoolExecutor e = executor();
        if (e == null) {
            return;
        }
        int dim = world.provider.dimensionId;
        ConcurrentHashMap<Long, Future<ExtendedChunkPrimer>> m = CACHE
            .computeIfAbsent(dim, d -> new ConcurrentHashMap<>());
        long k = key(cx, cz);
        if (m.containsKey(k)) {
            return;
        }
        while (CACHED.get() >= EhConfig.terrainCacheColumns && evictOldest()) {
            // вытесняем самые старые невостребованные колонки
        }
        if (CACHED.get() >= EhConfig.terrainCacheColumns) {
            return;
        }
        long seed = world.getSeed();
        HeightRange range = ExtendedHeight.getRange(world);
        boolean sky = !world.provider.hasNoSky;
        m.put(k, e.submit(() -> {
            long t0 = System.nanoTime();
            if (STRESS_MS > 0) {
                Thread.sleep(new Random().nextInt(STRESS_MS + 1));
            }
            ExtendedChunkPrimer p = compute(seed, range, sky, terrain, cx, cz);
            workerNanos.addAndGet(System.nanoTime() - t0);
            return p;
        }));
        ORDER.add(new long[] { dim, k });
        CACHED.incrementAndGet();
        submitted.incrementAndGet();
    }

    /** Вставка колонки не будет ждать пул: она досчитана или пул выключен */
    public static boolean isReady(World world, IParallelTerrain terrain, int cx, int cz) {
        if (executor() == null) {
            return true;
        }
        if (terrain instanceof IParallelDecorator) {
            return DecoratePipeline.isReady(world, cx, cz);
        }
        ConcurrentHashMap<Long, Future<ExtendedChunkPrimer>> m = CACHE.get(world.provider.dimensionId);
        Future<ExtendedChunkPrimer> f = m == null ? null : m.get(key(cx, cz));
        // Не поставлена (кэш полон) — рельеф G5 дёшев, считается здесь
        return f == null || f.isDone();
    }

    private static boolean evictOldest() {
        long[] old = ORDER.poll();
        if (old == null) {
            return false;
        }
        ConcurrentHashMap<Long, Future<ExtendedChunkPrimer>> m = CACHE.get((int) old[0]);
        Future<ExtendedChunkPrimer> f = m == null ? null : m.remove(old[1]);
        if (f != null) {
            f.cancel(false);
            CACHED.decrementAndGet();
            evicted.incrementAndGet();
        }
        return true;
    }

    /** Чанк колонки: готовая из пула (или дождаться её), иначе тот же расчёт здесь */
    public static Chunk provide(World world, IParallelTerrain terrain, int cx, int cz) {
        if (terrain instanceof IParallelDecorator) {
            return DecoratePipeline.provide(world, (IParallelDecorator) terrain, cx, cz);
        }
        long seed = world.getSeed();
        HeightRange range = ExtendedHeight.getRange(world);
        boolean sky = !world.provider.hasNoSky;
        ExtendedChunkPrimer primer = null;
        ConcurrentHashMap<Long, Future<ExtendedChunkPrimer>> m = CACHE.get(world.provider.dimensionId);
        Future<ExtendedChunkPrimer> f = m == null ? null : m.remove(key(cx, cz));
        if (f != null) {
            CACHED.decrementAndGet();
            boolean done = f.isDone();
            // Ещё никто не начал её считать: главный поток не ждёт её в хвосте очереди, а считает сам
            if (!done && f.cancel(false)) {
                f = null;
            }
        }
        if (f != null) {
            boolean done = f.isDone();
            long t0 = System.nanoTime();
            try {
                primer = f.get();
                (done ? ready : waited).incrementAndGet();
            } catch (ExecutionException ex) {
                failed.incrementAndGet();
                ExtendedHeightMod.LOG
                    .error("Terrain worker failed for chunk {}, {}; computing it here", cx, cz, ex.getCause());
            } catch (InterruptedException ex) {
                Thread.currentThread()
                    .interrupt();
            } catch (java.util.concurrent.CancellationException ex) {
                // отменена — посчитаем здесь
            }
            if (!done) {
                waitNanos.addAndGet(System.nanoTime() - t0);
            }
        }
        if (primer == null) {
            missed.incrementAndGet();
            long t0 = System.nanoTime();
            primer = compute(seed, range, sky, terrain, cx, cz);
            mainComputeNanos.addAndGet(System.nanoTime() - t0);
        }
        Chunk chunk = primer.toChunk(world, cx, cz);
        if (f != null && EhConfig.terrainVerifyEvery > 0 && ++provideCount % EhConfig.terrainVerifyEvery == 0) {
            verify(world, chunk, compute(seed, range, sky, terrain, cx, cz), cx, cz);
        }
        terrain.onChunkAssembled(world, chunk);
        return chunk;
    }

    /** Проверка: колонка из пула побитно равна посчитанной последовательно */
    private static void verify(World world, Chunk fromPool, ExtendedChunkPrimer sequential, int cx, int cz) {
        String d = diff(fromPool, sequential.toChunk(world, cx, cz));
        verified.incrementAndGet();
        if (d != null) {
            verifyMismatches.incrementAndGet();
            ExtendedHeightMod.LOG
                .error("Terrain verify: chunk {}, {} from the pool differs from sequential: {}", cx, cz, d);
        }
    }

    /** Первое расхождение двух чанков (секции, свет, карта высот, биомы) или null */
    public static String diff(Chunk a, Chunk b) {
        ExtendedBlockStorage[] sa = a.getBlockStorageArray(), sb = b.getBlockStorageArray();
        for (int i = 0; i < sa.length; i++) {
            if ((sa[i] == null) != (sb[i] == null)) {
                return "section " + i + " presence";
            }
            if (sa[i] == null) {
                continue;
            }
            if (!Arrays.equals(sa[i].getBlockLSBArray(), sb[i].getBlockLSBArray())
                || !Arrays.equals(sa[i].getMetadataArray().data, sb[i].getMetadataArray().data)) {
                return "section " + i + " blocks";
            }
            if ((sa[i].getBlockMSBArray() == null) != (sb[i].getBlockMSBArray() == null)
                || sa[i].getBlockMSBArray() != null
                    && !Arrays.equals(sa[i].getBlockMSBArray().data, sb[i].getBlockMSBArray().data)) {
                return "section " + i + " block ids above 255";
            }
            if (sa[i].getSkylightArray() != null
                && !Arrays.equals(sa[i].getSkylightArray().data, sb[i].getSkylightArray().data)) {
                return "section " + i + " sky light";
            }
            if (!Arrays.equals(sa[i].getBlocklightArray().data, sb[i].getBlocklightArray().data)) {
                return "section " + i + " block light";
            }
        }
        if (!Arrays.equals(a.heightMap, b.heightMap) || a.heightMapMinimum != b.heightMapMinimum) {
            return "height map";
        }
        if (!Arrays.equals(a.getBiomeArray(), b.getBiomeArray())) {
            return "biomes";
        }
        return null;
    }

    // ---- расчёт колонки (любой поток) ----

    /** Колонка целиком: generateColumn, секции её диапазона, затем секции и свет готовятся без World */
    public static ExtendedChunkPrimer compute(long seed, HeightRange range, boolean sky, IParallelTerrain terrain,
        int cx, int cz) {
        ExtendedChunkPrimer primer = new ExtendedChunkPrimer(range, sky);
        ColumnContext column = new ColumnContext(seed, cx, cz, range, primer);
        terrain.generateColumn(column);
        for (int sy = column.minSection(); sy <= column.maxSection(); sy++) {
            terrain.generateSection(new SectionContext(seed, cx, sy, cz, range, primer.section(sy)));
        }
        primer.prepare();
        return primer;
    }

    /** Стенд: посчитать колонки квадрата n×n в пуле (или здесь, если он выключен) и дождаться всех; нс на всё */
    public static long measureBatch(World world, IParallelTerrain terrain, int ox, int oz, int n) throws Exception {
        if (terrain instanceof IParallelDecorator) {
            return DecoratePipeline.measureBatch(world, (IParallelDecorator) terrain, ox, oz, n);
        }
        long seed = world.getSeed();
        HeightRange range = ExtendedHeight.getRange(world);
        boolean sky = !world.provider.hasNoSky;
        ThreadPoolExecutor e = executor();
        long t0 = System.nanoTime();
        if (e == null) {
            for (int x = ox; x < ox + n; x++) {
                for (int z = oz; z < oz + n; z++) {
                    compute(seed, range, sky, terrain, x, z);
                }
            }
            return System.nanoTime() - t0;
        }
        java.util.List<Future<ExtendedChunkPrimer>> all = new java.util.ArrayList<>();
        for (int x = ox; x < ox + n; x++) {
            for (int z = oz; z < oz + n; z++) {
                int cx = x, cz = z;
                all.add(e.submit(() -> compute(seed, range, sky, terrain, cx, cz)));
            }
        }
        for (Future<ExtendedChunkPrimer> f : all) {
            f.get();
        }
        return System.nanoTime() - t0;
    }

    // ---- метрики ----

    /** Для отчётов стенда: счётчики с начала работы */
    public static String stats() {
        return String.format(
            java.util.Locale.ROOT,
            "threads=%d submitted=%d ready=%d waited=%d missed=%d evicted=%d failed=%d cached=%d worker_ms=%.1f "
                + "wait_ms=%.1f main_compute_ms=%.1f verified=%d verify_mismatches=%d",
            configuredThreads(),
            submitted.get(),
            ready.get(),
            waited.get(),
            missed.get(),
            evicted.get(),
            failed.get(),
            CACHED.get(),
            workerNanos.get() / 1e6,
            waitNanos.get() / 1e6,
            mainComputeNanos.get() / 1e6,
            verified.get(),
            verifyMismatches.get());
    }

    public static long verifyMismatches() {
        return verifyMismatches.get();
    }

    public static long failed() {
        return failed.get();
    }
}
