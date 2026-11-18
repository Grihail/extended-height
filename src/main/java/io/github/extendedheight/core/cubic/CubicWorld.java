package io.github.extendedheight.core.cubic;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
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
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityEvent;
import net.minecraftforge.event.world.ChunkDataEvent;

import io.github.extendedheight.ExtendedHeightMod;
import io.github.extendedheight.api.gen.CubeContext;
import io.github.extendedheight.api.gen.CubeEvent;
import io.github.extendedheight.api.gen.CubeHint;
import io.github.extendedheight.api.gen.CubicColumnContext;
import io.github.extendedheight.api.gen.ICubicGenerator;
import io.github.extendedheight.core.ICubicChunk;
import io.github.extendedheight.core.RangeResolver;
import io.github.extendedheight.core.cubic.io.CubicStorage;
import io.github.extendedheight.mixins.early.cubic.WorldServerTicksAccessor;

/** Состояние кубического измерения на сервере: загрузка, генерация (рельеф), сохранение и выгрузка кубов */
public final class CubicWorld {

    /** Вертикальная дальность загрузки вокруг игрока в кубах (не больше горизонтальной) */
    public static volatile int verticalViewDistance = 8;
    /** Бюджет загрузки вокруг игроков за тик */
    private static final long LOAD_BUDGET_NANOS = 10_000_000L;
    /** Бюджет выгрузки за тик */
    private static final long UNLOAD_BUDGET_NANOS = 10_000_000L;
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
    private ICubicGenerator generator;
    private boolean generatorResolved;
    private int ticks;
    /** Смещения коробки вокруг игрока по возрастанию расстояния; ключ — (H, V) */
    private int[] boxOffsets;
    private int boxH = -1, boxV = -1;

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
            g.generateColumn(new CubicColumnContext(world.getSeed(), cx, cz, chunk.getBiomeArray()));
        }
        chunk.isModified = true;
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
        System.arraycopy(data.biomes, 0, chunk.getBiomeArray(), 0, 256);
        chunk.inhabitedTime = data.inhabitedTime;
        chunk.isTerrainPopulated = data.populated;
        col.surface = data.surface;
        col.pending = data.pending;
        col.tileCubes = data.tileCubes;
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
        data.biomes = chunk.getBiomeArray();
        data.inhabitedTime = chunk.inhabitedTime;
        data.lastUpdate = world.getTotalWorldTime();
        data.populated = chunk.isTerrainPopulated;
        data.surface = col.surface;
        data.pending = col.pending;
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
        insert(col, cube, true);
        loadedFromDisk++;
        loadNanos += System.nanoTime() - t0;
        return cube;
    }

    /** Рельеф куба генератором, синхронно (конвейер — C3) */
    Cube generate(CubicColumn col, int cy) {
        long t0 = System.nanoTime();
        Cube cube = new Cube(col.cx, cy, col.cz);
        ICubicGenerator g = generator();
        long seed = world.getSeed();
        if (g != null && g.hint(seed, col.cx, cy, col.cz) != CubeHint.AIR) {
            ExtendedBlockStorage ebs = new ExtendedBlockStorage(cy << 4, hasSky);
            CubeWriter writer = new CubeWriter(ebs);
            long tg = System.nanoTime();
            g.generateCube(new CubeContext(seed, col.cx, cy, col.cz, writer));
            writer.finish();
            terrainNanos += System.nanoTime() - tg;
            if (!ebs.isEmpty()) {
                cube.setStorage(ebs);
            }
        }
        cube.dirty = true;
        if (g != null) {
            g.onCubeAssembled(world, col.cx, cy, col.cz);
        }
        insert(col, cube, false);
        generated++;
        genNanos += System.nanoTime() - t0;
        return cube;
    }

    /** Вставка в мир: таблица и окно, индекс поверхности, затем тайлы, сущности и тики записи */
    private void insert(CubicColumn col, Cube cube, boolean fromDisk) {
        cube.setState(CubeState.LOADED);
        col.put(cube);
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
        MinecraftForge.EVENT_BUS.post(new CubeEvent.Load(world, col.cx, cube.cy, col.cz));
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

    /** Запланированные тики куба по очередям мира (перебор всех тиков; индекс по кубам — C6) */
    private NBTTagList ticksOf(Cube cube, boolean remove) {
        WorldServerTicksAccessor acc = (WorldServerTicksAccessor) world;
        TreeSet tree = acc.eh$tickTree();
        List thisTick = acc.eh$ticksThisTick();
        if ((tree == null || tree.isEmpty()) && (thisTick == null || thisTick.isEmpty())) {
            return null;
        }
        Set hash = acc.eh$tickSet();
        int x0 = cube.cx << 4, y0 = cube.cy << 4, z0 = cube.cz << 4;
        long now = world.getTotalWorldTime();
        NBTTagList out = null;
        for (int pass = 0; pass < 2; pass++) {
            Iterator it = pass == 0 ? (tree == null ? null : tree.iterator())
                : (thisTick == null ? null : thisTick.iterator());
            if (it == null) {
                continue;
            }
            while (it.hasNext()) {
                NextTickListEntry e = (NextTickListEntry) it.next();
                if (e.xCoord < x0 || e.xCoord >= x0 + 16
                    || e.yCoord < y0
                    || e.yCoord >= y0 + 16
                    || e.zCoord < z0
                    || e.zCoord >= z0 + 16) {
                    continue;
                }
                if (remove) {
                    hash.remove(e);
                    it.remove();
                }
                NBTTagCompound t = new NBTTagCompound();
                t.setInteger("i", Block.getIdFromBlock(e.func_151351_a()));
                t.setInteger("x", e.xCoord);
                t.setInteger("y", e.yCoord);
                t.setInteger("z", e.zCoord);
                t.setInteger("t", (int) (e.scheduledTime - now));
                t.setInteger("p", e.priority);
                if (out == null) {
                    out = new NBTTagList();
                }
                out.appendTag(t);
            }
        }
        return out;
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
        boolean hasTiles = false;
        for (TileEntity te : col.chunk.chunkTileEntityMap.values()) {
            if (te.yCoord >> 4 == cube.cy) {
                hasTiles = true;
                break;
            }
        }
        WorldServerTicksAccessor acc = (WorldServerTicksAccessor) world;
        boolean worldTicks = acc.eh$tickTree() != null && !acc.eh$tickTree()
            .isEmpty();
        if (cube.dirty || leaving != null || hasTiles || worldTicks || cube.masksStale) {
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
        Cube c = col.get(cy);
        if (c == null) {
            c = loadForAccess(col, cy);
        }
        return c == null ? null : c.storage();
    }

    /** Хранилище для записи meta или блока: LOAD; несгенерированный — отброс */
    ExtendedBlockStorage sectionWrite(CubicColumn col, int cy) {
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
    boolean prepareSetBlock(CubicColumn col, int y, Block block) {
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
        return true;
    }

    /** Перед setLightValue: свет пишется только в загруженный куб с хранилищем (пустые кубы — C4) */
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
        if (cube == null) {
            cube = loadFromDisk(col, cy);
            if (cube == null) {
                entityGenerates++;
                cube = generate(col, cy);
            }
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

    // ---- тик: коробка вокруг игроков и выгрузка ----

    void tick() {
        if (world.levelSaving) {
            return;
        }
        ticks++;
        List players = world.playerEntities;
        int h = MinecraftServer.getServer() == null ? 8
            : MinecraftServer.getServer()
                .getConfigurationManager()
                .getViewDistance();
        int v = Math.min(verticalViewDistance, h);
        if (!players.isEmpty()) {
            loadAroundPlayers(players, h, v);
        }
        if (ticks % 20 == 0) {
            sweep(players, h + 1, v + 1);
        }
    }

    private void loadAroundPlayers(List players, int h, int v) {
        if (boxOffsets == null || boxH != h || boxV != v) {
            boxOffsets = boxOffsets(h, v);
            boxH = h;
            boxV = v;
        }
        long deadline = System.nanoTime() + LOAD_BUDGET_NANOS;
        for (Object o : players) {
            Entity p = (Entity) o;
            int pcx = MathHelper.floor_double(p.posX) >> 4;
            int pcy = MathHelper.floor_double(p.posY) >> 4;
            int pcz = MathHelper.floor_double(p.posZ) >> 4;
            for (int i = 0; i < boxOffsets.length; i += 3) {
                int cy = pcy + boxOffsets[i + 1];
                if (!isValidCubeY(cy)) {
                    continue;
                }
                int cx = pcx + boxOffsets[i], cz = pcz + boxOffsets[i + 2];
                CubicColumn col = peekColumn(cx, cz);
                if (col != null && col.get(cy) != null) {
                    continue;
                }
                if (System.nanoTime() > deadline) {
                    return;
                }
                if (col == null) {
                    col = column(cx, cz);
                }
                if (col != null) {
                    provideCube(col, cy);
                }
            }
        }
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

    /** Выгрузка кубов дальше (h, v) от всех игроков, в пределах бюджета */
    public int sweep(List players, int h, int v) {
        ChunkProviderServer cps = world.theChunkProviderServer;
        long deadline = System.nanoTime() + UNLOAD_BUDGET_NANOS;
        int n = 0;
        for (Chunk chunk : new ArrayList<>(cps.loadedChunks)) {
            CubicColumn col = (CubicColumn) ((ICubicChunk) chunk).eh$cubic();
            if (col == null || col.cubeCount() == 0) {
                continue;
            }
            for (Cube cube : col.cubeList()) {
                if (nearPlayer(players, cube, h, v)) {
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

    private static boolean nearPlayer(List players, Cube cube, int h, int v) {
        for (Object o : players) {
            Entity p = (Entity) o;
            int pcx = MathHelper.floor_double(p.posX) >> 4;
            int pcy = MathHelper.floor_double(p.posY) >> 4;
            int pcz = MathHelper.floor_double(p.posZ) >> 4;
            if (Math.abs(cube.cx - pcx) <= h && Math.abs(cube.cz - pcz) <= h && Math.abs(cube.cy - pcy) <= v) {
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
            + entityGenerates;
    }
}
