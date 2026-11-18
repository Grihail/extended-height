package io.github.extendedheight.core.cubic.io;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.BitSet;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/** Файл области кубов или колонок: секторы 512 байт, CRC32 на запись, запись через копию */
public final class EhRegionFile implements Closeable {

    /** Вид файла: магия, код и число записей */
    public enum Kind {

        CUBES("EHCUBES\0", 1, 4096),
        COLUMNS("EHCOLMN\0", 2, 1024);

        final byte[] magic;
        final int code;
        public final int entries;

        Kind(String magic, int code, int entries) {
            this.magic = magic.getBytes(StandardCharsets.US_ASCII);
            this.code = code;
            this.entries = entries;
        }
    }

    public static final int FORMAT_VERSION = 1;
    public static final int SECTOR_SHIFT = 9;
    public static final int SECTOR = 1 << SECTOR_SHIFT;
    public static final int HEADER = 64;
    public static final int ENTRY = 8;
    public static final int RECORD_HEADER = 32;
    public static final int RECORD_VERSION = 1;
    public static final int COMPRESSION_NONE = 0;
    public static final int COMPRESSION_DEFLATE = 1;
    /** Флаг записи таблицы: куб сгенерирован и пуст, данных нет */
    public static final int FLAG_EMPTY = 1;

    /** Тест: записать данные и «упасть» до обновления таблицы */
    public static volatile boolean testCrashBeforeTable;

    /** Ответ чтения */
    public static final class Record {

        /** EMPTY: данных нет */
        public final boolean empty;
        /** Распакованные данные или null */
        public final byte[] data;
        public final long saveCounter;

        Record(boolean empty, byte[] data, long saveCounter) {
            this.empty = empty;
            this.data = data;
            this.saveCounter = saveCounter;
        }
    }

    public final File file;
    public final Kind kind;
    public final int rx, ry, rz;

    private final RandomAccessFile raf;
    private final int dataStart;
    private final int[] first;
    private final int[] count;
    private final byte[] flags;
    /** Записи таблицы, указывающие за файл или на чужие секторы */
    private final BitSet badEntries = new BitSet();
    private final BitSet used = new BitSet();
    private int totalSectors;
    private boolean closed;
    /** Были записи после последнего fsync */
    private boolean unsynced;
    /** Счётчик пользователей для кэша */
    int refs;

    private EhRegionFile(File file, Kind kind, int rx, int ry, int rz) throws IOException {
        this.file = file;
        this.kind = kind;
        this.rx = rx;
        this.ry = ry;
        this.rz = rz;
        this.first = new int[kind.entries];
        this.count = new int[kind.entries];
        this.flags = new byte[kind.entries];
        this.dataStart = (HEADER + kind.entries * ENTRY + SECTOR - 1) >> SECTOR_SHIFT;
        this.raf = new RandomAccessFile(file, "rw");
        try {
            if (raf.length() == 0) {
                create();
            } else {
                load();
            }
        } catch (IOException | RuntimeException e) {
            raf.close();
            throw e;
        }
    }

    public static EhRegionFile open(File file, Kind kind, int rx, int ry, int rz) throws IOException {
        return new EhRegionFile(file, kind, rx, ry, rz);
    }

    /** Новый файл: заголовок и пустая таблица */
    private void create() throws IOException {
        byte[] head = new byte[dataStart << SECTOR_SHIFT];
        System.arraycopy(kind.magic, 0, head, 0, 8);
        putShort(head, 8, FORMAT_VERSION);
        head[10] = (byte) kind.code;
        head[11] = (byte) SECTOR_SHIFT;
        putInt(head, 12, rx);
        putInt(head, 16, ry);
        putInt(head, 20, rz);
        putInt(head, 24, kind.entries);
        raf.seek(0);
        raf.write(head);
        used.set(0, dataStart);
        totalSectors = dataStart;
        unsynced = true;
    }

