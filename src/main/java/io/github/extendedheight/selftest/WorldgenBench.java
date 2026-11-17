package io.github.extendedheight.selftest;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import net.minecraft.network.Packet;
import net.minecraft.network.PacketBuffer;
import net.minecraft.network.play.server.S26PacketMapChunkBulk;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraft.world.storage.ThreadedFileIOBase;
import net.minecraftforge.common.DimensionManager;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.api.gen.IParallelDecorator;
import io.github.extendedheight.api.gen.IParallelTerrain;
import io.github.extendedheight.core.EhConfig;
import io.github.extendedheight.core.GenProfiler;
import io.github.extendedheight.core.GenProfiler.Stage;
import io.github.extendedheight.core.MixinPlugin;
import io.github.extendedheight.core.gen.DecoratePipeline;
import io.github.extendedheight.core.gen.GenBudget;
import io.github.extendedheight.core.gen.TerrainPool;
import io.netty.buffer.Unpooled;

/** Стенд генерации (фазы worldgen, worldgen-baseline): раунды генерации, света, пакетов, сохранения и загрузки */
final class WorldgenBench {

    static final int VANILLA_DIM = 4260;
    static final int VANILLA_EXT_DIM = 4261;
    static final int DENSE_DIM = 4262;
    /** Мир «корни» (bench2048): только по запросу в dims, диапазон — свойства rootsMinY/rootsMaxY */
    static final int ROOTS_DIM = 4263;
    static final HeightRange VANILLA_EXT_RANGE = HeightRange.of(-256, 511);
    static final HeightRange DENSE_RANGE = HeightRange.of(-256, 319);

    private final SelfTest test;
    private final MinecraftServer server;
    private final int size;
    private final int rounds;

    WorldgenBench(SelfTest test, MinecraftServer server) {
        this.test = test;
        this.server = server;
        this.size = Integer.parseInt(SelfTest.property("size", "16"));
        this.rounds = Integer.parseInt(SelfTest.property("rounds", "3"));
        this.prefetch = Boolean.parseBoolean(SelfTest.property("prefetch", "false"));
        // G5: потоки рельефа и проверка из свойств стенда; кэш вмещает растр раунда
        EhConfig.terrainThreads = Integer.parseInt(SelfTest.property("terrainThreads", "" + EhConfig.terrainThreads));
        EhConfig.terrainVerifyEvery = Integer
            .parseInt(SelfTest.property("terrainVerifyEvery", "" + EhConfig.terrainVerifyEvery));
        EhConfig.terrainCacheColumns = Math.max(EhConfig.terrainCacheColumns, (size + 1) * (size + 1) + 64);
        // G6: квадрат раунда с запасом по 5 колонок на окна украшения и свет
        EhConfig.pipelineColumns = Math.max(EhConfig.pipelineColumns, 2 * (size + 12) * (size + 12) + 64);
        // Проверка чистки конвейера: малый предел из свойств
        String pc = SelfTest.property("pipelineColumns", "");
        if (!pc.isEmpty()) {
            EhConfig.pipelineColumns = Integer.parseInt(pc);
        }
        // Стенд задаёт предел сам, без урезания по куче
        GenBudget.uncapped = true;
        this.spiral = "spiral".equals(SelfTest.property("order", "raster"));
    }

    /** G5: перед растром вся его область ставится в пул потоков рельефа */
    private final boolean prefetch;
    /** Порядок генерации квадрата: растр или спираль от центра (проверка независимости от маршрута) */
    private final boolean spiral;

