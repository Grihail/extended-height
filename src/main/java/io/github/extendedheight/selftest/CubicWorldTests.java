package io.github.extendedheight.selftest;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

import net.minecraft.block.Block;
import net.minecraft.entity.passive.EntityPig;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraftforge.common.DimensionManager;

import io.github.extendedheight.api.ExtendedHeight;
import io.github.extendedheight.api.gen.CubeContext;
import io.github.extendedheight.api.gen.CubeHint;
import io.github.extendedheight.api.gen.CubicWorlds;
import io.github.extendedheight.api.gen.ICubicGenerator;
import io.github.extendedheight.core.ICubicTableHolder;
import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.RangeResolver;
import io.github.extendedheight.core.SectionBlocks;
import io.github.extendedheight.core.cubic.Cube;
import io.github.extendedheight.core.cubic.CubeWriter;
import io.github.extendedheight.core.cubic.CubicColumn;
import io.github.extendedheight.core.cubic.CubicWorld;
import io.github.extendedheight.core.cubic.io.CubicStorage;
import io.github.extendedheight.core.cubic.io.EhRegionFile;
import io.github.extendedheight.selftest.bench2048.RootsCubicWorldProvider;

/** Фаза cubic (C2): мир «корни∞» 4264 на сервере — генерация, сохранение, выгрузка, загрузка, сущности, счётчики */
final class CubicWorldTests {

    static final int DIM = 4264;
    /** Полуразмер коробки: 17×17×17 кубов */
    private static final int R = 8;
    /** Колонка-якорь: без неё выгрузка последней колонки выгружает измерение */
    private static final int KEEP = -1000;

    private final SelfTest t;
    private final MinecraftServer server;

    CubicWorldTests(SelfTest t, MinecraftServer server) {
        this.t = t;
        this.server = server;
    }

    /** Pre-init: измерение 4264 и запрос кубического режима */
    static void preInit() {
        DimensionManager.registerProviderType(DIM, RootsCubicWorldProvider.class, false);
        DimensionManager.registerDimension(DIM, DIM);
        CubicWorlds.registerCubic(DIM);
    }

