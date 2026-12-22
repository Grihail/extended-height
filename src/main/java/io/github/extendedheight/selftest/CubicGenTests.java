package io.github.extendedheight.selftest;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import net.minecraft.init.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import cpw.mods.fml.common.IWorldGenerator;
import cpw.mods.fml.common.registry.GameRegistry;
import io.github.extendedheight.api.gen.CubeContext;
import io.github.extendedheight.api.gen.CubeHint;
import io.github.extendedheight.api.gen.CubeRegion;
import io.github.extendedheight.api.gen.CubicColumnContext;
import io.github.extendedheight.api.gen.CubicDecorators;
import io.github.extendedheight.api.gen.CubicWorlds;
import io.github.extendedheight.api.gen.ICubicDecorator;
import io.github.extendedheight.api.gen.ICubicGenerator;
import io.github.extendedheight.core.EhConfig;
import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.SectionBlocks;
import io.github.extendedheight.core.cubic.Cube;
import io.github.extendedheight.core.cubic.CubicColumn;
import io.github.extendedheight.core.cubic.CubicHooks;
import io.github.extendedheight.core.cubic.CubicWorld;
import io.github.extendedheight.core.cubic.gen.CubeDecorators;
import io.github.extendedheight.core.cubic.gen.CubePipeline;
import io.github.extendedheight.core.gen.TerrainPool;

/** Фаза cubic-gen (C3): конвейер кубов — детерминизм, цена, полёт, чужой populate в окне 0…255 */
final class CubicGenTests {

    static final int DIM = CubicWorldTests.DIM;
    /** Полуразмер коробки проверки детерминизма: 9×9×9 кубов */
    private static final int R = 4;
    /** Скорость полёта, блоков за тик (21,6 б/с) */
    private static final double SPEED = 21.6 / 20;

    private final SelfTest t;
    private final MinecraftServer server;

    CubicGenTests(SelfTest t, MinecraftServer server) {
        this.t = t;
        this.server = server;
    }

    /** Pre-init: измерение 4264 и тестовый IWorldGenerator (пишет на y = −5, 100, 300) */
    static void preInit() {
        CubicWorldTests.preInit();
        GameRegistry.registerWorldGenerator(new WindowProbe(), 0);
    }

    /** Чужой генератор: стекло на трёх высотах в середине 2×2 колонок */
    static final class WindowProbe implements IWorldGenerator {

        static int calls;
        static int height, topSolid, precipitation;

        @Override
        public void generate(Random random, int chunkX, int chunkZ, World world, IChunkProvider generator,
            IChunkProvider provider) {
            if (world.provider.dimensionId != DIM) {
                return;
            }
            calls++;
            // C7: высоты, которые видит чужой генератор, — только в колонке опыта (остальные populate не трогаем)
            if (chunkX == 40 && chunkZ == 40) {
                int px = (chunkX << 4) + 8, pz = (chunkZ << 4) + 8;
                height = world.getHeightValue(px, pz);
                topSolid = world.getTopSolidOrLiquidBlock(px, pz);
                precipitation = world.getPrecipitationHeight(px, pz);
            }
            for (int y : new int[] { -5, 100, 300 }) {
                world.setBlock((chunkX << 4) + 8, y, (chunkZ << 4) + 8, Blocks.glass, 0, 2);
            }
        }
    }

    void run() throws Exception {
        WorldServer w = server.worldServerForDimension(DIM);
        CubicWorld cw = (CubicWorld) ((ICubicWorld) w).eh$cubic();
        t.check("dim " + DIM + " is cubic", CubicWorlds.isCubic(w) && cw != null, cw);
        if (cw == null) {
            return;
        }
        ICubicGenerator g = (ICubicGenerator) w.theChunkProviderServer.currentChunkProvider;
        long seed = w.getSeed();
        int threads0 = EhConfig.terrainThreads;
        try {
            determinism(g, seed);
            decorators(g, seed);
            cost(g, seed);
            EhConfig.terrainThreads = threads0;
            worldMatchesPipeline(cw, g, seed);
            windowPopulate(w, cw);
            flight(cw);
        } finally {
            EhConfig.terrainThreads = threads0;
        }
    }

    // ---- 1. детерминизм ----

