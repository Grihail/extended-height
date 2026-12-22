package io.github.extendedheight.core.cubic;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.MathHelper;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.NextTickListEntry;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityEvent;
import net.minecraftforge.event.world.ChunkDataEvent;

import io.github.extendedheight.ExtendedHeightMod;
import io.github.extendedheight.api.gen.CubeEvent;
import io.github.extendedheight.api.gen.CubicColumnContext;
import io.github.extendedheight.api.gen.ICubicGenerator;
import io.github.extendedheight.core.EhConfig;
import io.github.extendedheight.core.ICubicChunk;
import io.github.extendedheight.core.RangeResolver;
import io.github.extendedheight.core.SectionBlocks;
import io.github.extendedheight.core.cubic.gen.CubeDecorators;
import io.github.extendedheight.core.cubic.gen.CubePipeline;
import io.github.extendedheight.core.cubic.io.CubicStorage;
import io.github.extendedheight.core.gen.GenBudget;
import io.github.extendedheight.core.gen.TerrainPool;
import io.github.extendedheight.core.gen.ViewOrder;
import io.github.extendedheight.mixins.early.cubic.WorldServerTicksAccessor;

/** Состояние кубического измерения на сервере: загрузка, генерация (конвейер C3), сохранение и выгрузка кубов */
public final class CubicWorld {

    /** Вертикальная дальность точек стенда в кубах (не больше горизонтальной); игроки — ключ cubic (C5) */
    public static volatile int verticalViewDistance = 8;
    /** Бюджет загрузки вокруг игроков за тик */
    private static final long LOAD_BUDGET_NANOS = 10_000_000L;
    /** Бюджет выгрузки за тик */
    private static final long UNLOAD_BUDGET_NANOS = 10_000_000L;
    /** Генерация заранее: раз в столько тиков, не больше заказов и времени за проход */
    private static final int PREGEN_EVERY = 2, PREGEN_PER_PASS = 256;
    private static final long PREGEN_BUDGET_NANOS = 2_000_000L;
    /** Упреждение по скорости, тиков (3 с) */
    private static final int PREDICT_TICKS = 60;
    /** Генерация заранее ждёт, пока в очереди пула больше стольких задач на поток */
    private static final int QUEUE_PER_THREAD = 64;
    /** Чужой populate окна: бюджет за тик */
    private static final long POPULATE_BUDGET_NANOS = 5_000_000L;
    /** Предел конвейера в кубах не меньше: рабочий набор коробки 17³ с запасом */
    private static final int MIN_PIPELINE_CUBES = 16384;
    private static final int MAX_OPEN_FILES = 256;
    private static final int LOG_FIRST = 10;
    private static final int LOG_EVERY = 1000;

    public final WorldServer world;
    public final int yLimitLog2;
    public final int minCubeY;
    public final int maxCubeYExcl;
    public final boolean hasSky;
    public final File dimensionDir;
    final Thread mainThread;
    private volatile CubicStorage storage;
    /** C4: свет кубов */
    public final CubicLight light = new CubicLight(this);
    /** C5: отправка кубов игрокам */
    public final PlayerCubeMap players = new PlayerCubeMap(this);
    /** C6: случайные тики, погода, ожидание тиков у края */
    public final CubicTicks updates = new CubicTicks(this);
    /** C6: спавн мобов по кубам */
    public final CubicSpawner spawner = new CubicSpawner(this);
    /** C6: тикеты загрузчиков */
    public final CubicTickets tickets = new CubicTickets(this);
    /** C6: запланированные тики по кубам */
    final TickIndex tickIndex = new TickIndex();
    /** Вставки индекса тиков встали (чужой мод мог занять TreeSet.add) */
    final boolean tickIndexOn = io.github.extendedheight.core.MixinPlugin.tickIndexWired();
    /** C5: вставок кубов в мир с запуска (игроку есть что слать) */
    long insertions;
    private ICubicGenerator generator;
    private boolean generatorResolved;
    private CubePipeline pipeline;
    /** Скорость игроков по тикам: id → (x, y, z прошлого тика, vx, vy, vz) */
    private final Map<Integer, double[]> motion = new HashMap<>();
    /** Колонки, которые могли стать готовыми к чужому populate */
    private final Set<Long> populateCandidates = new LinkedHashSet<>();
    /** Колонки, готовые к чужому populate: по оценке расстояния и взгляда */
    private final List<CubicColumn> populateReady = new ArrayList<>();
    /** Идёт чужой populate окна: ограда 0…255 */
    private boolean populating;
    /** Стенд: точки вместо игроков (x, y, z, vx, vy, vz в блоках за тик) и дальности; null / 0 — игроки и конфиг */
    public volatile double[][] benchFocus;
    public int benchH, benchV;
    /** Стенд: предел конвейера в кубах; 0 — по куче */
    public int benchBudget;
    private int ticks;
    /** Смещения коробки вокруг игрока по возрастанию расстояния; ключ — (H, V) */
    private final Map<Long, int[]> offsetCache = new HashMap<>();

    // ---- счётчики (главный поток, кроме offThreadReads) ----
    public long syncLoads;
    public long readUngenerated;
    public long writeDrops;
    public long noLoadMisses;
    public final AtomicLong offThreadReads = new AtomicLong();
    public long generated;
    public long loadedFromDisk;
    public long unloaded;
    public long cubesSaved;
    public long entityGenerates;
    /** C6: сущность в несгенерированном кубе ждёт его без генерации */
    public long entityDefers;
    /** C6: спавн сущности в незагруженный куб отклонён */
    public long spawnRefused;
    /** C7: игроков возвращено под предел Y, сущностей удалено за ним */
    public long limitClamps, limitRemovals;
    /** C6: кубы, сгенерированные для точки появления игрока */
    public long spawnPointGenerates;
    /** Кубы, которые главный поток ждал от конвейера (запасной путь) */
    public long syncGenerates;
    public long syncGenNanos;
    public long requested;
    public long pregenRequests;
    public long windowPopulates;
    public long windowDrops;
    /** Пойманные исключения чужих генераторов в populate окна */
    public long populateErrors;
    /** Генераторы, чья ошибка populate уже записана в лог */
    private final Set<String> populateErrorsLogged = new HashSet<>();
    /** Время своего тика кубов: сумма и самый долгий */
    public long tickNanos, maxTickNanos;
    public long genNanos;
    /** Только вызов генератора и пересчёт счётчиков хранилища */
    public long terrainNanos;
    public long loadNanos;
    public long snapshotNanos;

    public CubicWorld(World world, int yLimitLog2) {
        this.world = (WorldServer) world;
        this.yLimitLog2 = yLimitLog2;
        this.minCubeY = CubicLimits.minCubeY(yLimitLog2);
        this.maxCubeYExcl = CubicLimits.maxCubeYExcl(yLimitLog2);
        this.hasSky = !world.provider.hasNoSky;
        this.mainThread = Thread.currentThread();
        this.dimensionDir = RangeResolver.dimensionDirectory(world);
        if (dimensionDir == null) {
            throw new IllegalStateException(
                "Dimension " + world.provider.dimensionId + " is cubic, but its save folder is unknown");
        }
        this.storage = new CubicStorage(dimensionDir, yLimitLog2, MAX_OPEN_FILES, true);
        try {
            storage.initInfo(
                world.provider.getClass()
                    .getName());
        } catch (IOException e) {
            throw new IllegalStateException("Cannot write cubic.dat of dimension " + world.provider.dimensionId, e);
        }
        ExtendedHeightMod.LOG.info(
            "Dimension {}: cubic world, Y limit ±2^{} blocks, data in {}",
            world.provider.dimensionId,
            yLimitLog2,
            storage.root);
    }

    public CubicStorage storage() {
        return storage;
    }

    /** Стенд: закрыть файлы и открыть заново (как после перезапуска) */
    public void reopenStorage() throws IOException {
        storage.close();
        storage = new CubicStorage(dimensionDir, yLimitLog2, MAX_OPEN_FILES, true);
    }

    public void close() {
        if (pipeline != null) {
            pipeline.cancel();
        }
        try {
            storage.close();
        } catch (IOException e) {
            ExtendedHeightMod.LOG.error("Cubic storage: cannot close {}", storage.root, e);
        }
    }