    /** Измерения стенда; в baseline миксины выключены — только ванильный диапазон */
    static void preInit(boolean baseline) {
        BenchWorldProviders.mapFeatures = Boolean.parseBoolean(SelfTest.property("mapFeatures", "false"));
        register(VANILLA_DIM, BenchWorldProviders.Vanilla.class);
        if (baseline) {
            return;
        }
        register(VANILLA_EXT_DIM, BenchWorldProviders.Vanilla.class);
        register(DENSE_DIM, BenchWorldProviders.Dense.class);
        ExtendedHeight.register(VANILLA_EXT_DIM, VANILLA_EXT_RANGE.minY, VANILLA_EXT_RANGE.maxY);
        ExtendedHeight.register(DENSE_DIM, DENSE_RANGE.minY, DENSE_RANGE.maxY);
        register(ROOTS_DIM, io.github.extendedheight.selftest.bench2048.RootsWorldProvider.class);
        ExtendedHeight.register(
            ROOTS_DIM,
            Integer.parseInt(SelfTest.property("rootsMinY", "-1024")),
            Integer.parseInt(SelfTest.property("rootsMaxY", "1023")));
    }

    private static void register(int dim, Class<? extends net.minecraft.world.WorldProvider> provider) {
        DimensionManager.registerProviderType(dim, provider, false);
        DimensionManager.registerDimension(dim, dim);
    }

    void run(boolean baseline) throws Exception {
        String dims = SelfTest
            .property("dims", baseline ? "" + VANILLA_DIM : VANILLA_DIM + "," + VANILLA_EXT_DIM + "," + DENSE_DIM);
        test.info(
            "worldgen: size " + size
                + ", rounds "
                + rounds
                + " (+1 warm-up), mapFeatures "
                + BenchWorldProviders.mapFeatures
                + ", profiler "
                + (MixinPlugin.profileWorldgen() ? "ON" : "off")
                + ", seed "
                + server.worldServerForDimension(0)
                    .getSeed());
        if (!baseline) {
            // G4: писатель секций и чистый свет против старого пути праймера (чанки в мир не вставляются)
            PrimerTests.sectionWriter(test, server.worldServerForDimension(DENSE_DIM));
        }
        for (String d : dims.split(",")) {
            benchDimension(Integer.parseInt(d.trim()));
        }
    }

    // ---- одно измерение ----

    private void benchDimension(int dim) throws Exception {
        WorldServer world = server.worldServerForDimension(dim);
        ChunkProviderServer cps = world.theChunkProviderServer;
        // Без миксинов (baseline) диапазон мира недоступен — он ванильный
        HeightRange range = MixinPlugin.mixinsDisabled() ? HeightRange.VANILLA : ExtendedHeight.getRange(world);
        test.info(
            "worldgen dim " + dim
                + ": "
                + cps.currentChunkProvider.makeString()
                + ", range "
                + range
                + ", "
                + world.getChunkFromChunkCoords(-1000, -1000)
                    .getBlockStorageArray().length
                + " sections");
        // Чанк-якорь: без него выгрузка последнего чанка выгружает измерение
        Chunk keeper = world.getChunkFromChunkCoords(-1000, -1000);
        List<Map<String, Double>> measured = new ArrayList<>();
        try (PrintWriter hashes = new PrintWriter(
            new File(SelfTest.property("hashDir", "."), "worldgen-hashes-" + dim + ".txt"),
            "UTF-8")) {
            for (int round = 0; round <= rounds; round++) {
                Map<String, Double> m = round(world, cps, range, round, hashes, keeper);
                if (round > 0) {
                    measured.add(m);
                }
                StringBuilder sb = new StringBuilder(
                    "worldgen dim " + dim + " round " + round + (round == 0 ? " (warm-up)" : "") + ":");
                for (Map.Entry<String, Double> e : m.entrySet()) {
                    sb.append(String.format(Locale.ROOT, " %s=%.4g", e.getKey(), e.getValue()));
                }
                test.info(sb.toString());
            }
        }
        if (cps.currentChunkProvider instanceof IParallelTerrain) {
            test.info("worldgen dim " + dim + " terrain pool: prefetch " + prefetch + ", " + TerrainPool.stats());
            test.check(
                "terrain pool dim " + dim + ": no worker failures, columns from the pool equal sequential ones",
                TerrainPool.failed() == 0 && TerrainPool.verifyMismatches() == 0,
                TerrainPool.stats());
        }
        if (cps.currentChunkProvider instanceof IParallelDecorator) {
            test.info(
                "worldgen dim " + dim
                    + " decoration pipeline: order "
                    + (spiral ? "spiral" : "raster")
                    + ", "
                    + DecoratePipeline.stats());
            test.check(
                "decoration pipeline dim " + dim + ": no failures, columns equal a separate sequential run",
                DecoratePipeline.failed() == 0 && DecoratePipeline.verifyMismatches() == 0,
                DecoratePipeline.stats());
        }
        // Итог: минимум и медиана замеренных раундов
        for (String key : measured.get(0)
            .keySet()) {
            double[] v = new double[measured.size()];
            for (int i = 0; i < v.length; i++) {
                Double x = measured.get(i)
                    .get(key);
                v[i] = x == null ? 0 : x;
            }
            Arrays.sort(v);
            test.benchLine(
                String.format(
                    Locale.ROOT,
                    "wg %d %s min=%.4g median=%.4g n=%d",
                    dim,
                    key,
                    v[0],
                    v[v.length / 2],
                    v.length));
        }
    }

