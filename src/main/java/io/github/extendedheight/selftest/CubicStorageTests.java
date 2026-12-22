package io.github.extendedheight.selftest;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagDouble;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraft.world.storage.WorldInfo;

import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.core.CubicTable;
import io.github.extendedheight.core.ICubicTableHolder;
import io.github.extendedheight.core.IHeightTableHolder;
import io.github.extendedheight.core.SectionBlocks;
import io.github.extendedheight.core.cubic.ColumnData;
import io.github.extendedheight.core.cubic.Cube;
import io.github.extendedheight.core.cubic.CubeNbt;
import io.github.extendedheight.core.cubic.CubicLimits;
import io.github.extendedheight.core.cubic.SurfaceIndex;
import io.github.extendedheight.core.cubic.io.CubeCodec;
import io.github.extendedheight.core.cubic.io.CubicStorage;
import io.github.extendedheight.core.cubic.io.EhRegionFile;

/** C1 и формат v2: кодек куба, файлы областей, индекс поверхности, level.dat, замер (фаза cubic-io) */
final class CubicStorageTests {

    /** SHA-256 level.dat мира 2048 без LastPlayed, снятый кодом до C1 (e6abcfa) */
    static final String LEVEL_DAT_2048_SHA256 = "54cab19b1fa0f3b797fe37c909b86603b9d4e1f512e8008aae0228a14b8ba79e";

    private final SelfTest t;
    private final Random rand = new Random(20261118L);

    CubicStorageTests(SelfTest t) {
        this.t = t;
    }

    // ---- круг NBT (входит в -Quick) ----

    /** Куб и колонка → NBT → байты → NBT → куб: всё совпадает */
    void nbtRoundTrip() throws IOException {
        int bad = 0, total = 0;
        String first = null;
        for (int kind = 0; kind < 4; kind++) {
            for (int n = 0; n < 8; n++) {
                Cube c = makeCube(kind, rand.nextInt(64) - 32, rand.nextInt(4096) - 2048, rand.nextInt(64) - 32);
                Cube back = CubeNbt.readCube(viaBytes(CubeNbt.writeCube(c, true)), c.cx, c.cy, c.cz, true);
                total++;
                String diff = diff(c, back);
                if (diff != null) {
                    bad++;
                    if (first == null) first = "kind " + kind + ": " + diff;
                }
            }
        }
        t.check(
            "cubic: cube NBT round trip (" + total + " cubes: empty, stone, noise+Add, lists)",
            bad == 0,
            bad + " differ, first: " + first);

        Cube noSky = makeCube(2, 1, -3, 2);
        Cube backNoSky = CubeNbt.readCube(viaBytes(CubeNbt.writeCube(noSky, false)), 1, -3, 2, false);
        t.check(
            "cubic: cube NBT round trip without sky",
            backNoSky.storage() != null && backNoSky.storage()
                .getSkylightArray() == null
                && java.util.Arrays.equals(
                    SectionBlocks.lsb(noSky.storage()),
                    SectionBlocks.lsb(backNoSky.storage()))
                && java.util.Arrays.equals(
                    noSky.storage()
                        .getBlocklightArray().data,
                    backNoSky.storage()
                        .getBlocklightArray().data),
            backNoSky);

        ColumnData col = makeColumn(-7, 12);
        ColumnData colBack = CubeNbt.readColumn(viaBytes(CubeNbt.writeColumn(col)), -7, 12);
        String cd = diff(col, colBack);
        t.check("cubic: column NBT round trip (biomes, surface index, Level, pending)", cd == null, cd);
        codecRoundTrip();
        wideRoundTrip();
    }

    /** Старшие части id и метаданных: с EndlessIDs возвращаются, без него их блоки — воздух */
    private void wideRoundTrip() throws IOException {
        String[] keys = { "AddHigh", "AddTop", "DataHigh", "DataTop" };
        int bad = 0, total = 0;
        String first = null;
        for (int n = 1; n < 16; n++) {
            Cube c = makeCube(2, n, -n, 3);
            NBTTagCompound nbt = CubeNbt.writeCube(c, true);
            byte[][] parts = new byte[4][];
            for (int k = 0; k < 4; k++) {
                if ((n >> k & 1) != 0) {
                    parts[k] = new byte[SectionBlocks.widePartLength(k)];
                    // Половина куба с большими id, половина без них
                    byte[] half = new byte[parts[k].length / 2];
                    rand.nextBytes(half);
                    System.arraycopy(half, 0, parts[k], 0, half.length);
                    nbt.setByteArray(keys[k], parts[k]);
                }
            }
            boolean inlined = CubeCodec.inlineEntry(nbt) != 0;
            Cube back = CubeNbt.readCube(CubeCodec.decode(CubeCodec.encode(nbt)), n, -n, 3, true);
            NBTTagCompound again = CubeNbt.writeCube(back, true);
            String d = inlined ? "inlined" : null;
            for (int i = 0; i < 4096 && d == null; i++) {
                int high = nibble(parts[0], i) << 12 | (parts[1] == null ? 0 : (parts[1][i] & 255) << 16);
                int was = SectionBlocks.id(c.storage(), i) | high;
                int want = SectionBlocks.extendedIds() || high == 0 ? was : 0;
                int got = SectionBlocks.id(back.storage(), i);
                if (got != want) d = "id at " + i + ": " + got + ", expected " + want;
            }
            for (int k = 0; k < 4 && d == null; k++) {
                byte[] kept = again.hasKey(keys[k], 7) ? again.getByteArray(keys[k]) : null;
                if (!java.util.Arrays.equals(kept, SectionBlocks.extendedIds() ? parts[k] : null)) d = keys[k];
            }
            total++;
            if (d != null) {
                bad++;
                if (first == null) first = "parts " + n + ": " + d;
            }
        }
        t.check(
            "cubic: ids above 4095 and wide metadata " + (SectionBlocks.extendedIds() ? "round trip" : "are read as air")
                + " ("
                + total
                + " cubes)",
            bad == 0,
            bad + " differ, first: " + first);

        ColumnData col = makeColumn(3, 4);
        for (int i = 0; i < 256; i++) {
            col.biomes[i] = SectionBlocks.packBiome(i * 7);
        }
        col.biomes[5] = -1;
        ColumnData back = CubeNbt.readColumn(viaBytes(CubeNbt.writeColumn(col)), 3, 4);
        t.check("cubic: column biomes round trip", java.util.Arrays.equals(col.biomes, back.biomes), "differ");
    }

    private static int nibble(byte[] a, int i) {
        return a == null ? 0 : a[i >> 1] >> ((i & 1) << 2) & 15;
    }