    /** Генератор измерения: IChunkProvider, реализующий ICubicGenerator; иначе все кубы пустые */
    ICubicGenerator generator() {
        if (!generatorResolved) {
            generatorResolved = true;
            ChunkProviderServer cps = world.theChunkProviderServer;
            Object g = cps == null ? null : cps.currentChunkProvider;
            if (g instanceof ICubicGenerator) {
                generator = (ICubicGenerator) g;
            } else {
                ExtendedHeightMod.LOG.error(
                    "Dimension {} is cubic, but its generator {} does not implement ICubicGenerator; cubes are empty",
                    world.provider.dimensionId,
                    g == null ? "null"
                        : g.getClass()
                            .getName());
            }
        }
        return generator;
    }

    public boolean isValidCubeY(int cy) {
        return cy >= minCubeY && cy < maxCubeYExcl;
    }

    // ---- колонки ----

    /** Загруженная колонка или null; без загрузки */
    public CubicColumn peekColumn(int cx, int cz) {
        ChunkProviderServer cps = world.theChunkProviderServer;
        if (cps == null) {
            return null;
        }
        Object chunk = cps.loadedChunkHashMap.getValueByKey(ChunkCoordIntPair.chunkXZ2Int(cx, cz));
        return chunk == null ? null : (CubicColumn) ((ICubicChunk) chunk).eh$cubic();
    }

    /** Колонка с загрузкой (ванильный путь провайдера чанков) */
    public CubicColumn column(int cx, int cz) {
        Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
        return (CubicColumn) ((ICubicChunk) chunk).eh$cubic();
    }

    /** Новая колонка из конструктора Chunk: окно и флаги света */
    CubicColumn attach(Chunk chunk) {
        CubicColumn col = new CubicColumn(this, chunk);
        // Ванильный свет колонки в кубическом мире не зовётся (C4)
        chunk.isLightPopulated = true;
        return col;
    }

    /** Колонка с нуля: биомы от генератора */
    Chunk generateColumn(int cx, int cz) {
        Chunk chunk = new Chunk(world, cx, cz);
        ICubicGenerator g = generator();
        if (g != null) {
            short[] biomes = SectionBlocks.biomes(chunk);
            g.generateColumn(new CubicColumnContext(world.getSeed(), cx, cz, biomes));
            SectionBlocks.setBiomes(chunk, biomes);
        }
        chunk.isModified = true;
        light.columnReady((CubicColumn) ((ICubicChunk) chunk).eh$cubic());
        return chunk;
    }

    /** Колонка с диска или null (нет записи или запись битая) */
    Chunk loadColumn(int cx, int cz) {
        CubicStorage.ReadResult r = storage.readColumn(cx, cz);
        if (r.status != CubicStorage.Status.DATA) {
            if (r.status == CubicStorage.Status.CORRUPT) {
                ExtendedHeightMod.LOG.error("Cubic column {},{} is corrupt ({}); it is created anew", cx, cz, r.error);
            }
            return null;
        }
        ColumnData data;
        try {
            data = CubeNbt.readColumn(r.nbt, cx, cz);
        } catch (RuntimeException e) {
            ExtendedHeightMod.LOG.error("Cubic column {},{} cannot be read ({}); it is created anew", cx, cz, e);
            return null;
        }
        Chunk chunk = new Chunk(world, cx, cz);
        CubicColumn col = (CubicColumn) ((ICubicChunk) chunk).eh$cubic();
        SectionBlocks.setBiomes(chunk, data.biomes);
        chunk.inhabitedTime = data.inhabitedTime;
        chunk.isTerrainPopulated = data.populated;
        col.surface = data.surface;
        col.pending = data.pending;
        col.tileCubes = data.tileCubes;
        col.generated = IntervalSet.of(data.generated);
        if (col.pending != null && col.pending.hasKey("Debt", 11)) {
            col.lightDebts = IntervalSet.of(col.pending.getIntArray("Debt"));
            col.pending.removeTag("Debt");
        }
        light.columnReady(col);
        NBTTagCompound root = data.level;
        if (root == null) {
            root = new NBTTagCompound();
            root.setTag("Level", new NBTTagCompound());
        }
        col.modsRoot = root;
        MinecraftForge.EVENT_BUS.post(new ChunkDataEvent.Load(chunk, root));
        col.refreshHeights();
        return chunk;
    }

    /** Запись колонки и её изменённых кубов (кубы с сущностями и тайлами пишутся всегда) */
    void saveColumn(Chunk chunk) {
        CubicColumn col = (CubicColumn) ((ICubicChunk) chunk).eh$cubic();
        int[] tileCys = tileCubesOf(chunk);
        for (Cube cube : col.cubeList()) {
            if (cube.dirty || !cube.entityList.isEmpty() || Arrays.binarySearch(tileCys, cube.cy) >= 0) {
                saveCube(col, cube, false);
            }
        }
        ColumnData data = new ColumnData(col.cx, col.cz);
        data.biomes = SectionBlocks.biomes(chunk);
        data.inhabitedTime = chunk.inhabitedTime;
        data.lastUpdate = world.getTotalWorldTime();
        data.populated = chunk.isTerrainPopulated;
        data.surface = col.surface;
        NBTTagCompound pend = col.pending == null ? new NBTTagCompound() : (NBTTagCompound) col.pending.copy();
        if (!col.lightDebts.isEmpty()) {
            pend.setIntArray("Debt", col.lightDebts.toArray());
        }
        data.pending = pend;
        data.generated = col.generated.toArray();
        data.tileCubes = col.tileCubes;
        NBTTagCompound root = new NBTTagCompound();
        root.setTag("Level", new NBTTagCompound());
        MinecraftForge.EVENT_BUS.post(new ChunkDataEvent.Save(chunk, root));
        data.level = root;
        col.modsRoot = root;
        storage.writeColumn(col.cx, col.cz, CubeNbt.writeColumn(data));
    }

    /** cy кубов с тайлами в карте колонки, по возрастанию */
    private static int[] tileCubesOf(Chunk chunk) {
        if (chunk.chunkTileEntityMap.isEmpty()) {
            return new int[0];
        }
        int[] out = new int[chunk.chunkTileEntityMap.size()];
        int n = 0;
        for (ChunkPosition pos : chunk.chunkTileEntityMap.keySet()) {
            out[n++] = pos.chunkPosY >> 4;
        }
        out = Arrays.copyOf(out, n);
        Arrays.sort(out);
        return out;
    }

    /** Колонка выгружается: все её кубы сохраняются и снимаются с мира */
    void unloadColumnCubes(CubicColumn col) {
        for (Cube cube : col.cubeList()) {
            unloadCube(col, cube, true);
        }
        light.columnUnloaded(col);
    }

    // ---- кубы ----

    /** Загруженный куб или null; без диска */
    public Cube peekCube(int cx, int cy, int cz) {
        CubicColumn col = peekColumn(cx, cz);
        return col == null ? null : col.get(cy);
    }

    /** Куб с диска (колонка грузится); null — не сгенерирован */
    public Cube loadCube(int cx, int cy, int cz) {
        if (!isValidCubeY(cy)) {
            return null;
        }
        CubicColumn col = column(cx, cz);
        if (col == null) {
            return null;
        }
        Cube c = col.get(cy);
        return c != null ? c : loadFromDisk(col, cy);
    }

    /** Куб в мире: загруженный, с диска или сгенерированный (синхронно) */
    public Cube provideCube(int cx, int cy, int cz) {
        if (!isValidCubeY(cy)) {
            return null;
        }
        CubicColumn col = column(cx, cz);
        return col == null ? null : provideCube(col, cy);
    }

    Cube provideCube(CubicColumn col, int cy) {
        Cube c = col.get(cy);
        if (c == null) {
            c = loadFromDisk(col, cy);
        }
        if (c == null) {
            c = generate(col, cy);
        }
        return c;
    }

    /** Путь LOAD (getBlock): с диска в главном потоке, иначе null; счётчики и журнал */
    Cube loadForAccess(CubicColumn col, int cy) {
        if (!isValidCubeY(cy)) {
            return null;
        }
        if (Thread.currentThread() != mainThread) {
            offThreadReads.incrementAndGet();
            return null;
        }
        if (CubicAccess.isNoLoad()) {
            noLoadMisses++;
            return null;
        }
        Cube c = loadFromDisk(col, cy);
        if (c == null) {
            readUngenerated++;
            if (readUngenerated <= LOG_FIRST || readUngenerated % LOG_EVERY == 0) {
                ExtendedHeightMod.LOG.info(
                    "Cubic dim {}: read of ungenerated cube {},{},{} gives air ({} so far)",
                    world.provider.dimensionId,
                    col.cx,
                    cy,
                    col.cz,
                    readUngenerated);
            }
            return null;
        }
        syncLoads++;
        if (syncLoads <= LOG_FIRST || syncLoads % LOG_EVERY == 0) {
            ExtendedHeightMod.LOG.info(
                "Cubic dim {}: synchronous load of cube {},{},{} on access ({} so far)",
                world.provider.dimensionId,
                col.cx,
                cy,
                col.cz,
                syncLoads);
        }
        return c;
    }

