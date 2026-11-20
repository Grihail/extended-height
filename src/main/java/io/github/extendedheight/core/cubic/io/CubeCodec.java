package io.github.extendedheight.core.cubic.io;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;

import io.github.extendedheight.core.cubic.Cube;
import io.github.extendedheight.core.cubic.CubeNbt;

/** Запись куба v2: палитра (id + meta) с индексами переменной ширины, свет режимами, прочее — NBT */
public final class CubeCodec {

    /** Версия данных куба внутри записи */
    public static final int VERSION = 2;

    static final int F_SECTION = 1, F_ADD = 2, F_SKY = 4, F_EXTRA = 8, F_SKY_STALE = 16, F_INHABITED = 32;
    /** Режим света: весь 0, весь 15, массив 2048 байт */
    static final int L_ZERO = 0, L_FULL = 1, L_ARRAY = 2;
    /** Короче этого deflate не пробуем */
    public static final int DEFLATE_MIN = 64;

    /** Ключи, которые кодек кладёт в свои поля; остальное уходит в NBT-хвост */
    private static final Set<String> OWN = new HashSet<>(
        Arrays
            .asList("V", "Blocks", "Add", "Data", "BlockLight", "SkyLight", "LightEdges", "SkyStale", "InhabitedTime"));

    /** Палитра: ключ → номер + 1; после куба обнуляется по списку */
    private static final ThreadLocal<int[]> SLOT = ThreadLocal.withInitial(() -> new int[65536]);

    private CubeCodec() {}

    // ---- упаковка ----

    /** Готовые байты записи и флаг сжатия */
    public static final class Packed {

        public final byte[] bytes;
        public final int flags;

        Packed(byte[] bytes, int flags) {
            this.bytes = bytes;
            this.flags = flags;
        }
    }

    /** deflate, только если выходит короче */
    public static Packed pack(byte[] raw) {
        if (raw.length >= DEFLATE_MIN) {
            byte[] d = EhRegionFile.deflate(raw);
            if (d.length < raw.length) {
                return new Packed(d, EhRegionFile.FLAG_DEFLATE);
            }
        }
        return new Packed(raw, 0);
    }

    // ---- однородный куб в оглавлении ----

    /** Запись оглавления для однородного куба или 0, если куб не однородный */
    public static long inlineEntry(NBTTagCompound tag) {
        if (!tag.hasKey("Blocks", 7) || tag.getLong("InhabitedTime") != 0) {
            return 0;
        }
        for (Object k : tag.func_150296_c()) {
            if (!OWN.contains(k)) {
                return 0;
            }
        }
        byte[] blocks = tag.getByteArray("Blocks");
        byte[] data = tag.getByteArray("Data");
        if (blocks.length != 4096 || data.length != 2048 || !same(blocks) || !same(data) || !pairNibble(data[0])) {
            return 0;
        }
        boolean hasAdd = tag.hasKey("Add", 7);
        int add = 0;
        if (hasAdd) {
            byte[] a = tag.getByteArray("Add");
            if (a.length != 2048 || !same(a) || !pairNibble(a[0])) {
                return 0;
            }
            add = a[0] & 15;
        }
        int blockMode = uniformLight(tag, "BlockLight");
        int skyMode = tag.hasKey("SkyLight", 7) ? uniformLight(tag, "SkyLight") : -2;
        if (blockMode < 0 || skyMode == -1) {
            return 0;
        }
        int key = ((blocks[0] & 0xFF | add << 8) << 4) | (data[0] & 15);
        int light = (skyMode == -2 ? 0 : skyMode + 1) | (blockMode + 1) << 2;
        int edges = tag.getByte("LightEdges") & Cube.EDGE_ALL;
        if (tag.getBoolean("SkyStale")) edges |= 0x40;
        if (hasAdd) edges |= 0x80;
        return (long) EhRegionFile.T_INLINE << 56 | (long) key << 40 | (long) light << 32 | (long) edges << 24;
    }