    /** Кодек v2: палитра и свет туда-обратно; однородные кубы — в записи оглавления */
    private void codecRoundTrip() throws IOException {
        int bad = 0, total = 0, inlined = 0;
        String first = null;
        for (int kind = 0; kind < 4; kind++) {
            for (int n = 0; n < 8; n++) {
                Cube c = makeCube(kind, rand.nextInt(64) - 32, rand.nextInt(4096) - 2048, rand.nextInt(64) - 32);
                if (c.isTrivial()) continue;
                NBTTagCompound nbt = CubeNbt.writeCube(c, true);
                long inline = CubeCodec.inlineEntry(nbt);
                NBTTagCompound back = inline != 0 ? CubeCodec.fromInline(inline)
                    : CubeCodec.decode(CubeCodec.encode(nbt));
                if (inline != 0) inlined++;
                total++;
                String d = diff(c, CubeNbt.readCube(back, c.cx, c.cy, c.cz, true));
                if (d != null) {
                    bad++;
                    if (first == null) first = "kind " + kind + ": " + d;
                }
            }
        }
        t.check(
            "cubic: cube codec v2 round trip (" + total + " cubes, " + inlined + " uniform in the table entry)",
            bad == 0 && inlined == 8,
            bad + " differ, first: " + first + ", inlined " + inlined);

        // Однородные варианты: id > 255 с Add, без неба, весь свет 15, грани, вода с meta
        int ubad = 0;
        String ufirst = null;
        int[][] variants = { { 1, 0, 1, 0, 0 }, { 300, 5, 1, 1, 0x15 }, { 9, 7, 0, 1, 0 }, { 0, 0, 1, 0, 0x3F },
            { 4095, 15, 1, 1, 1 } };
        for (int[] v : variants) {
            boolean sky = v[2] != 0;
            Cube c = uniformCube(v[0], v[1], sky, v[3] != 0, 3, -7, 5);
            c.lightEdges = v[4];
            c.skyStale = v[4] == 1;
            NBTTagCompound nbt = CubeNbt.writeCube(c, sky);
            long inline = CubeCodec.inlineEntry(nbt);
            String d = inline == 0 ? "not inlined"
                : diff(c, CubeNbt.readCube(CubeCodec.fromInline(inline), 3, -7, 5, sky));
            NBTTagCompound viaData = CubeCodec.decode(CubeCodec.encode(nbt));
            if (d == null) d = diff(c, CubeNbt.readCube(viaData, 3, -7, 5, sky));
            if (d != null) {
                ubad++;
                if (ufirst == null) ufirst = "id " + v[0] + ": " + d;
            }
        }
        // Куб с тайлом не однородный, даже если блоки одни
        Cube withTile = uniformCube(1, 0, true, false, 0, 0, 0);
        withTile.tileEntities = makeCube(3, 0, 0, 0).tileEntities;
        boolean tileKept = CubeCodec.inlineEntry(CubeNbt.writeCube(withTile, true)) == 0;
        t.check(
            "cubic: uniform cubes (Add, no sky, light 15, light edges) fit the table entry and come back",
            ubad == 0 && tileKept,
            ubad + " differ, first: " + ufirst + ", cube with a tile inlined: " + !tileKept);
    }

    /** Куб из одного блока со светом 0 или 15 */
    private static Cube uniformCube(int id, int meta, boolean sky, boolean light15, int cx, int cy, int cz) {
        Cube c = new Cube(cx, cy, cz);
        ExtendedBlockStorage ebs = new ExtendedBlockStorage(cy << 4, sky);
        java.util.Arrays.fill(SectionBlocks.lsb(ebs), (byte) id);
        if (id > 255) {
            java.util.Arrays.fill(SectionBlocks.createMsb(ebs).data, (byte) ((id >> 8) * 0x11));
        }
        java.util.Arrays.fill(SectionBlocks.meta(ebs).data, (byte) (meta * 0x11));
        if (light15) {
            java.util.Arrays.fill(ebs.getBlocklightArray().data, (byte) 0xFF);
            if (sky) java.util.Arrays.fill(ebs.getSkylightArray().data, (byte) 0xFF);
        }
        ebs.removeInvalidBlocks();
        c.setStorage(ebs);
        return c;
    }

    // ---- фаза cubic-io ----

    void runAll(File dir) throws Exception {
        deleteTree(dir);
        nbtRoundTrip();
        fileRoundTrip(new File(dir, "roundtrip"));
        rewrites(new File(dir, "rewrites"));
        crashAndCorruption(new File(dir, "crash"));
        boundsAndLimit(new File(dir, "bounds"));
        surfaceIndex();
        levelDat();
        bench(new File(dir, "bench"));
        deleteTree(dir);
    }