    /** Колонки квадрата (n+1)x(n+1): растр или спираль от центра наружу */
    private List<int[]> order(int ox, int oz, int n) {
        List<int[]> out = new ArrayList<>();
        if (!spiral) {
            for (int x = ox; x <= ox + n; x++) {
                for (int z = oz; z <= oz + n; z++) {
                    out.add(new int[] { x, z });
                }
            }
            return out;
        }
        int cx = ox + n / 2, cz = oz + n / 2;
        int x = cx, z = cz, dx = 1, dz = 0, len = 1;
        while (out.size() < (n + 1) * (n + 1)) {
            for (int rep = 0; rep < 2; rep++) {
                for (int i = 0; i < len; i++) {
                    if (x >= ox && x <= ox + n && z >= oz && z <= oz + n) {
                        out.add(new int[] { x, z });
                    }
                    x += dx;
                    z += dz;
                }
                int t = dx;
                dx = -dz;
                dz = t;
            }
            len++;
        }
        return out;
    }

    private Map<String, Double> round(WorldServer world, ChunkProviderServer cps, HeightRange range, int round,
        PrintWriter hashes, Chunk keeper) throws Exception {
        Map<String, Double> m = new LinkedHashMap<>();
        int n = size;
        int ox = 100 + 40 * round, oz = 100 + 40 * round;
        int generated = (n + 1) * (n + 1);
        int inner = (n - 1) * (n - 1);
        System.gc();
        GenProfiler.reset();
        int loadedBefore = cps.loadedChunks.size();

        // 0. G5: только рельеф в пуле (без главного потока), другой квадрат того же размера
        if (prefetch && cps.currentChunkProvider instanceof IParallelTerrain) {
            long nanos = TerrainPool
                .measureBatch(world, (IParallelTerrain) cps.currentChunkProvider, ox + 5000, oz, n + 1);
            m.put("pool_only_ms", ms(nanos) / generated);
        }

        // 1. Генерация растром
        long t0 = System.nanoTime();
        if (prefetch && cps.currentChunkProvider instanceof IParallelTerrain) {
            IParallelTerrain terrain = (IParallelTerrain) cps.currentChunkProvider;
            for (int x = ox; x <= ox + n; x++) {
                for (int z = oz; z <= oz + n; z++) {
                    TerrainPool.prefetch(world, terrain, x, z);
                }
            }
        }
        for (int[] p : order(ox, oz, n)) {
            cps.loadChunk(p[0], p[1]);
        }
        long t1 = System.nanoTime();
        m.put("gen_ms", ms(t1 - t0) / generated);
        m.put("extra_chunks", (double) (cps.loadedChunks.size() - loadedBefore - generated));

        // 2. Тик света, пока меняется isLightPopulated
        List<Chunk> square = new ArrayList<>();
        for (int x = ox; x <= ox + n; x++) {
            for (int z = oz; z <= oz + n; z++) {
                square.add(cps.provideChunk(x, z));
            }
        }
        int passes = 0;
        boolean changed = true;
        while (changed && passes < 20) {
            changed = false;
            passes++;
            for (Chunk c : square) {
                boolean before = c.isLightPopulated;
                c.func_150804_b(false);
                changed |= c.isLightPopulated != before;
            }
        }
        long t2 = System.nanoTime();
        int lit = 0;
        for (Chunk c : square) {
            if (c.isLightPopulated) {
                lit++;
            }
        }
        m.put("light_ms", ms(t2 - t1) / generated);
        m.put("light_passes", (double) passes);
        m.put("light_unlit", (double) (square.size() - lit));
        long[][] genStages = GenProfiler.snapshot();
        // Откуда пошаговый свет и setBlock: время с вложенными по родительскому этапу
        Map<String, Double> byParent = new LinkedHashMap<>();
        if (MixinPlugin.profileWorldgen()) {
            for (Stage child : new Stage[] { Stage.LIGHT_BFS, Stage.SET_BLOCK }) {
                for (Stage parent : Stage.values()) {
                    double v = ms(GenProfiler.inclusiveNanos(child, parent)) / generated;
                    if (v > 0.001) {
                        byParent.put("in_" + child.name() + "_under_" + parent.name() + "_ms", v);
                    }
                }
            }
        }

        // 3. Пакеты внутренних чанков: сборка и запись, затем разбор
        List<Chunk> innerChunks = new ArrayList<>();
        for (int x = ox + 1; x < ox + n; x++) {
            for (int z = oz + 1; z < oz + n; z++) {
                innerChunks.add(cps.provideChunk(x, z));
            }
        }
        packets(innerChunks, range, m);

        // Свет по правилу computeLightValue: нарушения на миллион клеток внутренних освещённых чанков
        if (Boolean.parseBoolean(SelfTest.property("lightCheck", "false"))) {
            // Центральные 3x3 чанка раунда: полная проверка всех клеток дорогая
            List<Chunk> center = new ArrayList<>();
            int mid = n / 2;
            for (int x = ox + mid - 1; x <= ox + mid + 1; x++) {
                for (int z = oz + mid - 1; z <= oz + mid + 1; z++) {
                    center.add(cps.provideChunk(x, z));
                }
            }
            long[] v = LightCheck.run(world, range, center);
            double per = 1e6 / Math.max(1, v[4]);
            m.put("lightcheck_sky_under_ppm", v[0] * per);
            m.put("lightcheck_sky_over_ppm", v[1] * per);
            m.put("lightcheck_block_under_ppm", v[2] * per);
            m.put("lightcheck_block_over_ppm", v[3] * per);
        }

        // 4. Хеши внутренних чанков
        for (Chunk c : innerChunks) {
            long[] h = ChunkHash.of(c);
            hashes.printf(
                Locale.ROOT,
                "%d %d %d %016x %016x light=%016x height=%016x flags=%016x tiles=%016x entities=%016x%n",
                round,
                c.xPosition,
                c.zPosition,
                h[0],
                h[1],
                h[2],
                h[3],
                h[4],
                h[5],
                h[6]);
        }
        hashes.flush();
        // Отладка расхождений: состав блоков и тайлы чанков из свойства dumpChunks (cx:cz,cx:cz), раунд 1
        String dumpSpec = SelfTest.property("dumpChunks", "");
        if (!dumpSpec.isEmpty() && round == 1) {
            try (PrintWriter out = new PrintWriter(
                new java.io.FileWriter("worldgen-dump-" + world.provider.dimensionId + ".txt", true))) {
                for (String spec : dumpSpec.split(",")) {
                    String[] xz = spec.trim()
                        .split(":");
                    Chunk c = cps.provideChunk(ox + Integer.parseInt(xz[0]), oz + Integer.parseInt(xz[1]));
                    java.util.TreeMap<String, Integer> blocks = new java.util.TreeMap<>();
                    for (net.minecraft.world.chunk.storage.ExtendedBlockStorage ebs : c.getBlockStorageArray()) {
                        if (ebs == null) {
                            continue;
                        }
                        for (int i = 0; i < 4096; i++) {
                            net.minecraft.block.Block b = ebs.getBlockByExtId(i & 15, i >> 8, (i >> 4) & 15);
                            String key = net.minecraft.block.Block.blockRegistry.getNameForObject(b) + ":"
                                + ebs.getExtBlockMetadata(i & 15, i >> 8, (i >> 4) & 15);
                            blocks.merge(key, 1, Integer::sum);
                        }
                    }
                    out.println("chunk " + c.xPosition + " " + c.zPosition + " blocks " + blocks);
                    for (Object te : c.chunkTileEntityMap.values()) {
                        net.minecraft.nbt.NBTTagCompound tag = new net.minecraft.nbt.NBTTagCompound();
                        ((net.minecraft.tileentity.TileEntity) te).writeToNBT(tag);
                        out.println("chunk " + c.xPosition + " " + c.zPosition + " tile " + ChunkHash.canonical(tag));
                    }
                }
            }
        }
        // Отладка расхождений: сущности внутренних чанков текстом
        if (Boolean.parseBoolean(SelfTest.property("entityDump", "false"))) {
            try (PrintWriter dump = new PrintWriter(
                new java.io.FileWriter("worldgen-entities-" + world.provider.dimensionId + ".txt", true))) {
                for (Chunk c : innerChunks) {
                    for (List<?> list : c.entityLists) {
                        for (Object o : list) {
                            net.minecraft.entity.Entity e = (net.minecraft.entity.Entity) o;
                            net.minecraft.nbt.NBTTagCompound tag = new net.minecraft.nbt.NBTTagCompound();
                            e.writeToNBT(tag);
                            dump.println(
                                round + " "
                                    + c.xPosition
                                    + " "
                                    + c.zPosition
                                    + " "
                                    + e.getClass()
                                        .getSimpleName()
                                    + " "
                                    + ChunkHash.canonical(tag));
                        }
                    }
                }
            }
        }

        // 5. Сохранение: главный поток и вместе с потоком IO
        File regionDir = new File(world.getChunkSaveLocation(), "region");
        long mcaBefore = dirSize(regionDir);
        int toSave = 0;
        for (Chunk c : cps.loadedChunks) {
            if (c.needsSaving(true)) {
                toSave++;
            }
        }
        long t3 = System.nanoTime();
        cps.saveChunks(true, null);
        long t4 = System.nanoTime();
        ThreadedFileIOBase.threadedIOInstance.waitForFinish();
        long t5 = System.nanoTime();
        m.put("save_main_ms", ms(t4 - t3) / Math.max(1, toSave));
        m.put("save_total_ms", ms(t5 - t3) / Math.max(1, toSave));
        m.put("save_bytes", (double) (dirSize(regionDir) - mcaBefore) / Math.max(1, toSave));
        m.put("saved_chunks", (double) toSave);
        // Тики в стенде не исполняются: getPendingBlockUpdates при сохранении перебирает их все
        m.put("pending_ticks", (double) pendingTicks(world));

        // 6. Загрузка внутренних чанков с диска (без вставки в мир)
        long t6 = System.nanoTime();
        int loaded = 0;
        for (Chunk c : innerChunks) {
            if (cps.currentChunkLoader.loadChunk(world, c.xPosition, c.zPosition) != null) {
                loaded++;
            }
        }
        long t7 = System.nanoTime();
        m.put("load_ms", ms(t7 - t6) / Math.max(1, loaded));
        if (loaded != innerChunks.size()) {
            test.check(
                "worldgen dim " + world.provider.dimensionId + ": all inner chunks load back",
                false,
                loaded + "/" + innerChunks.size());
        }

        // Этапы профайлера (если включён): генерация и свет — на сгенерированный чанк, IO — на сохранённый или
        // загруженный
        if (MixinPlugin.profileWorldgen()) {
            long[][] all = GenProfiler.snapshot();
            for (Stage s : Stage.values()) {
                long[] v = genStages[s.ordinal()];
                if (v[1] > 0) {
                    m.put("st_" + s.name() + "_ms", ms(v[0]) / generated);
                    m.put("st_" + s.name() + "_calls", (double) v[1] / generated);
                }
            }
            m.putAll(byParent);
            for (Stage s : new Stage[] { Stage.SAVE_NBT, Stage.SAVE_IO, Stage.DISK_LOAD, Stage.NBT_READ }) {
                long nanos = all[s.ordinal()][0] - genStages[s.ordinal()][0];
                int per = s == Stage.SAVE_NBT || s == Stage.SAVE_IO ? toSave : loaded;
                m.put("io_" + s.name() + "_ms", ms(nanos) / Math.max(1, per));
            }
        }

        // 7. Выгрузка квадрата, кроме якоря
        for (Chunk c : new ArrayList<>(cps.loadedChunks)) {
            if (c != keeper) {
                cps.unloadChunksIfNotNearSpawn(c.xPosition, c.zPosition);
            }
        }
        for (int i = 0; i < 1000 && cps.loadedChunks.size() > 1; i++) {
            cps.unloadQueuedChunks();
        }
        ThreadedFileIOBase.threadedIOInstance.waitForFinish();
        if (cps.loadedChunks.size() > 1) {
            test.info(
                "worldgen dim " + world.provider.dimensionId
                    + ": "
                    + cps.loadedChunks.size()
                    + " chunks left loaded after unload");
        }
        return m;
    }

