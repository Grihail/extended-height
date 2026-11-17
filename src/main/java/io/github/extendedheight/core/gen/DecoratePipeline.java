package io.github.extendedheight.core.gen;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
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
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.ExtendedHeightMod;
import io.github.extendedheight.api.ExtendedChunkPrimer;
import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.api.gen.ColumnContext;
import io.github.extendedheight.api.gen.DecorationRegion;
import io.github.extendedheight.api.gen.IParallelDecorator;
import io.github.extendedheight.api.gen.SectionContext;
import io.github.extendedheight.core.EhConfig;

/**
 * G6: рельеф, украшение и свет колонки в рабочих потоках, чанк вставляется уже освещённым.
 * <p>
 * Граф задач: T(c) — рельеф колонки; D(w) — окно украшения (колонки w..w+1 по x и z), ждёт рельеф своих колонок и
 * пересекающиеся окна младших классов; L(c) — свет, ждёт все окна, задевающие колонки 3×3 вокруг c. Порядок окон
 * задан классами, поэтому мир не зависит ни от маршрута, ни от числа потоков. Граф строит только главный поток.
 */
public final class DecoratePipeline {

    private static final Map<Integer, Graph> GRAPHS = new ConcurrentHashMap<>();

    private static final AtomicLong terrainJobs = new AtomicLong(), windowJobs = new AtomicLong(),
        lightJobs = new AtomicLong();
    private static final AtomicLong terrainNanos = new AtomicLong(), windowNanos = new AtomicLong(),
        lightNanos = new AtomicLong();
    private static final AtomicLong ready = new AtomicLong(), waited = new AtomicLong(), waitNanos = new AtomicLong(),
        repeated = new AtomicLong(), resets = new AtomicLong(), failed = new AtomicLong();
    private static final AtomicLong verified = new AtomicLong(), verifyMismatches = new AtomicLong();
    private static long provideCount;

    private DecoratePipeline() {}

    // ---- главный поток ----

    private static Graph graph(World world, IParallelDecorator gen) {
        int dim = world.provider.dimensionId;
        Graph g = GRAPHS.get(dim);
        long seed = world.getSeed();
        if (g == null || g.gen != gen || g.seed != seed) {
            if (g != null) {
                g.cancel();
            }
            g = new Graph(seed, ExtendedHeight.getRange(world), !world.provider.hasNoSky, gen, executor());
            GRAPHS.put(dim, g);
        }
        return g;
    }

    private static Executor executor() {
        Executor e = TerrainPool.executorOrNull();
        return e != null ? e : Runnable::run;
    }

    /** Колонка понадобится скоро: поставить её граф в пул (без пула ничего не делает) */
    public static void prefetch(World world, IParallelDecorator gen, int cx, int cz) {
        if (TerrainPool.executorOrNull() == null) {
            return;
        }
        Graph g = graph(world, gen);
        if (g.size() > EhConfig.pipelineColumns) {
            // Переполнение (ушли далеко от поставленного): начинаем граф заново, результат тот же
            resets.incrementAndGet();
            g.cancel();
            g = new Graph(g.seed, g.range, g.sky, gen, executor());
            GRAPHS.put(world.provider.dimensionId, g);
        }
        g.l(cx, cz);
    }

    /** Чанк колонки: готовый из графа (или дождаться), повторный запрос — отдельным расчётом */
    public static Chunk provide(World world, IParallelDecorator gen, int cx, int cz) {
        Graph g = graph(world, gen);
        CompletableFuture<Ready> f = g.take(cx, cz);
        Ready r = null;
        if (f == null) {
            repeated.incrementAndGet();
        } else {
            boolean done = f.isDone();
            long t0 = System.nanoTime();
            try {
                r = f.join();
            } catch (CompletionException | CancellationException ex) {
                failed.incrementAndGet();
                ExtendedHeightMod.LOG.error(
                    "Decoration pipeline failed for chunk {}, {}; computing it here",
                    cx,
                    cz,
                    ex.getCause() != null ? ex.getCause() : ex);
            }
            if (r != null) {
                (done ? ready : waited).incrementAndGet();
                if (!done) {
                    waitNanos.addAndGet(System.nanoTime() - t0);
                }
            }
        }
        if (r == null) {
            r = isolated(world, gen, cx, cz);
        }
        Chunk chunk = assemble(world, r, cx, cz);
        if (EhConfig.terrainVerifyEvery > 0 && ++provideCount % EhConfig.terrainVerifyEvery == 0) {
            String d = TerrainPool.diff(chunk, assemble(world, isolated(world, gen, cx, cz), cx, cz));
            verified.incrementAndGet();
            if (d != null) {
                verifyMismatches.incrementAndGet();
                ExtendedHeightMod.LOG
                    .error("Pipeline verify: chunk {}, {} differs from a separate sequential run: {}", cx, cz, d);
            }
        }
        gen.onChunkAssembled(world, chunk);
        return chunk;
    }