    /** 2000 случайных кубов через хранилище и поток записи; повторное открытие */
    private void fileRoundTrip(File dir) throws Exception {
        Map<String, Cube> written = new HashMap<>();
        CubicStorage s = new CubicStorage(dir, CubicLimits.Y_LIMIT_LOG2, 256, true);
        s.initInfo("selftest");
        int minCy = CubicLimits.minCubeY(CubicLimits.Y_LIMIT_LOG2),
            maxCy = CubicLimits.maxCubeYExcl(CubicLimits.Y_LIMIT_LOG2) - 1;
        for (int i = 0; i < 2000; i++) {
            int kind = i % 4;
            int cy;
            switch (i % 5) {
                case 0:
                    cy = minCy + rand.nextInt(40);
                    break;
                case 1:
                    cy = maxCy - rand.nextInt(40);
                    break;
                default:
                    cy = rand.nextInt(200) - 100;
            }
            Cube c = makeCube(kind, rand.nextInt(80) - 40, cy, rand.nextInt(80) - 40);
            written.put(key(c), c);
            s.writeCube(c.cx, c.cy, c.cz, c.isTrivial() ? null : CubeNbt.writeCube(c, true));
        }
        // Чтение из очереди незаписанного, пока поток пишет
        int fromQueue = compareAll(s, written);
        waitDrained(s);
        s.flush();
        int fromFile = compareAll(s, written);
        s.close();
        CubicStorage reopened = new CubicStorage(dir, CubicLimits.Y_LIMIT_LOG2, 4, false);
        int afterReopen = compareAll(reopened, written);
        NBTTagCompound info = reopened.readInfo();
        reopened.close();
        t.check("cubic-io: 2000 cubes read back while queued", fromQueue == 0, fromQueue + " differ");
        t.check("cubic-io: 2000 cubes read back from files (IO thread)", fromFile == 0, fromFile + " differ");
        t.check(
            "cubic-io: 2000 cubes read back after reopen (cache of 4 files)",
            afterReopen == 0,
            afterReopen + " differ");
        t.check(
            "cubic-io: cubic.dat has format 2 and Y limit",
            info != null && info.getInteger("Format") == CubicStorage.INFO_FORMAT
                && CubicStorage.INFO_FORMAT == 2
                && info.getInteger("YLimitLog2") == CubicLimits.Y_LIMIT_LOG2,
            info);
        t.check("cubic-io: no write errors", s.writeErrors.get() == 0, s.writeErrors.get());
        t.check(
            "cubic-io: stone cubes went into the table entry (" + s.inlineWrites.get() + ")",
            s.inlineWrites.get() > 0,
            s.inlineWrites.get());
        // Файл формата 1 и cubic.dat формата 1 — отказ
        File oldFile = new File(dir, "old/c.0.0.0.ehc");
        oldFile.getParentFile()
            .mkdirs();
        try (RandomAccessFile raw = new RandomAccessFile(oldFile, "rw")) {
            byte[] head = new byte[64 + 4096 * 8];
            System.arraycopy("EHCUBES\0".getBytes("US-ASCII"), 0, head, 0, 8);
            head[9] = 1;
            head[10] = 1;
            head[11] = 9;
            head[26] = 0x10;
            raw.write(head);
        }
        boolean v1Refused = false;
        try {
            EhRegionFile.open(oldFile, EhRegionFile.Kind.CUBES, 0, 0, 0)
                .close();
        } catch (IOException e) {
            v1Refused = e.getMessage()
                .contains("unsupported format 1");
        }
        File oldRoot = new File(dir, "oldinfo");
        new File(oldRoot, CubicStorage.DIR).mkdirs();
        NBTTagCompound oldInfo = new NBTTagCompound();
        oldInfo.setInteger("Format", 1);
        try (java.io.OutputStream os = new java.io.FileOutputStream(
            new File(new File(oldRoot, CubicStorage.DIR), "cubic.dat"))) {
            CompressedStreamTools.writeCompressed(oldInfo, os);
        }
        boolean infoRefused = false;
        try {
            new CubicStorage(oldRoot, CubicLimits.Y_LIMIT_LOG2, 4, false).initInfo("selftest");
        } catch (IOException e) {
            infoRefused = true;
        }
        t.check(
            "cubic-io: format 1 region file and cubic.dat Format 1 are refused",
            v1Refused && infoRefused,
            v1Refused + "/" + infoRefused);
    }

    /** Число несовпадений между записанным и прочитанным */
    private int compareAll(CubicStorage s, Map<String, Cube> written) {
        int bad = 0;
        for (Cube c : written.values()) {
            CubicStorage.ReadResult r = s.readCube(c.cx, c.cy, c.cz);
            if (c.isTrivial()) {
                if (r.status != CubicStorage.Status.EMPTY) bad++;
                continue;
            }
            if (r.status != CubicStorage.Status.DATA) {
                bad++;
                continue;
            }
            if (diff(c, CubeNbt.readCube(r.nbt, c.cx, c.cy, c.cz, true)) != null) bad++;
        }
        return bad;
    }

    /** Перезапись с ростом и уменьшением; 10 000 перезаписей случайного размера и лишнее место */
    private void rewrites(File dir) throws Exception {
        dir.mkdirs();
        File file = new File(dir, "c.0.0.0.ehc");
        EhRegionFile f = EhRegionFile.open(file, EhRegionFile.Kind.CUBES, 0, 0, 0);
        byte[] small = randomBytes(300), big = randomBytes(5000);
        f.write(0, small, 0);
        long d1 = f.dataBytes();
        f.write(0, big, 0);
        long d2 = f.dataBytes();
        f.write(0, small, 0);
        long d3 = f.dataBytes();
        EhRegionFile.Record r = f.read(0);
        t.check(
            "cubic-io: rewrite grows and shrinks, old space reused, no gap left",
            d1 == 312 && d2 > d1
                && d3 == d1
                && f.freeBytes() == 0
                && r != null
                && java.util.Arrays.equals(r.data, small),
            "data " + d1 + "/" + d2 + "/" + d3 + ", free " + f.freeBytes());
        f.close();

        churn(new File(dir, "c.1.0.0.ehc"), 1024, true, true);
        churn(new File(dir, "c.2.0.0.ehc"), 1024, false, true);
        // Маленький файл: допуск свободного — 16 КБ, поэтому только в отчёт
        churn(new File(dir, "c.3.0.0.ehc"), 64, true, false);
    }

    /** Заполнить records записей и 10 000 раз переписать: размер любой или ±20 % от своего */
    private void churn(File file, int records, boolean anySize, boolean check) throws Exception {
        EhRegionFile f = EhRegionFile.open(file, EhRegionFile.Kind.CUBES, 0, 0, 0);
        int[] base = new int[records];
        for (int i = 0; i < records; i++) base[i] = 100 + rand.nextInt(6000);
        Map<Integer, byte[]> live = new HashMap<>();
        long t0 = System.nanoTime();
        for (int i = 0; i < records + 10_000; i++) {
            int idx = i < records ? i : rand.nextInt(records);
            int size = anySize ? 100 + rand.nextInt(6000) : (int) (base[idx] * (0.8 + 0.4 * rand.nextDouble()));
            byte[] data = randomBytes(size);
            CubeCodec.Packed p = CubeCodec.pack(data);
            f.write(idx, p.bytes, p.flags);
            live.put(idx, data);
        }
        double writeMs = (System.nanoTime() - t0) / 1e6 / (records + 10_000);
        f.sync();
        long liveBytes = f.liveBytes(), dataBytes = f.dataBytes(), moves = f.moves();
        long length = f.length();
        f.close();
        long t1 = System.nanoTime();
        EhRegionFile g = EhRegionFile.open(file, EhRegionFile.Kind.CUBES, 0, 0, 0);
        double openMs = (System.nanoTime() - t1) / 1e6;
        int bad = 0;
        for (Map.Entry<Integer, byte[]> e : live.entrySet()) {
            EhRegionFile.Record rec = g.read(e.getKey());
            if (rec == null || !java.util.Arrays.equals(rec.data, e.getValue())) bad++;
        }
        boolean sameMap = g.liveBytes() == liveBytes && g.dataBytes() == dataBytes
            && length == g.headerBytes() + dataBytes;
        g.close();
        String what = records + " records, " + (anySize ? "any size" : "size ±20% of its own");
        double waste = (double) dataBytes / liveBytes - 1;
        t.info(
            String.format(
                Locale.ROOT,
                "cubic-io: 10000 rewrites, %s: data %d B, live records %d B, extra %.1f %%, moves %d"
                    + " (%.2f per write), %.4f ms per write, open %.3f ms",
                what,
                dataBytes,
                liveBytes,
                waste * 100,
                moves,
                moves / (double) (records + 10_000),
                writeMs,
                openMs));
        t.check(
            "cubic-io: 10000 rewrites, " + what + ": all read back after reopen, same space map, no tail",
            bad == 0 && sameMap,
            bad + " differ, same map " + sameMap);
        if (check) {
            t.check(
                "cubic-io: 10000 rewrites, " + what + ": extra space within 8% of live records",
                waste <= 0.08,
                String.format(Locale.ROOT, "%.1f %%", waste * 100));
        }
    }