    /** Запись в несгенерированный куб — единственное место правила: отброс и счётчик (В-1, «а») */
    boolean onWriteToUngenerated(int cx, int cy, int cz) {
        writeDrops++;
        if (writeDrops <= LOG_FIRST || writeDrops % LOG_EVERY == 0) {
            ExtendedHeightMod.LOG.warn(
                "Cubic dim {}: write to ungenerated cube {},{},{} dropped ({} so far)",
                world.provider.dimensionId,
                cx,
                cy,
                cz,
                writeDrops);
        }
        return false;
    }

    /** Чтение записи куба и вставка; null — записи нет или она битая */
    Cube loadFromDisk(CubicColumn col, int cy) {
        long t0 = System.nanoTime();
        CubicStorage.ReadResult r = storage.readCube(col.cx, cy, col.cz);
        Cube cube;
        switch (r.status) {
            case DATA:
                try {
                    cube = CubeNbt.readCube(r.nbt, col.cx, cy, col.cz, hasSky);
                } catch (RuntimeException e) {
                    ExtendedHeightMod.LOG.error(
                        "Cubic cube {},{},{} cannot be read ({}); treated as ungenerated",
                        col.cx,
                        cy,
                        col.cz,
                        e);
                    return null;
                }
                break;
            case EMPTY:
                cube = new Cube(col.cx, cy, col.cz);
                break;
            default:
                return null;
        }
        light.ensureColumns(col.cx, col.cz);
        insert(col, cube, true);
        light.inserted(col, cube, null, false);
        loadedFromDisk++;
        loadNanos += System.nanoTime() - t0;
        return cube;
    }

    /** Конвейер генерации измерения; null — генератора нет (кубы пустые) */
    public CubePipeline pipeline() {
        if (pipeline == null && generator() != null) {
            pipeline = newPipeline(CubePipeline.segmentFor(generator));
        }
        return pipeline;
    }

    /** Конвейер с декораторами чужих модов этого мира */
    private CubePipeline newPipeline(int segment) {
        return new CubePipeline(
            world.getSeed(),
            generator,
            segment,
            hasSky,
            light,
            CubeDecorators.resolve(world.provider.dimensionId, generator));
    }

    /** Конвейер, если уже создан (без создания) */
    CubePipeline pipelineIfCreated() {
        return pipeline;
    }

    /** Стенд: конвейер заново с другой высотой отрезка рельефа (мир от неё не зависит) */
    public void benchPipeline(int segment) {
        if (pipeline != null) {
            pipeline.cancel();
        }
        pipeline = generator() == null ? null : newPipeline(segment);
    }

    /** Запасной путь: куб нужен сейчас (сущность, явный запрос) — ждём конвейер в главном потоке */
    Cube generate(CubicColumn col, int cy) {
        long t0 = System.nanoTime();
        CubePipeline p = pipeline();
        syncGenerates++;
        if (syncGenerates <= LOG_FIRST || syncGenerates % LOG_EVERY == 0) {
            ExtendedHeightMod.LOG.debug(
                "Cubic dim {}: cube {},{},{} generated on demand in the main thread ({} so far)",
                world.provider.dimensionId,
                col.cx,
                cy,
                col.cz,
                syncGenerates);
        }
        CubePipeline.Ready r = p == null ? null : p.provide(col.cx, cy, col.cz);
        Cube cube = r == null ? emptyGenerated(col.cx, cy, col.cz) : assemble(r);
        syncGenNanos += System.nanoTime() - t0;
        insertGenerated(col, cube, r);
        genNanos += System.nanoTime() - t0;
        return cube;
    }

    private static Cube emptyGenerated(int cx, int cy, int cz) {
        Cube c = new Cube(cx, cy, cz);
        c.dirty = true;
        return c;
    }

    /** Готовый куб конвейера → куб мира: свет из задачи L, тайлы, сущности и тики — списками для вставки */
    private Cube assemble(CubePipeline.Ready r) {
        if (EhConfig.terrainVerifyEvery > 0 && pipeline.delivered.get() % EhConfig.terrainVerifyEvery == 0
            && !pipeline.verify(r)) {
            ExtendedHeightMod.LOG
                .error("Cube pipeline verify: cube {},{},{} differs from a separate run", r.cx, r.cy, r.cz);
        }
        Cube cube = new Cube(r.cx, r.cy, r.cz);
        ExtendedBlockStorage ebs = r.ebs;
        boolean lit = r.blockLight != null;
        if (ebs != null && !ebs.isEmpty()) {
            ebs.setBlocklightArray(lit ? new NibbleArray(r.blockLight, 4) : new NibbleArray(4096, 4));
            if (hasSky) {
                ebs.setSkylightArray(
                    lit && r.skyLight != null ? new NibbleArray(r.skyLight, 4) : new NibbleArray(4096, 4));
            }
            cube.setStorage(ebs);
        } else if (lit && !r.lightDefault) {
            // Пустой куб со светом не как по умолчанию (свет сбоку): хранилище из воздуха
            ExtendedBlockStorage air = new ExtendedBlockStorage(r.cy << 4, hasSky);
            air.setBlocklightArray(new NibbleArray(r.blockLight, 4));
            if (hasSky && r.skyLight != null) {
                air.setSkylightArray(new NibbleArray(r.skyLight, 4));
            }
            cube.setStorage(air);
        }
        if (!lit) {
            // Свет не считался: досчитает мир
            cube.lightEdges = Cube.EDGE_ALL;
        }
        cube.lightEmitters = r.emitters();
        cube.tileEntities = r.tileList();
        cube.entities = r.entityList();
        cube.tileTicks = r.tickList();
        cube.dirty = true;
        return cube;
    }

    /** Вставка сгенерированного куба: событие генератора, мир, сверка света, кандидаты окна для чужого populate */
    private void insertGenerated(CubicColumn col, Cube cube, CubePipeline.Ready r) {
        light.ensureColumns(col.cx, col.cz);
        ICubicGenerator g = generator();
        if (g != null) {
            g.onCubeAssembled(world, col.cx, cube.cy, col.cz);
        }
        insert(col, cube, false);
        light.inserted(col, cube, r == null ? null : r.skyBits, true);
        generated++;
    }

    /** Вставка в мир: таблица и окно, индекс поверхности, затем тайлы, сущности и тики записи */
    private void insert(CubicColumn col, Cube cube, boolean fromDisk) {
        cube.setState(CubeState.LOADED);
        col.put(cube);
        insertions++;
        if (cube.cy >= 0 && cube.cy < 16) {
            // Окно 0…15: колонка и три соседа с меньшими x, z могут стать готовыми к чужому populate
            populateCandidates.add(ChunkCoordIntPair.chunkXZ2Int(col.cx, col.cz));
            populateCandidates.add(ChunkCoordIntPair.chunkXZ2Int(col.cx - 1, col.cz));
            populateCandidates.add(ChunkCoordIntPair.chunkXZ2Int(col.cx, col.cz - 1));
            populateCandidates.add(ChunkCoordIntPair.chunkXZ2Int(col.cx - 1, col.cz - 1));
        }
        col.surface.setCube(cube.cy, cube.opaqueMask(), cube.nonAirMask());
        if (cube.cy >= 0) {
            col.refreshHeightsFor(cube.cy);
        }
        if (!fromDisk) {
            col.chunk.isModified = true;
        }
        NBTTagList tiles = cube.tileEntities, entities = cube.entities, ticks = cube.tileTicks;
        cube.tileEntities = null;
        cube.entities = null;
        cube.tileTicks = null;
        if (tiles != null) {
            for (int i = 0; i < tiles.tagCount(); i++) {
                TileEntity te = TileEntity.createAndLoadEntity(tiles.getCompoundTagAt(i));
                if (te != null) {
                    col.chunk.addTileEntity(te);
                }
            }
        }
        if (entities != null) {
            restoreEntities(col, entities);
        }
        if (ticks != null) {
            for (int i = 0; i < ticks.tagCount(); i++) {
                NBTTagCompound t = ticks.getCompoundTagAt(i);
                world.func_147446_b(
                    t.getInteger("x"),
                    t.getInteger("y"),
                    t.getInteger("z"),
                    Block.getBlockById(t.getInteger("i")),
                    t.getInteger("t"),
                    t.getInteger("p"));
            }
        }
        MinecraftForge.EVENT_BUS.post(new CubeEvent.Load(world, col.cx, cube.cy, col.cz, !fromDisk));
    }