    /** Колонка отдельным графом в этом потоке: тот же результат, что у общего графа */
    private static Ready isolated(World world, IParallelDecorator gen, int cx, int cz) {
        Graph g = new Graph(
            world.getSeed(),
            ExtendedHeight.getRange(world),
            !world.provider.hasNoSky,
            gen,
            Runnable::run);
        return g.l(cx, cz)
            .join();
    }

    /** Чанк из готовой колонки: свет заселён, украшение сделано; populate добавит только IWorldGenerator модов */
    private static Chunk assemble(World world, Ready r, int cx, int cz) {
        Chunk chunk = new Chunk(world, cx, cz);
        System.arraycopy(r.sections, 0, chunk.getBlockStorageArray(), 0, r.sections.length);
        System.arraycopy(r.biomes, 0, chunk.getBiomeArray(), 0, r.biomes.length);
        System.arraycopy(r.heightMap, 0, chunk.heightMap, 0, 256);
        chunk.heightMapMinimum = r.heightMapMinimum;
        Arrays.fill(chunk.precipitationHeightMap, -999);
        // Свет готов при ещё не заселённом рельефе: MixinChunkLight пропускает пересчёт света в populate
        chunk.isLightPopulated = true;
        chunk.isModified = true;
        for (NBTTagCompound tag : r.tiles) {
            TileEntity te = TileEntity.createAndLoadEntity(tag);
            if (te != null) {
                chunk.addTileEntity(te);
            }
        }
        for (NBTTagCompound tag : r.entities) {
            Entity e = EntityList.createEntityFromNBT(tag, world);
            if (e != null) {
                chunk.addEntity(e);
            }
        }
        return chunk;
    }

    /** Стенд: n×n колонок отдельным графом в пуле (или здесь), с нуля; нс на всё */
    public static long measureBatch(World world, IParallelDecorator gen, int ox, int oz, int n) {
        Graph g = new Graph(world.getSeed(), ExtendedHeight.getRange(world), !world.provider.hasNoSky, gen, executor());
        long t0 = System.nanoTime();
        List<CompletableFuture<Ready>> all = new ArrayList<>();
        for (int x = ox; x < ox + n; x++) {
            for (int z = oz; z < oz + n; z++) {
                all.add(g.l(x, z));
            }
        }
        for (CompletableFuture<Ready> f : all) {
            f.join();
        }
        return System.nanoTime() - t0;
    }

    /** Остановка сервера */
    public static void clear() {
        for (Graph g : GRAPHS.values()) {
            g.cancel();
        }
        GRAPHS.clear();
    }

    public static String stats() {
        int t = 0, l = 0;
        for (Graph g : GRAPHS.values()) {
            synchronized (g) {
                t += g.t.size();
                l += g.l.size();
            }
        }
        return String.format(
            Locale.ROOT,
            "terrain=%d (%.2f ms) windows=%d (%.2f ms) light=%d (%.2f ms) ready=%d waited=%d wait_ms=%.1f "
                + "repeated=%d resets=%d failed=%d held_terrain=%d held_ready=%d verified=%d verify_mismatches=%d",
            terrainJobs.get(),
            perJob(terrainNanos, terrainJobs),
            windowJobs.get(),
            perJob(windowNanos, windowJobs),
            lightJobs.get(),
            perJob(lightNanos, lightJobs),
            ready.get(),
            waited.get(),
            waitNanos.get() / 1e6,
            repeated.get(),
            resets.get(),
            failed.get(),
            t,
            l,
            verified.get(),
            verifyMismatches.get());
    }

