package io.github.extendedheight.core.gen;

import java.util.Arrays;

import net.minecraft.block.Block;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.api.HeightRange;

/**
 * G6 (G3b): полный свет колонки без World — наименьшая неподвижная точка правила World.computeLightValue над
 * итоговыми блоками окрестности 3×3 колонки. Источник дальше 15 блоков до центра не дотягивается, поэтому окрестности
 * в одну колонку с каждой стороны достаточно. Непрозрачность и свечение — Block.getLightOpacity()/getLightValue()
 * без координат.
 */
public final class ColumnLight {

    private static final int W = 48;
    private static final int LAYER = W * W;

    /** Таблицы по id блока: сырая непрозрачность и свечение */
    private static volatile int[] opacityById, emissionById;

    /** Рабочие массивы потока: свет области и очереди по значению */
    private static final ThreadLocal<Work> WORK = ThreadLocal.withInitial(Work::new);

    private ColumnLight() {}

    /** Итоговые данные одной колонки для света: секции и карта высот */
    public interface Source {

        ExtendedBlockStorage[] sections();

        /** Карта высот по правилу generateSkylightMap (minY там, где нет блоков) */
        int[] heights();

        /** Светящиеся клетки: пары (индекс секции << 12 | y << 8 | z << 4 | x, свечение) */
        int[] emitters();
    }

    /** Результат: новые секции центра со светом (исходные секции не меняются) */
    public static final class Result {

        public ExtendedBlockStorage[] sections;
        public int heightMapMinimum;
    }

    static void tables() {
        if (opacityById != null) {
            return;
        }
        int[] op = new int[4096], em = new int[4096];
        for (int id = 0; id < 4096; id++) {
            Block b = Block.getBlockById(id);
            op[id] = b.getLightOpacity();
            em[id] = b.getLightValue();
        }
        emissionById = em;
        opacityById = op;
    }

    static int blockId(ExtendedBlockStorage ebs, int i) {
        int id = ebs.getBlockLSBArray()[i] & 255;
        NibbleArray msb = ebs.getBlockMSBArray();
        if (msb != null) {
            int nib = msb.data[i >> 1];
            id |= ((i & 1) == 0 ? nib & 15 : nib >> 4 & 15) << 8;
        }
        return id;
    }