    /** NBT куба из записи оглавления; битая запись — IllegalArgumentException */
    public static NBTTagCompound fromInline(long e) {
        if (EhRegionFile.typeOf(e) != EhRegionFile.T_INLINE || (e & 0xFFFFFF) != 0) {
            throw new IllegalArgumentException("bad inline entry " + Long.toHexString(e));
        }
        int key = (int) (e >>> 40) & 0xFFFF;
        int light = (int) (e >>> 32) & 0xFF;
        int edges = (int) (e >>> 24) & 0xFF;
        int sky = light & 3, block = light >> 2 & 3;
        if ((light & 0xF0) != 0 || sky == 3 || block == 0 || block == 3) {
            throw new IllegalArgumentException("bad inline light " + light);
        }
        boolean hasAdd = (edges & 0x80) != 0;
        if (!hasAdd && key >> 12 != 0) {
            throw new IllegalArgumentException("inline id > 255 without Add");
        }
        NBTTagCompound tag = new NBTTagCompound();
        tag.setByte("V", (byte) CubeNbt.CUBE_VERSION);
        byte[] blocks = new byte[4096];
        fill(blocks, (byte) (key >> 4));
        tag.setByteArray("Blocks", blocks);
        if (hasAdd) {
            tag.setByteArray("Add", nibbles(key >> 12));
        }
        tag.setByteArray("Data", nibbles(key & 15));
        tag.setByteArray("BlockLight", nibbles(block == 2 ? 15 : 0));
        if (sky != 0) {
            tag.setByteArray("SkyLight", nibbles(sky == 2 ? 15 : 0));
        }
        if ((edges & Cube.EDGE_ALL) != 0) {
            tag.setByte("LightEdges", (byte) (edges & Cube.EDGE_ALL));
        }
        if ((edges & 0x40) != 0) {
            tag.setBoolean("SkyStale", true);
        }
        return tag;
    }

    // ---- запись с данными ----