    private static double perJob(AtomicLong nanos, AtomicLong jobs) {
        return jobs.get() == 0 ? 0 : nanos.get() / 1e6 / jobs.get();
    }

    public static long verifyMismatches() {
        return verifyMismatches.get();
    }

    public static long failed() {
        return failed.get();
    }

    // ---- граф ----

    private static long key(int x, int z) {
        return (long) x << 32 | z & 0xFFFFFFFFL;
    }

    /** Класс окна по чётности: окна одного класса не пересекаются */
    static int windowClass(int wx, int wz) {
        return (wx & 1) | (wz & 1) << 1;
    }

    /** Готовая колонка: секции со светом, карта высот, биомы, тайлы и сущности */
    static final class Ready {

        ExtendedBlockStorage[] sections;
        int[] heightMap;
        int heightMapMinimum;
        byte[] biomes;
        List<NBTTagCompound> tiles, entities;
    }

    /** Колонка в работе: праймер рельефа, который дописывают окна, и отложенные тайлы и сущности */
    static final class Col implements ColumnLight.Source {

        final ExtendedChunkPrimer primer;
        final Map<Long, NBTTagCompound> tiles = new LinkedHashMap<>();
        final List<NBTTagCompound> entities = new ArrayList<>();
        private int[] heights, emitters;

        Col(ExtendedChunkPrimer primer) {
            this.primer = primer;
        }

        @Override
        public ExtendedBlockStorage[] sections() {
            return primer.rawSections();
        }

        // Считаются после всех окон колонки; их ждут задачи света нескольких колонок
        @Override
        public synchronized int[] heights() {
            if (heights == null) {
                heights = ColumnLight.heights(sections(), primer.range());
            }
            return heights;
        }

        @Override
        public synchronized int[] emitters() {
            if (emitters == null) {
                emitters = ColumnLight.emitters(sections());
            }
            return emitters;
        }
    }

    static final class Graph {

        final long seed;
        final HeightRange range;
        final boolean sky;
        final IParallelDecorator gen;
        final Executor ex;
        final Map<Long, CompletableFuture<Col>> t = new HashMap<>();
        final Map<Long, CompletableFuture<Void>> d = new HashMap<>();
        final Map<Long, CompletableFuture<Ready>> l = new HashMap<>();
        /** Отданные колонки и колонки, чей рельеф уже отпущен (все 9 вокруг отданы) */
        final Set<Long> consumed = new HashSet<>(), pruned = new HashSet<>();
        volatile boolean cancelled;

        Graph(long seed, HeightRange range, boolean sky, IParallelDecorator gen, Executor ex) {
            this.seed = seed;
            this.range = range;
            this.sky = sky;
            this.gen = gen;
            this.ex = ex;
        }

        synchronized int size() {
            return t.size() + l.size();
        }

        void cancel() {
            cancelled = true;
        }

        synchronized CompletableFuture<Col> t(int cx, int cz) {
            long k = key(cx, cz);
            CompletableFuture<Col> f = t.get(k);
            if (f == null) {
                if (pruned.contains(k)) {
                    throw new IllegalStateException("Pipeline: terrain " + cx + ", " + cz + " needed after release");
                }
                f = CompletableFuture.supplyAsync(() -> terrain(cx, cz), ex);
                t.put(k, f);
            }
            return f;
        }