    /** Карта высот колонки: как ColumnSkylight (сырая непрозрачность), minY для пустых столбцов */
    static int[] heights(ExtendedBlockStorage[] sections, HeightRange range) {
        tables();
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
                    if (ebs != null && opacityById[blockId(ebs, ((y - 1) & 15) << 8 | z << 4 | x)] != 0) {
                        break;
                    }
                    --y;
                }
                h[z << 4 | x] = y > minY ? y : minY;
            }
        }
        return h;
    }

    /** Светящиеся клетки колонки */
    static int[] emitters(ExtendedBlockStorage[] sections) {
        tables();
        int[] out = new int[16];
        int n = 0;
        for (int s = 0; s < sections.length; s++) {
            ExtendedBlockStorage ebs = sections[s];
            if (ebs == null) {
                continue;
            }
            for (int i = 0; i < 4096; i++) {
                int e = emissionById[blockId(ebs, i)];
                if (e > 0) {
                    if (n + 2 > out.length) {
                        out = Arrays.copyOf(out, out.length * 2);
                    }
                    out[n++] = s << 12 | i;
                    out[n++] = e;
                }
            }
        }
        return Arrays.copyOf(out, n);
    }

    /** Свет центральной колонки; nine[(dz + 1) * 3 + (dx + 1)] — итоговые колонки окрестности */
    public static Result compute(Source[] nine, HeightRange range, boolean sky) {
        tables();
        Work w = WORK.get();
        int minY = range.minY, maxY = range.maxY;
        int[] hgt = w.hgt;
        int maxH = minY;
        for (int cz = 0; cz < 3; cz++) {
            for (int cx = 0; cx < 3; cx++) {
                int[] h = nine[cz * 3 + cx].heights();
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        int v = h[z << 4 | x];
                        hgt[(cz * 16 + z) * W + cx * 16 + x] = v;
                        if (v > maxH) {
                            maxH = v;
                        }
                    }
                }
            }
        }
        int rows = range.maxY - range.minY + 1;
        w.ensure(rows);
        Source center = nine[4];
        byte[] outSky = w.outSky, outBlock = w.outBlock;
        int[] ch = center.heights();

        if (sky) {
            // Выше maxH всё небо: строки области нужны только до maxH
            int skyRows = maxH - minY + 1;
            Arrays.fill(w.light, 0, Math.min(rows, skyRows) * LAYER, (byte) 0);
            w.reset();
            for (int z = 0; z < W; z++) {
                for (int x = 0; x < W; x++) {
                    int h = hgt[z * W + x];
                    if (h - 1 >= minY) {
                        relax(w, nine, range, x, h - 1, z, 15);
                    }
                    // Столбец соседа выше: его клетки на уровне нашего неба получают свет сбоку
                    for (int d = 0; d < 4; d++) {
                        int nx = x + (d == 0 ? 1 : d == 1 ? -1 : 0), nz = z + (d == 2 ? 1 : d == 3 ? -1 : 0);
                        if (nx < 0 || nx >= W || nz < 0 || nz >= W) {
                            continue;
                        }
                        int hn = hgt[nz * W + nx];
                        for (int y = h; y < hn; y++) {
                            relax(w, nine, range, nx, y, nz, 15);
                        }
                    }
                }
            }
            bfs(w, nine, range, hgt, true);
            for (int y = minY; y <= maxY; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        int o = ((y - minY) << 8) | z << 4 | x;
                        outSky[o] = y >= ch[z << 4 | x] ? 15
                            : y - minY < skyRows ? w.light[((y - minY) * W + z + 16) * W + x + 16] : 0;
                    }
                }
            }
        }

        // Блочный свет: источники — светящиеся клетки окрестности
        Arrays.fill(w.light, 0, rows * LAYER, (byte) 0);
        w.reset();
        int minSection = range.minSection();
        for (int cz = 0; cz < 3; cz++) {
            for (int cx = 0; cx < 3; cx++) {
                int[] em = nine[cz * 3 + cx].emitters();
                for (int k = 0; k < em.length; k += 2) {
                    int p = em[k], s = p >>> 12, i = p & 4095;
                    int x = cx * 16 + (i & 15), z = cz * 16 + (i >> 4 & 15), y = ((s + minSection) << 4) + (i >> 8);
                    int idx = ((y - minY) * W + z) * W + x;
                    int v = em[k + 1];
                    if (v > w.light[idx]) {
                        w.light[idx] = (byte) v;
                        w.push(v, idx);
                    }
                }
            }
        }
        bfs(w, nine, range, hgt, false);
        for (int y = minY; y <= maxY; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    outBlock[((y - minY) << 8) | z << 4 | x] = w.light[((y - minY) * W + z + 16) * W + x + 16];
                }
            }
        }
        return build(center, range, sky, ch, outSky, outBlock);
    }

    /** Действующая непрозрачность клетки по правилу computeLightValue; 15 и больше — свет не проходит */
    private static int effOpacity(Source[] nine, HeightRange range, int x, int y, int z) {
        ExtendedBlockStorage ebs = nine[(z >> 4) * 3 + (x >> 4)].sections()[(y >> 4) - range.minSection()];
        if (ebs == null) {
            return 1;
        }
        int id = blockId(ebs, (y & 15) << 8 | (z & 15) << 4 | (x & 15));
        int op = opacityById[id];
        if (op >= 15 && emissionById[id] > 0) {
            return 1;
        }
        return op < 1 ? 1 : op;
    }

    private static void relax(Work w, Source[] nine, HeightRange range, int x, int y, int z, int from) {
        int e = effOpacity(nine, range, x, y, z);
        if (e >= 15) {
            return;
        }
        int cand = from - e;
        if (cand <= 0) {
            return;
        }
        int idx = ((y - range.minY) * W + z) * W + x;
        if (cand > w.light[idx]) {
            w.light[idx] = (byte) cand;
            w.push(cand, idx);
        }
    }

    /** Распространение по убыванию значения; клетки неба (y >= высоты) не трогаются */
    private static void bfs(Work w, Source[] nine, HeightRange range, int[] hgt, boolean sky) {
        int minY = range.minY, maxY = range.maxY;
        for (int v = 15; v >= 2; v--) {
            int[] q = w.queue[v];
            for (int k = 0; k < w.size[v]; k++) {
                int idx = q[k];
                if (w.light[idx] != v) {
                    continue;
                }
                int x = idx % W, z = idx / W % W, y = idx / LAYER + minY;
                if (x > 0) {
                    step(w, nine, range, hgt, sky, x - 1, y, z, v);
                }
                if (x < W - 1) {
                    step(w, nine, range, hgt, sky, x + 1, y, z, v);
                }
                if (z > 0) {
                    step(w, nine, range, hgt, sky, x, y, z - 1, v);
                }
                if (z < W - 1) {
                    step(w, nine, range, hgt, sky, x, y, z + 1, v);
                }
                if (y > minY) {
                    step(w, nine, range, hgt, sky, x, y - 1, z, v);
                }
                if (y < maxY) {
                    step(w, nine, range, hgt, sky, x, y + 1, z, v);
                }
            }
            w.size[v] = 0;
        }
    }

    private static void step(Work w, Source[] nine, HeightRange range, int[] hgt, boolean sky, int x, int y, int z,
        int v) {
        if (sky && y >= hgt[z * W + x]) {
            return;
        }
        relax(w, nine, range, x, y, z, v);
    }

    /** Новые секции центра: копии блоков со светом; пустые секции с неочевидным светом создаются */
    private static Result build(Source center, HeightRange range, boolean sky, int[] ch, byte[] outSky,
        byte[] outBlock) {
        ExtendedBlockStorage[] src = center.sections();
        ExtendedBlockStorage[] out = new ExtendedBlockStorage[src.length];
        int minSection = range.minSection(), minY = range.minY;
        for (int s = 0; s < src.length; s++) {
            int base = (s + minSection) << 4;
            int o0 = (base - minY) << 8;
            ExtendedBlockStorage from = src[s];
            // Копия: исходную секцию в это время читают задачи света соседних колонок
            ExtendedBlockStorage ebs = new ExtendedBlockStorage(base, sky);
            boolean blocks = false;
            if (from != null) {
                System.arraycopy(from.getBlockLSBArray(), 0, ebs.getBlockLSBArray(), 0, 4096);
                System.arraycopy(from.getMetadataArray().data, 0, ebs.getMetadataArray().data, 0, 2048);
                if (from.getBlockMSBArray() != null) {
                    ebs.setBlockMSBArray(new NibbleArray(from.getBlockMSBArray().data.clone(), 4));
                }
                ebs.removeInvalidBlocks();
                blocks = !ebs.isEmpty();
            }
            if (!blocks && !needsSection(base, o0, ch, sky, outSky, outBlock)) {
                continue;
            }
            byte[] bl = ebs.getBlocklightArray().data;
            for (int i = 0; i < 4096; i++) {
                bl[i >> 1] |= (byte) ((outBlock[o0 + i] & 15) << ((i & 1) << 2));
            }
            if (sky) {
                byte[] sl = ebs.getSkylightArray().data;
                for (int i = 0; i < 4096; i++) {
                    sl[i >> 1] |= (byte) ((outSky[o0 + i] & 15) << ((i & 1) << 2));
                }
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

    /** Пустой секции хватает null, если её свет такой, какой Chunk даёт без секции (небо 15 над картой, иначе 0) */
    private static boolean needsSection(int base, int o0, int[] ch, boolean sky, byte[] outSky, byte[] outBlock) {
        for (int i = 0; i < 4096; i++) {
            if (outBlock[o0 + i] != 0) {
                return true;
            }
            if (sky) {
                int y = base + (i >> 8);
                int implied = y >= ch[i & 255] ? 15 : 0;
                if (outSky[o0 + i] != implied) {
                    return true;
                }
            }
        }
        return false;
    }

    private static final class Work {

        final int[] hgt = new int[LAYER];
        byte[] light = new byte[0], outSky = new byte[0], outBlock = new byte[0];
        final int[][] queue = new int[16][];
        final int[] size = new int[16];

        Work() {
            for (int v = 0; v < 16; v++) {
                queue[v] = new int[1024];
            }
        }

        void ensure(int rows) {
            if (light.length < rows * LAYER) {
                light = new byte[rows * LAYER];
                outSky = new byte[rows << 8];
                outBlock = new byte[rows << 8];
            }
        }

        void reset() {
            Arrays.fill(size, 0);
        }

        void push(int v, int idx) {
            int[] q = queue[v];
            if (size[v] == q.length) {
                q = queue[v] = Arrays.copyOf(q, q.length * 2);
            }
            q[size[v]++] = idx;
        }
    }
}