    /** Пачки как в EntityPlayerMP: ванильный диапазон — S26 по 5, расширенный — SPacketExt по maxChunksPerBulk */
    private static void packets(List<Chunk> chunks, HeightRange range, Map<String, Double> m) throws IOException {
        List<Chunk> ready = new ArrayList<>();
        for (Chunk c : chunks) {
            if (c.func_150802_k()) {
                ready.add(c);
            }
        }
        boolean vanilla = range.isVanilla();
        int batch = vanilla ? S26PacketMapChunkBulk.func_149258_c()
            : io.github.extendedheight.net.ChunkCodec.maxChunksPerBulk(range.sectionCount());
        long writeNanos = 0, readNanos = 0, bytes = 0;
        for (int i = 0; i < ready.size(); i += batch) {
            List<Chunk> part = ready.subList(i, Math.min(ready.size(), i + batch));
            long a = System.nanoTime();
            Packet packet = vanilla ? new S26PacketMapChunkBulk(part)
                : new io.github.extendedheight.net.SPacketExtMapChunkBulk(part);
            PacketBuffer buf = new PacketBuffer(Unpooled.buffer());
            packet.writePacketData(buf);
            long b = System.nanoTime();
            bytes += buf.readableBytes();
            Packet back = vanilla ? new S26PacketMapChunkBulk()
                : new io.github.extendedheight.net.SPacketExtMapChunkBulk();
            back.readPacketData(buf);
            long c = System.nanoTime();
            writeNanos += b - a;
            readNanos += c - b;
        }
        int k = Math.max(1, ready.size());
        m.put("packet_ready", (double) ready.size() / Math.max(1, chunks.size()));
        m.put("packet_write_ms", ms(writeNanos) / k);
        m.put("packet_read_ms", ms(readNanos) / k);
        m.put("packet_bytes", (double) bytes / k);
    }

    /** Размер очереди запланированных тиков мира (поле TreeSet в WorldServer) */
    private static int pendingTicks(WorldServer world) {
        for (java.lang.reflect.Field f : WorldServer.class.getDeclaredFields()) {
            if (java.util.TreeSet.class.isAssignableFrom(f.getType())) {
                try {
                    f.setAccessible(true);
                    return ((java.util.TreeSet<?>) f.get(world)).size();
                } catch (ReflectiveOperationException e) {
                    return -1;
                }
            }
        }
        return -1;
    }

    private static double ms(long nanos) {
        return nanos / 1e6;
    }

    private static long dirSize(File dir) {
        long total = 0;
        File[] files = dir.listFiles();
        for (File f : files == null ? new File[0] : files) {
            total += f.length();
        }
        return total;
    }
}