        synchronized CompletableFuture<Void> d(int wx, int wz) {
            long k = key(wx, wz);
            CompletableFuture<Void> f = d.get(k);
            if (f != null) {
                return f;
            }
            CompletableFuture<Col> c00 = t(wx, wz), c10 = t(wx + 1, wz), c01 = t(wx, wz + 1), c11 = t(wx + 1, wz + 1);
            List<CompletableFuture<?>> deps = new ArrayList<>(Arrays.asList(c00, c10, c01, c11));
            int cls = windowClass(wx, wz);
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if ((dx != 0 || dz != 0) && windowClass(wx + dx, wz + dz) < cls) {
                        deps.add(d(wx + dx, wz + dz));
                    }
                }
            }
            f = CompletableFuture.allOf(deps.toArray(new CompletableFuture<?>[0]))
                .thenRunAsync(() -> decorate(wx, wz, c00.join(), c10.join(), c01.join(), c11.join()), ex);
            d.put(k, f);
            return f;
        }

        synchronized CompletableFuture<Ready> l(int cx, int cz) {
            long k = key(cx, cz);
            CompletableFuture<Ready> f = l.get(k);
            if (f != null) {
                return f;
            }
            // Колонки 3x3 итоговые, когда готовы все окна, задевающие их: окна cx-2..cx+1 × cz-2..cz+1
            List<CompletableFuture<?>> deps = new ArrayList<>(16);
            for (int wz = cz - 2; wz <= cz + 1; wz++) {
                for (int wx = cx - 2; wx <= cx + 1; wx++) {
                    deps.add(d(wx, wz));
                }
            }
            @SuppressWarnings("unchecked")
            CompletableFuture<Col>[] nine = new CompletableFuture[9];
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    nine[(dz + 1) * 3 + dx + 1] = t(cx + dx, cz + dz);
                }
            }
            f = CompletableFuture.allOf(deps.toArray(new CompletableFuture<?>[0]))
                .thenApplyAsync(v -> light(nine), ex);
            l.put(k, f);
            return f;
        }

        /** Главный поток забирает колонку; null — она уже была отдана (повторный запрос) */
        synchronized CompletableFuture<Ready> take(int cx, int cz) {
            long k = key(cx, cz);
            if (consumed.contains(k)) {
                return null;
            }
            CompletableFuture<Ready> f = l(cx, cz);
            l.remove(k);
            consumed.add(k);
            // Рельеф колонки, вокруг которой все 9 отданы, больше никому не нужен
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if (allConsumedAround(cx + dx, cz + dz)) {
                        long kk = key(cx + dx, cz + dz);
                        t.remove(kk);
                        pruned.add(kk);
                    }
                }
            }
            return f;
        }

        private boolean allConsumedAround(int cx, int cz) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if (!consumed.contains(key(cx + dx, cz + dz))) {
                        return false;
                    }
                }
            }
            return true;
        }

        // ---- задачи (любой поток) ----

        private Col terrain(int cx, int cz) {
            if (cancelled) {
                throw new CancellationException();
            }
            long t0 = System.nanoTime();
            TerrainPool.stress();
            // Без неба: свет считает задача света в новых секциях
            ExtendedChunkPrimer p = new ExtendedChunkPrimer(range, false);
            ColumnContext column = new ColumnContext(seed, cx, cz, range, p);
            gen.generateColumn(column);
            for (int sy = column.minSection(); sy <= column.maxSection(); sy++) {
                gen.generateSection(new SectionContext(seed, cx, sy, cz, range, p.section(sy)));
            }
            terrainNanos.addAndGet(System.nanoTime() - t0);
            terrainJobs.incrementAndGet();
            return new Col(p);
        }

        private void decorate(int wx, int wz, Col c00, Col c10, Col c01, Col c11) {
            if (cancelled) {
                throw new CancellationException();
            }
            long t0 = System.nanoTime();
            TerrainPool.stress();
            Region r = new Region(seed, range, wx, wz, new Col[] { c00, c10, c01, c11 });
            for (int sy = range.minSection(); sy <= range.maxSection(); sy++) {
                if (r.anySection(sy)) {
                    r.at(sy);
                    gen.decorate(r);
                }
            }
            windowNanos.addAndGet(System.nanoTime() - t0);
            windowJobs.incrementAndGet();
        }

        private Ready light(CompletableFuture<Col>[] nine) {
            if (cancelled) {
                throw new CancellationException();
            }
            long t0 = System.nanoTime();
            TerrainPool.stress();
            Col[] cols = new Col[9];
            for (int i = 0; i < 9; i++) {
                cols[i] = nine[i].join();
            }
            ColumnLight.Result res = ColumnLight.compute(cols, range, sky);
            Col center = cols[4];
            Ready r = new Ready();
            r.sections = res.sections;
            r.heightMap = center.heights()
                .clone();
            r.heightMapMinimum = res.heightMapMinimum;
            r.biomes = center.primer.rawBiomes()
                .clone();
            r.tiles = new ArrayList<>(center.tiles.values());
            r.entities = new ArrayList<>(center.entities);
            lightNanos.addAndGet(System.nanoTime() - t0);
            lightJobs.incrementAndGet();
            return r;
        }
    }

    // ---- окно украшения ----

    /** Окно 2×2×2 секции: колонки wx..wx+1 × wz..wz+1, секции sy..sy+1 */
    static final class Region implements DecorationRegion {

        private final long seed;
        private final HeightRange range;
        private final int wx, wz, x0, z0;
        private final Col[] cols;
        private int sy, y0;
        private Random random;

        Region(long seed, HeightRange range, int wx, int wz, Col[] cols) {
            this.seed = seed;
            this.range = range;
            this.wx = wx;
            this.wz = wz;
            this.x0 = wx << 4;
            this.z0 = wz << 4;
            this.cols = cols;
        }

        boolean anySection(int sy) {
            int i = sy - range.minSection();
            for (Col c : cols) {
                ExtendedBlockStorage[] s = c.sections();
                if (s[i] != null || i + 1 < s.length && s[i + 1] != null) {
                    return true;
                }
            }
            return false;
        }

        void at(int sy) {
            this.sy = sy;
            this.y0 = sy << 4;
            this.random = null;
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
        public int sy() {
            return sy;
        }

        @Override
        public int cz() {
            return wz;
        }

        @Override
        public HeightRange range() {
            return range;
        }

        @Override
        public Random random() {
            if (random == null) {
                long h = seed ^ wx * 341873128712L ^ sy * 0x632BE59BD9B4E019L ^ wz * 132897987541L;
                // splitmix64: соседние окна получают несвязанные сиды
                h = (h ^ h >>> 30) * 0xBF58476D1CE4E5B9L;
                h = (h ^ h >>> 27) * 0x94D049BB133111EBL;
                random = new Random(h ^ h >>> 31);
            }
            return random;
        }

        @Override
        public boolean contains(int x, int y, int z) {
            return x - x0 >= 0 && x - x0 < 32
                && z - z0 >= 0
                && z - z0 < 32
                && y - y0 >= 0
                && y - y0 < 32
                && range.contains(y);
        }

        private Col col(int x, int z) {
            return cols[(z - z0) >> 4 << 1 | (x - x0) >> 4];
        }

        @Override
        public Block getBlock(int x, int y, int z) {
            if (!contains(x, y, z)) {
                return Blocks.air;
            }
            return col(x, z).primer.section(y >> 4)
                .get(x & 15, y & 15, z & 15);
        }

        @Override
        public int getMeta(int x, int y, int z) {
            if (!contains(x, y, z)) {
                return 0;
            }
            return col(x, z).primer.section(y >> 4)
                .getMeta(x & 15, y & 15, z & 15);
        }

        @Override
        public boolean setBlock(int x, int y, int z, Block block, int meta) {
            if (!contains(x, y, z)) {
                return false;
            }
            col(x, z).primer.section(y >> 4)
                .set(x & 15, y & 15, z & 15, block, meta);
            return true;
        }

        @Override
        public BiomeGenBase getBiome(int x, int z) {
            if (x - x0 < 0 || x - x0 >= 32 || z - z0 < 0 || z - z0 >= 32) {
                return null;
            }
            int id = col(x, z).primer.rawBiomes()[(z & 15) << 4 | (x & 15)] & 255;
            return id == 255 ? null : BiomeGenBase.getBiome(id);
        }

        @Override
        public boolean addTileEntity(NBTTagCompound tag) {
            int x = tag.getInteger("x"), y = tag.getInteger("y"), z = tag.getInteger("z");
            if (!contains(x, y, z)) {
                return false;
            }
            col(x, z).tiles.put(cellKey(x, y, z), (NBTTagCompound) tag.copy());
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
            col(x, z).entities.add((NBTTagCompound) tag.copy());
            return true;
        }
    }

    /** Ключ клетки для тайлов колонки */
    private static long cellKey(int x, int y, int z) {
        return ((long) (x & 15) << 4 | (z & 15)) << 32 | y & 0xFFFFFFFFL;
    }
}