    /** Как AnvilChunkLoader.loadEntities: сущности и всадники, затем вход в мир */
    private void restoreEntities(CubicColumn col, NBTTagList list) {
        List<Entity> added = new ArrayList<>();
        for (int i = 0; i < list.tagCount(); i++) {
            NBTTagCompound tag = list.getCompoundTagAt(i);
            Entity e = EntityList.createEntityFromNBT(tag, world);
            col.chunk.hasEntities = true;
            if (e == null) {
                continue;
            }
            addEntity(col, e);
            added.add(e);
            Entity rider = e;
            for (NBTTagCompound t = tag; t.hasKey("Riding", 10); t = t.getCompoundTag("Riding")) {
                Entity mount = EntityList.createEntityFromNBT(t.getCompoundTag("Riding"), world);
                if (mount != null) {
                    addEntity(columnOf(mount, col), mount);
                    added.add(mount);
                    rider.mountEntity(mount);
                }
                rider = mount;
                if (rider == null) {
                    break;
                }
            }
        }
        for (Entity e : added) {
            e.onChunkLoad();
        }
        world.addLoadedEntities(added);
    }

    private CubicColumn columnOf(Entity e, CubicColumn fallback) {
        int cx = MathHelper.floor_double(e.posX / 16.0D), cz = MathHelper.floor_double(e.posZ / 16.0D);
        return cx == fallback.cx && cz == fallback.cz ? fallback : column(cx, cz);
    }

    /** Снимок и запись куба; на выгрузке тики снимаются с мира */
    private void saveCube(CubicColumn col, Cube cube, boolean unloading) {
        long t0 = System.nanoTime();
        NBTTagCompound nbt = snapshot(col, cube, unloading);
        storage.writeCube(col.cx, cube.cy, col.cz, nbt);
        cube.dirty = false;
        cubesSaved++;
        snapshotNanos += System.nanoTime() - t0;
    }

    /** NBT куба (null — пустой без данных, флаг EMPTY) */
    private NBTTagCompound snapshot(CubicColumn col, Cube cube, boolean removeTicks) {
        col.refreshMasks(cube);
        NBTTagList entities = null;
        for (Entity e : cube.entityList) {
            NBTTagCompound t = new NBTTagCompound();
            try {
                if (e.writeToNBTOptional(t)) {
                    if (entities == null) {
                        entities = new NBTTagList();
                    }
                    entities.appendTag(t);
                }
            } catch (Exception ex) {
                ExtendedHeightMod.LOG.error("Entity {} cannot be saved; it will not persist", e, ex);
            }
        }
        NBTTagList tiles = null;
        for (TileEntity te : col.chunk.chunkTileEntityMap.values()) {
            if (te.yCoord >> 4 != cube.cy) {
                continue;
            }
            NBTTagCompound t = new NBTTagCompound();
            try {
                te.writeToNBT(t);
                if (tiles == null) {
                    tiles = new NBTTagList();
                }
                tiles.appendTag(t);
            } catch (Exception ex) {
                ExtendedHeightMod.LOG.error("Tile entity {} cannot be saved; it will not persist", te, ex);
            }
        }
        cube.entities = entities;
        cube.tileEntities = tiles;
        cube.tileTicks = ticksOf(cube, removeTicks);
        NBTTagCompound nbt = cube.isTrivial() ? null : CubeNbt.writeCube(cube, hasSky);
        cube.entities = null;
        cube.tileEntities = null;
        cube.tileTicks = null;
        markTileCube(col, cube.cy, tiles != null);
        return nbt;
    }

    private static void markTileCube(CubicColumn col, int cy, boolean has) {
        int[] a = col.tileCubes;
        int i = Arrays.binarySearch(a, cy);
        if (has && i < 0) {
            int at = -i - 1;
            int[] b = new int[a.length + 1];
            System.arraycopy(a, 0, b, 0, at);
            b[at] = cy;
            System.arraycopy(a, at, b, at + 1, a.length - at);
            col.tileCubes = b;
        } else if (!has && i >= 0) {
            int[] b = new int[a.length - 1];
            System.arraycopy(a, 0, b, 0, i);
            System.arraycopy(a, i + 1, b, i, a.length - i - 1);
            col.tileCubes = b;
        }
    }

    /** Запланированные тики куба по индексу (C6); на выгрузке снимаются с мира */
    private NBTTagList ticksOf(Cube cube, boolean remove) {
        WorldServerTicksAccessor acc = (WorldServerTicksAccessor) world;
        List<NextTickListEntry> list = takeTicks(cube.cx, cube.cy, cube.cz, remove);
        if (list == null) {
            return null;
        }
        long now = world.getTotalWorldTime();
        NBTTagList out = new NBTTagList();
        for (NextTickListEntry e : list) {
            NBTTagCompound t = new NBTTagCompound();
            t.setInteger("i", Block.getIdFromBlock(e.func_151351_a()));
            t.setInteger("x", e.xCoord);
            t.setInteger("y", e.yCoord);
            t.setInteger("z", e.zCoord);
            t.setInteger("t", (int) (e.scheduledTime - now));
            t.setInteger("p", e.priority);
            out.appendTag(t);
        }
        return out;
    }

    /** Стенд: живые тики куба по индексу, без снятия; -1 — нет */
    public int benchCubeTicks(int cx, int cy, int cz) {
        List<NextTickListEntry> l = takeTicks(cx, cy, cz, false);
        return l == null ? -1 : l.size();
    }

    /** Тики куба: по индексу или, если вставки индекса не встали, перебором очередей мира (как до C6) */
    private List<NextTickListEntry> takeTicks(int cx, int cy, int cz, boolean remove) {
        WorldServerTicksAccessor acc = (WorldServerTicksAccessor) world;
        if (tickIndexOn) {
            return tickIndex.take(cx, cy, cz, acc.eh$tickTree(), acc.eh$tickSet(), acc.eh$ticksThisTick(), remove);
        }
        Set hash = acc.eh$tickSet();
        List<NextTickListEntry> out = null;
        for (int pass = 0; pass < 2; pass++) {
            java.util.Collection src = pass == 0 ? acc.eh$tickTree() : acc.eh$ticksThisTick();
            if (src == null || src.isEmpty()) {
                continue;
            }
            Iterator it = src.iterator();
            while (it.hasNext()) {
                NextTickListEntry e = (NextTickListEntry) it.next();
                if (e.xCoord >> 4 != cx || e.yCoord >> 4 != cy || e.zCoord >> 4 != cz) {
                    continue;
                }
                if (remove) {
                    hash.remove(e);
                    it.remove();
                }
                if (out == null) {
                    out = new ArrayList<>();
                }
                out.add(e);
            }
        }
        return out;
    }

    /** C6: тик встал в очередь мира */
    void tickAdded(NextTickListEntry e) {
        if (tickIndexOn) {
            tickIndex.add(e, ((WorldServerTicksAccessor) world).eh$tickTree());
        }
    }

    /** C6: тик снят с очереди мира перед исполнением */
    void tickRemoved(NextTickListEntry e) {
        if (tickIndexOn) {
            tickIndex.remove(e);
        }
    }

    /** C6: тик у края загруженного ждёт: обратно в очередь через delay тиков */
    void requeueTick(NextTickListEntry old, int delay) {
        WorldServerTicksAccessor acc = (WorldServerTicksAccessor) world;
        NextTickListEntry e = new NextTickListEntry(old.xCoord, old.yCoord, old.zCoord, old.func_151351_a());
        e.setScheduledTime(world.getTotalWorldTime() + delay);
        e.setPriority(old.priority);
        if (acc.eh$tickSet()
            .add(e)) {
            acc.eh$tickTree()
                .add(e);
            tickAdded(e);
        }
    }