    void run() throws Exception {
        WorldServer w = server.worldServerForDimension(DIM);
        CubicWorld cw = (CubicWorld) ((ICubicWorld) w).eh$cubic();
        t.check("dim " + DIM + " is cubic", CubicWorlds.isCubic(w) && cw != null, cw);
        if (cw == null) {
            return;
        }
        t.check(
            "cubic world exposes the vanilla window range 0..255",
            ExtendedHeight.getRange(w)
                .isVanilla(),
            ExtendedHeight.getRange(w));
        t.check(
            "level.dat cubic table has dim " + DIM,
            ((ICubicTableHolder) RangeResolver.rootInfo(w.getWorldInfo())).eh$getCubicTable()
                .isCubic(DIM),
            ((ICubicTableHolder) RangeResolver.rootInfo(w.getWorldInfo())).eh$getCubicTable());
        t.check("overworld stays non-cubic", !CubicWorlds.isCubic(server.worldServerForDimension(0)), "cubic");
        t.check("eh-cubic/cubic.dat written", new File(cw.storage().root, "cubic.dat").isFile(), cw.storage().root);
        ChunkProviderServer cps = w.theChunkProviderServer;
        w.getChunkFromChunkCoords(KEEP, KEEP);

        int side = 2 * R + 1, total = side * side * side;
        // ---- 0. рельеф без мира: прогрев, порядок обхода не влияет на блоки ----
        orderIndependence(w, side, total);
        // ---- 1. генерация коробки ----
        long usedBefore = usedHeap();
        long gen0 = cw.generated, genNs0 = cw.genNanos, terrainNs0 = cw.terrainNanos;
        long t0 = System.nanoTime();
        long[] hashes = new long[total];
        int nonEmpty = 0;
        for (int i = 0; i < total; i++) {
            int[] p = pos(i, side);
            Cube c = cw.provideCube(p[0], p[1], p[2]);
            if (c != null && c.storage() != null) {
                nonEmpty++;
            }
        }
        double genWallMs = (System.nanoTime() - t0) / 1e6;
        long usedGen = usedHeap();
        t.check(
            "box " + side + "^3 generated (" + total + " cubes)",
            cw.generated - gen0 == total && cw.loadedCubeCount() >= total,
            cw.stats());
        double genMsPerCube = (cw.genNanos - genNs0) / 1e6 / total;
        double terrainMsPerCube = (cw.terrainNanos - terrainNs0) / 1e6 / total;
        long estimate = estimateBytes(cw);
        for (int i = 0; i < total; i++) {
            int[] p = pos(i, side);
            hashes[i] = hash(cw.peekCube(p[0], p[1], p[2]));
        }
        long heights = heightsHash(cw);
        // Образцы блоков слоя cx = +R: его кубы потом выгружаются и читаются через getBlock
        Random rand = new Random(4264);
        int samples = 300;
        int[][] sample = new int[samples][];
        for (int i = 0; i < samples; i++) {
            int x = (R << 4) + rand.nextInt(16), y = (-R << 4) + rand.nextInt(side << 4),
                z = (-R << 4) + rand.nextInt(side << 4);
            Block b = CubicWorlds.peekBlock(w, x, y, z);
            sample[i] = new int[] { x, y, z, Block.getIdFromBlock(b), CubicWorlds.peekMeta(w, x, y, z) };
        }

        // ---- 2. сохранение и выгрузка ванильным путём колонок ----
        long saved0 = cw.cubesSaved, snap0 = cw.snapshotNanos;
        CubicStorage st = cw.storage();
        long rec0 = st.recordsWritten.get(), wr0 = st.writeNanos.get();
        cps.unloadAllChunks();
        cps.loadChunk(KEEP, KEEP);
        for (int guard = 0; guard < 1000 && cps.getLoadedChunkCount() > 1; guard++) {
            cps.unloadQueuedChunks();
        }
        long savedCubes = cw.cubesSaved - saved0;
        double snapMsPerCube = (cw.snapshotNanos - snap0) / 1e6 / Math.max(1, savedCubes);
        t.check(
            "all columns and cubes unloaded through the vanilla column path",
            cps.getLoadedChunkCount() == 1 && cw.loadedCubeCount() == 0,
            cps.getLoadedChunkCount() + " columns, " + cw.loadedCubeCount() + " cubes");
        t.check("every generated cube saved once on unload", savedCubes == total, savedCubes);
        long tf = System.nanoTime();
        st.flush();
        double flushMs = (System.nanoTime() - tf) / 1e6;
        long records = st.recordsWritten.get() - rec0;
        double writeMsPerRecord = (st.writeNanos.get() - wr0) / 1e6 / Math.max(1, records);
        long diskBytes = dirBytes(new File(st.root, "cubes"));
        cw.reopenStorage();
        int[] types = tableTypes(new File(st.root, "cubes"));
        long usedEmpty = usedHeap();

        // ---- 3. загрузка с диска: хеши те же ----
        long load0 = cw.loadedFromDisk, loadNs0 = cw.loadNanos, gen1 = cw.generated;
        int missing = 0, mismatched = 0;
        for (int i = 0; i < total; i++) {
            int[] p = pos(i, side);
            Cube c = cw.loadCube(p[0], p[1], p[2]);
            if (c == null) {
                missing++;
            } else if (hash(c) != hashes[i]) {
                mismatched++;
            }
        }
        long usedLoaded = usedHeap();
        double loadMsPerCube = (cw.loadNanos - loadNs0) / 1e6 / Math.max(1, cw.loadedFromDisk - load0);
        t.check(
            "box reloaded from disk without generation",
            missing == 0 && cw.generated == gen1 && cw.loadedFromDisk - load0 == total,
            "missing " + missing + ", " + cw.stats());
        t.check("cube hashes equal after save, unload, reopen and load", mismatched == 0, mismatched + " differ");
        t.check(
            "column heightMap (window view of the surface index) equal after reload",
            heightsHash(cw) == heights,
            "differs");

        // ---- 4. getBlock за краем загруженного ----
        CubicColumn[] layer = new CubicColumn[side];
        for (int dz = -R; dz <= R; dz++) {
            CubicColumn col = cw.peekColumn(R, dz);
            for (int dy = -R; dy <= R; dy++) {
                Cube c = col.get(dy);
                if (c != null) {
                    cw.unloadCube(col, c, false);
                }
            }
        }
        long sync0 = cw.syncLoads;
        Set<Long> touched = new HashSet<>();
        int wrong = 0;
        for (int[] s : sample) {
            Block b = w.getBlock(s[0], s[1], s[2]);
            int meta = w.getBlockMetadata(s[0], s[1], s[2]);
            if (Block.getIdFromBlock(b) != s[3] || meta != s[4]) {
                wrong++;
            }
            touched.add(((long) (s[1] >> 4) << 32) ^ (s[2] >> 4));
        }
        long syncLoads = cw.syncLoads - sync0;
        t.check(
            "getBlock in unloaded cubes loads them from disk synchronously (syncLoads = cubes touched)",
            syncLoads == touched.size() && wrong == 0,
            "syncLoads " + syncLoads + ", cubes " + touched.size() + ", wrong blocks " + wrong);
        long ung0 = cw.readUngenerated;
        int notAir = 0, created = 0;
        for (int i = 0; i < 200; i++) {
            int x = (20 << 4) + rand.nextInt(20 << 4), y = rand.nextInt(4000) - 2000, z = rand.nextInt(320) - 160;
            if (w.getBlock(x, y, z) != Blocks.air) {
                notAir++;
            }
            if (cw.peekCube(x >> 4, y >> 4, z >> 4) != null) {
                created++;
            }
        }
        long ung = cw.readUngenerated - ung0;
        t.check(
            "getBlock in ungenerated cubes gives air and counts readUngenerated, creates no cube",
            ung == 200 && notAir == 0 && created == 0,
            "readUngenerated " + ung + ", not air " + notAir + ", created " + created);

        // ---- 5. сущность и тайл на y = 5000 и y = -5000 ----
        int ex = 40, ez = 40;
        for (int y : new int[] { 5000, -5000 }) {
            cw.provideCube(ex >> 4, y >> 4, ez >> 4);
            cw.provideCube(ex >> 4, (y + 1) >> 4, ez >> 4);
            boolean placed = w.setBlock(ex, y, ez, Blocks.chest, 0, 3);
            TileEntity te = w.getTileEntity(ex, y, ez);
            if (te instanceof TileEntityChest) {
                ((TileEntityChest) te).setInventorySlotContents(0, new ItemStack(Items.diamond, y > 0 ? 7 : 11));
                te.markDirty();
            }
            EntityPig pig = new EntityPig(w);
            pig.setLocationAndAngles(ex + 0.5, y + 1, ez + 0.5, 0, 0);
            pig.setCustomNameTag("eh" + y);
            boolean spawned = w.spawnEntityInWorld(pig);
            t.check(
                "chest and pig placed at y = " + y,
                placed && te instanceof TileEntityChest && spawned && pig.chunkCoordY == ((y + 1) >> 4),
                "placed " + placed + ", tile " + te + ", spawned " + spawned + ", chunkCoordY " + pig.chunkCoordY);
        }
        cps.unloadChunksIfNotNearSpawn(ex >> 4, ez >> 4);
        for (int guard = 0; guard < 100 && cps.chunkExists(ex >> 4, ez >> 4); guard++) {
            cps.unloadQueuedChunks();
        }
        t.check("entity column unloaded", !cps.chunkExists(ex >> 4, ez >> 4), "still loaded");
        cw.storage()
            .flush();
        cw.reopenStorage();
        for (int y : new int[] { 5000, -5000 }) {
            Block b = w.getBlock(ex, y, ez);
            TileEntity te = w.getTileEntity(ex, y, ez);
            ItemStack stack = te instanceof TileEntityChest ? ((TileEntityChest) te).getStackInSlot(0) : null;
            List pigs = w.getEntitiesWithinAABB(
                EntityPig.class,
                AxisAlignedBB.getBoundingBox(ex - 2, y - 2, ez - 2, ex + 3, y + 4, ez + 3));
            String name = pigs.size() == 1 ? ((EntityPig) pigs.get(0)).getCustomNameTag() : "-";
            t.check(
                "chest with items and named pig survive unload and load at y = " + y,
                b == Blocks.chest && stack != null
                    && stack.getItem() == Items.diamond
                    && stack.stackSize == (y > 0 ? 7 : 11)
                    && pigs.size() == 1
                    && ("eh" + y).equals(name),
                "block " + b + ", stack " + stack + ", pigs " + pigs.size() + " " + name);
        }

        // ---- 6. setBlock в несгенерированный куб ----
        int far = 100000;
        long drops0 = cw.writeDrops;
        boolean set = w.setBlock(ex, far, ez, Blocks.stone, 0, 3);
        boolean meta = w.setBlockMetadataWithNotify(ex, far + 1, ez, 3, 3);
        cw.storage()
            .flush();
        CubicStorage.Status onDisk = cw.storage()
            .readCube(ex >> 4, far >> 4, ez >> 4).status;
        t.check(
            "setBlock into an ungenerated cube is dropped and counted, nothing is created",
            !set && !meta
                && cw.writeDrops - drops0 == 2
                && cw.peekCube(ex >> 4, far >> 4, ez >> 4) == null
                && onDisk == CubicStorage.Status.ABSENT,
            "set " + set + ", meta " + meta + ", writeDrops +" + (cw.writeDrops - drops0) + ", on disk " + onDisk);

        // ---- 7. выгрузка без игроков тиковым проходом ----
        for (int guard = 0; guard < 1000 && cw.sweep(Collections.emptyList(), R + 1, R + 1) > 0; guard++) {
            // пусто
        }
        t.check("sweep without players unloads every cube", cw.loadedCubeCount() == 0, cw.loadedCubeCount());
        t.check(
            "no region files in the cubic dimension",
            !RangeResolver.hasSavedChunks(new File(cw.dimensionDir, "region")),
            new File(cw.dimensionDir, "region"));

        // ---- отчёт ----
        double mbGen = (usedGen - usedBefore) / 1048576.0 / (total / 1000.0);
        double mbLoaded = (usedLoaded - usedEmpty) / 1048576.0 / (total / 1000.0);
        t.info("cubic: " + cw.stats());
        t.info(
            String.format(
                Locale.ROOT,
                "cubic: box %d cubes, %d non-empty; generation wall %.1f ms; flush %.1f ms for %d records; disk %d bytes"
                    + " (%.0f per cube)",
                total,
                nonEmpty,
                genWallMs,
                flushMs,
                records,
                diskBytes,
                diskBytes / (double) total));
        t.benchLine(String.format(Locale.ROOT, "cubic gen_ms_per_cube %.4f", genMsPerCube));
        t.benchLine(String.format(Locale.ROOT, "cubic gen_terrain_ms_per_cube %.4f", terrainMsPerCube));
        t.benchLine(
            String.format(
                Locale.ROOT,
                "cubic heap_mb_per_1000_cubes_estimate %.2f",
                estimate / 1048576.0 / (total / 1000.0)));
        t.benchLine(String.format(Locale.ROOT, "cubic save_main_ms_per_cube %.4f", snapMsPerCube));
        t.benchLine(String.format(Locale.ROOT, "cubic save_io_ms_per_cube %.4f", writeMsPerRecord));
        t.benchLine(String.format(Locale.ROOT, "cubic load_ms_per_cube %.4f", loadMsPerCube));
        t.benchLine(String.format(Locale.ROOT, "cubic heap_mb_per_1000_cubes_generated %.2f", mbGen));
        t.benchLine(String.format(Locale.ROOT, "cubic heap_mb_per_1000_cubes_loaded %.2f", mbLoaded));
        t.benchLine(String.format(Locale.ROOT, "cubic non_empty_share %.3f", nonEmpty / (double) total));
        t.benchLine(
            String.format(
                Locale.ROOT,
                "cubic disk_bytes_per_cube %.0f disk_bytes_per_nonempty_cube %.0f",
                diskBytes / (double) total,
                diskBytes / (double) Math.max(1, nonEmpty)));
        t.benchLine(
            String.format(
                Locale.ROOT,
                "cubic table_empty %d table_inline %d table_records %d inline_share %.3f",
                types[EhRegionFile.T_EMPTY],
                types[EhRegionFile.T_INLINE],
                types[EhRegionFile.T_RECORD],
                types[EhRegionFile.T_INLINE] / (double) total));
    }

