package io.github.extendedheight.core.cubic;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntPredicate;

import net.minecraft.nbt.NBTTagCompound;

/** Индекс поверхности колонки: серии кубов с одинаковыми масками столбиков, без загрузки кубов */
public final class SurfaceIndex {

    /** «Нет»: в столбике нет такого куба или подсказки */
    public static final int NONE = Integer.MIN_VALUE;

    /** Серия подряд идущих кубов с одинаковыми масками */
    private static final class Run {

        int from;
        int to;
        final long[] opaque;
        final long[] nonAir;

        Run(int from, int to, long[] opaque, long[] nonAir) {
            this.from = from;
            this.to = to;
            this.opaque = opaque;
            this.nonAir = nonAir;
        }

        boolean sameMasks(long[] op, long[] na) {
            return Arrays.equals(opaque, op) && Arrays.equals(nonAir, na);
        }
    }

    /** По возрастанию cy, без пересечений */
    private final List<Run> runs = new ArrayList<>();
    private final int[] topOpaque = new int[256];
    private final int[] topNonAir = new int[256];
    private boolean cacheValid;

    public int seriesCount() {
        return runs.size();
    }

    public boolean isEmpty() {
        return runs.isEmpty();
    }

    /** Записать маски сгенерированного куба; пустые маски убирают куб из индекса */
    public void setCube(int cy, long[] opaque, long[] nonAir) {
        if (isZero(opaque) && isZero(nonAir)) {
            removeCube(cy);
            return;
        }
        int i = find(cy);
        if (i >= 0) {
            Run r = runs.get(i);
            if (r.sameMasks(opaque, nonAir)) {
                return;
            }
            i = cut(i, cy);
        } else {
            i = -i - 1;
        }
        runs.add(i, new Run(cy, cy, opaque.clone(), nonAir.clone()));
        // Слияние с соседями при тех же масках
        if (i + 1 < runs.size()) {
            Run next = runs.get(i + 1);
            if (next.from == cy + 1 && next.sameMasks(opaque, nonAir)) {
                runs.get(i).to = next.to;
                runs.remove(i + 1);
            }
        }
        if (i > 0) {
            Run prev = runs.get(i - 1);
            Run cur = runs.get(i);
            if (prev.to == cy - 1 && prev.sameMasks(opaque, nonAir)) {
                prev.to = cur.to;
                runs.remove(i);
            }
        }
        cacheValid = false;
    }

    /** Убрать куб из индекса (пуст или удалён) */
    public void removeCube(int cy) {
        int i = find(cy);
        if (i < 0) {
            return;
        }
        cut(i, cy);
        cacheValid = false;
    }

    /** Вырезает cy из серии i; возвращает место вставки для cy */
    private int cut(int i, int cy) {
        Run r = runs.get(i);
        runs.remove(i);
        int at = i;
        if (r.from < cy) {
            runs.add(at++, new Run(r.from, cy - 1, r.opaque, r.nonAir));
        }
        if (r.to > cy) {
            runs.add(at, new Run(cy + 1, r.to, r.opaque, r.nonAir));
        }
        return at;
    }