    /** Выгрузка куба: запись, сущности и тайлы снимаются с мира; куб с игроком без force не выгружается */
    public boolean unloadCube(CubicColumn col, Cube cube, boolean force) {
        List<Entity> leaving = null;
        for (Entity e : cube.entityList) {
            if (e instanceof EntityPlayer) {
                if (!force) {
                    return false;
                }
                continue;
            }
            if (leaving == null) {
                leaving = new ArrayList<>();
            }
            leaving.add(e);
        }
        // Недосчитанный свет — сейчас, чтобы на диск ушёл готовый
        light.unloading(cube);
        boolean hasTiles = false;
        for (TileEntity te : col.chunk.chunkTileEntityMap.values()) {
            if (te.yCoord >> 4 == cube.cy) {
                hasTiles = true;
                break;
            }
        }
        // Без индекса — как до C6: любая очередь тиков мира — повод записать куб
        boolean cubeTicks = tickIndexOn ? tickIndex.has(cube.cx, cube.cy, cube.cz)
            : !((WorldServerTicksAccessor) world).eh$tickTree()
                .isEmpty();
        if (cube.dirty || leaving != null || hasTiles || cubeTicks || cube.masksStale) {
            saveCube(col, cube, true);
        }
        if (leaving != null) {
            world.unloadEntities(leaving);
        }
        if (hasTiles) {
            Iterator<Map.Entry<ChunkPosition, TileEntity>> it = col.chunk.chunkTileEntityMap.entrySet()
                .iterator();
            while (it.hasNext()) {
                Map.Entry<ChunkPosition, TileEntity> e = it.next();
                if (e.getKey().chunkPosY >> 4 == cube.cy) {
                    world.func_147457_a(e.getValue());
                    it.remove();
                }
            }
        }
        col.remove(cube);
        cube.setState(CubeState.STORED);
        unloaded++;
        MinecraftForge.EVENT_BUS.post(new CubeEvent.Unload(world, col.cx, cube.cy, col.cz));
        return true;
    }

    // ---- блоки, свет, сущности (из миксинов Chunk) ----

    /** Хранилище для чтения блока: LOAD */
    ExtendedBlockStorage sectionRead(CubicColumn col, int cy) {
        if (populating && (cy < 0 || cy > 15)) {
            return null;
        }
        Cube c = col.get(cy);
        if (c == null) {
            c = loadForAccess(col, cy);
        }
        return c == null ? null : c.storage();
    }

    /** Хранилище для записи meta или блока: LOAD; несгенерированный — отброс */
    ExtendedBlockStorage sectionWrite(CubicColumn col, int cy) {
        if (populating && (cy < 0 || cy > 15)) {
            windowDrops++;
            return null;
        }
        Cube c = col.get(cy);
        if (c == null) {
            c = loadForAccess(col, cy);
            if (c == null) {
                onWriteToUngenerated(col.cx, cy, col.cz);
                return null;
            }
        }
        c.dirty = true;
        return c.storage();
    }

    /** Перед setBlock колонки: куб есть (с диска), хранилище для не-воздуха создано; false — отброс */
    boolean prepareSetBlock(CubicColumn col, int x, int y, int z, Block block) {
        if (fencedOut(y)) {
            return false;
        }
        int cy = y >> 4;
        Cube c = col.get(cy);
        if (c == null) {
            c = loadForAccess(col, cy);
            if (c == null) {
                return onWriteToUngenerated(col.cx, cy, col.cz);
            }
        }
        if (block != Blocks.air) {
            col.storageForWrite(c);
        }
        c.dirty = true;
        c.masksStale = true;
        light.beforeSet(c, x, y, z);
        return true;
    }

    /** После setBlock колонки: пересвет, если поменялись свойства света клетки */
    void afterSetBlock(CubicColumn col, int x, int y, int z) {
        light.afterSet(col, x, y, z);
    }

    /** Перед setLightValue: свет пишется только в загруженный куб с хранилищем */
    boolean prepareLight(CubicColumn col, int y) {
        Cube c = col.get(y >> 4);
        if (c == null || c.storage() == null) {
            return false;
        }
        c.dirty = true;
        return true;
    }

    /** Chunk.addEntity: куб по y сущности; незагруженный — с диска, иначе генерация (счётчик) */
    void addEntity(CubicColumn col, Entity e) {
        Chunk chunk = col.chunk;
        chunk.hasEntities = true;
        int cy = MathHelper.floor_double(e.posY / 16.0D);
        cy = Math.max(minCubeY, Math.min(maxCubeYExcl - 1, cy));
        Cube cube = col.get(cy);
        if (cube == null && col.generated.contains(cy)) {
            cube = loadFromDisk(col, cy);
        }
        if (cube == null) {
            // C6: куб не сгенерирован — сущность ждёт его вне списков кубов, главный поток не генерирует
            entityDefers++;
            e.addedToChunk = false;
            return;
        }
        int ecx = MathHelper.floor_double(e.posX / 16.0D), ecz = MathHelper.floor_double(e.posZ / 16.0D);
        if (ecx != col.cx || ecz != col.cz) {
            ExtendedHeightMod.LOG.warn("Wrong location! {} (at {}, {} instead of {}, {})", e, ecx, ecz, col.cx, col.cz);
        }
        MinecraftForge.EVENT_BUS.post(new EntityEvent.EnteringChunk(e, col.cx, col.cz, e.chunkCoordX, e.chunkCoordZ));
        e.addedToChunk = true;
        e.chunkCoordX = col.cx;
        e.chunkCoordY = cy;
        e.chunkCoordZ = col.cz;
        cube.entityList.add(e);
    }

    /** C6: точка появления — над верхним непрозрачным блоком сгенерированной земли; MIN_VALUE — ванильный путь */
    int spawnTopY(int x, int z) {
        CubicColumn col = column(x >> 4, z >> 4);
        int lx = x & 15, lz = z & 15;
        int start = light.tops(col)[lz << 4 | lx];
        if (start == SurfaceIndex.NONE) {
            return Integer.MIN_VALUE;
        }
        // Сверху вниз по кубам: земля под подсказкой генерируется здесь же (редко: появление игрока)
        for (int cy = start; cy > start - 32 && cy >= minCubeY; cy--) {
            Cube c = col.get(cy);
            if (c == null && col.generated.contains(cy)) {
                c = loadFromDisk(col, cy);
            }
            if (c == null) {
                if (Thread.currentThread() != mainThread) {
                    return Integer.MIN_VALUE;
                }
                spawnPointGenerates++;
                c = provideCube(col, cy);
            }
            ExtendedBlockStorage ebs = c == null ? null : c.storage();
            if (ebs == null) {
                continue;
            }
            for (int y = 15; y >= 0; y--) {
                if (ebs.getBlockByExtId(lx, y, lz)
                    .getLightOpacity() > 0) {
                    return (cy << 4) + y + 1;
                }
            }
        }
        return Integer.MIN_VALUE;
    }

    /** C6: куб сущности готов (загружен или поднят с диска); иначе она ждёт, а спавн отклоняется */
    boolean entityCubeReady(int cx, int cy, int cz, boolean spawning) {
        if (!isValidCubeY(cy)) {
            cy = Math.max(minCubeY, Math.min(maxCubeYExcl - 1, cy));
        }
        CubicColumn col = peekColumn(cx, cz);
        if (col == null) {
            if (spawning) {
                spawnRefused++;
            }
            return false;
        }
        if (col.get(cy) != null || col.generated.contains(cy) && loadFromDisk(col, cy) != null) {
            return true;
        }
        if (spawning) {
            spawnRefused++;
        }
        return false;
    }

    void removeEntity(CubicColumn col, Entity e, int cy) {
        Cube cube = col.get(cy);
        if (cube != null) {
            cube.entityList.remove(e);
        }
    }

    /** Список сущностей куба для AABB-запросов; незагруженный — пустой */
    List entityList(CubicColumn col, int cy) {
        Cube cube = col.get(cy);
        return cube == null ? java.util.Collections.emptyList() : cube.entityList;
    }

    /** Кубы ±1 вокруг сущности загружены: иначе она замирает, как у края мира */
    boolean canUpdateEntity(Entity e) {
        if (e instanceof EntityPlayer) {
            return true;
        }
        int cx = MathHelper.floor_double(e.posX) >> 4;
        int cy = MathHelper.floor_double(e.posY) >> 4;
        int cz = MathHelper.floor_double(e.posZ) >> 4;
        return cubesLoaded(cx - 1, cy - 1, cz - 1, cx + 1, cy + 1, cz + 1);
    }