    /** Обрыв записи до оглавления; испорченный байт → CORRUPT, копия, остальные целы */
    private void crashAndCorruption(File dir) throws Exception {
        dir.mkdirs();
        File file = new File(dir, "c.0.0.0.ehc");
        EhRegionFile f = EhRegionFile.open(file, EhRegionFile.Kind.CUBES, 0, 0, 0);
        byte[] v1 = randomBytes(1500), v2 = randomBytes(2500);
        f.write(5, v1, 0);
        boolean threw = false;
        EhRegionFile.testCrashBeforeTable = true;
        try {
            f.write(5, v2, 0);
        } catch (IOException e) {
            threw = true;
        } finally {
            EhRegionFile.testCrashBeforeTable = false;
        }
        f.close();
        EhRegionFile g = EhRegionFile.open(file, EhRegionFile.Kind.CUBES, 0, 0, 0);
        EhRegionFile.Record r = g.read(5);
        long dataAfterCrash = g.dataBytes();
        g.write(5, v2, 0);
        EhRegionFile.Record r2 = g.read(5);
        g.close();
        EhRegionFile h = EhRegionFile.open(file, EhRegionFile.Kind.CUBES, 0, 0, 0);
        EhRegionFile.Record r3 = h.read(5);
        h.close();
        t.check(
            "cubic-io: crash after data, before table -> old record intact, torn tail is free; next write fine",
            threw && r != null
                && java.util.Arrays.equals(r.data, v1)
                && dataAfterCrash == 1512
                && r2 != null
                && java.util.Arrays.equals(r2.data, v2)
                && r3 != null
                && java.util.Arrays.equals(r3.data, v2),
            "threw " + threw + ", data after crash " + dataAfterCrash);

        // Испорченный байт через хранилище
        File sdir = new File(dir, "storage");
        CubicStorage s = new CubicStorage(sdir, CubicLimits.Y_LIMIT_LOG2, 16, false);
        Cube a = makeCube(2, 3, 4, 5), b = makeCube(3, 4, 4, 5);
        s.writeCube(a.cx, a.cy, a.cz, CubeNbt.writeCube(a, true));
        s.writeCube(b.cx, b.cy, b.cz, CubeNbt.writeCube(b, true));
        s.close();
        File region = s.cubeFile(a.cx, a.cy, a.cz);
        EhRegionFile probe = EhRegionFile.open(region, EhRegionFile.Kind.CUBES, 0, 0, 0);
        long off = probe.recordOffset(CubicStorage.cubeIndex(a.cx, a.cy, a.cz));
        probe.close();
        try (RandomAccessFile raw = new RandomAccessFile(region, "rw")) {
            raw.seek(off + EhRegionFile.RECORD_HEADER + 20);
            int v = raw.read();
            raw.seek(off + EhRegionFile.RECORD_HEADER + 20);
            raw.write(v ^ 0x5A);
        }
        CubicStorage s2 = new CubicStorage(sdir, CubicLimits.Y_LIMIT_LOG2, 16, false);
        CubicStorage.ReadResult ra = s2.readCube(a.cx, a.cy, a.cz);
        CubicStorage.ReadResult rb = s2.readCube(b.cx, b.cy, b.cz);
        s2.close();
        String[] copies = s2.corruptDir()
            .list();
        t.check(
            "cubic-io: flipped byte -> CORRUPT with a copy in corrupt/, neighbour reads fine",
            ra.status == CubicStorage.Status.CORRUPT && copies != null
                && copies.length == 1
                && rb.status == CubicStorage.Status.DATA
                && diff(b, CubeNbt.readCube(rb.nbt, b.cx, b.cy, b.cz, true)) == null,
            ra.status + " ("
                + ra.error
                + "), copies "
                + (copies == null ? 0 : copies.length)
                + ", neighbour "
                + rb.status);
    }

    /** EMPTY без секторов, отрицательные координаты и границы областей, предел Y */
    private void boundsAndLimit(File dir) throws Exception {
        CubicStorage s = new CubicStorage(dir, CubicLimits.Y_LIMIT_LOG2, 16, false);
        s.writeCube(2, 2, 2, null);
        s.flush();
        EhRegionFile f = EhRegionFile.open(s.cubeFile(2, 2, 2), EhRegionFile.Kind.CUBES, 0, 0, 0);
        long dataBytes = f.dataBytes();
        boolean emptyEntry = f.typeAt(CubicStorage.cubeIndex(2, 2, 2)) == EhRegionFile.T_EMPTY;
        f.close();
        t.check(
            "cubic-io: EMPTY cube uses no data bytes and reads as EMPTY",
            dataBytes == 0 && emptyEntry
                && s.readCube(2, 2, 2).status == CubicStorage.Status.EMPTY
                && s.readCube(2, 3, 2).status == CubicStorage.Status.ABSENT,
            "data bytes " + dataBytes);

        int[] edges = { -17, -16, -1, 0, 15, 16 };
        List<Cube> cubes = new ArrayList<>();
        Set<String> files = new HashSet<>();
        for (int x : edges) {
            for (int y : edges) {
                for (int z : edges) {
                    Cube c = makeCube(2, x, y, z);
                    cubes.add(c);
                    s.writeCube(x, y, z, CubeNbt.writeCube(c, true));
                    files.add(
                        s.cubeFile(x, y, z)
                            .getName());
                }
            }
        }
        s.close();
        CubicStorage s2 = new CubicStorage(dir, CubicLimits.Y_LIMIT_LOG2, 2, false);
        int bad = 0;
        for (Cube c : cubes) {
            CubicStorage.ReadResult r = s2.readCube(c.cx, c.cy, c.cz);
            if (r.status != CubicStorage.Status.DATA
                || diff(c, CubeNbt.readCube(r.nbt, c.cx, c.cy, c.cz, true)) != null) bad++;
        }
        int closed = s2.cache()
            .closedByLimit();
        t.check(
            "cubic-io: region edges -17,-16,-1,0,15,16 on all axes: 64 files, all cubes read back",
            bad == 0 && files.size() == 64
                && files.contains("c.-2.-2.-2.ehc")
                && files.contains("c.-1.0.-1.ehc")
                && files.contains("c.1.1.1.ehc"),
            bad + " differ, files " + files.size());
        t.check(
            "cubic-io: cache of 2 files closes one at a time",
            closed > 0 && s2.cache()
                .openCount() <= 2,
            "closed " + closed
                + ", open "
                + s2.cache()
                    .openCount());

        int log2 = CubicLimits.Y_LIMIT_LOG2;
        boolean belowRejected = rejects(() -> s2.writeCube(0, CubicLimits.minCubeY(log2) - 1, 0, null));
        boolean aboveRejected = rejects(() -> s2.writeCube(0, CubicLimits.maxCubeYExcl(log2), 0, null));
        boolean readRejected = rejects(() -> s2.readCube(0, CubicLimits.maxCubeYExcl(log2), 0));
        boolean edgeOk = !rejects(() -> s2.writeCube(0, CubicLimits.maxCubeYExcl(log2) - 1, 0, null))
            && !rejects(() -> s2.writeCube(0, CubicLimits.minCubeY(log2), 0, null));
        s2.close();
        t.check(
            "cubic-io: Y limit ±2^" + log2 + ": outside rejected, edge cubes accepted",
            belowRejected && aboveRejected
                && readRejected
                && edgeOk
                && CubicLimits.MIN_Y == -(1 << 25)
                && CubicLimits.MAX_Y_EXCL == 1 << 25,
            belowRejected + "/" + aboveRejected + "/" + readRejected + "/" + edgeOk);
    }