    /** Чтение заголовка и таблицы; карта свободных секторов — по таблице */
    private void load() throws IOException {
        long length = raf.length();
        if (length < (long) HEADER + kind.entries * ENTRY) {
            throw new IOException(file + ": truncated header (" + length + " bytes)");
        }
        byte[] head = new byte[HEADER + kind.entries * ENTRY];
        raf.seek(0);
        raf.readFully(head);
        if (!Arrays.equals(Arrays.copyOf(head, 8), kind.magic)) {
            throw new IOException(file + ": not a " + kind + " region file");
        }
        int version = getShort(head, 8);
        if (version != FORMAT_VERSION || head[10] != kind.code || head[11] != SECTOR_SHIFT) {
            throw new IOException(file + ": unsupported format " + version + "/" + head[10] + "/" + head[11]);
        }
        if (getInt(head, 12) != rx || getInt(head, 16) != ry
            || getInt(head, 20) != rz
            || getInt(head, 24) != kind.entries) {
            throw new IOException(file + ": header coordinates do not match the file name");
        }
        totalSectors = (int) ((length + SECTOR - 1) >> SECTOR_SHIFT);
        used.set(0, dataStart);
        for (int i = 0; i < kind.entries; i++) {
            int at = HEADER + i * ENTRY;
            int f = getInt(head, at);
            int c = getShort(head, at + 4);
            flags[i] = head[at + 6];
            if (f == 0) {
                continue;
            }
            // Запись за файлом или поверх чужой: битая, её секторы не занимаем
            if (f < dataStart || c == 0
                || (long) f + c > totalSectors
                || used.get(f, f + c)
                    .cardinality() != 0) {
                badEntries.set(i);
                continue;
            }
            first[i] = f;
            count[i] = c;
            used.set(f, f + c);
        }
    }

    /** null — записи нет; EMPTY — запись без данных */
    public synchronized Record read(int index, int cx, int cy, int cz) throws IOException {
        ensureOpen();
        if (badEntries.get(index)) {
            throw new CorruptRecordException("table entry " + index + " points outside the file or overlaps", null);
        }
        if (first[index] == 0) {
            return (flags[index] & FLAG_EMPTY) != 0 ? new Record(true, null, 0) : null;
        }
        byte[] raw = new byte[count[index] << SECTOR_SHIFT];
        raf.seek((long) first[index] << SECTOR_SHIFT);
        int got = readUpTo(raw);
        int len = getInt(raw, 0);
        if (got < RECORD_HEADER || len < 0 || len > got - RECORD_HEADER) {
            throw new CorruptRecordException("record length " + len + " does not fit " + got + " bytes", raw);
        }
        byte[] payload = Arrays.copyOfRange(raw, RECORD_HEADER, RECORD_HEADER + len);
        CRC32 crc = new CRC32();
        crc.update(payload);
        if ((int) crc.getValue() != getInt(raw, 8)) {
            throw new CorruptRecordException("CRC mismatch", Arrays.copyOf(raw, RECORD_HEADER + len));
        }
        if (raw[4] != RECORD_VERSION) {
            throw new CorruptRecordException(
                "unknown record version " + raw[4],
                Arrays.copyOf(raw, RECORD_HEADER + len));
        }
        int rcx = getInt(raw, 12), rcy = getInt(raw, 16), rcz = getInt(raw, 20);
        if (rcx != cx || rcy != cy || rcz != cz) {
            throw new CorruptRecordException(
                "record is for " + rcx + "," + rcy + "," + rcz + ", expected " + cx + "," + cy + "," + cz,
                Arrays.copyOf(raw, RECORD_HEADER + len));
        }
        long counter = getLong(raw, 24);
        byte[] data;
        if (raw[5] == COMPRESSION_NONE) {
            data = payload;
        } else if (raw[5] == COMPRESSION_DEFLATE) {
            try {
                data = inflate(payload);
            } catch (DataFormatException e) {
                throw new CorruptRecordException("inflate: " + e.getMessage(), Arrays.copyOf(raw, RECORD_HEADER + len));
            }
        } else {
            throw new CorruptRecordException("unknown compression " + raw[5], Arrays.copyOf(raw, RECORD_HEADER + len));
        }
        return new Record(false, data, counter);
    }