    /** Записи оглавлений всех файлов кубов по типам */
    private static int[] tableTypes(File dir) throws java.io.IOException {
        int[] sum = new int[4];
        File[] files = dir.listFiles();
        for (File f : files == null ? new File[0] : files) {
            String[] p = f.getName()
                .split("\\.");
            EhRegionFile r = EhRegionFile.open(
                f,
                EhRegionFile.Kind.CUBES,
                Integer.parseInt(p[1]),
                Integer.parseInt(p[2]),
                Integer.parseInt(p[3]));
            int[] c = r.typeCounts();
            r.close();
            for (int i = 0; i < 4; i++) sum[i] += c[i];
        }
        return sum;
    }

    /** Рельеф кубов коробки вне мира: по колонкам и вразброс — те же хеши; мс на куб для обоих порядков */
    private void orderIndependence(WorldServer w, int side, int total) {
        ICubicGenerator g = (ICubicGenerator) w.theChunkProviderServer.currentChunkProvider;
        long seed = w.getSeed();
        // Прогрев JIT на другой коробке
        for (int i = 0; i < total; i++) {
            int[] p = pos(i, side);
            detached(g, seed, p[0] + 1000, p[1], p[2]);
        }
        long[] byColumn = new long[total];
        detachedNanos = 0;
        for (int i = 0; i < total; i++) {
            int[] p = pos(i, side);
            byColumn[i] = detached(g, seed, p[0], p[1], p[2]);
        }
        double columnMs = detachedNanos / 1e6 / total;
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < total; i++) {
            order.add(i);
        }
        Collections.shuffle(order, new Random(42));
        int differ = 0;
        detachedNanos = 0;
        for (int i : order) {
            int[] p = pos(i, side);
            if (detached(g, seed, p[0], p[1], p[2]) != byColumn[i]) {
                differ++;
            }
        }
        double shuffledMs = detachedNanos / 1e6 / total;
        t.check("terrain of a cube does not depend on generation order (column vs shuffled)", differ == 0, differ);
        t.benchLine(String.format(Locale.ROOT, "cubic terrain_ms_per_cube_column_order %.4f", columnMs));
        t.benchLine(String.format(Locale.ROOT, "cubic terrain_ms_per_cube_shuffled %.4f", shuffledMs));
    }

    /** Время только вызова генератора в detached */
    private static long detachedNanos;

    /** Куб генератором в отдельное хранилище, хеш */
    private static long detached(ICubicGenerator g, long seed, int cx, int cy, int cz) {
        if (g.hint(seed, cx, cy, cz) == CubeHint.AIR) {
            return 0x5EEDL;
        }
        ExtendedBlockStorage ebs = new ExtendedBlockStorage(cy << 4, true);
        CubeWriter writer = new CubeWriter(ebs);
        long t0 = System.nanoTime();
        g.generateCube(new CubeContext(seed, cx, cy, cz, writer));
        writer.finish();
        detachedNanos += System.nanoTime() - t0;
        Cube c = new Cube(cx, cy, cz);
        if (!ebs.isEmpty()) {
            c.setStorage(ebs);
        }
        return hash(c);
    }

    /** i-й куб коробки: (cx, cy, cz) от -R до R */
    private static int[] pos(int i, int side) {
        // cy быстрее всего: колонка снизу вверх, как идёт кэш узлов RootsDensity
        return new int[] { i / side % side - R, i % side - R, i / (side * side) - R };
    }

    /** Хеш блоков, meta и света куба; пустой куб — свой */
    private static long hash(Cube c) {
        if (c == null) {
            return -1;
        }
        ExtendedBlockStorage e = c.storage();
        if (e == null) {
            return 0x5EEDL;
        }
        long h = 0xcbf29ce484222325L;
        h = mix(h, SectionBlocks.lsb(e));
        NibbleArray msb = SectionBlocks.msb(e);
        h = mix(h, msb == null ? null : msb.data);
        h = mix(h, SectionBlocks.meta(e).data);
        h = mix(h, e.getBlocklightArray().data);
        h = mix(h, e.getSkylightArray() == null ? null : e.getSkylightArray().data);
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

    /** Хеш heightMap колонок коробки */
    private static long heightsHash(CubicWorld cw) {
        long h = 17;
        for (int x = -R; x <= R; x++) {
            for (int z = -R; z <= R; z++) {
                CubicColumn col = cw.peekColumn(x, z);
                Chunk chunk = col == null ? null : col.chunk;
                if (chunk == null) {
                    return 0;
                }
                for (int v : chunk.heightMap) {
                    h = h * 31 + v;
                }
            }
        }
        return h;
    }

    /** Занятая куча после сборок мусора, пока число не перестанет падать */
    private static long usedHeap() throws InterruptedException {
        Runtime rt = Runtime.getRuntime();
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 8; i++) {
            System.gc();
            Thread.sleep(50);
            long used = rt.totalMemory() - rt.freeMemory();
            if (used >= best - (best >> 8)) {
                return Math.min(best, used);
            }
            best = Math.min(best, used);
        }
        return best;
    }

    /** Нижняя оценка памяти загруженных кубов: массивы хранилищ и объекты (без колонок) */
    private static long estimateBytes(CubicWorld cw) {
        long n = 0;
        for (Chunk chunk : cw.world.theChunkProviderServer.loadedChunks) {
            CubicColumn col = (CubicColumn) ((io.github.extendedheight.core.ICubicChunk) chunk).eh$cubic();
            if (col == null) {
                continue;
            }
            for (Cube c : col.cubeList()) {
                // Объект куба, две маски, список сущностей
                n += 96 + 2 * 48 + 24;
                ExtendedBlockStorage e = c.storage();
                if (e != null) {
                    n += 48 + 16 + 4096;
                    n += 3 * (24 + 16 + 2048);
                    if (SectionBlocks.msb(e) != null) {
                        n += 24 + 16 + 2048;
                    }
                }
            }
        }
        return n;
    }

    private static long dirBytes(File dir) {
        long n = 0;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                n += f.length();
            }
        }
        return n;
    }
}