    /** Хеши кубов коробки при разных маршрутах, числе потоков и высоте отрезка — одинаковы */
    private void determinism(ICubicGenerator g, long seed) {
        List<int[]> box = box(0, 0, 0, R, R);
        long[] ref = run(g, seed, 0, CubePipeline.segmentFor(g), box, "raster");
        // Украшение должно что-то менять, иначе проверка пустая
        long[] bare = run(new NoDecor(g), seed, 0, CubePipeline.segmentFor(g), box, "raster");
        int changed = 0;
        for (int i = 0; i < ref.length; i++) {
            if (ref[i] != bare[i]) {
                changed++;
            }
        }
        t.check(
            "decoration changes cubes of the test box (" + changed + " of " + ref.length + ")",
            changed > ref.length / 10,
            changed);
        Object[][] runs = { { 1, "spiral" }, { 1, "down" }, { 2, "raster" }, { 2, "reverse" }, { 2, "spiral" },
            { 2, "up" }, { 2, "down" }, { 4, "raster" }, { 0, "reverse" } };
        for (Object[] r : runs) {
            int n = (Integer) r[0];
            String route = (String) r[1];
            long[] h = run(g, seed, n, CubePipeline.segmentFor(g), box, route);
            t.check(
                "pipeline cubes identical (blocks and light): " + n + " threads, route " + route,
                Arrays.equals(h, ref),
                differ(h, ref) + " of " + ref.length + " differ");
        }
        for (int seg : new int[] { 4, 8 }) {
            long[] h = run(g, seed, 2, seg, box, "spiral");
            t.check(
                "pipeline cubes identical with terrain segment " + seg,
                Arrays.equals(h, ref),
                differ(h, ref) + " differ");
        }
        // Чистка и сброс посреди генерации: тот же результат
        long[] h = runSqueezed(g, seed, box);
        t.check(
            "pipeline cubes identical with trims and resets every few cubes",
            Arrays.equals(h, ref),
            differ(h, ref));
    }