    /** Индекс поверхности против наивного подсчёта; серии; NBT */
    private void surfaceIndex() {
        SurfaceIndex index = new SurfaceIndex();
        Map<Integer, long[][]> naive = new HashMap<>();
        for (int i = 0; i < 10_000; i++) {
            int cy = rand.nextInt(4000) - 2000;
            if (rand.nextInt(5) == 0) {
                index.removeCube(cy);
                naive.remove(cy);
                continue;
            }
            long[] op = new long[4], na = new long[4];
            // Несколько типичных масок, чтобы серии склеивались
            int pattern = rand.nextInt(6);
            for (int k = 0; k < 4; k++) {
                op[k] = pattern == 0 ? -1L
                    : pattern == 1 ? 0 : pattern == 2 ? 0x00FF00FF00FF00FFL : rand.nextLong() & rand.nextLong();
                na[k] = op[k] | (pattern == 1 ? 0x0F0F0F0F0F0F0F0FL : 0);
            }
            index.setCube(cy, op, na);
            if ((op[0] | op[1] | op[2] | op[3] | na[0] | na[1] | na[2] | na[3]) == 0) {
                naive.remove(cy);
            } else {
                naive.put(cy, new long[][] { op, na });
            }
        }
        int bad = 0;
        for (int b = 0; b < 256; b++) {
            int x = b & 15, z = b >> 4;
            int top = SurfaceIndex.NONE, topNa = SurfaceIndex.NONE;
            for (Map.Entry<Integer, long[][]> e : naive.entrySet()) {
                if ((e.getValue()[0][b >> 6] >>> (b & 63) & 1) != 0) top = Math.max(top, e.getKey());
                if ((e.getValue()[1][b >> 6] >>> (b & 63) & 1) != 0) topNa = Math.max(topNa, e.getKey());
            }
            if (index.topCube(x, z) != top || index.topNonAirCube(x, z) != topNa) bad++;
            // Следующий ниже верха
            if (top != SurfaceIndex.NONE) {
                int below = SurfaceIndex.NONE;
                for (Map.Entry<Integer, long[][]> e : naive.entrySet()) {
                    if (e.getKey() < top && (e.getValue()[0][b >> 6] >>> (b & 63) & 1) != 0)
                        below = Math.max(below, e.getKey());
                }
                if (index.nextBelow(x, z, top) != below) bad++;
            }
        }
        t.check(
            "cubic: surface index topCube/nextBelow match naive count over 10000 random cubes",
            bad == 0,
            bad + " columns differ");

        SurfaceIndex back = SurfaceIndex.readNbt(index.writeNbt());
        int nbtBad = 0;
        for (int b = 0; b < 256; b++) {
            if (back.topCube(b & 15, b >> 4) != index.topCube(b & 15, b >> 4)
                || back.topNonAirCube(b & 15, b >> 4) != index.topNonAirCube(b & 15, b >> 4)) nbtBad++;
        }
        t.check(
            "cubic: surface index NBT round trip (" + index.seriesCount() + " series)",
            nbtBad == 0 && back.seriesCount() == index.seriesCount(),
            nbtBad);

        SurfaceIndex stone = new SurfaceIndex();
        long[] full = { -1L, -1L, -1L, -1L };
        for (int cy = -1000; cy < 0; cy += 2) {
            stone.setCube(cy, full, full);
        }
        for (int cy = -999; cy < 0; cy += 2) {
            stone.setCube(cy, full, full);
        }
        t.check(
            "cubic: 1000 stone cubes inserted out of order -> one series",
            stone.seriesCount() == 1 && stone.topCube(3, 3) == -1,
            stone.seriesCount());
        stone.removeCube(-500);
        boolean split = stone.seriesCount() == 2 && stone.nextBelow(0, 0, -499) == -501;
        stone.setCube(-500, full, full);
        t.check(
            "cubic: removing a cube splits the series, re-adding merges it",
            split && stone.seriesCount() == 1,
            stone.seriesCount());

        // Правило неба с подсказкой: несгенерированное ниже подсказки — земля
        SurfaceIndex sky = new SurfaceIndex();
        sky.setCube(-10, full, full);
        boolean skyOk = sky.isSky(0, 100, 0, SurfaceIndex.NONE, cy -> true)
            && !sky.isSky(0, -150, 0, SurfaceIndex.NONE, cy -> true)
            && sky.isSky(0, -100, 0, SurfaceIndex.NONE, cy -> false)
            && !sky.isSky(0, -100, 0, 63, cy -> cy != 2)
            && sky.isSky(0, -100, 0, 63, cy -> true)
            && sky.isSky(0, 64, 0, 63, cy -> false);
        t.check("cubic: sky rule with generator hint", skyOk, null);
    }

