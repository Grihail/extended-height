package io.github.extendedheight.core.cubic.io;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.storage.IThreadedFileIO;
import net.minecraft.world.storage.ThreadedFileIOBase;

import io.github.extendedheight.ExtendedHeightMod;
import io.github.extendedheight.Tags;
import io.github.extendedheight.core.cubic.CubicLimits;

/** Хранилище eh-cubic/: кубы (кодек v2) и колонки (NBT), запись в потоке ThreadedFileIOBase, очередь незаписанного */
public final class CubicStorage implements IThreadedFileIO, Closeable {

    public static final String DIR = "eh-cubic";
    /** 2 — формат v2 (палитра, однородные кубы в оглавлении, записи без дыр) */
    public static final int INFO_FORMAT = 2;
    /** Записей за один вызов writeNextIO: ванильный поток спит 10 мс между вызовами */
    private static final int BATCH = 64;
    private static final long BATCH_NANOS = 20_000_000L;

    public enum Status {
        DATA,
        EMPTY,
        ABSENT,
        CORRUPT
    }

    /** Ответ чтения: nbt только для DATA */
    public static final class ReadResult {

        public final Status status;
        public final NBTTagCompound nbt;
        public final String error;

        ReadResult(Status status, NBTTagCompound nbt, String error) {
            this.status = status;
            this.nbt = nbt;
            this.error = error;
        }
    }

    private static final ReadResult ABSENT = new ReadResult(Status.ABSENT, null, null);
    private static final ReadResult EMPTY = new ReadResult(Status.EMPTY, null, null);

    /** Ключ очереди: куб или колонка */
    private static final class Key {

        final boolean column;
        final int x, y, z;