    private static int differ(long[] a, long[] b) {
        int n = 0;
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) {
                n++;
            }
        }
        return n;
    }

    /** Коробка (2r+1)³ вокруг (cx, cy, cz), растр x → z → y */
    private static List<int[]> box(int cx, int cy, int cz, int rh, int rv) {
        List<int[]> out = new ArrayList<>();
        for (int y = -rv; y <= rv; y++) {
            for (int z = -rh; z <= rh; z++) {
                for (int x = -rh; x <= rh; x++) {
                    out.add(new int[] { cx + x, cy + y, cz + z });
                }
            }
        }
        return out;
    }

    /** Порядок заказов маршрута; хеши — в порядке коробки */
    private static List<int[]> route(List<int[]> box, String route) {
        List<int[]> order = new ArrayList<>(box);
        switch (route) {
            case "reverse":
                Collections.reverse(order);
                break;
            case "spiral":
                // Кольца от центра по горизонтали, внутри кольца — сверху вниз
                order.sort((a, b) -> a[3] != b[3] ? Integer.compare(a[3], b[3]) : Integer.compare(b[1], a[1]));
                break;
            case "down":
                order.sort((a, b) -> Integer.compare(b[1], a[1]));
                break;
            case "up":
                order.sort((a, b) -> Integer.compare(a[1], b[1]));
                break;
            default:
        }
        return order;
    }

    private long[] run(ICubicGenerator g, long seed, int threads, int seg, List<int[]> box, String routeName) {
        return run(g, seed, threads, seg, box, routeName, CubeDecorators.NONE, null);
    }

    /** Прогон коробки с декораторами; keep — куда сложить готовые кубы (или null) */
    private long[] run(ICubicGenerator g, long seed, int threads, int seg, List<int[]> box, String routeName,
        CubeDecorators.Entry[] decos, List<CubePipeline.Ready> keep) {
        EhConfig.terrainThreads = threads;
        CubePipeline p = new CubePipeline(seed, g, seg, true, null, decos);
        last = p;
        List<int[]> ring = new ArrayList<>();
        for (int[] c : box) {
            ring.add(
                new int[] { c[0], c[1], c[2], Math
                    .max(Math.abs(c[0] - box.get(box.size() / 2)[0]), Math.abs(c[2] - box.get(box.size() / 2)[2])) });
        }
        for (int[] c : route(ring, routeName)) {
            p.request(c[0], c[1], c[2]);
        }
        long[] out = new long[box.size()];
        for (int i = 0; i < box.size(); i++) {
            int[] c = box.get(i);
            CubePipeline.Ready r = p.provide(c[0], c[1], c[2]);
            out[i] = hash(r);
            if (keep != null) {
                keep.add(r);
            }
        }
        p.cancel();
        t.check(
            "no failed or separate cubes, threads " + threads + " " + routeName,
            p.failed.get() == 0 && p.isolated.get() == 0,
            p.stats());
        return out;
    }

    /** Граф с крошечным бюджетом: чистка и сброс каждые несколько кубов, кубы забираются по одному */
    private long[] runSqueezed(ICubicGenerator g, long seed, List<int[]> box) {
        EhConfig.terrainThreads = 2;
        CubePipeline p = new CubePipeline(seed, g, CubePipeline.segmentFor(g));
        long[] out = new long[box.size()];
        for (int i = 0; i < box.size(); i++) {
            int[] c = box.get(i);
            p.setFocus(new double[] { (c[0] << 4) + 8, (c[1] << 4) + 8, (c[2] << 4) + 8, 0, 0, 0 });
            p.request(c[0], c[1], c[2]);
            out[i] = hash(p.provide(c[0], c[1], c[2]));
            p.maintain(2, 1, 64, false, true);
        }
        t.info("cubic-gen squeezed run: " + p.stats());
        p.cancel();
        return out;
    }

    /** Хеш блоков, meta, тайлов, сущностей, тиков и света (C4) готового куба */
    static long hash(CubePipeline.Ready r) {
        long h = 0xcbf29ce484222325L;
        ExtendedBlockStorage e = r.ebs;
        if (e == null || e.isEmpty()) {
            h = 0x5EEDL;
        } else {
            h = mix(h, SectionBlocks.lsb(e));
            NibbleArray msb = SectionBlocks.msb(e);
            h = mix(h, msb == null ? null : msb.data);
            h = mix(h, SectionBlocks.meta(e).data);
            for (Object l : new Object[] { r.tileList(), r.entityList(), r.tickList() }) {
                h = h * 31 + (l == null ? 0
                    : l.toString()
                        .hashCode());
            }
        }
        return lightHash(h, r);
    }

    /** Свет готового куба поверх хеша */
    static long lightHash(long h, CubePipeline.Ready r) {
        h = mix(h, r.blockLight);
        return mix(h, r.skyLight);
    }

    private static long hashStorage(ExtendedBlockStorage e) {
        if (e == null || e.isEmpty()) {
            return 0x5EEDL;
        }
        long h = 0xcbf29ce484222325L;
        h = mix(h, SectionBlocks.lsb(e));
        NibbleArray msb = SectionBlocks.msb(e);
        h = mix(h, msb == null ? null : msb.data);
        h = mix(h, SectionBlocks.meta(e).data);
        return h;
    }

    private static long mix(long h, byte[] data) {
        if (data == null) {
            return h * 0x100000001b3L ^ 0x77;
        }
        for (byte b : data) {
            h = (h ^ (b & 0xFF)) * 0x100000001b3L;
        }
        return h;
    }

    /** Генератор без украшения: для проверки, что украшение что-то меняет */
    private static final class NoDecor implements ICubicGenerator {

        private final ICubicGenerator g;

        NoDecor(ICubicGenerator g) {
            this.g = g;
        }

        @Override
        public void generateColumn(CubicColumnContext ctx) {
            g.generateColumn(ctx);
        }

        @Override
        public CubeHint hint(long seed, int cx, int cy, int cz) {
            return g.hint(seed, cx, cy, cz);
        }

        @Override
        public void generateCube(CubeContext ctx) {
            g.generateCube(ctx);
        }

        @Override
        public void decorate(CubeRegion region) {}
    }

    // ---- 1б. декораторы чужих модов (ICubicDecorator) ----

    /** y меток: середины окон wy = −313 и 312 */
    static final int DEEP_Y = -5000, SKY_Y = 5000;
    private static boolean decoratorsRegistered;
    /** Конвейер последнего прогона run */
    private CubePipeline last;
    /** Окна, где метка ставилась: «y:wx:wz» */
    static final Set<String> MARKED = ConcurrentHashMap.newKeySet();

    /** Декораторы стенда выбирают только генератор-обёртку Probe: мир 4264 их не видит */
    private static void registerDecorators() {
        if (decoratorsRegistered) {
            return;
        }
        decoratorsRegistered = true;
        // Порядок регистрации нарочно не совпадает с порядком вызова
        CubicDecorators.register("ehtest:deep", new DeepMarker());
        CubicDecorators.register("ehtest:never", new Never());
        CubicDecorators.register("ehtest:sky", new SkyMarker());
        CubicDecorators.register("ehtest:boom", new Boom());
    }

    /** Метки на −5000 и +5000, хеши по маршрутам и потокам, вне диапазона — мир прежний, исключение не мешает */
    private void decorators(ICubicGenerator g, long seed) {
        registerDecorators();
        Probe probe = new Probe(g);
        CubeDecorators.Entry[] world = CubeDecorators.resolve(DIM, g), mine = CubeDecorators.resolve(DIM, probe);
        StringBuilder ids = new StringBuilder();
        for (CubeDecorators.Entry e : mine) {
            ids.append(ids.length() == 0 ? "" : ",")
                .append(e.id);
        }
        t.check(
            "decorators: none for the Roots world; for the probe generator by priority, then id",
            world.length == 0 && "ehtest:sky,ehtest:boom,ehtest:deep".equals(ids.toString()),
            world.length + " / " + ids);
        int seg = CubePipeline.segmentFor(g);
        // Вне своего диапазона y декораторы ничего не меняют
        List<int[]> origin = box(0, 0, 0, 1, 1);
        long[] plain = run(g, seed, 2, seg, origin, "raster");
        long[] probed = run(probe, seed, 2, seg, origin, "raster", mine, null);
        t.check(
            "decorators outside their y range leave cubes unchanged (" + plain.length + " cubes)",
            Arrays.equals(plain, probed),
            differ(plain, probed) + " differ");
        long logged0 = CubeDecorators.failuresLogged.get();
        long errors = 0, calls = 0;
        for (int y : new int[] { DEEP_Y, SKY_Y }) {
            List<int[]> box = box(0, y >> 4, 0, 1, 1);
            List<CubePipeline.Ready> cubes = new ArrayList<>();
            long[] ref = run(probe, seed, 0, seg, box, "raster", mine, cubes);
            errors += last.decoErrors.get();
            calls += last.decoCalls.get();
            int marks = markers(cubes, y);
            // Окна с серединой в коробке, где метка ставилась: на глубине окно бывает целиком пустым
            int expected = 0;
            for (int wx = -1; wx <= 1; wx++) {
                for (int wz = -1; wz <= 1; wz++) {
                    expected += MARKED.contains(y + ":" + wx + ":" + wz) ? 1 : 0;
                }
            }
            t.info("cubic-gen decorators y = " + y + ": " + last.stats());
            t.check(
                "decorator markers at y = " + y + ": one per marked window with its middle in the box",
                marks == expected && expected >= (y == SKY_Y ? 9 : 5),
                marks + " found, " + expected + " windows marked of 9");
            Object[][] runs = { { 1, "spiral" }, { 2, "reverse" }, { 2, "up" }, { 4, "down" } };
            for (Object[] r : runs) {
                long[] h = run(probe, seed, (Integer) r[0], seg, box, (String) r[1], mine, null);
                errors += last.decoErrors.get();
                t.check(
                    "decorated cubes identical at y = " + y + ": " + r[0] + " threads, route " + r[1],
                    Arrays.equals(h, ref),
                    differ(h, ref) + " of " + ref.length + " differ");
            }
        }
        t.check(
            "decorator exceptions caught and counted, logged once per class; writes outside the window refused",
            errors > 1 && CubeDecorators.failuresLogged.get() - logged0 == 1 && DeepMarker.outside.get() == 0,
            "errors " + errors
                + ", calls "
                + calls
                + ", logged +"
                + (CubeDecorators.failuresLogged.get() - logged0)
                + ", outside writes accepted "
                + DeepMarker.outside.get());
        // Небо вдали от декоратора пустых окон — по-прежнему даром, его диапазон — считается
        CubePipeline p = new CubePipeline(seed, probe, seg, true, null, mine);
        p.provide(0, 400, 0);
        long far = p.terrainJobs.get();
        p.provide(0, SKY_Y >> 4, 0);
        long near = p.terrainJobs.get() - far;
        p.cancel();
        t.check(
            "empty-window decorator: sky far from its range stays free, its range is computed",
            far == 0 && near > 0,
            "terrain jobs far " + far + ", near " + near);
    }

    /** Шерсть в слое y среди кубов */
    private static int markers(List<CubePipeline.Ready> cubes, int y) {
        int n = 0;
        for (CubePipeline.Ready r : cubes) {
            if (r.cy != y >> 4 || r.ebs == null) {
                continue;
            }
            for (int i = 0; i < 256; i++) {
                if (r.ebs.getBlockByExtId(i & 15, y & 15, i >> 4) == Blocks.wool) {
                    n++;
                }
            }
        }
        return n;
    }

    /** Генератор-обёртка: тот же мир, декораторы стенда выбирают только её */
    static final class Probe implements ICubicGenerator {

        private final ICubicGenerator g;

        Probe(ICubicGenerator g) {
            this.g = g;
        }

        @Override
        public void generateColumn(CubicColumnContext ctx) {
            g.generateColumn(ctx);
        }

        @Override
        public CubeHint hint(long seed, int cx, int cy, int cz) {
            return g.hint(seed, cx, cy, cz);
        }

        @Override
        public void generateCube(CubeContext ctx) {
            g.generateCube(ctx);
        }

        @Override
        public void generateCubes(CubeContext[] cubes) {
            g.generateCubes(cubes);
        }

        @Override
        public int terrainSegment() {
            return g.terrainSegment();
        }

        @Override
        public void decorate(CubeRegion region) {
            g.decorate(region);
        }
    }

    /** Метка на y = −5000 в середине окна, цвет от Random декоратора; пробует писать вне окна */
    static final class DeepMarker implements ICubicDecorator {

        static final AtomicInteger outside = new AtomicInteger();

        @Override
        public boolean appliesTo(int dimension, ICubicGenerator generator) {
            return generator instanceof Probe;
        }

        @Override
        public int minY() {
            return DEEP_Y;
        }

        @Override
        public int maxY() {
            return DEEP_Y;
        }

        @Override
        public void decorate(CubeRegion r) {
            r.setBlock(
                r.originX(),
                DEEP_Y,
                r.originZ(),
                Blocks.wool,
                r.random()
                    .nextInt(16));
            MARKED.add(DEEP_Y + ":" + r.cx() + ":" + r.cz());
            if (r.setBlock(r.originX(), r.originY() + 40, r.originZ(), Blocks.wool, 0)) {
                outside.incrementAndGet();
            }
        }
    }

    /** Метка на y = +5000 в пустом небе: окна без блоков, раньше всех по приоритету */
    static final class SkyMarker implements ICubicDecorator {

        @Override
        public boolean appliesTo(int dimension, ICubicGenerator generator) {
            return generator instanceof Probe;
        }

        @Override
        public int minY() {
            return SKY_Y;
        }

        @Override
        public int maxY() {
            return SKY_Y;
        }

        @Override
        public int priority() {
            return -1;
        }

        @Override
        public boolean emptyWindows() {
            return true;
        }

        @Override
        public void decorate(CubeRegion r) {
            r.setBlock(
                r.originX(),
                SKY_Y,
                r.originZ(),
                Blocks.wool,
                r.random()
                    .nextInt(16));
            MARKED.add(SKY_Y + ":" + r.cx() + ":" + r.cz());
        }
    }

    /** Бросает в каждом окне на −5000 раньше метки (id по алфавиту): метка всё равно ставится */
    static final class Boom implements ICubicDecorator {

        @Override
        public boolean appliesTo(int dimension, ICubicGenerator generator) {
            return generator instanceof Probe;
        }

        @Override
        public int minY() {
            return DEEP_Y;
        }

        @Override
        public int maxY() {
            return DEEP_Y;
        }

        @Override
        public void decorate(CubeRegion r) {
            throw new IllegalStateException("selftest: decorator failure");
        }
    }

    /** Отказ по измерению: в 4264 не зовётся, иначе испортил бы хеши */
    static final class Never implements ICubicDecorator {

        @Override
        public boolean appliesTo(int dimension, ICubicGenerator generator) {
            return generator instanceof Probe && dimension != DIM;
        }

        @Override
        public void decorate(CubeRegion r) {
            r.setBlock(r.originX(), r.originY(), r.originZ(), Blocks.bedrock);
        }
    }

    // ---- 2. цена ----

    /** Мс на куб рельефа, на окно и на выданный куб; кубов в секунду при 1 и 2 потоках */
    private void cost(ICubicGenerator g, long seed) {
        int rh = 8, rv = 8;
        // Прогрев JIT: все высоты отрезка
        for (int seg : new int[] { 1, 4, 8 }) {
            runCost(g, seed, 0, seg, 5000 + seg * 100, rh, rv, false);
        }
        for (int seg : new int[] { 1, 4, 8 }) {
            runCost(g, seed, 0, seg, 10000, rh, rv, true);
        }
        // Пул: задачи идут по приоритету, не по порядку колонки
        for (int seg : new int[] { 1, 4 }) {
            runCost(g, seed, 2, seg, 15000, rh, rv, true);
        }
        for (int n : new int[] { 1, 2 }) {
            runCost(g, seed, n, CubePipeline.segmentFor(g), 20000, rh, rv, true);
        }
    }

    private void runCost(ICubicGenerator g, long seed, int threads, int seg, int ox, int rh, int rv, boolean report) {
        EhConfig.terrainThreads = threads;
        CubePipeline p = new CubePipeline(seed, g, seg);
        List<int[]> box = box(ox, 0, 0, rh, rv);
        long t0 = System.nanoTime();
        for (int[] c : box) {
            p.request(c[0], c[1], c[2]);
        }
        int nonEmpty = 0;
        for (int[] c : box) {
            CubePipeline.Ready r = p.provide(c[0], c[1], c[2]);
            if (r.ebs != null && !r.ebs.isEmpty()) {
                nonEmpty++;
            }
        }
        double wallMs = (System.nanoTime() - t0) / 1e6;
        long held = p.heldBytes();
        p.cancel();
        if (!report) {
            return;
        }
        int n = box.size();
        long terrainCubes = p.terrainCubes.get(), air = p.terrainAir.get();
        double terrainMs = p.terrainNanos.get() / 1e6;
        double windowMs = p.windowNanos.get() / 1e6;
        double lightMs = (p.lightNanos.get() + p.snapNanos.get()) / 1e6;
        long lightJobs = p.lightJobs.get();
        String tag = threads == 0 ? "seg" + seg : threads + "t_seg" + seg;
        t.info(
            String.format(
                Locale.ROOT,
                "cubic-gen cost %s: %d cubes (%d non-empty) in %.0f ms wall; terrain %d cubes (%d air by hint), "
                    + "%.1f ms; windows %d run, %d skipped, %.1f ms; light %d cubes, %.1f ms; held after %.1f MB",
                tag,
                n,
                nonEmpty,
                wallMs,
                terrainCubes,
                air,
                terrainMs,
                p.windowJobs.get(),
                p.windowSkipped.get(),
                windowMs,
                lightJobs,
                lightMs,
                held / 1048576.0));
        if (threads == 0) {
            t.benchLine(
                String.format(
                    Locale.ROOT,
                    "cubic-gen %s terrain_ms_per_cube %.4f window_ms_per_window %.4f light_ms_per_cube %.4f "
                        + "total_cpu_ms_per_cube %.4f terrain_per_cube %.2f windows_per_cube %.2f "
                        + "light_per_cube %.2f",
                    tag,
                    terrainMs / Math.max(1, terrainCubes - air),
                    windowMs / Math.max(1, p.windowJobs.get()),
                    lightMs / Math.max(1, lightJobs),
                    (terrainMs + windowMs + lightMs) / n,
                    terrainCubes / (double) n,
                    (p.windowJobs.get() + p.windowSkipped.get()) / (double) n,
                    lightJobs / (double) n));
        } else {
            t.benchLine(
                String.format(
                    Locale.ROOT,
                    "cubic-gen %s cubes_per_s %.0f wall_ms_per_cube %.4f terrain_ms_per_cube %.4f light_ms_per_cube %.4f "
                        + "task_ms_per_cube %.4f",
                    tag,
                    n / (wallMs / 1000),
                    wallMs / n,
                    terrainMs / Math.max(1, terrainCubes - air),
                    lightMs / Math.max(1, lightJobs),
                    (terrainMs + windowMs + lightMs) / n));
        }
    }

    // ---- 3. мир = конвейер ----

    /** Кубы мира (запасной путь главного потока) совпадают с отдельным конвейером */
    private void worldMatchesPipeline(CubicWorld cw, ICubicGenerator g, long seed) {
        List<int[]> box = box(0, 0, 0, 1, 1);
        CubePipeline p = new CubePipeline(seed, g, CubePipeline.segmentFor(g));
        long sync0 = cw.syncGenerates;
        int differ = 0;
        for (int[] c : box) {
            Cube cube = cw.provideCube(c[0], c[1], c[2]);
            if (hashStorage(cube.storage()) != hashStorage(p.provide(c[0], c[1], c[2]).ebs)) {
                differ++;
            }
        }
        p.cancel();
        t.check("world cubes (main-thread fallback) equal a separate pipeline run", differ == 0, differ + " differ");
        t.check(
            "fallback generation counted (syncGenerates)",
            cw.syncGenerates - sync0 == box.size(),
            cw.syncGenerates - sync0);
    }

    // ---- 4. чужой populate в окне 0…255 ----

    private void windowPopulate(WorldServer w, CubicWorld cw) {
        int x0 = 40, z0 = 40;
        for (int cx = x0; cx <= x0 + 1; cx++) {
            for (int cz = z0; cz <= z0 + 1; cz++) {
                for (int cy = 0; cy < 16; cy++) {
                    cw.provideCube(cx, cy, cz);
                }
            }
        }
        long drops0 = cw.windowDrops, pop0 = cw.windowPopulates;
        int calls0 = WindowProbe.calls;
        CubicHooks.tick(cw);
        int x = (x0 << 4) + 8, z = (z0 << 4) + 8;
        boolean mid = CubicWorlds.peekBlock(w, x, 100, z) == Blocks.glass;
        boolean low = CubicWorlds.peekBlock(w, x, -5, z) == Blocks.glass,
            high = CubicWorlds.peekBlock(w, x, 300, z) == Blocks.glass;
        t.check(
            "foreign IWorldGenerator runs once in the 0..255 window: y = 100 written, -5 and 300 dropped and counted",
            cw.windowPopulates - pop0 == 1 && WindowProbe.calls - calls0 == 1
                && mid
                && !low
                && !high
                && cw.windowDrops - drops0 == 2
                && cw.peekCube(x0, 300 >> 4, z0) == null
                && cw.peekColumn(x0, z0).chunk.isTerrainPopulated,
            "populates +" + (cw.windowPopulates - pop0)
                + ", calls +"
                + (WindowProbe.calls - calls0)
                + ", y100 "
                + mid
                + ", y-5 "
                + low
                + ", y300 "
                + high
                + ", windowDrops +"
                + (cw.windowDrops - drops0));
        // C7: вне populate — правда; в populate — то же, если внутри окна, иначе «нет поверхности» (0, -1, -1)
        int realHeight = w.getHeightValue(x, z), realTop = w.getTopSolidOrLiquidBlock(x, z),
            realRain = w.getPrecipitationHeight(x, z);
        // Верх столбика по индексу и подсказке генератора: вне окна — «нет поверхности»
        int[] tops = cw.peekColumn(x0, z0)
            .skyTops();
        int top = tops == null ? 0 : tops[8 << 4 | 8];
        boolean outside = top == io.github.extendedheight.core.cubic.SurfaceIndex.NONE || top < 0 || top > 15;
        int expHeight = outside || realHeight > 255 ? 0 : realHeight;
        int expTop = outside || realTop < 0 || realTop > 255 ? -1 : realTop;
        int expRain = outside || realRain < 0 || realRain > 255 ? -1 : realRain;
        t.check(
            "foreign populate sees heights inside the 0..255 window or 'no surface' (0 / -1 / -1)",
            WindowProbe.height == expHeight && WindowProbe.topSolid == expTop && WindowProbe.precipitation == expRain,
            "populate " + WindowProbe.height
                + "/"
                + WindowProbe.topSolid
                + "/"
                + WindowProbe.precipitation
                + ", real "
                + realHeight
                + "/"
                + realTop
                + "/"
                + realRain
                + ", top cube "
                + top);
    }

    // ---- 5. полёт ----

    /** Коробка 17×17×17 вокруг точки, летящей 21,6 б/с: отставание, самый долгий тик, память конвейера */
    private void flight(CubicWorld cw) throws InterruptedException {
        cw.benchH = 8;
        cw.benchV = 8;
        try {
            segment(cw, "horizontal", 30000, 200, 0, SPEED, 0, 0, 30);
            segment(cw, "up", 60000, 0, 0, 0, SPEED, 0, 30);
            segment(cw, "down", 90000, 0, 0, 0, -SPEED, 0, 30);
            segment(cw, "down60", 120000, 0, 0, 0, -3.0, 0, 15);
            // Отрезки рельефа по 4 куба: сравнение с отрезками генератора
            cw.benchPipeline(4);
            try {
                segment(cw, "horizontal_seg4", 135000, 200, 0, SPEED, 0, 0, 30);
            } finally {
                cw.benchPipeline(
                    CubePipeline.segmentFor(
                        cw.pipeline()
                            .gen()));
            }
            // Тесный предел: чистка, сбросы графа и отдельные графы на ходу
            int markers = CubePipeline.maxMarkers;
            CubePipeline.maxMarkers = 4096;
            cw.benchBudget = 8192;
            try {
                segment(cw, "tight", 150000, 200, 0, SPEED * 0.7, 0, SPEED * 0.7, 30);
            } finally {
                CubePipeline.maxMarkers = markers;
                cw.benchBudget = 0;
            }
            // Сверка выданных кубов с отдельным расчётом
            int every = EhConfig.terrainVerifyEvery;
            EhConfig.terrainVerifyEvery = 97;
            long v0 = cw.pipeline().verified.get(), m0 = cw.pipeline().verifyMismatches.get();
            try {
                segment(cw, "verify", 180000, 200, 0, SPEED, 0, 0, 10);
            } finally {
                EhConfig.terrainVerifyEvery = every;
            }
            long verified = cw.pipeline().verified.get() - v0;
            t.check(
                "pipeline verify: delivered cubes equal a separate run",
                verified > 0 && cw.pipeline().verifyMismatches.get() == m0,
                verified + " verified, " + (cw.pipeline().verifyMismatches.get() - m0) + " mismatches");
        } finally {
            cw.benchFocus = null;
            cw.benchH = 0;
            cw.benchV = 0;
        }
    }

    void segment(CubicWorld cw, String name, double x, double y, double z, double vx, double vy, double vz, int seconds)
        throws InterruptedException {
        CubePipeline p = cw.pipeline();
        int h = cw.benchH, v = cw.benchV;
        long del0 = p.delivered.get(), terr0 = p.terrainCubes.get() - p.terrainAir.get(), win0 = p.windowJobs.get();
        long cpu0 = p.terrainNanos.get() + p.windowNanos.get() + p.lightNanos.get() + p.snapNanos.get();
        long light0 = p.lightNanos.get() + p.snapNanos.get(), lightJobs0 = p.lightJobs.get();
        long rel0 = cw.light.relights, relNs0 = cw.light.relightNanos;
        long sync0 = cw.syncGenerates, iso0 = p.isolated.get(), gen0 = cw.generated, fail0 = p.failed.get(),
            reset0 = p.resets.get();
        // Холодный старт: стоим, пока коробка не заполнится (не дольше 60 с)
        cw.benchFocus = new double[][] { { x, y, z, 0, 0, 0 } };
        long c0 = System.nanoTime();
        double coldS = -1;
        for (int tick = 0; tick < 1200; tick++) {
            long ts = System.nanoTime();
            CubicHooks.tick(cw);
            if (missing(cw, x, y, z, h, v) == 0) {
                coldS = (System.nanoTime() - c0) / 1e9;
                break;
            }
            sleepRest(ts);
        }
        long poolCpu0 = poolCpuNanos(), wall0 = System.nanoTime();
        int ticks = seconds * 20;
        double[][] path = new double[ticks + 1][];
        path[0] = new double[] { x, y, z };
        int maxMissing = 0, maxNearMissing = 0;
        long sumMissing = 0, maxTick = 0, sumTick = 0;
        double maxLag = 0;
        long maxHeld = 0;
        int maxWeight = 0;
        for (int tick = 1; tick <= ticks; tick++) {
            long ts = System.nanoTime();
            x += vx;
            y += vy;
            z += vz;
            path[tick] = new double[] { x, y, z };
            cw.benchFocus = new double[][] { { x, y, z, vx, vy, vz } };
            long a = System.nanoTime();
            CubicHooks.tick(cw);
            long dt = System.nanoTime() - a;
            maxTick = Math.max(maxTick, dt);
            sumTick += dt;
            int miss = missing(cw, x, y, z, h, v);
            maxMissing = Math.max(maxMissing, miss);
            sumMissing += miss;
            maxNearMissing = Math.max(maxNearMissing, missing(cw, x, y, z, 1, 1));
            // Отставание: где на пути последняя точка, вокруг которой ±1 куб уже готов
            int back = 0;
            while (back < tick
                && missing(cw, path[tick - back][0], path[tick - back][1], path[tick - back][2], 1, 1) > 0) {
                back++;
            }
            maxLag = Math.max(maxLag, back * Math.sqrt(vx * vx + vy * vy + vz * vz));
            if (tick % 20 == 0) {
                maxHeld = Math.max(maxHeld, p.heldBytes());
                maxWeight = Math.max(maxWeight, p.weight());
            }
            sleepRest(ts);
        }
        double wallS = (System.nanoTime() - wall0) / 1e9;
        double poolCores = (poolCpuNanos() - poolCpu0) / 1e9 / wallS;
        long delivered = p.delivered.get() - del0;
        double taskMs = (p.terrainNanos.get() + p.windowNanos.get() + p.lightNanos.get() + p.snapNanos.get() - cpu0)
            / 1e6
            / Math.max(1, delivered);
        double lightMs = (p.lightNanos.get() + p.snapNanos.get() - light0) / 1e6
            / Math.max(1, p.lightJobs.get() - lightJobs0);
        long relights = cw.light.relights - rel0;
        double relightMs = (cw.light.relightNanos - relNs0) / 1e6;
        long terrain = p.terrainCubes.get() - p.terrainAir.get() - terr0;
        int endMissing = missing(cw, x, y, z, h, v);
        int total = (2 * h + 1) * (2 * h + 1) * (2 * v + 1);
        t.info(
            String.format(
                Locale.ROOT,
                "cubic-gen flight %s: cold start %.2f s; %d ticks; missing in box (of %d): max %d, mean %.1f, end %d; "
                    + "missing near (27): max %d; lag max %.1f blocks; tick max %.1f ms, mean %.2f ms; "
                    + "pipeline held max %.1f MB, weight max %d; generated %d, terrain (non-air) per delivered %.2f, "
                    + "windows %d; pool %.2f cores; syncGenerates +%d, isolated +%d, resets +%d",
                name,
                coldS,
                ticks,
                total,
                maxMissing,
                sumMissing / (double) ticks,
                endMissing,
                maxNearMissing,
                maxLag,
                maxTick / 1e6,
                sumTick / 1e6 / ticks,
                maxHeld / 1048576.0,
                maxWeight,
                cw.generated - gen0,
                terrain / (double) Math.max(1, delivered),
                p.windowJobs.get() - win0,
                poolCores,
                cw.syncGenerates - sync0,
                p.isolated.get() - iso0,
                p.resets.get() - reset0));
        t.benchLine(
            String.format(
                Locale.ROOT,
                "cubic-gen flight_%s cold_s %.2f missing_max %d missing_mean %.1f near_missing_max %d lag_blocks_max %.1f "
                    + "tick_ms_max %.1f tick_ms_mean %.2f held_mb_max %.1f pool_cores %.2f task_ms_per_cube %.4f "
                    + "terrain_per_cube %.2f light_ms_per_cube %.4f world_relights %d world_relight_ms %.1f",
                name,
                coldS,
                maxMissing,
                sumMissing / (double) ticks,
                maxNearMissing,
                maxLag,
                maxTick / 1e6,
                sumTick / 1e6 / ticks,
                maxHeld / 1048576.0,
                poolCores,
                taskMs,
                terrain / (double) Math.max(1, delivered),
                lightMs,
                relights,
                relightMs));
        t.check("flight " + name + ": cold start fills the box", coldS >= 0, coldS);
        t.check("flight " + name + ": no failed pipeline tasks", p.failed.get() == fail0, p.failed.get() - fail0);
        t.check(
            "flight " + name + ": no main-thread fallback generation while flying",
            cw.syncGenerates - sync0 == 0,
            cw.syncGenerates - sync0);
        t.info("cubic-gen flight " + name + " world: " + cw.stats());
        long used = usedHeap();
        t.benchLine(String.format(Locale.ROOT, "cubic-gen flight_%s heap_used_mb %.0f", name, used / 1048576.0));
    }

    /** Незагруженных кубов в коробке (h, v) вокруг точки */
    private static int missing(CubicWorld cw, double x, double y, double z, int h, int v) {
        int pcx = (int) Math.floor(x) >> 4, pcy = (int) Math.floor(y) >> 4, pcz = (int) Math.floor(z) >> 4;
        int n = 0;
        for (int dx = -h; dx <= h; dx++) {
            for (int dz = -h; dz <= h; dz++) {
                CubicColumn col = cw.peekColumn(pcx + dx, pcz + dz);
                for (int dy = -v; dy <= v; dy++) {
                    if (col == null || col.get(pcy + dy) == null) {
                        n++;
                    }
                }
            }
        }
        return n;
    }

    private static void sleepRest(long tickStart) throws InterruptedException {
        long rest = 50_000_000L - (System.nanoTime() - tickStart);
        if (rest > 0) {
            Thread.sleep(rest / 1_000_000L, (int) (rest % 1_000_000L));
        }
    }

    /** Процессорное время потоков пула генерации */
    private static long poolCpuNanos() {
        ThreadMXBean mx = ManagementFactory.getThreadMXBean();
        long n = 0;
        for (Thread th : Thread.getAllStackTraces()
            .keySet()) {
            if (th instanceof TerrainPool.TerrainThread) {
                long c = mx.getThreadCpuTime(th.getId());
                if (c > 0) {
                    n += c;
                }
            }
        }
        return n;
    }

    private static long usedHeap() throws InterruptedException {
        Runtime rt = Runtime.getRuntime();
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 6; i++) {
            System.gc();
            Thread.sleep(50);
            best = Math.min(best, rt.totalMemory() - rt.freeMemory());
        }
        return best;
    }

}