    /** level.dat: кубическая запись, защита от старых версий, байты мира 2048 */
    private void levelDat() throws Exception {
        // Мир 2048 без кубических измерений: те же байты, что до C1
        NBTTagCompound in2048 = baseLevel();
        NBTTagList table = new NBTTagList();
        table.appendTag(rangeEntry(4262, -1024, 1023));
        table.appendTag(rangeEntry(4263, -512, 767));
        in2048.setTag(IHeightTableHolder.NBT_KEY, table);
        NBTTagCompound out2048 = new WorldInfo(in2048).getNBTTagCompound();
        out2048.removeTag("LastPlayed");
        String sha = sha256(out2048);
        t.info("cubic-io: level.dat (2048 world) sha256 " + sha);
        if (LEVEL_DAT_2048_SHA256.isEmpty()) {
            t.info("cubic-io: no reference level.dat hash compiled in");
        } else {
            t.check(
                "cubic-io: level.dat of a 2048 world byte-identical to e6abcfa",
                sha.equals(LEVEL_DAT_2048_SHA256),
                sha);
        }
        t.check(
            "cubic-io: level.dat of a 2048 world has no " + CubicTable.NBT_KEY,
            !out2048.hasKey(CubicTable.NBT_KEY),
            null);

        NBTTagCompound vanilla = new WorldInfo(baseLevel()).getNBTTagCompound();
        t.check(
            "cubic-io: vanilla level.dat has no ExtendedHeight tags",
            !vanilla.hasKey(IHeightTableHolder.NBT_KEY) && !vanilla.hasKey(CubicTable.NBT_KEY),
            null);

        WorldInfo probe = new WorldInfo(baseLevel());
        if (!(probe instanceof ICubicTableHolder)) {
            t.info("cubic-io: WorldInfo has no cubic table yet, cubic level.dat checks skipped");
            return;
        }
        // Кубическое измерение 4264 рядом с измерением 2048
        WorldInfo info = new WorldInfo(in2048);
        ((ICubicTableHolder) info).eh$getCubicTable()
            .put(new CubicTable.Entry(4264, CubicTable.FORMAT, 25));
        NBTTagCompound written = info.getNBTTagCompound();
        WorldInfo reread = new WorldInfo(written);
        CubicTable cubic = ((ICubicTableHolder) reread).eh$getCubicTable();
        Map<Integer, HeightRange> ranges = ((IHeightTableHolder) reread).eh$getHeightTable();
        t.check(
            "cubic-io: level.dat with a cubic dim: modes survive write and read",
            cubic.isCubic(4264) && cubic.get(4264).yLimitLog2 == 25
                && cubic.entries()
                    .size() == 1
                && ranges.size() == 2
                && !ranges.containsKey(4264)
                && ranges.get(4262).minY == -1024,
            cubic + " " + ranges);
        // Защитная запись в старом теге и её отказ в старой версии
        NBTTagList old = written.getTagList(IHeightTableHolder.NBT_KEY, 10);
        String oldError = null;
        boolean guard = false;
        for (int i = 0; i < old.tagCount(); i++) {
            NBTTagCompound e = old.getCompoundTagAt(i);
            String error = HeightRange.validate(e.getInteger("MinY"), e.getInteger("MaxY"));
            if (e.getInteger("Dim") == 4264 && e.getBoolean(CubicTable.GUARD_KEY)) {
                guard = true;
            }
            if (error != null && oldError == null) {
                oldError = error;
            }
        }
        t.check(
            "cubic-io: guard entry {Dim 4264, MinY 1, MaxY 0, Cubic} is rejected by the pre-cubic check",
            guard && oldError != null && HeightRange.validate(1, 0) != null,
            guard + " " + oldError);
        WorldInfo copy = new WorldInfo(reread);
        t.check(
            "cubic-io: WorldInfo copy keeps the cubic table",
            ((ICubicTableHolder) copy).eh$getCubicTable()
                .isCubic(4264),
            null);
        // Неизвестный формат — отказ открыть
        NBTTagCompound future = (NBTTagCompound) written.copy();
        NBTTagList fl = new NBTTagList();
        NBTTagCompound fe = new NBTTagCompound();
        fe.setInteger("Dim", 4264);
        fe.setInteger("Format", 2);
        fe.setInteger("YLimitLog2", 25);
        fl.appendTag(fe);
        future.setTag(CubicTable.NBT_KEY, fl);
        t.check("cubic-io: unknown cubic format refuses to load", rejects(() -> new WorldInfo(future)), null);
        // Защитная запись без кубической таблицы — отказ
        NBTTagCompound orphan = (NBTTagCompound) written.copy();
        orphan.removeTag(CubicTable.NBT_KEY);
        t.check(
            "cubic-io: guard entry without the cubic table refuses to load",
            rejects(() -> new WorldInfo(orphan)),
            null);
    }

    private static NBTTagCompound baseLevel() {
        NBTTagCompound n = new NBTTagCompound();
        n.setLong("RandomSeed", 20261018L);
        n.setString("generatorName", "default");
        n.setInteger("generatorVersion", 1);
        n.setInteger("GameType", 0);
        n.setBoolean("MapFeatures", true);
        n.setInteger("SpawnX", 8);
        n.setInteger("SpawnY", 64);
        n.setInteger("SpawnZ", -8);
        n.setLong("Time", 12345L);
        n.setLong("DayTime", 6000L);
        n.setString("LevelName", "c1");
        n.setInteger("version", 19133);
        return n;
    }

    private static NBTTagCompound rangeEntry(int dim, int minY, int maxY) {
        NBTTagCompound e = new NBTTagCompound();
        e.setInteger("Dim", dim);
        e.setInteger("MinY", minY);
        e.setInteger("MaxY", maxY);
        return e;
    }

