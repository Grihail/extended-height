package io.github.extendedheight.core.gen;

import java.util.Arrays;

import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.core.SectionBlocks;
import io.github.extendedheight.mixins.early.ExtendedBlockStorageAccessor;

/**
 * G6 (G3b): полный свет колонки без World — наименьшая неподвижная точка правила World.computeLightValue над
 * итоговыми блоками окрестности 3×3 колонки. Источник дальше 15 блоков до центра не дотягивается, поэтому окрестности
 * в одну колонку с каждой стороны достаточно. Непрозрачность и свечение — Block.getLightOpacity()/getLightValue()
 * без координат.
 */
// Клетка со светом не больше её расстояния до центра центр не осветит: её не пишем и не раздаём
public final class ColumnLight {

    private static final int W = 48;
    private static final int LAYER = W * W;
    /** Расстояние столбика области до центральной колонки по горизонтали (сумма по x и z) */
    private static final byte[] DIST = new byte[LAYER];
    /** x и z столбика по индексу в слое */
    private static final byte[] XOF = new byte[LAYER], ZOF = new byte[LAYER];

    static {
        for (int z = 0; z < W; z++) {
            for (int x = 0; x < W; x++) {
                int dx = Math.max(0, Math.max(16 - x, x - 31)), dz = Math.max(0, Math.max(16 - z, z - 31));
                DIST[z * W + x] = (byte) Math.min(127, dx + dz);
                XOF[z * W + x] = (byte) x;
                ZOF[z * W + x] = (byte) z;
            }
        }
    }

    /** Рабочие массивы потока: свет области, очереди по значению, упакованный результат */
    private static final ThreadLocal<Work> WORK = ThreadLocal.withInitial(Work::new);

    private ColumnLight() {}

    /** Итоговые данные одной колонки для света: секции, карта высот, источники и счётчики */
    public interface Source {

        ExtendedBlockStorage[] sections();

        /** Карта высот по правилу generateSkylightMap (minY там, где нет блоков) */
        int[] heights();

        /** Светящиеся клетки: пары (индекс секции << 12 | y << 8 | z << 4 | x, свечение) */
        int[] emitters();

        /** Счётчики секций как у removeInvalidBlocks: [2 * s] — не воздух, [2 * s + 1] — со случайным тиком */
        int[] counts();
    }

    /** Результат: новые секции центра со светом (исходные секции не меняются) */
    public static final class Result {

        public ExtendedBlockStorage[] sections;
        public int heightMapMinimum;
    }

    /** Источники и счётчики колонки за один проход по блокам */
    static final class Scan {

        final int[] emitters, counts;

        Scan(int[] emitters, int[] counts) {
            this.emitters = emitters;
            this.counts = counts;
        }
    }

