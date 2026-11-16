package io.github.extendedheight.net;

import io.github.extendedheight.api.HeightRange;
import io.netty.buffer.ByteBuf;

/** Изменяемая 128-битная маска секций: бит i — storageArrays[i] */
public final class SectionMask {

    /** Сколько бит в маске; должно покрывать HeightRange.MAX_SECTIONS */
    public static final int BITS = 128;
    /** Байт маски на проводе */
    public static final int WIRE_BYTES = 16;

    static {
        // Маска обязана вмещать все секции наибольшего диапазона
        if (HeightRange.MAX_SECTIONS > BITS) throw new AssertionError("SectionMask is too narrow");
    }

    /** Биты 0..63 */
    public long lo;
    /** Биты 64..127 */
    public long hi;

    public SectionMask() {}

    public SectionMask(long lo, long hi) {
        this.lo = lo;
        this.hi = hi;
    }

    /** Все 128 бит */
    public static SectionMask all() {
        return new SectionMask(-1L, -1L);
    }

    /** Первые n бит (0..128) */
    public static SectionMask all(int n) {
        if (n < 0 || n > BITS) throw new IllegalArgumentException("Bad section count " + n);
        long lo = n >= 64 ? -1L : (1L << n) - 1;
        long hi = n >= BITS ? -1L : n <= 64 ? 0L : (1L << (n - 64)) - 1;
        return new SectionMask(lo, hi);
    }

    public boolean get(int i) {
        if (i < 0 || i >= BITS) return false;
        return ((i < 64 ? lo : hi) & 1L << (i & 63)) != 0;
    }

    public SectionMask set(int i) {
        if (i < 0 || i >= BITS) throw new IndexOutOfBoundsException("Section bit " + i);
        if (i < 64) lo |= 1L << i;
        else hi |= 1L << (i - 64);
        return this;
    }

    public void clear() {
        lo = 0L;
        hi = 0L;
    }

    public int bitCount() {
        return Long.bitCount(lo) + Long.bitCount(hi);
    }

    public boolean isEmpty() {
        return (lo | hi) == 0L;
    }

    public SectionMask copy() {
        return new SectionMask(lo, hi);
    }

    public static SectionMask read(ByteBuf buf) {
        long lo = buf.readLong();
        long hi = buf.readLong();
        return new SectionMask(lo, hi);
    }

    public void write(ByteBuf buf) {
        buf.writeLong(lo);
        buf.writeLong(hi);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof SectionMask)) return false;
        SectionMask other = (SectionMask) o;
        return lo == other.lo && hi == other.hi;
    }

    @Override
    public int hashCode() {
        return Long.hashCode(lo) * 31 + Long.hashCode(hi);
    }

    /** Шестнадцатеричная запись, старшие биты слева */
    @Override
    public String toString() {
        return hi == 0L ? Long.toHexString(lo) : Long.toHexString(hi) + String.format("%016x", lo);
    }
}
