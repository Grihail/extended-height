package io.github.extendedheight.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

/** Таблица «измерение → кубический режим» в level.dat под {@value #NBT_KEY}; без классов core/cubic */
public final class CubicTable {

    public static final String NBT_KEY = "ExtendedHeightCubic";
    /** Ключ защитной записи в старом теге ExtendedHeight */
    public static final String GUARD_KEY = "Cubic";
    /** Защитная запись: MinY > MaxY, старые версии мода её отвергают */
    public static final int GUARD_MIN_Y = 1;
    public static final int GUARD_MAX_Y = 0;
    public static final int FORMAT = 1;
    /** Константы времени компиляции: javac подставляет число, класс CubicLimits не грузится */
    public static final int DEFAULT_Y_LIMIT_LOG2 = io.github.extendedheight.core.cubic.CubicLimits.Y_LIMIT_LOG2;
    public static final int MIN_Y_LIMIT_LOG2 = io.github.extendedheight.core.cubic.CubicLimits.MIN_Y_LIMIT_LOG2;

    /** Запись измерения */
    public static final class Entry {

        public final int dim;
        public final int format;
        public final int yLimitLog2;

        public Entry(int dim, int format, int yLimitLog2) {
            this.dim = dim;
            this.format = format;
            this.yLimitLog2 = yLimitLog2;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Entry)) return false;
            Entry e = (Entry) o;
            return dim == e.dim && format == e.format && yLimitLog2 == e.yLimitLog2;
        }

        @Override
        public int hashCode() {
            return (dim * 31 + format) * 31 + yLimitLog2;
        }

        @Override
        public String toString() {
            return dim + ":cubic(format " + format + ", ±2^" + yLimitLog2 + ")";
        }
    }

    /** Нижний допустимый y кубического мира с пределом ±2^log2 */
    public static int minY(int yLimitLog2) {
        return -(1 << yLimitLog2);
    }

    /** Верхний допустимый y (не включительно) */
    public static int maxYExcl(int yLimitLog2) {
        return 1 << yLimitLog2;
    }

    private final Map<Integer, Entry> entries = new LinkedHashMap<>();

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public boolean isCubic(int dim) {
        return entries.containsKey(dim);
    }

    public Entry get(int dim) {
        return entries.get(dim);
    }

    public Map<Integer, Entry> entries() {
        return Collections.unmodifiableMap(entries);
    }

    public void put(Entry e) {
        String error = validate(e.format, e.yLimitLog2);
        if (error != null) {
            throw new IllegalArgumentException("Bad cubic entry " + e + ": " + error);
        }
        entries.put(e.dim, e);
    }

    public void putAll(CubicTable other) {
        entries.putAll(other.entries);
    }

    /** null, если запись допустима */
    public static String validate(int format, int yLimitLog2) {
        if (format != FORMAT) return "unsupported format " + format + " (this version reads " + FORMAT + ")";
        if (yLimitLog2 < MIN_Y_LIMIT_LOG2 || yLimitLog2 > DEFAULT_Y_LIMIT_LOG2) {
            return "YLimitLog2 must be in " + MIN_Y_LIMIT_LOG2 + ".." + DEFAULT_Y_LIMIT_LOG2;
        }
        return null;
    }

    /** Чтение списка; неизвестная запись — исключение (не угадываем) */
    public void readNbt(NBTTagList list) {
        for (int i = 0; i < list.tagCount(); i++) {
            NBTTagCompound tag = list.getCompoundTagAt(i);
            int dim = tag.getInteger("Dim");
            int format = tag.getInteger("Format");
            int log2 = tag.getInteger("YLimitLog2");
            String error = validate(format, log2);
            if (error != null) {
                throw new IllegalStateException(
                    "level.dat: invalid " + NBT_KEY + " entry for dimension " + dim + ": " + error);
            }
            entries.put(dim, new Entry(dim, format, log2));
        }
    }

    public NBTTagList writeNbt() {
        NBTTagList list = new NBTTagList();
        for (Entry e : entries.values()) {
            NBTTagCompound tag = new NBTTagCompound();
            tag.setInteger("Dim", e.dim);
            tag.setInteger("Format", e.format);
            tag.setInteger("YLimitLog2", e.yLimitLog2);
            list.appendTag(tag);
        }
        return list;
    }

    /** Защитная запись для старого тега ExtendedHeight */
    public static NBTTagCompound guardEntry(int dim) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setInteger("Dim", dim);
        tag.setInteger("MinY", GUARD_MIN_Y);
        tag.setInteger("MaxY", GUARD_MAX_Y);
        tag.setBoolean(GUARD_KEY, true);
        return tag;
    }

    public static boolean isGuardEntry(NBTTagCompound entry) {
        return entry.getBoolean(GUARD_KEY);
    }

    @Override
    public String toString() {
        return entries.values()
            .toString();
    }
}