    private static String sha256(NBTTagCompound nbt) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        CompressedStreamTools.write(nbt, new DataOutputStream(bytes));
        byte[] d = MessageDigest.getInstance("SHA-256")
            .digest(bytes.toByteArray());
        StringBuilder sb = new StringBuilder();
        for (byte b : d) {
            sb.append(String.format(Locale.ROOT, "%02x", b));
        }
        return sb.toString();
    }

    // ---- замер ----

    /** 20 000 кубов, похожих на рельеф (треть пустых): запись через поток IO и чтение */
    private void bench(File dir) throws Exception {
        int n = 20_000;
        List<Cube> cubes = new ArrayList<>(n);
        int side = 28;
        for (int i = 0; i < n; i++) {
            int x = i % side, z = (i / side) % side, y = i / (side * side) - 12;
            cubes.add(terrainCube(x, y, z));
        }
        int nonEmpty = 0;
        for (Cube c : cubes) {
            if (!c.isTrivial()) nonEmpty++;
        }
        System.gc();
        CubicStorage s = new CubicStorage(dir, CubicLimits.Y_LIMIT_LOG2, 256, true);
        long t0 = System.nanoTime();
        for (Cube c : cubes) {
            s.writeCube(c.cx, c.cy, c.cz, c.isTrivial() ? null : CubeNbt.writeCube(c, true));
        }
        long t1 = System.nanoTime();
        waitDrained(s);
        s.flush();
        long t2 = System.nanoTime();
        s.close();
        long diskBytes = 0;
        File[] files = new File(new File(dir, CubicStorage.DIR), "cubes").listFiles();
        for (File f : files == null ? new File[0] : files) {
            diskBytes += f.length();
        }

        // Чтение холодным хранилищем: файл → распаковка → NBT → куб
        CubicStorage r = new CubicStorage(dir, CubicLimits.Y_LIMIT_LOG2, 256, false);
        long t3 = System.nanoTime();
        int bad = 0;
        for (Cube c : cubes) {
            CubicStorage.ReadResult rr = r.readCube(c.cx, c.cy, c.cz);
            if (rr.status == CubicStorage.Status.DATA) {
                Cube back = CubeNbt.readCube(rr.nbt, c.cx, c.cy, c.cz, true);
                if (back.storage() == null) bad++;
            } else if (rr.status != CubicStorage.Status.EMPTY) {
                bad++;
            }
        }
        long t4 = System.nanoTime();
        r.close();
        t.check("cubic-io: bench cubes read back", bad == 0, bad);
        // Оглавление, лишнее место и открытие файла
        long live = 0, data = 0;
        int inline = 0, records = 0;
        long to = System.nanoTime();
        for (File f : files == null ? new File[0] : files) {
            String[] p = f.getName()
                .split("\\.");
            EhRegionFile rf = EhRegionFile.open(
                f,
                EhRegionFile.Kind.CUBES,
                Integer.parseInt(p[1]),
                Integer.parseInt(p[2]),
                Integer.parseInt(p[3]));
            live += rf.liveBytes();
            data += rf.dataBytes();
            int[] c = rf.typeCounts();
            inline += c[EhRegionFile.T_INLINE];
            records += c[EhRegionFile.T_RECORD];
            rf.close();
        }
        double openMs = (System.nanoTime() - to) / 1e6 / Math.max(1, files == null ? 0 : files.length);
        t.benchLine(
            String.format(
                Locale.ROOT,
                "cubic-io table_inline_share=%.3f (of all cubes) inline_of_nonempty=%.3f records=%d deflated=%d"
                    + " extra_space_pct=%.1f open_ms_per_file=%.3f",
                inline / (double) n,
                inline / (double) Math.max(1, nonEmpty),
                records,
                s.deflatedWrites.get(),
                100.0 * (data - live) / Math.max(1, live),
                openMs));
        double snapUs = (t1 - t0) / 1e3 / n, ioUs = (t2 - t1) / 1e3 / n, totalWriteUs = (t2 - t0) / 1e3 / n;
        double readUs = (t4 - t3) / 1e3 / n;
        t.benchLine(
            String.format(
                Locale.ROOT,
                "cubic-io cubes=%d nonEmpty=%d files=%d",
                n,
                nonEmpty,
                files == null ? 0 : files.length));
        t.benchLine(
            String.format(Locale.ROOT, "cubic-io write_snapshot_us_per_cube=%.2f (main thread: NBT snapshot)", snapUs));
        t.benchLine(
            String.format(
                Locale.ROOT,
                "cubic-io write_io_busy_ms_per_cube=%.4f (IO thread work: codec v2 + deflate if smaller + file)",
                s.writeNanos.get() / 1e6 / n));
        t.benchLine(
            String.format(
                Locale.ROOT,
                "cubic-io write_drain_ms_per_cube=%.4f (wall time until the queue is written, incl. vanilla IO thread sleeps)",
                ioUs / 1000));
        t.benchLine(String.format(Locale.ROOT, "cubic-io write_total_ms_per_cube=%.4f", totalWriteUs / 1000));
        t.benchLine(
            String
                .format(Locale.ROOT, "cubic-io read_ms_per_cube=%.4f (file + inflate + codec + cube)", readUs / 1000));
        t.benchLine(
            String.format(
                Locale.ROOT,
                "cubic-io disk_bytes_per_cube=%.0f disk_bytes_per_nonempty_cube=%.0f disk_MB=%.2f",
                (double) diskBytes / n,
                (double) diskBytes / Math.max(1, nonEmpty),
                diskBytes / 1048576.0));
    }

    /** Куб «рельефа»: камень с пещерами, руда, верхние кубы пусты */
    private Cube terrainCube(int cx, int cy, int cz) {
        Cube c = new Cube(cx, cy, cz);
        if (cy > 2) {
            return c;
        }
        ExtendedBlockStorage ebs = new ExtendedBlockStorage(cy << 4, true);
        byte[] lsb = SectionBlocks.lsb(ebs);
        NibbleArray meta = SectionBlocks.meta(ebs);
        NibbleArray sky = ebs.getSkylightArray();
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int wx = cx * 16 + x, wy = cy * 16 + y, wz = cz * 16 + z;
                    double d = Math.sin(wx * 0.11) + Math.sin(wz * 0.13) + Math.sin(wy * 0.17 + wx * 0.05) - wy * 0.03;
                    int id;
                    if (d < 0.2) {
                        id = 0;
                        if (wy > 24) sky.set(x, y, z, 15);
                    } else if (wy > 30 && d < 0.6) {
                        id = 3;
                    } else {
                        id = rand.nextInt(100) == 0 ? 16 : 1;
                    }
                    lsb[y << 8 | z << 4 | x] = (byte) id;
                    if (id == 3 && rand.nextInt(4) == 0) meta.set(x, y, z, 1);
                }
            }
        }
        ebs.removeInvalidBlocks();
        c.setStorage(ebs);
        return c;
    }

    // ---- данные для проверок ----

    /** 0 — пустой, 1 — весь камень, 2 — шум с Add, 3 — шум со списками */
    private Cube makeCube(int kind, int cx, int cy, int cz) {
        Cube c = new Cube(cx, cy, cz);
        if (kind == 0) {
            return c;
        }
        ExtendedBlockStorage ebs = new ExtendedBlockStorage(cy << 4, true);
        byte[] lsb = SectionBlocks.lsb(ebs);
        if (kind == 1) {
            java.util.Arrays.fill(lsb, (byte) 1);
        } else {
            rand.nextBytes(lsb);
            if (kind == 2) {
                rand.nextBytes(SectionBlocks.createMsb(ebs).data);
            }
            rand.nextBytes(SectionBlocks.meta(ebs).data);
            rand.nextBytes(ebs.getBlocklightArray().data);
            rand.nextBytes(ebs.getSkylightArray().data);
        }
        ebs.removeInvalidBlocks();
        c.setStorage(ebs);
        if (kind == 3) {
            c.entities = new NBTTagList();
            NBTTagCompound pig = new NBTTagCompound();
            pig.setString("id", "Pig");
            NBTTagList pos = new NBTTagList();
            pos.appendTag(new NBTTagDouble(cx * 16 + 3.5));
            pos.appendTag(new NBTTagDouble(cy * 16 + 1.0));
            pos.appendTag(new NBTTagDouble(cz * 16 + 7.25));
            pig.setTag("Pos", pos);
            c.entities.appendTag(pig);
            c.tileEntities = new NBTTagList();
            NBTTagCompound chest = new NBTTagCompound();
            chest.setString("id", "Chest");
            chest.setInteger("x", cx * 16 + 1);
            chest.setInteger("y", cy * 16 + 2);
            chest.setInteger("z", cz * 16 + 3);
            c.tileEntities.appendTag(chest);
            c.tileTicks = new NBTTagList();
            NBTTagCompound tick = new NBTTagCompound();
            tick.setInteger("i", 8);
            tick.setInteger("x", cx * 16);
            tick.setInteger("y", cy * 16 + 15);
            tick.setInteger("z", cz * 16);
            tick.setInteger("t", 5);
            tick.setInteger("p", 0);
            c.tileTicks.appendTag(tick);
            c.lightEdges = 0x15;
            c.skyStale = true;
            c.inhabitedTime = 777;
            c.mods = new NBTTagCompound();
            c.mods.setString("testmod", "hello");
        }
        return c;
    }

    private ColumnData makeColumn(int cx, int cz) {
        ColumnData col = new ColumnData(cx, cz);
        byte[] biomes = new byte[256];
        rand.nextBytes(biomes);
        col.biomes = SectionBlocks.biomesOf(biomes, null);
        col.inhabitedTime = 1234;
        col.lastUpdate = 99;
        col.populated = true;
        long[] full = { -1L, -1L, -1L, -1L };
        long[] some = { 5L, 0, 1L << 40, 0 };
        for (int cy = -50; cy < 4; cy++) {
            col.surface.setCube(cy, full, full);
        }
        col.surface.setCube(10, some, full);
        col.pending = new NBTTagCompound();
        col.pending.setIntArray("Sky", new int[] { 1, 2, 3, 4 });
        col.tileCubes = new int[] { -3, 0, 10 };
        col.level = new NBTTagCompound();
        col.level.setString("modTag", "kept");
        return col;
    }

    // ---- сравнение ----

    private static String key(Cube c) {
        return c.cx + "," + c.cy + "," + c.cz;
    }

    /** null — кубы совпадают */
    static String diff(Cube a, Cube b) {
        if ((a.storage() == null) != (b.storage() == null)) return "storage presence";
        if (a.storage() != null && blocksHash(a) != blocksHash(b)) return "arrays";
        if (!java.util.Arrays.equals(a.opaqueMask(), b.opaqueMask())
            || !java.util.Arrays.equals(a.nonAirMask(), b.nonAirMask())) return "masks";
        if (!sameList(a.entities, b.entities)) return "entities";
        if (!sameList(a.tileEntities, b.tileEntities)) return "tile entities";
        if (!sameList(a.tileTicks, b.tileTicks)) return "tile ticks";
        if (a.lightEdges != b.lightEdges || a.skyStale != b.skyStale || a.inhabitedTime != b.inhabitedTime)
            return "flags";
        boolean am = a.mods != null && !a.mods.hasNoTags(), bm = b.mods != null && !b.mods.hasNoTags();
        if (am != bm || (am && !a.mods.equals(b.mods))) return "mods";
        return null;
    }

    private static boolean sameList(NBTTagList a, NBTTagList b) {
        boolean ae = a == null || a.tagCount() == 0, be = b == null || b.tagCount() == 0;
        return ae && be || (!ae && !be && a.equals(b));
    }

    static String diff(ColumnData a, ColumnData b) {
        if (!java.util.Arrays.equals(a.biomes, b.biomes)) return "biomes";
        if (a.inhabitedTime != b.inhabitedTime || a.lastUpdate != b.lastUpdate || a.populated != b.populated)
            return "fields";
        if (a.surface.seriesCount() != b.surface.seriesCount()) return "surface series";
        for (int i = 0; i < 256; i++) {
            if (a.surface.topCube(i & 15, i >> 4) != b.surface.topCube(i & 15, i >> 4)) return "surface top";
        }
        if (!java.util.Arrays.equals(a.tileCubes, b.tileCubes)) return "tile cubes";
        if (a.pending == null || !a.pending.equals(b.pending)) return "pending";
        if (a.level == null || !a.level.equals(b.level)) return "level";
        return null;
    }

    /** FNV-1a по массивам секции; отсутствующий и нулевой Add равны */
    static long blocksHash(Cube c) {
        ExtendedBlockStorage s = c.storage();
        long h = 0xcbf29ce484222325L;
        h = fnv(h, SectionBlocks.lsb(s));
        NibbleArray msb = SectionBlocks.msb(s);
        h = fnv(h, msb == null ? new byte[2048] : msb.data);
        h = fnv(h, SectionBlocks.meta(s).data);
        h = fnv(h, s.getBlocklightArray().data);
        if (s.getSkylightArray() != null) h = fnv(h, s.getSkylightArray().data);
        for (int k = 0; k < SectionBlocks.WIDE_PARTS; k++) {
            byte[] wide = SectionBlocks.widePart(s, k);
            if (wide != null) h = fnv(h, wide);
        }
        return h ^ s.getYLocation();
    }

    private static long fnv(long h, byte[] a) {
        for (byte v : a) {
            h ^= v & 0xFF;
            h *= 0x100000001b3L;
        }
        return h;
    }

    // ---- служебное ----

    private static NBTTagCompound viaBytes(NBTTagCompound nbt) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        CompressedStreamTools.write(nbt, new DataOutputStream(bytes));
        return CompressedStreamTools
            .read(new java.io.DataInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray())));
    }

    private byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        rand.nextBytes(b);
        // Половина нулей: данные сжимаются, как настоящие
        for (int i = 0; i < n; i += 2) b[i] = 0;
        return b;
    }

    private static void waitDrained(CubicStorage s) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 120_000;
        while (s.pendingCount() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(5);
        }
    }

    private static boolean rejects(Runnable r) {
        try {
            r.run();
            return false;
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static void deleteTree(File f) {
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteTree(c);
        }
        f.delete();
    }
}
