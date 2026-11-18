package io.github.extendedheight.core.cubic.io;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/** Файл области v2: оглавление с однородными кубами, записи точной длины (кратно 8 байтам), без дыр */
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

    public static final int FORMAT_VERSION = 2;
    /** Единица смещения и длины: 8 байт */
    public static final int UNIT_SHIFT = 3;
    public static final int UNIT = 1 << UNIT_SHIFT;
    public static final int HEADER = 64;
    public static final int ENTRY = 8;
    /** Заголовок записи: CRC32, номер записи, версия, флаги */
    public static final int RECORD_HEADER = 8;
    public static final int RECORD_VERSION = 2;
    public static final int MAX_RECORD = 0xFFFFFF;
    /** Флаг записи: данные сжаты deflate */
    public static final int FLAG_DEFLATE = 1;

    /** Тип записи оглавления (старший байт) */
    public static final int T_ABSENT = 0, T_EMPTY = 1, T_INLINE = 2, T_RECORD = 3;

    /** Свободное место, которое терпим без переезда записей: доля живых и минимум в байтах */
    static final int SLACK_PERCENT = 3;
    static final int SLACK_MIN = 16384;
    /** Переездов за одну запись и сколько хвостовых записей смотреть */
    static final int MAX_MOVES = 2;
    static final int MOVE_SCAN = 8;

    /** Тест: записать данные и «упасть» до обновления оглавления */
    public static volatile boolean testCrashBeforeTable;

    /** Ответ чтения: EMPTY, однородный куб из оглавления или данные */
    public static final class Record {

        public final int type;
        /** Запись оглавления однородного куба */
        public final long inline;
        /** Распакованные данные (только T_RECORD) */
        public final byte[] data;
        public final boolean deflated;

        Record(int type, long inline, byte[] data, boolean deflated) {
            this.type = type;
            this.inline = inline;
            this.data = data;
            this.deflated = deflated;
        }
    }

    static final Record EMPTY_RECORD = new Record(T_EMPTY, 0, null, false);

    public final File file;
    public final Kind kind;
    public final int rx, ry, rz;

    private final RandomAccessFile raf;
    /** Начало данных в единицах */
    private final long dataStart;
    private final long[] entry;
    /** Записи, указывающие за файл или на чужие байты */
    private final BitSet badEntries = new BitSet();
    /** Смещение записи → номер; строится при первом переезде */
    private TreeMap<Long, Integer> byOffset;
    /** Свободные куски: смещение → длина (единицы) */
    private final TreeMap<Long, Long> freeByOffset = new TreeMap<>();
    /** Те же куски по размеру: длина << 32 | смещение */
    private final TreeSet<Long> freeBySize = new TreeSet<>();
    /** Конец данных (единицы); за ним — пусто */
    private long end;
    private long freeUnits;
    private long liveUnits;
    private long liveBytes;
    private boolean closed;
    private boolean unsynced;
    /** Переездов записей ради плотности */
    private long moves;
    /** Счётчик пользователей для кэша */
    int refs;

    private EhRegionFile(File file, Kind kind, int rx, int ry, int rz) throws IOException {
        this.file = file;
        this.kind = kind;
        this.rx = rx;
        this.ry = ry;
        this.rz = rz;
        this.entry = new long[kind.entries];
        this.dataStart = (HEADER + (long) kind.entries * ENTRY) >> UNIT_SHIFT;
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

    /** Новый файл: заголовок и пустое оглавление */
    private void create() throws IOException {
        byte[] head = new byte[(int) (dataStart << UNIT_SHIFT)];
        System.arraycopy(kind.magic, 0, head, 0, 8);
        putShort(head, 8, FORMAT_VERSION);
        head[10] = (byte) kind.code;
        head[11] = (byte) UNIT_SHIFT;
        putInt(head, 12, rx);
        putInt(head, 16, ry);
        putInt(head, 20, rz);
        putInt(head, 24, kind.entries);
        raf.seek(0);
        raf.write(head);
        end = dataStart;
        unsynced = true;
    }

    /** Заголовок и оглавление; свободные куски — промежутки между записями */
    private void load() throws IOException {
        long length = raf.length();
        int tocBytes = (int) (dataStart << UNIT_SHIFT);
        if (length < tocBytes) {
            throw new IOException(file + ": truncated header (" + length + " bytes)");
        }
        byte[] head = new byte[tocBytes];
        raf.seek(0);
        raf.readFully(head);
        if (!Arrays.equals(Arrays.copyOf(head, 8), kind.magic)) {
            throw new IOException(file + ": not a " + kind + " region file");
        }
        int version = getShort(head, 8);
        if (version != FORMAT_VERSION || head[10] != kind.code || head[11] != UNIT_SHIFT) {
            throw new IOException(file + ": unsupported format " + version + "/" + head[10] + "/" + head[11]);
        }
        if (getInt(head, 12) != rx || getInt(head, 16) != ry
            || getInt(head, 20) != rz
            || getInt(head, 24) != kind.entries) {
            throw new IOException(file + ": header coordinates do not match the file name");
        }
        long fileUnits = length >> UNIT_SHIFT;
        long[] sorted = new long[kind.entries];
        int n = 0;
        for (int i = 0; i < kind.entries; i++) {
            long e = getLong(head, HEADER + i * ENTRY);
            entry[i] = e;
            int type = typeOf(e);
            if (type == T_RECORD) {
                long off = offsetOf(e);
                int len = lengthOf(e);
                // Запись за файлом или с битой длиной: не занимает места
                if (off < dataStart || len < RECORD_HEADER || off + units(len) > fileUnits) {
                    badEntries.set(i);
                    continue;
                }
                sorted[n++] = off << 12 | i;
            } else if (type > T_RECORD) {
                badEntries.set(i);
            }
        }
        Arrays.sort(sorted, 0, n);
        long pos = dataStart;
        for (int k = 0; k < n; k++) {
            int i = (int) (sorted[k] & 0xFFF);
            long off = sorted[k] >>> 12;
            long u = units(lengthOf(entry[i]));
            // Наложение на предыдущую: битая
            if (off < pos) {
                badEntries.set(i);
                continue;
            }
            if (off > pos) {
                addFree(pos, off - pos);
            }
            liveUnits += u;
            liveBytes += lengthOf(entry[i]);
            pos = off + u;
        }
        end = pos;
    }

    /** null — записи нет */
    public synchronized Record read(int index) throws IOException {
        ensureOpen();
        if (badEntries.get(index)) {
            throw new CorruptRecordException(
                "table entry " + index + " is broken or overlaps (" + Long.toHexString(entry[index]) + ")",
                null);
        }
        long e = entry[index];
        switch (typeOf(e)) {
            case T_ABSENT:
                return null;
            case T_EMPTY:
                return EMPTY_RECORD;
            case T_INLINE:
                return new Record(T_INLINE, e, null, false);
            default:
                break;
        }
        int len = lengthOf(e);
        byte[] raw = new byte[len];
        raf.seek(offsetOf(e) << UNIT_SHIFT);
        raf.readFully(raw);
        CRC32 crc = new CRC32();
        crc.update(raw, 4, len - 4);
        if ((int) crc.getValue() != getInt(raw, 0)) {
            throw new CorruptRecordException("CRC mismatch", raw);
        }
        if (getShort(raw, 4) != index) {
            throw new CorruptRecordException("record is for entry " + getShort(raw, 4) + ", expected " + index, raw);
        }
        if (raw[6] != RECORD_VERSION) {
            throw new CorruptRecordException("unknown record version " + raw[6], raw);
        }
        boolean deflated = (raw[7] & FLAG_DEFLATE) != 0;
        byte[] data;
        if (deflated) {
            try {
                data = inflate(raw, RECORD_HEADER, len - RECORD_HEADER);
            } catch (DataFormatException ex) {
                throw new CorruptRecordException("inflate: " + ex.getMessage(), raw);
            }
        } else {
            data = Arrays.copyOfRange(raw, RECORD_HEADER, len);
        }
        return new Record(T_RECORD, 0, data, deflated);
    }

    /** Записать данные как есть (flags — FLAG_DEFLATE, если payload уже сжат) */
    public synchronized void write(int index, byte[] payload, int flags) throws IOException {
        ensureOpen();
        int len = RECORD_HEADER + payload.length;
        if (len > MAX_RECORD) {
            throw new IOException("record " + index + " in " + file + " is too large: " + payload.length + " bytes");
        }
        long u = units(len);
        byte[] rec = new byte[(int) (u << UNIT_SHIFT)];
        putShort(rec, 4, index);
        rec[6] = RECORD_VERSION;
        rec[7] = (byte) flags;
        System.arraycopy(payload, 0, rec, RECORD_HEADER, payload.length);
        CRC32 crc = new CRC32();
        crc.update(rec, 4, len - 4);
        putInt(rec, 0, (int) crc.getValue());
        long off = allocate(u, Long.MAX_VALUE);
        // 1. данные в свободное место (старая запись цела)
        raf.seek(off << UNIT_SHIFT);
        raf.write(rec);
        if (testCrashBeforeTable) {
            throw new IOException("simulated crash before the table update");
        }
        // 2. 8 байт оглавления; 3. старое место — в свободное
        setEntry(index, (long) T_RECORD << 56 | (long) len << 32 | off);
        compact();
    }

    /** Однородный куб: только оглавление (старший байт записи — T_INLINE) */
    public synchronized void writeInline(int index, long inline) throws IOException {
        ensureOpen();
        if (typeOf(inline) != T_INLINE) {
            throw new IllegalArgumentException("not an inline entry: " + Long.toHexString(inline));
        }
        setEntry(index, inline);
        compact();
    }

    /** Куб сгенерирован и пуст */
    public synchronized void writeEmpty(int index) throws IOException {
        ensureOpen();
        setEntry(index, (long) T_EMPTY << 56);
        compact();
    }

    public synchronized void delete(int index) throws IOException {
        ensureOpen();
        setEntry(index, 0);
        compact();
    }

    private void setEntry(int index, long e) throws IOException {
        byte[] b = new byte[ENTRY];
        putLong(b, 0, e);
        raf.seek(HEADER + (long) index * ENTRY);
        raf.write(b);
        unsynced = true;
        long old = entry[index];
        if (typeOf(old) == T_RECORD && !badEntries.get(index)) {
            long off = offsetOf(old);
            if (byOffset != null) byOffset.remove(off);
            liveUnits -= units(lengthOf(old));
            liveBytes -= lengthOf(old);
            release(off, units(lengthOf(old)));
        }
        badEntries.clear(index);
        entry[index] = e;
        if (typeOf(e) == T_RECORD) {
            if (byOffset != null) byOffset.put(offsetOf(e), index);
            liveUnits += units(lengthOf(e));
            liveBytes += lengthOf(e);
        }
    }

    // ---- место ----

    /** Наименьший подходящий свободный кусок левее limit, иначе конец (если limit не задан) или -1 */
    private long allocate(long u, long limit) {
        Long key = freeBySize.ceiling(u << 32);
        while (key != null) {
            long off = key & 0xFFFFFFFFL;
            if (off < limit) {
                long len = key >>> 32;
                removeFree(off, len);
                if (len > u) {
                    addFree(off + u, len - u);
                }
                return off;
            }
            key = freeBySize.higher(key);
        }
        if (limit != Long.MAX_VALUE) {
            return -1;
        }
        long off = end;
        end += u;
        return off;
    }

    /** Освободить кусок: слить с соседями; у конца — укоротить данные */
    private void release(long off, long u) {
        Map.Entry<Long, Long> prev = freeByOffset.floorEntry(off - 1);
        if (prev != null && prev.getKey() + prev.getValue() == off) {
            removeFree(prev.getKey(), prev.getValue());
            off = prev.getKey();
            u += prev.getValue();
        }
        Long next = freeByOffset.get(off + u);
        if (next != null) {
            removeFree(off + u, next);
            u += next;
        }
        if (off + u == end) {
            end = off;
        } else {
            addFree(off, u);
        }
    }

    private void addFree(long off, long u) {
        freeByOffset.put(off, u);
        freeBySize.add(u << 32 | off);
        freeUnits += u;
    }

    private void removeFree(long off, long u) {
        freeByOffset.remove(off);
        freeBySize.remove(u << 32 | off);
        freeUnits -= u;
    }

    /** Свободного больше допуска: хвостовые записи переезжают в подходящие куски левее */
    private void compact() throws IOException {
        for (int m = 0; m < MAX_MOVES; m++) {
            if (freeUnits << UNIT_SHIFT <= Math.max(SLACK_MIN, (liveUnits << UNIT_SHIFT) * SLACK_PERCENT / 100)) {
                return;
            }
            boolean moved = false;
            Iterator<Map.Entry<Long, Integer>> it = offsets().descendingMap()
                .entrySet()
                .iterator();
            for (int k = 0; k < MOVE_SCAN && it.hasNext() && !moved; k++) {
                Map.Entry<Long, Integer> last = it.next();
                long off = last.getKey();
                int index = last.getValue();
                long e = entry[index];
                long u = units(lengthOf(e));
                long to = allocate(u, off);
                if (to < 0) {
                    continue;
                }
                // Копия в свободный кусок, затем оглавление; байты не проверяются
                byte[] raw = new byte[(int) (u << UNIT_SHIFT)];
                raf.seek(off << UNIT_SHIFT);
                raf.readFully(raw);
                raf.seek(to << UNIT_SHIFT);
                raf.write(raw);
                setEntry(index, e & ~0xFFFFFFFFL | to);
                moves++;
                moved = true;
            }
            if (!moved) {
                return;
            }
        }
    }

    /** Карта смещений записей: строится по оглавлению при первой нужде */
    private TreeMap<Long, Integer> offsets() {
        if (byOffset == null) {
            byOffset = new TreeMap<>();
            for (int i = 0; i < entry.length; i++) {
                if (typeOf(entry[i]) == T_RECORD && !badEntries.get(i)) {
                    byOffset.put(offsetOf(entry[i]), i);
                }
            }
        }
        return byOffset;
    }

    /** fsync и обрезка пустого хвоста */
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
        if (raf.length() > end << UNIT_SHIFT) {
            raf.setLength(end << UNIT_SHIFT);
            unsynced = true;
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

    // ---- сведения для проверок и замеров ----

    /** Смещение записи в байтах или -1 */
    public synchronized long recordOffset(int index) {
        return typeOf(entry[index]) == T_RECORD ? offsetOf(entry[index]) << UNIT_SHIFT : -1;
    }

    /** Сумма точных длин живых записей с заголовками */
    public synchronized long liveBytes() {
        return liveBytes;
    }

    /** Байт данных от конца оглавления до конца последней записи */
    public synchronized long dataBytes() {
        return (end - dataStart) << UNIT_SHIFT;
    }

    public synchronized long freeBytes() {
        return freeUnits << UNIT_SHIFT;
    }

    public synchronized long moves() {
        return moves;
    }

    public long headerBytes() {
        return dataStart << UNIT_SHIFT;
    }

    public synchronized long length() throws IOException {
        return raf.length();
    }

    public synchronized int typeAt(int index) {
        return typeOf(entry[index]);
    }

    public synchronized boolean hasEntry(int index) {
        return typeOf(entry[index]) != T_ABSENT;
    }

    /** Число записей по типам: ABSENT, EMPTY, INLINE, RECORD */
    public synchronized int[] typeCounts() {
        int[] c = new int[4];
        for (long e : entry) {
            int t = typeOf(e);
            if (t < 4) c[t]++;
        }
        return c;
    }

    // ---- оглавление ----

    public static int typeOf(long e) {
        return (int) (e >>> 56);
    }

    static long offsetOf(long e) {
        return e & 0xFFFFFFFFL;
    }

    static int lengthOf(long e) {
        return (int) (e >>> 32) & 0xFFFFFF;
    }

    static long units(long bytes) {
        return (bytes + UNIT - 1) >> UNIT_SHIFT;
    }

    // ---- сжатие ----

    private static final ThreadLocal<Deflater> DEFLATER = ThreadLocal.withInitial(Deflater::new);
    private static final ThreadLocal<Inflater> INFLATER = ThreadLocal.withInitial(Inflater::new);

    static byte[] deflate(byte[] data) {
        Deflater d = DEFLATER.get();
        d.reset();
        d.setInput(data);
        d.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, data.length / 2));
        byte[] buf = new byte[8192];
        while (!d.finished()) {
            int n = d.deflate(buf);
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    static byte[] inflate(byte[] packed, int from, int len) throws DataFormatException {
        Inflater inf = INFLATER.get();
        inf.reset();
        inf.setInput(packed, from, len);
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(256, len * 4));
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