    /** NBT куба (вид CubeNbt) → байты v2 */
    public static byte[] encode(NBTTagCompound tag) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(1024);
        DataOutputStream out = new DataOutputStream(bytes);
        boolean section = tag.hasKey("Blocks", 7);
        boolean hasAdd = section && tag.hasKey("Add", 7);
        boolean sky = section && tag.hasKey("SkyLight", 7);
        long inhabited = tag.getLong("InhabitedTime");
        NBTTagCompound extra = null;
        for (Object k : tag.func_150296_c()) {
            if (!OWN.contains(k)) {
                if (extra == null) extra = new NBTTagCompound();
                extra.setTag((String) k, tag.getTag((String) k));
            }
        }
        int flags = (section ? F_SECTION : 0) | (hasAdd ? F_ADD : 0)
            | (sky ? F_SKY : 0)
            | (extra != null ? F_EXTRA : 0)
            | (tag.getBoolean("SkyStale") ? F_SKY_STALE : 0)
            | (inhabited != 0 ? F_INHABITED : 0);
        out.writeByte(VERSION);
        out.writeByte(flags);
        out.writeByte(tag.getByte("LightEdges") & Cube.EDGE_ALL);
        if (inhabited != 0) {
            out.writeLong(inhabited);
        }
        if (section) {
            writeBlocks(
                out,
                check(tag.getByteArray("Blocks"), 4096),
                hasAdd ? check(tag.getByteArray("Add"), 2048) : null,
                check(tag.getByteArray("Data"), 2048));
            writeLight(out, check(tag.getByteArray("BlockLight"), 2048));
            if (sky) {
                writeLight(out, check(tag.getByteArray("SkyLight"), 2048));
            }
        }
        if (extra != null) {
            CompressedStreamTools.write(extra, out);
        }
        out.flush();
        return bytes.toByteArray();
    }

    /** Байты v2 → NBT куба (вид CubeNbt); битые данные — IOException */
    public static NBTTagCompound decode(byte[] data) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
        int version = in.readUnsignedByte();
        if (version != VERSION) {
            throw new IOException("unknown cube data version " + version);
        }
        int flags = in.readUnsignedByte();
        int edges = in.readUnsignedByte();
        NBTTagCompound tag = new NBTTagCompound();
        tag.setByte("V", (byte) CubeNbt.CUBE_VERSION);
        if (edges != 0) {
            tag.setByte("LightEdges", (byte) edges);
        }
        if ((flags & F_SKY_STALE) != 0) {
            tag.setBoolean("SkyStale", true);
        }
        if ((flags & F_INHABITED) != 0) {
            tag.setLong("InhabitedTime", in.readLong());
        }
        if ((flags & F_SECTION) != 0) {
            readBlocks(in, tag, (flags & F_ADD) != 0);
            tag.setByteArray("BlockLight", readLight(in));
            if ((flags & F_SKY) != 0) {
                tag.setByteArray("SkyLight", readLight(in));
            }
        }
        if ((flags & F_EXTRA) != 0) {
            NBTTagCompound extra = CompressedStreamTools.read(in);
            for (Object k : extra.func_150296_c()) {
                tag.setTag((String) k, extra.getTag((String) k));
            }
        }
        if (in.available() != 0) {
            throw new IOException(in.available() + " trailing bytes in cube data");
        }
        return tag;
    }

    /** Палитра и индексы: ключ блока = id << 4 | meta */
    private static void writeBlocks(DataOutputStream out, byte[] lsb, byte[] add, byte[] meta) throws IOException {
        int[] slot = SLOT.get();
        int[] keys = new int[4096];
        int[] palette = new int[4096];
        int n = 0;
        try {
            for (int i = 0; i < 4096; i++) {
                int sh = (i & 1) << 2;
                int id = lsb[i] & 0xFF;
                if (add != null) id |= (add[i >> 1] >> sh & 15) << 8;
                int key = id << 4 | (meta[i >> 1] >> sh & 15);
                int s = slot[key];
                if (s == 0) {
                    palette[n] = key;
                    s = ++n;
                    slot[key] = s;
                }
                keys[i] = s - 1;
            }
            out.writeShort(n);
            for (int k = 0; k < n; k++) {
                out.writeShort(palette[k]);
            }
        } finally {
            for (int k = 0; k < n; k++) {
                slot[palette[k]] = 0;
            }
        }
        int bits = bitsFor(n);
        out.writeByte(bits);
        if (bits == 0) {
            return;
        }
        byte[] packed = new byte[512 * bits];
        long acc = 0;
        int accBits = 0, at = 0;
        for (int i = 0; i < 4096; i++) {
            acc = acc << bits | keys[i];
            accBits += bits;
            while (accBits >= 8) {
                accBits -= 8;
                packed[at++] = (byte) (acc >>> accBits);
            }
        }
        out.write(packed);
    }

    private static void readBlocks(DataInputStream in, NBTTagCompound tag, boolean hasAdd) throws IOException {
        int n = in.readUnsignedShort();
        if (n < 1 || n > 4096) {
            throw new IOException("bad palette size " + n);
        }
        int[] palette = new int[n];
        for (int k = 0; k < n; k++) {
            palette[k] = in.readUnsignedShort();
            if (!hasAdd && palette[k] >> 12 != 0) {
                throw new IOException("block id > 255 without Add");
            }
        }
        int bits = in.readUnsignedByte();
        if (bits != bitsFor(n)) {
            throw new IOException("bad index width " + bits + " for palette " + n);
        }
        byte[] lsb = new byte[4096];
        byte[] meta = new byte[2048];
        byte[] add = hasAdd ? new byte[2048] : null;
        if (bits == 0) {
            int key = palette[0];
            fill(lsb, (byte) (key >> 4));
            fill(meta, (byte) ((key & 15) * 0x11));
            if (add != null) fill(add, (byte) ((key >> 12) * 0x11));
        } else {
            // Три байта запаса: чтение идёт по 24 бита
            byte[] packed = new byte[512 * bits + 3];
            in.readFully(packed, 0, 512 * bits);
            int mask = (1 << bits) - 1;
            // Таблицы по номеру палитры: младший байт id, meta, старшие биты id
            byte[] pl = new byte[mask + 1], pm = new byte[mask + 1], pa = new byte[mask + 1];
            for (int k = 0; k < n; k++) {
                pl[k] = (byte) (palette[k] >> 4);
                pm[k] = (byte) (palette[k] & 15);
                pa[k] = (byte) (palette[k] >> 12);
            }
            long acc = 0;
            int accBits = 0, at = 0, bad = 0;
            for (int i = 0; i < 4096; i += 2) {
                if (accBits < 2 * bits) {
                    acc = acc << 24 | (packed[at] & 0xFF) << 16
                        | (packed[at + 1] & 0xFF) << 8
                        | (packed[at + 2] & 0xFF);
                    at += 3;
                    accBits += 24;
                }
                accBits -= bits;
                int a = (int) (acc >>> accBits) & mask;
                accBits -= bits;
                int b = (int) (acc >>> accBits) & mask;
                bad |= (n - 1 - a) | (n - 1 - b);
                lsb[i] = pl[a];
                lsb[i + 1] = pl[b];
                meta[i >> 1] = (byte) (pm[a] | pm[b] << 4);
                if (add != null) add[i >> 1] = (byte) (pa[a] | pa[b] << 4);
            }
            if (bad < 0) {
                throw new IOException("palette index out of " + n);
            }
        }
        tag.setByteArray("Blocks", lsb);
        if (add != null) {
            tag.setByteArray("Add", add);
        }
        tag.setByteArray("Data", meta);
    }

    private static void writeLight(DataOutputStream out, byte[] light) throws IOException {
        if (allEqual(light, (byte) 0)) {
            out.writeByte(L_ZERO);
        } else if (allEqual(light, (byte) 0xFF)) {
            out.writeByte(L_FULL);
        } else {
            out.writeByte(L_ARRAY);
            out.write(light);
        }
    }

    private static byte[] readLight(DataInputStream in) throws IOException {
        int mode = in.readUnsignedByte();
        switch (mode) {
            case L_ZERO:
                return new byte[2048];
            case L_FULL:
                return nibbles(15);
            case L_ARRAY:
                byte[] b = new byte[2048];
                in.readFully(b);
                return b;
            default:
                throw new IOException("bad light mode " + mode);
        }
    }

    // ---- мелочи ----

    static int bitsFor(int n) {
        return n <= 1 ? 0 : 32 - Integer.numberOfLeadingZeros(n - 1);
    }

    /** -1 — свет не однородный; 0 — весь 0; 1 — весь 15 */
    private static int uniformLight(NBTTagCompound tag, String key) {
        byte[] b = tag.getByteArray(key);
        if (b.length != 2048) return -1;
        if (allEqual(b, (byte) 0)) return 0;
        if (allEqual(b, (byte) 0xFF)) return 1;
        return -1;
    }

    private static boolean same(byte[] b) {
        return allEqual(b, b[0]);
    }

    private static boolean allEqual(byte[] b, byte v) {
        for (byte x : b) {
            if (x != v) return false;
        }
        return true;
    }

    private static boolean pairNibble(byte b) {
        return (b & 15) == (b >> 4 & 15);
    }

    private static byte[] nibbles(int v) {
        byte[] b = new byte[2048];
        if (v != 0) fill(b, (byte) (v * 0x11));
        return b;
    }

    /** Заливка копированием, не циклом: C2 Java 8u51 падает на замене цикла заливки (OptimizeFill) */
    private static void fill(byte[] a, byte v) {
        a[0] = v;
        for (int len = 1; len < a.length; len <<= 1) {
            System.arraycopy(a, 0, a, len, Math.min(len, a.length - len));
        }
    }

    private static byte[] check(byte[] b, int len) throws IOException {
        if (b.length != len) {
            throw new IOException("array of " + b.length + " bytes, expected " + len);
        }
        return b;
    }
}