    /** Записать данные: сжатие вне замка, затем новые секторы, таблица, освобождение старых */
    public void write(int index, int cx, int cy, int cz, byte[] data) throws IOException {
        byte[] packed = deflate(data);
        writeRecord(index, cx, cy, cz, packed, COMPRESSION_DEFLATE);
    }

    private synchronized void writeRecord(int index, int cx, int cy, int cz, byte[] payload, int compression)
        throws IOException {
        ensureOpen();
        int need = (RECORD_HEADER + payload.length + SECTOR - 1) >> SECTOR_SHIFT;
        if (need > 0xFFFF) {
            throw new IOException("record " + cx + "," + cy + "," + cz + " is too large: " + payload.length + " bytes");
        }
        long counter = 1;
        if (first[index] != 0) {
            byte[] old = new byte[8];
            raf.seek(((long) first[index] << SECTOR_SHIFT) + 24);
            raf.readFully(old);
            counter = getLong(old, 0) + 1;
        }
        byte[] rec = new byte[need << SECTOR_SHIFT];
        putInt(rec, 0, payload.length);
        rec[4] = RECORD_VERSION;
        rec[5] = (byte) compression;
        CRC32 crc = new CRC32();
        crc.update(payload);
        putInt(rec, 8, (int) crc.getValue());
        putInt(rec, 12, cx);
        putInt(rec, 16, cy);
        putInt(rec, 20, cz);
        putLong(rec, 24, counter);
        System.arraycopy(payload, 0, rec, RECORD_HEADER, payload.length);
        int at = allocate(need);
        // 1. данные в свободные секторы (старая запись цела)
        raf.seek((long) at << SECTOR_SHIFT);
        raf.write(rec);
        used.set(at, at + need);
        if (testCrashBeforeTable) {
            throw new IOException("simulated crash before the table update");
        }
        // 2. 8 байт таблицы; 3. освобождение старых секторов
        setEntry(index, at, need, 0);
    }

    /** Куб сгенерирован и пуст: только флаг в таблице */
    public synchronized void writeEmpty(int index) throws IOException {
        ensureOpen();
        setEntry(index, 0, 0, FLAG_EMPTY);
    }

    /** Убрать запись */
    public synchronized void delete(int index) throws IOException {
        ensureOpen();
        setEntry(index, 0, 0, 0);
    }

    private void setEntry(int index, int f, int c, int flag) throws IOException {
        byte[] e = new byte[ENTRY];
        putInt(e, 0, f);
        putShort(e, 4, c);
        e[6] = (byte) flag;
        raf.seek(HEADER + (long) index * ENTRY);
        raf.write(e);
        unsynced = true;
        if (first[index] != 0) {
            used.clear(first[index], first[index] + count[index]);
        }
        badEntries.clear(index);
        first[index] = f;
        count[index] = c;
        flags[index] = (byte) flag;
    }

    /** Наименьший подходящий свободный промежуток, иначе хвост файла */
    private int allocate(int need) {
        int best = -1, bestLen = Integer.MAX_VALUE;
        int pos = used.nextClearBit(dataStart);
        while (pos < totalSectors) {
            int end = Math.min(used.nextSetBit(pos) < 0 ? totalSectors : used.nextSetBit(pos), totalSectors);
            int len = end - pos;
            if (end == totalSectors) {
                // Свободный хвост можно удлинить
                if (best < 0) {
                    best = pos;
                }
                break;
            }
            if (len >= need && len < bestLen) {
                best = pos;
                bestLen = len;
                if (len == need) {
                    break;
                }
            }
            pos = used.nextClearBit(end);
        }
        int at = best >= 0 ? best : totalSectors;
        totalSectors = Math.max(totalSectors, at + need);
        return at;
    }