    /** Карта высот колонки: как ColumnSkylight (сырая непрозрачность), minY для пустых столбцов */
    static int[] heights(ExtendedBlockStorage[] sections, HeightRange range) {
        int[] opacity = BlockTables.get().opacity;
        int minY = range.minY, minSection = range.minSection();
        int topIndex = sections.length - 1;
        while (topIndex >= 0 && sections[topIndex] == null) {
            topIndex--;
        }
        int top = topIndex >= 0 ? (topIndex + minSection) << 4 : minY;
        int[] h = new int[256];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int y = top + 16 - 1;
                while (y > minY) {
                    ExtendedBlockStorage ebs = sections[((y - 1) >> 4) - minSection];
                    if (ebs != null && opacity[BlockTables.id(ebs, ((y - 1) & 15) << 8 | z << 4 | x)] != 0) {
                        break;
                    }
                    --y;
                }
                h[z << 4 | x] = y > minY ? y : minY;
            }
        }
        return h;
    }

    /** Светящиеся клетки и счётчики секций колонки */
    static Scan scan(ExtendedBlockStorage[] sections) {
        BlockTables t = BlockTables.get();
        byte[] flags = t.flags;
        int[] emission = t.emission;
        int[] out = new int[16];
        int[] counts = new int[sections.length * 2];
        int n = 0;
        for (int s = 0; s < sections.length; s++) {
            ExtendedBlockStorage ebs = sections[s];
            if (ebs == null) {
                continue;
            }
            byte[] lsb = SectionBlocks.lsb(ebs);
            NibbleArray msbArray = SectionBlocks.msb(ebs);
            byte[] msb = msbArray == null ? null : msbArray.data;
            boolean wide = SectionBlocks.isWide(ebs);
            int nonAir = 0, ticks = 0;
            for (int i = 0; i < 4096; i++) {
                int id = lsb[i] & 255;
                if (wide) {
                    id = SectionBlocks.id(ebs, i);
                } else if (msb != null) {
                    int nib = msb[i >> 1];
                    id |= ((i & 1) == 0 ? nib & 15 : nib >> 4 & 15) << 8;
                }
                int f = flags[id];
                nonAir += f & BlockTables.NON_AIR;
                ticks += f >> 1 & 1;
                int e = emission[id];
                if (e > 0) {
                    if (n + 2 > out.length) {
                        out = Arrays.copyOf(out, out.length * 2);
                    }
                    out[n++] = s << 12 | i;
                    out[n++] = e;
                }
            }
            counts[2 * s] = nonAir;
            counts[2 * s + 1] = ticks;
        }
        return new Scan(Arrays.copyOf(out, n), counts);
    }

    /** Свет центральной колонки; nine[(dz + 1) * 3 + (dx + 1)] — итоговые колонки окрестности */
    public static Result compute(Source[] nine, HeightRange range, boolean sky) {
        BlockTables t = BlockTables.get();
        Work w = WORK.get();
        int minY = range.minY;
        int rows = range.maxY - minY + 1, sections = rows >> 4;
        w.ensure(rows, sections);
        try {
            w.bind(nine, sections);
            // Высоты области — в строках от minY
            int[] hgt = w.hgt;
            for (int cz = 0; cz < 3; cz++) {
                for (int cx = 0; cx < 3; cx++) {
                    int[] h = nine[cz * 3 + cx].heights();
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            hgt[(cz * 16 + z) * W + cx * 16 + x] = h[z << 4 | x] - minY;
                        }
                    }
                }
            }
            Source center = nine[4];
            int[] ch = center.heights();

            if (sky) {
                seedSky(w, t.eff, hgt);
                bfs(w, t.eff, rows, hgt, true);
                packSky(w, ch, minY, sections);
                w.clear();
            }

            // Блочный свет: источники — светящиеся клетки окрестности, которые могут осветить центр
            byte[] light = w.light;
            for (int cz = 0; cz < 3; cz++) {
                for (int cx = 0; cx < 3; cx++) {
                    int[] em = nine[cz * 3 + cx].emitters();
                    for (int k = 0; k < em.length; k += 2) {
                        int p = em[k], s = p >>> 12, i = p & 4095;
                        int x = cx * 16 + (i & 15), z = cz * 16 + (i >> 4 & 15), row = (s << 4) + (i >> 8);
                        int v = em[k + 1];
                        if (v <= DIST[z * W + x]) {
                            continue;
                        }
                        int idx = row * LAYER + z * W + x;
                        int cur = light[idx];
                        if (v > cur) {
                            light[idx] = (byte) v;
                            if (cur == 0) {
                                w.touch(idx, row);
                            }
                            w.push(v, idx);
                        }
                    }
                }
            }
            if (w.touched > 0) {
                bfs(w, t.eff, rows, hgt, false);
            }
            packBlock(w, sections);
            w.clear();
            return build(center, range, sky, ch, w);
        } finally {
            // Сбой посреди расчёта: область всё равно чистая для следующей колонки
            w.clear();
            w.unbind();
        }
    }

    /** Источники неба: клетка под картой высот и клетки соседнего более высокого столбика на уровне нашего неба */
    private static void seedSky(Work w, byte[] eff, int[] hgt) {
        for (int z = 0; z < W; z++) {
            for (int x = 0; x < W; x++) {
                int h = hgt[z * W + x];
                if (h - 1 >= 0) {
                    relax(w, eff, x, h - 1, z, 15);
                }
                for (int d = 0; d < 4; d++) {
                    int nx = x + (d == 0 ? 1 : d == 1 ? -1 : 0), nz = z + (d == 2 ? 1 : d == 3 ? -1 : 0);
                    if (nx < 0 || nx >= W || nz < 0 || nz >= W || DIST[nz * W + nx] >= 14) {
                        continue;
                    }
                    int hn = hgt[nz * W + nx];
                    for (int y = h; y < hn; y++) {
                        relax(w, eff, nx, y, nz, 15);
                    }
                }
            }
        }
    }

    /** Свет from от соседа в клетку (x, row, z); бесполезную для центра клетку не пишем */
    private static void relax(Work w, byte[] eff, int x, int row, int z, int from) {
        int xz = z * W + x;
        int idx = row * LAYER + xz;
        byte[] light = w.light;
        int cur = light[idx];
        int dist = DIST[xz];
        // Непрозрачность не меньше 1: больше from - 1 не получить
        if (cur >= from - 1 || from - 1 <= dist) {
            return;
        }
        int cand = from - w.eff(eff, x, row, z);
        if (cand <= cur || cand <= dist) {
            return;
        }
        light[idx] = (byte) cand;
        if (cur == 0) {
            w.touch(idx, row);
        }
        w.push(cand, idx);
    }

    /** Распространение по убыванию значения; клетки неба (выше карты высот) не трогаются */
    private static void bfs(Work w, byte[] eff, int rows, int[] hgt, boolean sky) {
        byte[] light = w.light;
        for (int v = 15; v >= 2; v--) {
            // Новые клетки уходят только в младшие очереди: эта не растёт
            int[] q = w.queue[v];
            int n = w.size[v];
            for (int k = 0; k < n; k++) {
                int idx = q[k];
                if (light[idx] != v) {
                    continue;
                }
                int row = idx / LAYER, xz = idx - row * LAYER;
                // Раздают только клетки ближе 15 к центру: x и z соседей всегда в области
                int x = XOF[xz], z = ZOF[xz];
                step(w, eff, hgt, sky, x - 1, row, z, v);
                step(w, eff, hgt, sky, x + 1, row, z, v);
                step(w, eff, hgt, sky, x, row, z - 1, v);
                step(w, eff, hgt, sky, x, row, z + 1, v);
                if (row > 0) {
                    step(w, eff, hgt, sky, x, row - 1, z, v);
                }
                if (row < rows - 1) {
                    step(w, eff, hgt, sky, x, row + 1, z, v);
                }
            }
            w.size[v] = 0;
        }
    }

    private static void step(Work w, byte[] eff, int[] hgt, boolean sky, int x, int row, int z, int v) {
        if (sky && row >= hgt[z * W + x]) {
            return;
        }
        relax(w, eff, x, row, z, v);
    }

    /** Небесный свет центра в полубайты по секциям; отмечает секции, где он не такой, как без секции */
    private static void packSky(Work w, int[] ch, int minY, int sections) {
        byte[] light = w.light, nib = w.skyNib;
        boolean[] odd = w.skyOdd;
        int[] chr = w.chr;
        int minCh = Integer.MAX_VALUE, maxCh = Integer.MIN_VALUE;
        for (int i = 0; i < 256; i++) {
            chr[i] = ch[i] - minY;
            minCh = Math.min(minCh, chr[i]);
            maxCh = Math.max(maxCh, chr[i]);
        }
        int lo = w.rowLo, hi = w.rowHi;
        for (int s = 0; s < sections; s++) {
            int base = s << 4, off = s << 11;
            odd[s] = false;
            if (base >= maxCh) {
                // Целиком над картой высот: везде 15
                Arrays.fill(nib, off, off + 2048, (byte) 0xFF);
                continue;
            }
            if (base + 15 < minCh && (base + 15 < lo || base > hi)) {
                // Целиком под картой высот, свет сюда не дошёл
                Arrays.fill(nib, off, off + 2048, (byte) 0);
                continue;
            }
            boolean any = false;
            for (int i = 0; i < 4096; i += 2) {
                int row = base + (i >> 8), xz = i & 255;
                int at = row * LAYER + ((xz >> 4) + 16) * W + (xz & 15) + 16;
                int a = row >= chr[xz] ? 15 : light[at];
                int b = row >= chr[xz + 1] ? 15 : light[at + 1];
                any |= row < chr[xz] && a != 0 || row < chr[xz + 1] && b != 0;
                nib[off + (i >> 1)] = (byte) (a | b << 4);
            }
            odd[s] = any;
        }
    }

    /** Блочный свет центра в полубайты по секциям; отмечает секции, где он не ноль */
    private static void packBlock(Work w, int sections) {
        byte[] light = w.light, nib = w.blockNib;
        boolean[] any = w.blockAny;
        int lo = w.rowLo, hi = w.rowHi;
        for (int s = 0; s < sections; s++) {
            int base = s << 4, off = s << 11;
            any[s] = false;
            if (base + 15 < lo || base > hi) {
                Arrays.fill(nib, off, off + 2048, (byte) 0);
                continue;
            }
            boolean nz = false;
            for (int i = 0; i < 4096; i += 2) {
                int row = base + (i >> 8), xz = i & 255;
                int at = row * LAYER + ((xz >> 4) + 16) * W + (xz & 15) + 16;
                int a = light[at], b = light[at + 1];
                nz |= (a | b) != 0;
                nib[off + (i >> 1)] = (byte) (a | b << 4);
            }
            any[s] = nz;
        }
    }

    /** Новые секции центра: копии блоков со светом; пустые секции с неочевидным светом создаются */
    private static Result build(Source center, HeightRange range, boolean sky, int[] ch, Work w) {
        ExtendedBlockStorage[] src = center.sections();
        int[] counts = center.counts();
        ExtendedBlockStorage[] out = new ExtendedBlockStorage[src.length];
        int minSection = range.minSection(), minY = range.minY;
        for (int s = 0; s < src.length; s++) {
            int base = (s + minSection) << 4;
            ExtendedBlockStorage from = src[s];
            ExtendedBlockStorage ebs = null;
            boolean blocks = false;
            if (from != null) {
                // Копия: исходную секцию в это время читают задачи света соседних колонок
                ebs = new ExtendedBlockStorage(base, sky);
                SectionBlocks.copy(from, ebs);
                if (ebs instanceof ExtendedBlockStorageAccessor) {
                    // Счётчики уже посчитаны по таблицам id: обход removeInvalidBlocks не нужен
                    ((ExtendedBlockStorageAccessor) ebs).eh$setBlockRefCount(counts[2 * s]);
                    ((ExtendedBlockStorageAccessor) ebs).eh$setTickRefCount(counts[2 * s + 1]);
                } else {
                    ebs.removeInvalidBlocks();
                }
                blocks = !ebs.isEmpty();
            }
            if (!blocks && !w.blockAny[s] && !(sky && w.skyOdd[s])) {
                continue;
            }
            if (ebs == null) {
                ebs = new ExtendedBlockStorage(base, sky);
            }
            System.arraycopy(w.blockNib, s << 11, ebs.getBlocklightArray().data, 0, 2048);
            if (sky) {
                System.arraycopy(w.skyNib, s << 11, ebs.getSkylightArray().data, 0, 2048);
            }
            out[s] = ebs;
        }
        Result r = new Result();
        r.sections = out;
        int min = Integer.MAX_VALUE;
        for (int v : ch) {
            if (v > minY && v < min) {
                min = v;
            }
        }
        r.heightMapMinimum = min;
        return r;
    }

    private static final class Work {

        final int[] hgt = new int[LAYER];
        final int[] chr = new int[256];
        byte[] light = new byte[0], skyNib = new byte[0], blockNib = new byte[0];
        boolean[] skyOdd = new boolean[0], blockAny = new boolean[0];
        final int[][] queue = new int[16][];
        final int[] size = new int[16];
        /** Клетки, ставшие ненулевыми: по ним область очищается */
        int[] touchedList = new int[4096];
        int touched;
        /** Строки тронутых клеток */
        int rowLo = Integer.MAX_VALUE, rowHi = Integer.MIN_VALUE;
        /** Массивы id секций окрестности: [колонка * секций + секция] */
        byte[][] lsb = new byte[0][], msb = new byte[0][];
        /** Секции с id больше 4095 (EndlessIDs), остальные — null */
        ExtendedBlockStorage[] wide = new ExtendedBlockStorage[0];
        int sections;

        Work() {
            for (int v = 0; v < 16; v++) {
                queue[v] = new int[1024];
            }
        }

        void ensure(int rows, int sections) {
            if (light.length < rows * LAYER) {
                light = new byte[rows * LAYER];
            }
            if (skyNib.length < sections << 11) {
                skyNib = new byte[sections << 11];
                blockNib = new byte[sections << 11];
                skyOdd = new boolean[sections];
                blockAny = new boolean[sections];
            }
            if (lsb.length < 9 * sections) {
                lsb = new byte[9 * sections][];
                msb = new byte[9 * sections][];
                wide = new ExtendedBlockStorage[9 * sections];
            }
        }

        void bind(Source[] nine, int sections) {
            this.sections = sections;
            for (int c = 0; c < 9; c++) {
                ExtendedBlockStorage[] s = nine[c].sections();
                for (int i = 0; i < sections; i++) {
                    ExtendedBlockStorage ebs = s[i];
                    lsb[c * sections + i] = ebs == null ? null : SectionBlocks.lsb(ebs);
                    NibbleArray m = ebs == null ? null : SectionBlocks.msb(ebs);
                    msb[c * sections + i] = m == null ? null : m.data;
                    wide[c * sections + i] = ebs != null && SectionBlocks.isWide(ebs) ? ebs : null;
                }
            }
        }

        /** Ссылки на секции колонок не держим между задачами */
        void unbind() {
            Arrays.fill(lsb, null);
            Arrays.fill(msb, null);
            Arrays.fill(wide, null);
        }

        /** Действующая непрозрачность клетки области; нет секции — воздух */
        int eff(byte[] eff, int x, int row, int z) {
            int at = ((z >> 4) * 3 + (x >> 4)) * sections + (row >> 4);
            byte[] l = lsb[at];
            if (l == null) {
                return 1;
            }
            int i = (row & 15) << 8 | (z & 15) << 4 | (x & 15);
            int id = l[i] & 255;
            byte[] m = msb[at];
            if (m != null) {
                if (wide[at] != null) {
                    return eff[SectionBlocks.id(wide[at], i)];
                }
                int nib = m[i >> 1];
                id |= ((i & 1) == 0 ? nib & 15 : nib >> 4 & 15) << 8;
            }
            return eff[id];
        }

        void touch(int idx, int row) {
            if (touched == touchedList.length) {
                touchedList = Arrays.copyOf(touchedList, touched * 2);
            }
            touchedList[touched++] = idx;
            if (row < rowLo) {
                rowLo = row;
            }
            if (row > rowHi) {
                rowHi = row;
            }
        }

        void push(int v, int idx) {
            int[] q = queue[v];
            if (size[v] == q.length) {
                q = queue[v] = Arrays.copyOf(q, q.length * 2);
            }
            q[size[v]++] = idx;
        }

        /** Обнулить тронутые клетки и очереди */
        void clear() {
            byte[] l = light;
            int[] t = touchedList;
            for (int k = 0; k < touched; k++) {
                l[t[k]] = 0;
            }
            touched = 0;
            rowLo = Integer.MAX_VALUE;
            rowHi = Integer.MIN_VALUE;
            Arrays.fill(size, 0);
        }
    }
}