        Key(boolean column, int x, int y, int z) {
            this.column = column;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Key)) return false;
            Key k = (Key) o;
            return column == k.column && x == k.x && y == k.y && z == k.z;
        }

        @Override
        public int hashCode() {
            int h = x * 0x9E3779B1 + y * 0x85EBCA77;
            return (h ^ (h >>> 15)) * 31 + z * 0xC2B2AE3D + (column ? 1 : 0);
        }
    }

    /** Снимок для записи: nbt == null — EMPTY */
    private static final class Pending {

        final NBTTagCompound nbt;

        Pending(NBTTagCompound nbt) {
            this.nbt = nbt;
        }
    }

    public final File root;
    private final File cubesDir;
    private final File columnsDir;
    private final File corruptDir;
    private final int yLimitLog2;
    private final boolean ioThread;
    private final RegionCache cache;
    private final LinkedHashMap<Key, Pending> pending = new LinkedHashMap<>();
    private final Object writeLock = new Object();

    public final AtomicLong recordsWritten = new AtomicLong();
    /** Однородные кубы, записанные прямо в оглавление */
    public final AtomicLong inlineWrites = new AtomicLong();
    /** Записи, которые сжатие сделало короче */
    public final AtomicLong deflatedWrites = new AtomicLong();
    /** Время записи без ожидания очереди: кодек, сжатие, файл */
    public final AtomicLong writeNanos = new AtomicLong();
    public final AtomicLong writeErrors = new AtomicLong();
    public final AtomicLong corruptReads = new AtomicLong();

    /** ioThread = false: запись только через flush в вызывающем потоке */
    public CubicStorage(File dimensionDir, int yLimitLog2, int maxOpenFiles, boolean ioThread) {
        if (!CubicLimits.isValidLog2(yLimitLog2)) {
            throw new IllegalArgumentException("Bad Y limit log2 " + yLimitLog2);
        }
        this.root = new File(dimensionDir, DIR);
        this.cubesDir = new File(root, "cubes");
        this.columnsDir = new File(root, "columns");
        this.corruptDir = new File(root, "corrupt");
        this.yLimitLog2 = yLimitLog2;
        this.ioThread = ioThread;
        this.cache = new RegionCache(maxOpenFiles);
    }

    public RegionCache cache() {
        return cache;
    }

    // ---- cubic.dat ----

    /** Пишет cubic.dat, если его нет; возвращает действующий */
    public NBTTagCompound initInfo(String generator) throws IOException {
        NBTTagCompound info = readInfo();
        if (info != null) {
            if (info.getInteger("Format") != INFO_FORMAT) {
                throw new IOException(
                    root + ": cubic data format "
                        + info.getInteger("Format")
                        + " is not supported (this version reads "
                        + INFO_FORMAT
                        + ")");
            }
            return info;
        }
        info = new NBTTagCompound();
        info.setInteger("Format", INFO_FORMAT);
        info.setInteger("YLimitLog2", yLimitLog2);
        info.setString("Generator", generator == null ? "" : generator);
        info.setString("CreatedBy", Tags.VERSION);
        mkdirs(root);
        File tmp = new File(root, "cubic.dat.tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            CompressedStreamTools.writeCompressed(info, out);
        }
        Files.move(tmp.toPath(), new File(root, "cubic.dat").toPath());
        return info;
    }

    public NBTTagCompound readInfo() throws IOException {
        File f = new File(root, "cubic.dat");
        if (!f.isFile()) {
            return null;
        }
        try (InputStream in = new FileInputStream(f)) {
            return CompressedStreamTools.readCompressed(in);
        }
    }

    // ---- кубы ----

    public ReadResult readCube(int cx, int cy, int cz) {
        CubicLimits.checkCubeY(cy, yLimitLog2);
        return read(new Key(false, cx, cy, cz));
    }

    /** nbt == null — куб сгенерирован и пуст (флаг EMPTY) */
    public void writeCube(int cx, int cy, int cz, NBTTagCompound nbt) {
        CubicLimits.checkCubeY(cy, yLimitLog2);
        enqueue(new Key(false, cx, cy, cz), nbt);
    }

    // ---- колонки ----

    public ReadResult readColumn(int cx, int cz) {
        return read(new Key(true, cx, 0, cz));
    }

    public void writeColumn(int cx, int cz, NBTTagCompound nbt) {
        if (nbt == null) {
            throw new IllegalArgumentException("column record must have data");
        }
        enqueue(new Key(true, cx, 0, cz), nbt);
    }

    // ---- общее ----

    private void enqueue(Key key, NBTTagCompound nbt) {
        synchronized (pending) {
            pending.put(key, new Pending(nbt));
        }
        if (ioThread) {
            ThreadedFileIOBase.threadedIOInstance.queueIO(this);
        }
    }

    /** Незаписанных в очереди */
    public int pendingCount() {
        synchronized (pending) {
            return pending.size();
        }
    }

    private ReadResult read(Key key) {
        Pending p;
        synchronized (pending) {
            p = pending.get(key);
        }
        if (p != null) {
            return p.nbt == null ? EMPTY : new ReadResult(Status.DATA, (NBTTagCompound) p.nbt.copy(), null);
        }
        File file = fileOf(key);
        EhRegionFile f = null;
        try {
            if (!file.isFile()) {
                return ABSENT;
            }
            f = acquire(key, file);
            EhRegionFile.Record r = f.read(indexOf(key));
            if (r == null) {
                return ABSENT;
            }
            if (r.type == EhRegionFile.T_EMPTY) {
                return EMPTY;
            }
            if (r.type == EhRegionFile.T_INLINE) {
                try {
                    return new ReadResult(Status.DATA, CubeCodec.fromInline(r.inline), null);
                } catch (RuntimeException e) {
                    byte[] raw = new byte[8];
                    EhRegionFile.putLong(raw, 0, r.inline);
                    throw new CorruptRecordException("inline entry: " + e.getMessage(), raw);
                }
            }
            try {
                NBTTagCompound nbt = key.column
                    ? CompressedStreamTools.read(new DataInputStream(new ByteArrayInputStream(r.data)))
                    : CubeCodec.decode(r.data);
                return new ReadResult(Status.DATA, nbt, null);
            } catch (IOException | RuntimeException e) {
                throw new CorruptRecordException("data: " + e, r.data);
            }
        } catch (CorruptRecordException e) {
            corruptReads.incrementAndGet();
            saveCorrupt(key, e);
            return new ReadResult(Status.CORRUPT, null, e.getMessage());
        } catch (IOException e) {
            ExtendedHeightMod.LOG.error("Cubic storage: cannot read {}", describe(key), e);
            return new ReadResult(Status.CORRUPT, null, e.toString());
        } finally {
            if (f != null) {
                cache.release(f);
            }
        }
    }

    /** Копия битой записи в corrupt/ и ошибка в журнал */
    private void saveCorrupt(Key key, CorruptRecordException e) {
        ExtendedHeightMod.LOG.error("Cubic storage: corrupt record {}: {}", describe(key), e.getMessage());
        if (e.raw == null) {
            return;
        }
        try {
            mkdirs(corruptDir);
            String name = (key.column ? "k." + key.x + "." + key.z : "c." + key.x + "." + key.y + "." + key.z) + "."
                + System.currentTimeMillis()
                + ".bin";
            Files.write(new File(corruptDir, name).toPath(), e.raw);
        } catch (IOException io) {
            ExtendedHeightMod.LOG.error("Cubic storage: cannot save a copy of the corrupt record", io);
        }
    }

    /** Поток записи: пачка записей за вызов; true — в очереди ещё есть */
    @Override
    public boolean writeNextIO() {
        long start = System.nanoTime();
        for (int i = 0; i < BATCH && System.nanoTime() - start < BATCH_NANOS; i++) {
            if (!writeOne()) {
                return false;
            }
        }
        return pendingCount() > 0;
    }

    /** Одна запись из очереди; записи идут по одной, чтобы новая не обогнала старую */
    private boolean writeOne() {
        synchronized (writeLock) {
            Key key;
            Pending p;
            synchronized (pending) {
                Iterator<Map.Entry<Key, Pending>> it = pending.entrySet()
                    .iterator();
                if (!it.hasNext()) {
                    return false;
                }
                Map.Entry<Key, Pending> e = it.next();
                key = e.getKey();
                p = e.getValue();
            }
            EhRegionFile f = null;
            long start = System.nanoTime();
            try {
                f = acquire(key, fileOf(key));
                long inline;
                if (p.nbt == null) {
                    f.writeEmpty(indexOf(key));
                } else if (!key.column && (inline = CubeCodec.inlineEntry(p.nbt)) != 0) {
                    f.writeInline(indexOf(key), inline);
                    inlineWrites.incrementAndGet();
                } else {
                    byte[] raw;
                    if (key.column) {
                        ByteArrayOutputStream bytes = new ByteArrayOutputStream(4096);
                        CompressedStreamTools.write(p.nbt, new DataOutputStream(bytes));
                        raw = bytes.toByteArray();
                    } else {
                        raw = CubeCodec.encode(p.nbt);
                    }
                    CubeCodec.Packed packed = CubeCodec.pack(raw);
                    f.write(indexOf(key), packed.bytes, packed.flags);
                    if (packed.flags != 0) deflatedWrites.incrementAndGet();
                }
                recordsWritten.incrementAndGet();
                writeNanos.addAndGet(System.nanoTime() - start);
            } catch (IOException | RuntimeException e) {
                writeErrors.incrementAndGet();
                ExtendedHeightMod.LOG.error("Cubic storage: cannot write {}", describe(key), e);
            } finally {
                if (f != null) {
                    cache.release(f);
                }
                synchronized (pending) {
                    // Новый снимок того же ключа остаётся в очереди
                    if (pending.get(key) == p) {
                        pending.remove(key);
                    }
                }
            }
            return true;
        }
    }

    /** Записать всю очередь в этом потоке и сделать fsync (сохранение мира, выход) */
    public void flush() throws IOException {
        while (writeOne()) {
            // пусто
        }
        cache.syncAll();
    }

    @Override
    public void close() throws IOException {
        flush();
        cache.closeAll();
    }

    private EhRegionFile acquire(Key key, File file) throws IOException {
        if (key.column) {
            return cache.acquire(
                file,
                EhRegionFile.Kind.COLUMNS,
                CubicLimits.columnRegion(key.x),
                0,
                CubicLimits.columnRegion(key.z));
        }
        return cache.acquire(
            file,
            EhRegionFile.Kind.CUBES,
            CubicLimits.cubeRegion(key.x),
            CubicLimits.cubeRegion(key.y),
            CubicLimits.cubeRegion(key.z));
    }

    private File fileOf(Key key) {
        if (key.column) {
            return new File(
                columnsDir,
                "k." + CubicLimits.columnRegion(key.x) + "." + CubicLimits.columnRegion(key.z) + ".ehk");
        }
        return new File(
            cubesDir,
            "c." + CubicLimits.cubeRegion(
                key.x) + "." + CubicLimits.cubeRegion(key.y) + "." + CubicLimits.cubeRegion(key.z) + ".ehc");
    }

    /** Номер записи в таблице области */
    private static int indexOf(Key key) {
        if (key.column) {
            return CubicLimits.columnLocal(key.z) << 5 | CubicLimits.columnLocal(key.x);
        }
        return (CubicLimits.cubeLocal(key.y) << 8) | (CubicLimits.cubeLocal(key.z) << 4) | CubicLimits.cubeLocal(key.x);
    }

    /** Файл и номер записи куба: для проверок стенда */
    public File cubeFile(int cx, int cy, int cz) {
        return fileOf(new Key(false, cx, cy, cz));
    }

    public static int cubeIndex(int cx, int cy, int cz) {
        return indexOf(new Key(false, cx, cy, cz));
    }

    public File corruptDir() {
        return corruptDir;
    }

    private static String describe(Key key) {
        return key.column ? "column " + key.x + "," + key.z : "cube " + key.x + "," + key.y + "," + key.z;
    }

    private static void mkdirs(File dir) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("Cannot create " + dir);
        }
    }
}