    /** Индекс серии с cy или -(место вставки) - 1 */
    private int find(int cy) {
        int lo = 0, hi = runs.size() - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            Run r = runs.get(mid);
            if (r.to < cy) {
                lo = mid + 1;
            } else if (r.from > cy) {
                hi = mid - 1;
            } else {
                return mid;
            }
        }
        return -lo - 1;
    }

    /** Верхний куб с непрозрачным блоком в столбике или NONE */
    public int topCube(int x, int z) {
        ensureCache();
        return topOpaque[(z << 4) | x];
    }

    /** Верхний куб с любым блоком в столбике или NONE */
    public int topNonAirCube(int x, int z) {
        ensureCache();
        return topNonAir[(z << 4) | x];
    }

    /** Маска непрозрачных столбиков куба cy (только чтение) или null — куба нет в индексе */
    public long[] opaqueAt(int cy) {
        int i = find(cy);
        return i < 0 ? null : runs.get(i).opaque;
    }

    /** Ближайший непрозрачный куб в столбике ниже cy или NONE */
    public int nextBelow(int x, int z, int cy) {
        int bit = (z << 4) | x;
        for (int i = runs.size() - 1; i >= 0; i--) {
            Run r = runs.get(i);
            if (r.from >= cy) {
                continue;
            }
            if (has(r.opaque, bit)) {
                return Math.min(r.to, cy - 1);
            }
        }
        return NONE;
    }

    /** Небо ли клетка: выше верха столбика с учётом подсказки генератора (несгенерированное ниже неё — земля) */
    public boolean isSky(int x, int y, int z, int hintTop, IntPredicate generated) {
        int top = topCube(x, z);
        if (top != NONE && y <= (top << 4) + 15) {
            return false;
        }
        if (hintTop == NONE || y > hintTop) {
            return true;
        }
        for (int cy = y >> 4, last = hintTop >> 4; cy <= last; cy++) {
            if (!generated.test(cy)) {
                return false;
            }
        }
        return true;
    }

    private void ensureCache() {
        if (cacheValid) {
            return;
        }
        SafeFill.fill(topOpaque, NONE);
        SafeFill.fill(topNonAir, NONE);
        int leftOpaque = 256, leftNonAir = 256;
        for (int i = runs.size() - 1; i >= 0 && (leftOpaque > 0 || leftNonAir > 0); i--) {
            Run r = runs.get(i);
            for (int b = 0; b < 256; b++) {
                if (topOpaque[b] == NONE && has(r.opaque, b)) {
                    topOpaque[b] = r.to;
                    leftOpaque--;
                }
                if (topNonAir[b] == NONE && has(r.nonAir, b)) {
                    topNonAir[b] = r.to;
                    leftNonAir--;
                }
            }
        }
        cacheValid = true;
    }

    private static boolean has(long[] mask, int bit) {
        return (mask[bit >> 6] >>> (bit & 63) & 1) != 0;
    }

    private static boolean isZero(long[] mask) {
        for (long v : mask) {
            if (v != 0) return false;
        }
        return true;
    }

    /** NBT: границы серий как int[], маски как byte[] (в NBT 1.7.10 нет long[]) */
    public NBTTagCompound writeNbt() {
        NBTTagCompound tag = new NBTTagCompound();
        int[] bounds = new int[runs.size() * 2];
        byte[] masks = new byte[runs.size() * 64];
        for (int i = 0; i < runs.size(); i++) {
            Run r = runs.get(i);
            bounds[i * 2] = r.from;
            bounds[i * 2 + 1] = r.to;
            putLongs(masks, i * 64, r.opaque);
            putLongs(masks, i * 64 + 32, r.nonAir);
        }
        tag.setIntArray("B", bounds);
        tag.setByteArray("M", masks);
        return tag;
    }

    public static SurfaceIndex readNbt(NBTTagCompound tag) {
        SurfaceIndex index = new SurfaceIndex();
        int[] bounds = tag.getIntArray("B");
        byte[] masks = tag.getByteArray("M");
        int n = bounds.length / 2;
        if (masks.length != n * 64) {
            throw new IllegalArgumentException("Surface index: " + n + " series but " + masks.length + " mask bytes");
        }
        int prevTo = NONE;
        for (int i = 0; i < n; i++) {
            int from = bounds[i * 2], to = bounds[i * 2 + 1];
            if (from > to || (i > 0 && from <= prevTo)) {
                throw new IllegalArgumentException("Surface index: bad series " + from + ".." + to);
            }
            prevTo = to;
            index.runs.add(new Run(from, to, getLongs(masks, i * 64), getLongs(masks, i * 64 + 32)));
        }
        return index;
    }

    private static void putLongs(byte[] out, int at, long[] v) {
        for (int k = 0; k < 4; k++) {
            long x = v[k];
            for (int b = 7; b >= 0; b--) {
                out[at++] = (byte) (x >>> (b * 8));
            }
        }
    }

    private static long[] getLongs(byte[] in, int at) {
        long[] v = new long[4];
        for (int k = 0; k < 4; k++) {
            long x = 0;
            for (int b = 0; b < 8; b++) {
                x = (x << 8) | (in[at++] & 0xFF);
            }
            v[k] = x;
        }
        return v;
    }
}