    /** fsync и обрезка свободного хвоста */
    public synchronized void sync() throws IOException {
        ensureOpen();
        trimTail();
        if (unsynced) {
            raf.getFD()
                .sync();
            unsynced = false;
        }
    }

    private void trimTail() throws IOException {
        int last = used.length();
        if (last < totalSectors) {
            totalSectors = Math.max(last, dataStart);
            raf.setLength((long) totalSectors << SECTOR_SHIFT);
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        try {
            trimTail();
            if (unsynced) {
                raf.getFD()
                    .sync();
            }
        } finally {
            raf.close();
        }
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    private void ensureOpen() throws IOException {
        if (closed) {
            throw new IOException(file + " is closed");
        }
    }

    // ---- сведения для проверок ----

    /** Смещение записи в байтах или -1 */
    public synchronized long recordOffset(int index) {
        return first[index] == 0 ? -1 : (long) first[index] << SECTOR_SHIFT;
    }

    /** Секторов под живые записи */
    public synchronized int liveSectors() {
        return used.cardinality() - dataStart;
    }

    public int headerSectors() {
        return dataStart;
    }

    public synchronized long length() throws IOException {
        return raf.length();
    }

    public synchronized boolean hasEntry(int index) {
        return first[index] != 0 || (flags[index] & FLAG_EMPTY) != 0;
    }

    public synchronized boolean isEmptyEntry(int index) {
        return first[index] == 0 && (flags[index] & FLAG_EMPTY) != 0;
    }

    // ---- сжатие ----

    private static final ThreadLocal<Deflater> DEFLATER = ThreadLocal.withInitial(Deflater::new);
    private static final ThreadLocal<Inflater> INFLATER = ThreadLocal.withInitial(Inflater::new);

    static byte[] deflate(byte[] data) {
        Deflater d = DEFLATER.get();
        d.reset();
        d.setInput(data);
        d.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, data.length / 4));
        byte[] buf = new byte[8192];
        while (!d.finished()) {
            int n = d.deflate(buf);
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    static byte[] inflate(byte[] packed) throws DataFormatException {
        Inflater inf = INFLATER.get();
        inf.reset();
        inf.setInput(packed);
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(256, packed.length * 4));
        byte[] buf = new byte[8192];
        while (!inf.finished()) {
            int n = inf.inflate(buf);
            if (n == 0 && (inf.needsInput() || inf.needsDictionary())) {
                throw new DataFormatException("truncated deflate stream");
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    // ---- байты ----

    private int readUpTo(byte[] buf) throws IOException {
        int got = 0;
        while (got < buf.length) {
            int n = raf.read(buf, got, buf.length - got);
            if (n < 0) {
                break;
            }
            got += n;
        }
        return got;
    }

    static void putInt(byte[] b, int at, int v) {
        b[at] = (byte) (v >>> 24);
        b[at + 1] = (byte) (v >>> 16);
        b[at + 2] = (byte) (v >>> 8);
        b[at + 3] = (byte) v;
    }

    static int getInt(byte[] b, int at) {
        return (b[at] & 0xFF) << 24 | (b[at + 1] & 0xFF) << 16 | (b[at + 2] & 0xFF) << 8 | (b[at + 3] & 0xFF);
    }

    static void putShort(byte[] b, int at, int v) {
        b[at] = (byte) (v >>> 8);
        b[at + 1] = (byte) v;
    }

    static int getShort(byte[] b, int at) {
        return (b[at] & 0xFF) << 8 | (b[at + 1] & 0xFF);
    }

    static void putLong(byte[] b, int at, long v) {
        putInt(b, at, (int) (v >>> 32));
        putInt(b, at + 4, (int) v);
    }

    static long getLong(byte[] b, int at) {
        return ((long) getInt(b, at) << 32) | (getInt(b, at + 4) & 0xFFFFFFFFL);
    }
}