    /** Все кубы коробки загружены; кубы за пределом Y не мешают */
    boolean cubesLoaded(int x0, int y0, int z0, int x1, int y1, int z1) {
        y0 = Math.max(y0, minCubeY);
        y1 = Math.min(y1, maxCubeYExcl - 1);
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                CubicColumn col = peekColumn(x, z);
                if (col == null) {
                    return false;
                }
                for (int y = y0; y <= y1; y++) {
                    if (col.get(y) == null) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    // ---- тик: коробка вокруг игроков, генерация заранее, чужой populate, выгрузка ----

    void tick() {
        if (world.levelSaving) {
            return;
        }
        long t0 = System.nanoTime();
        ticks++;
        int h = viewH();
        List<double[]> focus = focus(h);
        int v = 0;
        for (double[] f : focus) {
            v = Math.max(v, (int) f[9]);
        }
        if (v == 0) {
            v = benchV > 0 ? benchV : Math.min(verticalViewDistance, h);
        }
        CubePipeline p = pipeline();
        double maxSpeed = 0;
        if (p != null) {
            double[] f = new double[focus.size() * 6];
            for (int i = 0; i < focus.size(); i++) {
                double[] o = focus.get(i);
                System.arraycopy(o, 0, f, i * 6, 3);
                System.arraycopy(o, 6, f, i * 6 + 3, 3);
                maxSpeed = Math.max(maxSpeed, Math.sqrt(o[3] * o[3] + o[4] * o[4] + o[5] * o[5]));
            }
            p.setFocus(f);
        }
        if (!focus.isEmpty()) {
            loadAround(focus, h);
        }
        if (p != null && !focus.isEmpty() && ticks % PREGEN_EVERY == 0) {
            pregen(focus, h);
        }
        populateWindows(focus);
        tickets.tick(System.nanoTime() + LOAD_BUDGET_NANOS / 2);
        light.tick();
        if (p != null) {
            // Упреждение по скорости: запас графа впереди не отпускается
            int ahead = (int) Math.ceil(maxSpeed * PREDICT_TICKS / 16);
            p.maintain(
                h + CubePipeline.REACH_H + 2 + ahead,
                v + CubePipeline.REACH_V + 2 + ahead,
                benchBudget > 0 ? benchBudget : GenBudget.cubes(MIN_PIPELINE_CUBES),
                GenBudget.pressure(),
                ticks % 20 == 10);
        }
        if (ticks % 20 == 0) {
            sweep(focus, h + 1, v + 1);
        }
        // C5: колонки и кубы игрокам — после пересвета, чтобы свежие кубы уходили уже со светом
        players.tick(h);
        long dt = System.nanoTime() - t0;
        tickNanos += dt;
        maxTickNanos = Math.max(maxTickNanos, dt);
    }

    /** Горизонтальная дальность: стенд или view-distance сервера */
    int viewH() {
        return benchH > 0 ? benchH
            : MinecraftServer.getServer() == null ? 8
                : MinecraftServer.getServer()
                    .getConfigurationManager()
                    .getViewDistance();
    }

    /** C6: замена ванильных случайных тиков и погоды */
    void tickBlocks() {
        updates.tick(viewH());
    }

    /** C6: замена ванильного спавна мобов */
    int spawnMobs(boolean hostile, boolean peaceful, boolean animals) {
        return spawner.spawn(hostile, peaceful, animals, viewH());
    }

    /** Точки интереса: x, y, z, скорость, взгляд, V и окно (1 — игрок: окно 0…15 грузится целиком, C5) */
    private List<double[]> focus(int h) {
        List<double[]> out = new ArrayList<>();
        double[][] bench = benchFocus;
        if (bench != null) {
            int bv = benchV > 0 ? benchV : Math.min(verticalViewDistance, h);
            for (double[] b : bench) {
                double len = Math.sqrt(b[3] * b[3] + b[4] * b[4] + b[5] * b[5]);
                double[] d = len < 1e-9 ? new double[3]
                    : ViewOrder.blend(b[3] / len, b[4] / len, b[5] / len, b[3], b[4], b[5]);
                // Стенд: прежняя коробка без окна, чтобы сценарии C2–C4 не менялись
                out.add(new double[] { b[0], b[1], b[2], b[3], b[4], b[5], d[0], d[1], d[2], bv, 0 });
            }
            return out;
        }
        Set<Integer> seen = new java.util.HashSet<>();
        for (Object o : viewPlayers()) {
            EntityPlayer pl = (EntityPlayer) o;
            seen.add(pl.getEntityId());
            double[] m = motion.get(pl.getEntityId());
            if (m == null) {
                m = new double[] { pl.posX, pl.posY, pl.posZ, 0, 0, 0 };
                motion.put(pl.getEntityId(), m);
            }
            // Сглаженная скорость по смещению за тик (телепорт гасится порогом)
            double vx = pl.posX - m[0], vy = pl.posY - m[1], vz = pl.posZ - m[2];
            if (vx * vx + vy * vy + vz * vz > 100 * 100) {
                vx = vy = vz = 0;
            }
            m[3] = m[3] * 0.7 + vx * 0.3;
            m[4] = m[4] * 0.7 + vy * 0.3;
            m[5] = m[5] * 0.7 + vz * 0.3;
            m[0] = pl.posX;
            m[1] = pl.posY;
            m[2] = pl.posZ;
            double[] d = ViewOrder.direction3d(pl, m[3], m[4], m[5]);
            int pv = pl instanceof net.minecraft.entity.player.EntityPlayerMP
                ? PlayerCubeMap.verticalFor((net.minecraft.entity.player.EntityPlayerMP) pl, h)
                : Math.min(verticalViewDistance, h);
            out.add(new double[] { pl.posX, pl.posY, pl.posZ, m[3], m[4], m[5], d[0], d[1], d[2], pv, 1 });
        }
        motion.keySet()
            .retainAll(seen);
        return out;
    }

    /** Игроки мира по списку сервера: и те, кого моды снимают с world.playerEntities на время тика */
    List<EntityPlayer> viewPlayers() {
        MinecraftServer s = MinecraftServer.getServer();
        List<EntityPlayer> out = new ArrayList<>();
        if (s == null || s.getConfigurationManager() == null) {
            for (Object o : world.playerEntities) {
                out.add((EntityPlayer) o);
            }
            return out;
        }
        for (Object o : s.getConfigurationManager().playerEntityList) {
            EntityPlayer p = (EntityPlayer) o;
            if (p.worldObj == world) {
                out.add(p);
            }
        }
        // C7: игроки мира не из списка сервера (FakePlayer стенда и модов) — тоже точки обзора
        for (Object o : world.playerEntities) {
            if (!out.contains(o)) {
                out.add((EntityPlayer) o);
            }
        }
        return out;
    }

    /** C5: сглаженная скорость игрока (блоков за тик) */
    double[] motionOf(EntityPlayer pl) {
        double[] m = motion.get(pl.getEntityId());
        return m == null ? new double[3] : new double[] { m[3], m[4], m[5] };
    }

    /** Смещения коробки (H, V) по возрастанию расстояния, с кэшем */
    private int[] offsetsFor(int h, int v) {
        long key = (long) h << 32 | v;
        int[] o = offsetCache.get(key);
        if (o == null) {
            if (offsetCache.size() > 16) {
                offsetCache.clear();
            }
            o = boxOffsets(h, v);
            offsetCache.put(key, o);
        }
        return o;
    }

    /**
     * Коробка вокруг точек: загруженное пропускаем; готовое из конвейера вставляем, с диска читаем, иначе заказываем
     */
    private void loadAround(List<double[]> focus, int h) {
        long deadline = System.nanoTime() + LOAD_BUDGET_NANOS;
        for (double[] f : focus) {
            int v = (int) f[9];
            int[] offs = offsetsFor(h, v);
            int pcx = MathHelper.floor_double(f[0]) >> 4;
            int pcy = MathHelper.floor_double(f[1]) >> 4;
            int pcz = MathHelper.floor_double(f[2]) >> 4;
            boolean window = f[10] != 0 && holdsWindow(f, pcy, v);
            for (int i = 0; i < offs.length; i += 3) {
                if (!ensureCube(pcx + offs[i], pcy + offs[i + 1], pcz + offs[i + 2], deadline)) {
                    return;
                }
                // C5: окно 0…15 колонки целиком — вместе с её кубом на высоте игрока (иначе нет populate)
                if (window && offs[i + 1] == 0 && !ensureWindow(pcx + offs[i], pcy, pcz + offs[i + 2], v, deadline)) {
                    return;
                }
            }
            if (f[10] != 0 && !loadLead(f, h, v, pcx, pcy, pcz, deadline)) {
                return;
            }
        }
    }

    /** Игрок держит окно 0…15: коробка с запасом и упреждением по вертикальной скорости задевает его */
    private static boolean holdsWindow(double[] f, int pcy, int v) {
        int ahead = (int) Math.ceil(Math.abs(f[4]) * PREDICT_TICKS / 16);
        return PlayerCubeMap.touchesWindow(pcy, v + 2 * PlayerCubeMap.LEAD + ahead);
    }

    /** Кубы окна колонки вне коробки, от ближнего к игроку; false — бюджет кончился */
    private boolean ensureWindow(int cx, int pcy, int cz, int v, long deadline) {
        for (int k = 0; k < 16; k++) {
            int cy = pcy > 7 ? 15 - k : k;
            if (Math.abs(cy - pcy) > v && !ensureCube(cx, cy, cz, deadline)) {
                return false;
            }
        }
        return true;
    }

    /** C6: куб для тикета — тот же путь, что у коробки игроков */
    boolean ensureCubeFor(int cx, int cy, int cz, long deadline) {
        return ensureCube(cx, cy, cz, deadline);
    }

    /** C6: слои впереди по движению игрока (до LEAD по каждой оси); false — бюджет кончился */
    private boolean loadLead(double[] f, int h, int v, int pcx, int pcy, int pcz, long deadline) {
        int x0 = pcx - h - PlayerCubeMap.leadLo(f[3]), x1 = pcx + h + PlayerCubeMap.leadHi(f[3]);
        int y0 = pcy - v - PlayerCubeMap.leadLo(f[4]), y1 = pcy + v + PlayerCubeMap.leadHi(f[4]);
        int z0 = pcz - h - PlayerCubeMap.leadLo(f[5]), z1 = pcz + h + PlayerCubeMap.leadHi(f[5]);
        if (x1 - x0 == 2 * h && y1 - y0 == 2 * v && z1 - z0 == 2 * h) {
            return true;
        }
        if (holdsWindow(f, pcy, v) && (x1 - x0 > 2 * h || z1 - z0 > 2 * h)) {
            // Колонки впереди грузят и окно 0…15: иначе populate края и отправка окна ждут шага
            for (int x = x0; x <= x1; x++) {
                for (int z = z0; z <= z1; z++) {
                    if (Math.abs(x - pcx) <= h && Math.abs(z - pcz) <= h) {
                        continue;
                    }
                    for (int cy = 0; cy < 16; cy++) {
                        if (!ensureCube(x, cy, z, deadline)) {
                            return false;
                        }
                    }
                }
            }
        }
        // Ближний слой раньше дальнего
        for (int layer = 1; layer <= 2 * PlayerCubeMap.LEAD; layer++) {
            for (int x = x0; x <= x1; x++) {
                for (int z = z0; z <= z1; z++) {
                    for (int y = y0; y <= y1; y++) {
                        int out = Math.max(
                            Math.max(Math.max(x - pcx - h, pcx - h - x), Math.max(z - pcz - h, pcz - h - z)),
                            Math.max(y - pcy - v, pcy - v - y));
                        if (out == layer && !ensureCube(x, y, z, deadline)) {
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }

    /** Куб в мир: загруженный — пропуск; готовый из конвейера, с диска, иначе заказ; false — бюджет кончился */
    private boolean ensureCube(int cx, int cy, int cz, long deadline) {
        if (!isValidCubeY(cy)) {
            return true;
        }
        CubePipeline p = pipeline();
        CubicColumn col = peekColumn(cx, cz);
        if (col != null && col.get(cy) != null) {
            return true;
        }
        int st = p == null ? 0 : p.status(cx, cy, cz);
        if (st == 1) {
            return true;
        }
        if (System.nanoTime() > deadline) {
            return false;
        }
        if (col == null) {
            col = column(cx, cz);
        }
        if (st == 2) {
            CubePipeline.Ready r = p.take(cx, cy, cz);
            if (r != null) {
                insertGenerated(col, assemble(r), r);
            }
            return true;
        }
        if (loadFromDisk(col, cy) != null) {
            return true;
        }
        if (p == null) {
            insertGenerated(col, emptyGenerated(cx, cy, cz), null);
            return true;
        }
        p.request(cx, cy, cz);
        requested++;
        if (p.status(cx, cy, cz) == 2) {
            // Готов сразу (свет пустого по подсказкам куба считается тут же или уже посчитан)
            CubePipeline.Ready r = p.take(cx, cy, cz);
            if (r != null) {
                insertGenerated(col, assemble(r), r);
            }
        }
        return true;
    }

    /** Генерация заранее: коробка вокруг точки упреждения (скорость × 3 с); диск проверяется до заказа */
    private void pregen(List<double[]> focus, int h) {
        CubePipeline p = pipeline();
        if (TerrainPool.queueSize() > QUEUE_PER_THREAD * Math.max(1, TerrainPool.configuredThreads())) {
            // Пул не успевает: заранее не копим, иначе нужное сейчас ждёт за горой задач
            return;
        }
        long deadline = System.nanoTime() + PREGEN_BUDGET_NANOS;
        int budget = PREGEN_PER_PASS;
        for (double[] f : focus) {
            if (f[3] * f[3] + f[4] * f[4] + f[5] * f[5] < 0.01) {
                continue;
            }
            int pcx = MathHelper.floor_double(f[0] + f[3] * PREDICT_TICKS) >> 4;
            int pcy = MathHelper.floor_double(f[1] + f[4] * PREDICT_TICKS) >> 4;
            int pcz = MathHelper.floor_double(f[2] + f[5] * PREDICT_TICKS) >> 4;
            int[] boxOffsets = offsetsFor(h, (int) f[9]);
            for (int i = 0; i < boxOffsets.length; i += 3) {
                int cy = pcy + boxOffsets[i + 1];
                if (!isValidCubeY(cy)) {
                    continue;
                }
                int cx = pcx + boxOffsets[i], cz = pcz + boxOffsets[i + 2];
                CubicColumn col = peekColumn(cx, cz);
                if (col != null && col.get(cy) != null || p.status(cx, cy, cz) != 0) {
                    continue;
                }
                if (--budget < 0 || System.nanoTime() > deadline) {
                    return;
                }
                if (storage.readCube(cx, cy, cz).status != CubicStorage.Status.ABSENT) {
                    continue;
                }
                p.request(cx, cy, cz);
                pregenRequests++;
            }
        }
    }

    /** Чужой populate окна 0…255: колонка готова, когда кубы 0…15 её и соседей +x, +z, +xz загружены */
    private void populateWindows(List<double[]> focus) {
        if (populating) {
            return;
        }
        // Кандидаты проверяются один раз: готовые уходят в очередь
        for (long key : populateCandidates) {
            int cx = (int) (key & 0xFFFFFFFFL), cz = (int) (key >>> 32);
            CubicColumn col = peekColumn(cx, cz);
            if (col != null && !col.populateQueued && !col.chunk.isTerrainPopulated && windowReady(col)) {
                col.populateQueued = true;
                populateReady.add(col);
            }
        }
        populateCandidates.clear();
        if (populateReady.isEmpty()) {
            return;
        }
        // Выгруженные и заселённые — из очереди
        populateReady.removeIf(c -> {
            boolean gone = peekColumn(c.cx, c.cz) != c || c.chunk.isTerrainPopulated;
            c.populateQueued &= !gone;
            return gone;
        });
        // Ближние к игрокам и по взгляду — первыми
        for (CubicColumn col : populateReady) {
            col.populateScore = windowScore(focus, col.cx, col.cz);
        }
        populateReady.sort((a, b) -> Double.compare(a.populateScore, b.populateScore));
        long deadline = System.nanoTime() + POPULATE_BUDGET_NANOS;
        int n = 0;
        while (n < populateReady.size() && System.nanoTime() < deadline) {
            CubicColumn col = populateReady.get(n++);
            col.populateQueued = false;
            // Выгружена или уже заселена — мимо; соседи могли уйти — проверка ещё раз
            if (peekColumn(col.cx, col.cz) == col && !col.chunk.isTerrainPopulated && windowReady(col)) {
                populateWindow(col);
            }
        }
        populateReady.subList(0, n)
            .clear();
    }

    /** Окно колонки и соседей +x, +z, +xz загружено целиком */
    private boolean windowReady(CubicColumn col) {
        return windowLoaded(col) && windowLoaded(peekColumn(col.cx + 1, col.cz))
            && windowLoaded(peekColumn(col.cx, col.cz + 1))
            && windowLoaded(peekColumn(col.cx + 1, col.cz + 1));
    }

    /** Оценка колонки для populate: ближайший к точке куб окна, с учётом взгляда; без точек — 0 */
    private static double windowScore(List<double[]> focus, int cx, int cz) {
        double best = focus.isEmpty() ? 0 : Double.MAX_VALUE;
        for (double[] f : focus) {
            int cy = Math.max(0, Math.min(15, MathHelper.floor_double(f[1]) >> 4));
            best = Math.min(best, ViewOrder.score3d(f[0], f[1], f[2], f[6], f[7], f[8], cx, cy, cz));
        }
        return best;
    }

    private static boolean windowLoaded(CubicColumn col) {
        if (col == null) {
            return false;
        }
        for (int cy = 0; cy < 16; cy++) {
            if (col.get(cy) == null) {
                return false;
            }
        }
        return true;
    }

    /** Ванильный populate колонки (генератор и IWorldGenerator модов) с оградой окна 0…255 */
    public void populateWindow(CubicColumn col) {
        ChunkProviderServer cps = world.theChunkProviderServer;
        populating = true;
        CubicAccess.beginNoLoad();
        try {
            cps.populate(cps, col.cx, col.cz);
        } finally {
            CubicAccess.endNoLoad();
            populating = false;
        }
        col.chunk.isTerrainPopulated = true;
        col.chunk.isModified = true;
        windowPopulates++;
    }

    /** Стенд: колонок в очереди чужого populate */
    public int populateQueue() {
        return populateCandidates.size() + populateReady.size();
    }

    /** Идёт чужой populate окна */
    public boolean isPopulating() {
        return populating;
    }

    /** Высота для чужого populate: поверхность вне окна 0…255 — «нет поверхности» (none), как в пустом мире */
    public int windowHeight(int y, int none) {
        return populating && (y < 0 || y > 255) ? none : y;
    }

    /** C7: идёт чужой populate, а верх столбика (индекс и подсказка генератора) вне окна 0…255 или его нет */
    public boolean surfaceOutsideWindow(CubicColumn col, int x, int z) {
        if (!populating || col == null) {
            return false;
        }
        int[] t = col.skyTops();
        if (t == null) {
            return false;
        }
        int top = t[(z & 15) << 4 | (x & 15)];
        return top == CubicLight.NONE || top < 0 || top > 15;
    }

    /** Исключение чужого генератора в populate: счётчик, в лог один раз на класс */
    public void populateFailed(Object gen, Throwable t) {
        populateErrors++;
        String name = gen == null ? "null"
            : gen.getClass()
                .getName();
        if (populateErrorsLogged.add(name)) {
            StackTraceElement[] st = t.getStackTrace();
            ExtendedHeightMod.LOG.error(
                "Cubic populate: generator {} failed ({}) at {}; skipped, further failures only counted",
                name,
                t,
                st.length > 0 ? st[0] : "?");
        }
    }

    /** Ограда чужого populate: запись вне 0…255 — отброс и счётчик */
    private boolean fencedOut(int y) {
        if (populating && (y < 0 || y > 255)) {
            windowDrops++;
            return true;
        }
        return false;
    }

    /** Смещения коробки (dx, dy, dz) по возрастанию расстояния */
    private static int[] boxOffsets(int h, int v) {
        List<int[]> list = new ArrayList<>();
        for (int dx = -h; dx <= h; dx++) {
            for (int dy = -v; dy <= v; dy++) {
                for (int dz = -h; dz <= h; dz++) {
                    list.add(new int[] { dx, dy, dz });
                }
            }
        }
        list.sort(
            (a, b) -> Integer
                .compare(a[0] * a[0] + a[1] * a[1] + a[2] * a[2], b[0] * b[0] + b[1] * b[1] + b[2] * b[2]));
        int[] out = new int[list.size() * 3];
        for (int i = 0; i < list.size(); i++) {
            System.arraycopy(list.get(i), 0, out, i * 3, 3);
        }
        return out;
    }

    /** Выгрузка кубов дальше (h, v) от всех точек интереса, в пределах бюджета; точки — (x, y, z, …) в блоках */
    public int sweep(List<double[]> focus, int h, int v) {
        ChunkProviderServer cps = world.theChunkProviderServer;
        long deadline = System.nanoTime() + UNLOAD_BUDGET_NANOS;
        int n = 0;
        for (Chunk chunk : new ArrayList<>(cps.loadedChunks)) {
            CubicColumn col = (CubicColumn) ((ICubicChunk) chunk).eh$cubic();
            if (col == null || col.cubeCount() == 0) {
                continue;
            }
            for (Cube cube : col.cubeList()) {
                if (near(focus, cube, h, v) || tickets.holds(cube)) {
                    continue;
                }
                if (unloadCube(col, cube, false)) {
                    n++;
                }
                if (System.nanoTime() > deadline) {
                    return n;
                }
            }
        }
        return n;
    }

    /** Куб в коробке точки: v — общий запас; у игроков (C5) — своя дальность + 1 и окно 0…15 */
    private static boolean near(List<double[]> focus, Cube cube, int h, int v) {
        for (double[] p : focus) {
            int pcx = MathHelper.floor_double(p[0]) >> 4;
            int pcy = MathHelper.floor_double(p[1]) >> 4;
            int pcz = MathHelper.floor_double(p[2]) >> 4;
            boolean player = p.length > 10 && p[10] != 0;
            // C6: у игрока слои впереди по движению тоже держатся
            int dx = cube.cx - pcx, dz = cube.cz - pcz, dy = cube.cy - pcy;
            if (dx < -h - (player ? PlayerCubeMap.leadLo(p[3]) : 0)
                || dx > h + (player ? PlayerCubeMap.leadHi(p[3]) : 0)
                || dz < -h - (player ? PlayerCubeMap.leadLo(p[5]) : 0)
                || dz > h + (player ? PlayerCubeMap.leadHi(p[5]) : 0)) {
                continue;
            }
            int pv = p.length > 9 ? (int) p[9] + 1 : v;
            if (dy >= -pv - (player ? PlayerCubeMap.leadLo(p[4]) : 0)
                && dy <= pv + (player ? PlayerCubeMap.leadHi(p[4]) : 0)) {
                return true;
            }
            if (p.length > 10 && p[10] != 0 && cube.cy >= 0 && cube.cy < 16 && holdsWindow(p, pcy, pv)) {
                return true;
            }
        }
        return false;
    }
    // ---- сводка ----

    public int loadedCubeCount() {
        int n = 0;
        for (Chunk chunk : world.theChunkProviderServer.loadedChunks) {
            CubicColumn col = (CubicColumn) ((ICubicChunk) chunk).eh$cubic();
            if (col != null) {
                n += col.cubeCount();
            }
        }
        return n;
    }

    public String stats() {
        return "loaded " + loadedCubeCount()
            + ", generated "
            + generated
            + ", fromDisk "
            + loadedFromDisk
            + ", unloaded "
            + unloaded
            + ", saved "
            + cubesSaved
            + ", syncLoads "
            + syncLoads
            + ", readUngenerated "
            + readUngenerated
            + ", writeDrops "
            + writeDrops
            + ", noLoadMisses "
            + noLoadMisses
            + ", offThreadReads "
            + offThreadReads.get()
            + ", entityGenerates "
            + entityGenerates
            + ", entityDefers "
            + entityDefers
            + ", spawnRefused "
            + spawnRefused
            + ", spawnPointGenerates "
            + spawnPointGenerates
            + ", tickIndex "
            + tickIndex.size()
            + "/"
            + tickIndex.cubes()
            + ", syncGenerates "
            + syncGenerates
            + ", requested "
            + requested
            + ", pregen "
            + pregenRequests
            + ", windowPopulates "
            + windowPopulates
            + ", windowDrops "
            + windowDrops
            + ", populateErrors "
            + populateErrors
            + "; light: "
            + light.stats()
            + "; ticks: "
            + updates.stats()
            + "; spawn: "
            + spawner.stats()
            + "; tickets: "
            + tickets.stats()
            + "; players: "
            + players.stats()
            + (pipeline == null ? "" : "; pipeline: " + pipeline.stats());
    }
}
