package io.github.extendedheight.core.gen;

import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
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
            setPriority(Thread.NORM_PRIORITY - 1);
        }
    }

    public static boolean isWorkerThread() {
        return Thread.currentThread() instanceof TerrainThread;
    }

    /** Число потоков из конфига: -1 — ядра минус 2 (не меньше 1), 0 — пул выключен */
    public static int configuredThreads() {
        int n = EhConfig.terrainThreads;
        if (n < 0) {
            n = Math.max(
                1,
                Runtime.getRuntime()
                    .availableProcessors() - 2);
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
            ThreadPoolExecutor e = new ThreadPoolExecutor(
                n,
                n,
                30,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                r -> new TerrainThread(r, counter.incrementAndGet()));
            e.allowCoreThreadTimeOut(true);
            executor = e;
            executorThreads = n;
        }
        return executor;
    }

    /** Пул для конвейера G6; null — пул выключен */
    static ThreadPoolExecutor executorOrNull() {
        return executor();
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
