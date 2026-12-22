package io.github.extendedheight.core.cubic.gen;

import java.util.Arrays;

import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.core.SectionBlocks;
import io.github.extendedheight.core.cubic.SafeFill;
import io.github.extendedheight.core.gen.BlockTables;

/** C4: свет куба — наименьшая неподвижная точка computeLightValue по 27 кубам; небо — выше верха в области */
// Клетку со светом не больше её расстояния до центра не пишем и не раздаём: центр она не осветит
public final class CubeLight {

    static final int W = 48, LAYER = W * W, VOL = LAYER * W;
    /** Расстояние по оси до центрального куба (клетки 16…31) */
    private static final byte[] AXIS = new byte[W];
    /** x и z столбика по индексу в слое */
    private static final byte[] XOF = new byte[LAYER], ZOF = new byte[LAYER];
    /** Нет светящихся клеток */
    public static final int[] NO_EMITTERS = new int[0];
    /** Маска «все столбики непрозрачны» */
    public static final long[] FULL = { -1L, -1L, -1L, -1L };
    private static final long[] NONE = new long[4];

    static {
        for (int i = 0; i < W; i++) {
            AXIS[i] = (byte) Math.max(0, Math.max(16 - i, i - 31));
        }
        for (int z = 0; z < W; z++) {
            for (int x = 0; x < W; x++) {
                XOF[z * W + x] = (byte) x;
                ZOF[z * W + x] = (byte) z;
            }
        }
    }

    private static final ThreadLocal<Work> WORK = ThreadLocal.withInitial(Work::new);

    private CubeLight() {}

    // ---- входы ----

    /** Блоки куба для света: массивы id (только чтение), светящиеся клетки, маска непрозрачных столбиков */
    public static final class Snap {

        /** Пустой куб: воздух, без света своего */
        public static final Snap EMPTY = new Snap(null, null, null, NO_EMITTERS, NONE, false);

        /** null — только воздух */
        public final byte[] lsb;
        public final byte[] msb;
        /** Есть id больше 4095 (EndlessIDs): копия секции, из которой они читаются; иначе null */
        public final ExtendedBlockStorage wide;
        /** Пары (индекс y << 8 | z << 4 | x, свечение) */
        public final int[] emitters;
        /** Бит z << 4 | x: в столбике есть непрозрачный блок */
        public final long[] opaque;
        /** Все клетки непрозрачны и ничего не светится: свет внутри — 0 */
        public final boolean allOpaque;

        Snap(byte[] lsb, byte[] msb, ExtendedBlockStorage wide, int[] emitters, long[] opaque, boolean allOpaque) {
            this.lsb = lsb;
            this.msb = msb;
            this.wide = wide;
            this.emitters = emitters;
            this.opaque = opaque;
            this.allOpaque = allOpaque;
        }

        /** Снимок хранилища: копии массивов id (хранилище потом уходит в мир) */
        public static Snap copyOf(ExtendedBlockStorage ebs) {
            if (ebs == null || ebs.isEmpty()) {
                return EMPTY;
            }
            byte[] lsb = SectionBlocks.lsb(ebs)
                .clone();
            NibbleArray m = SectionBlocks.msb(ebs);
            byte[] msb = m == null ? null : m.data.clone();
            ExtendedBlockStorage wide = SectionBlocks.wideCopy(ebs);
            byte[] eff = BlockTables.effTable();
            int[] opacity = BlockTables.opacityTable();
            int[] emission = BlockTables.emissionTable();
            long[] opaque = new long[4];
            int[] em = NO_EMITTERS;
            int n = 0;
            boolean allOpaque = true;
            for (int i = 0; i < 4096; i++) {
                int id = id(lsb, msb, wide, i);
                if (eff[id] < 15) {
                    allOpaque = false;
                }
                if (opacity[id] > 0) {
                    int b = i & 255;
                    opaque[b >> 6] |= 1L << (b & 63);
                }
                int e = emission[id];
                if (e > 0) {
                    if (n + 2 > em.length) {
                        em = Arrays.copyOf(em, Math.max(16, em.length * 2));
                    }
                    em[n++] = i;
                    em[n++] = e;
                    allOpaque = false;
                }
            }
            return new Snap(lsb, msb, wide, n == 0 ? NO_EMITTERS : Arrays.copyOf(em, n), opaque, allOpaque);
        }
    }

    /** Светящиеся клетки хранилища (для кубов мира) */
    public static int[] emitters(ExtendedBlockStorage ebs) {
        if (ebs == null || ebs.isEmpty()) {
            return NO_EMITTERS;
        }
        byte[] lsb = SectionBlocks.lsb(ebs);
        NibbleArray m = SectionBlocks.msb(ebs);
        byte[] msb = m == null ? null : m.data;
        ExtendedBlockStorage wide = SectionBlocks.isWide(ebs) ? ebs : null;
        int[] emission = BlockTables.emissionTable();
        int[] em = NO_EMITTERS;
        int n = 0;
        for (int i = 0; i < 4096; i++) {
            int e = emission[id(lsb, msb, wide, i)];
            if (e > 0) {
                if (n + 2 > em.length) {
                    em = Arrays.copyOf(em, Math.max(16, em.length * 2));
                }
                em[n++] = i;
                em[n++] = e;
            }
        }
        return n == 0 ? NO_EMITTERS : Arrays.copyOf(em, n);
    }

    /** wide != null — id читаются из него; проверяется только при msb: без старших бит id не больше 255 */
    static int id(byte[] lsb, byte[] msb, ExtendedBlockStorage wide, int i) {
        int id = lsb[i] & 255;
        if (msb != null) {
            if (wide != null) {
                return SectionBlocks.id(wide, i);
            }
            int nib = msb[i >> 1];
            id |= ((i & 1) == 0 ? nib & 15 : nib >> 4 & 15) << 8;
        }
        return id;
    }

    /** Область: 27 кубов (номер (dy + 1) * 9 + (dz + 1) * 3 + (dx + 1)) и закрытость неба над ней */
    public static final class Region {

        final byte[][] lsb = new byte[27][], msb = new byte[27][];
        final ExtendedBlockStorage[] wide = new ExtendedBlockStorage[27];
        final int[][] emitters = new int[27][];
        final long[][] opaque = new long[27][];
        final boolean[] missing = new boolean[27];
        /** Бит z * 48 + x: над областью (выше куба cy + 1) столбик закрыт */
        public final long[] blockedAbove = new long[36];
        public boolean sky;
        boolean centerOpaque;
        /** Кубов-границ (не загружены): маска по номерам */
        public int missingMask;

        /** Известный куб из снимка */
        public void set(int k, Snap s) {
            if (s == null) {
                s = Snap.EMPTY;
            }
            lsb[k] = s.lsb;
            msb[k] = s.msb;
            wide[k] = s.wide;
            emitters[k] = s.emitters;
            opaque[k] = s.opaque;
            missing[k] = false;
            if (k == 13) {
                centerOpaque = s.allOpaque;
            }
        }

        /** Известный куб мира: живые массивы (главный поток) */
        public void set(int k, ExtendedBlockStorage ebs, int[] em, long[] mask) {
            if (ebs == null || ebs.isEmpty()) {
                lsb[k] = null;
                msb[k] = null;
                wide[k] = null;
                emitters[k] = NO_EMITTERS;
            } else {
                lsb[k] = SectionBlocks.lsb(ebs);
                NibbleArray m = SectionBlocks.msb(ebs);
                msb[k] = m == null ? null : m.data;
                wide[k] = SectionBlocks.isWide(ebs) ? ebs : null;
                emitters[k] = em;
            }
            opaque[k] = mask;
            missing[k] = false;
            if (k == 13) {
                centerOpaque = false;
            }
        }

        /** Незагруженный куб — стена; маска — где он закрывает небо (по индексу) */
        public void setMissing(int k, long[] mask) {
            lsb[k] = null;
            msb[k] = null;
            wide[k] = null;
            emitters[k] = NO_EMITTERS;
            opaque[k] = mask;
            missing[k] = true;
            missingMask |= 1 << k;
        }

        public void reset() {
            missingMask = 0;
            centerOpaque = false;
            SafeFill.fill(blockedAbove, 0);
        }

        /** Столбик (x, z) области закрыт сверху */
        public void blockAbove(int x, int z) {
            int b = z * W + x;
            blockedAbove[b >> 6] |= 1L << (b & 63);
        }

        /** Колонка (dx, dz) области по верху неба в кубах: закрыто, где верх не ниже cy + 2 */
        public void blockAbove(int[] tops, int dx, int dz, int cy) {
            fillBlocked(blockedAbove, tops, dx, dz, cy);
        }
    }

    /** Биты закрытого неба одной колонки области (верх неба — номера кубов) */
    public static void fillBlocked(long[] bits, int[] tops, int dx, int dz, int cy) {
        int limit = cy + 2;
        for (int i = 0; i < 256; i++) {
            if (tops[i] >= limit) {
                int b = ((dz + 1) * 16 + (i >> 4)) * W + (dx + 1) * 16 + (i & 15);
                bits[b >> 6] |= 1L << (b & 63);
            }
        }
    }

    /** Свет центра в ванильном порядке полубайтов */
    public static final class Out {

        public byte[] block = new byte[2048], skyl = new byte[2048];
        public boolean blockZero, skyZero, skyFull;
        /** Небо как у куба без хранилища: 15 у неба, 0 ниже */
        public boolean skyDefault;
    }

    // ---- расчёт ----

    /** Свет центрального куба области; out — новые массивы */
    public static void compute(Region r, Out out) {
        Work w = WORK.get();
        try {
            w.bind(r);
            int state = r.sky ? w.skyFrom(r) : 1;
            if (r.centerOpaque) {
                // Центр весь непрозрачен: неба в нём нет, свет не входит
                state = 1;
            }
            if (state == 1) {
                SafeFill.fill(out.skyl, (byte) 0);
                out.skyZero = true;
                out.skyFull = false;
                out.skyDefault = true;
            } else if (state == 2) {
                SafeFill.fill(out.skyl, (byte) 0xFF);
                out.skyZero = false;
                out.skyFull = true;
                out.skyDefault = true;
            } else {
                w.seedSky();
                w.bfs(true);
                w.packSky(out);
                w.clear();
            }
            if (!r.centerOpaque && w.seedBlock(r)) {
                w.bfs(false);
                w.packBlock(out.block);
                out.blockZero = isZero(out.block);
                w.clear();
            } else {
                SafeFill.fill(out.block, (byte) 0);
                out.blockZero = true;
            }
        } finally {
            w.clear();
            w.unbind();
        }
    }

    private static boolean isZero(byte[] a) {
        for (byte b : a) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    private static final class Work {

        final byte[] light = new byte[VOL];
        final int[] skyFrom = new int[LAYER];
        final int[][] queue = new int[16][];
        final int[] size = new int[16];
        int[] touchedList = new int[4096];
        int touched;
        final byte[][] lsb = new byte[27][], msb = new byte[27][];
        final ExtendedBlockStorage[] wide = new ExtendedBlockStorage[27];
        final boolean[] missing = new boolean[27];
        byte[] eff;
        int[] opacity;
        boolean sky;

        Work() {
            for (int v = 0; v < 16; v++) {
                queue[v] = new int[1024];
            }
        }

        void bind(Region r) {
            for (int k = 0; k < 27; k++) {
                lsb[k] = r.lsb[k];
                msb[k] = r.msb[k];
                wide[k] = r.wide[k];
                missing[k] = r.missing[k];
            }
            eff = BlockTables.effTable();
            opacity = BlockTables.opacityTable();
        }

        void unbind() {
            SafeFill.fill(lsb, null);
            SafeFill.fill(msb, null);
            SafeFill.fill(wide, null);
        }

        /** Действующая непрозрачность клетки; незагруженный куб — стена */
        int eff(int x, int row, int z) {
            int k = (row >> 4) * 9 + (z >> 4) * 3 + (x >> 4);
            if (missing[k]) {
                return 15;
            }
            byte[] l = lsb[k];
            if (l == null) {
                return 1;
            }
            return eff[id(l, msb[k], wide[k], (row & 15) << 8 | (z & 15) << 4 | (x & 15))];
        }

        /** Нижняя строка неба по столбикам; 0 — считать, 1 — у центра неба нет и не будет, 2 — центр весь в небе */
        int skyFrom(Region r) {
            long[] above = r.blockedAbove;
            boolean anySky = false, centerAllSky = true;
            for (int z = 0; z < W; z++) {
                for (int x = 0; x < W; x++) {
                    int xz = z * W + x;
                    int s;
                    if ((above[xz >> 6] >>> (xz & 63) & 1) != 0) {
                        s = W;
                    } else {
                        s = 0;
                        int bit = (z & 15) << 4 | (x & 15), ck = (z >> 4) * 3 + (x >> 4);
                        for (int ry = 2; ry >= 0; ry--) {
                            int k = ry * 9 + ck;
                            long[] m = r.opaque[k];
                            if (m == null || (m[bit >> 6] >>> (bit & 63) & 1) == 0) {
                                continue;
                            }
                            if (missing[k]) {
                                s = (ry + 1) << 4;
                                break;
                            }
                            byte[] l = lsb[k];
                            int found = -1;
                            if (l != null) {
                                for (int y = 15; y >= 0; y--) {
                                    if (opacity[id(l, msb[k], wide[k], y << 8 | bit)] > 0) {
                                        found = y;
                                        break;
                                    }
                                }
                            }
                            if (found >= 0) {
                                s = (ry << 4) + found + 1;
                                break;
                            }
                        }
                    }
                    skyFrom[xz] = s;
                    if (s < W) {
                        anySky = true;
                    }
                    if (x >= 16 && x < 32 && z >= 16 && z < 32 && s > 16) {
                        centerAllSky = false;
                    }
                }
            }
            if (!anySky) {
                return 1;
            }
            return centerAllSky ? 2 : 0;
        }

        /** Источники неба: клетка под небом и боковые соседи на уровне чужого неба */
        void seedSky() {
            sky = true;
            for (int z = 0; z < W; z++) {
                for (int x = 0; x < W; x++) {
                    int s = skyFrom[z * W + x];
                    if (s >= W) {
                        continue;
                    }
                    if (s >= 1) {
                        relax(x, s - 1, z, 15);
                    }
                    for (int d = 0; d < 4; d++) {
                        int nx = x + (d == 0 ? 1 : d == 1 ? -1 : 0), nz = z + (d == 2 ? 1 : d == 3 ? -1 : 0);
                        if (nx < 0 || nx >= W || nz < 0 || nz >= W || AXIS[nx] + AXIS[nz] >= 14) {
                            continue;
                        }
                        int top = Math.min(W, skyFrom[nz * W + nx]);
                        for (int y = s; y < top; y++) {
                            relax(nx, y, nz, 15);
                        }
                    }
                }
            }
        }

        /** Источники блочного света; false — ни одного, который дотянется до центра */
        boolean seedBlock(Region r) {
            sky = false;
            boolean any = false;
            byte[] l = light;
            for (int k = 0; k < 27; k++) {
                int[] em = r.emitters[k];
                if (em == null || em.length == 0 || missing[k]) {
                    continue;
                }
                int ox = (k % 3) << 4, oz = (k / 3 % 3) << 4, oy = (k / 9) << 4;
                for (int j = 0; j < em.length; j += 2) {
                    int i = em[j], v = em[j + 1];
                    int x = ox + (i & 15), z = oz + (i >> 4 & 15), row = oy + (i >> 8);
                    if (v <= AXIS[x] + AXIS[z] + AXIS[row]) {
                        continue;
                    }
                    int idx = row * LAYER + z * W + x;
                    int cur = l[idx];
                    if (v > cur) {
                        l[idx] = (byte) v;
                        if (cur == 0) {
                            touch(idx);
                        }
                        push(v, idx);
                        any = true;
                    }
                }
            }
            return any;
        }

        /** Свет from от соседа в клетку; бесполезную для центра клетку не пишем */
        void relax(int x, int row, int z, int from) {
            int idx = row * LAYER + z * W + x;
            int cur = light[idx];
            int dist = AXIS[x] + AXIS[z] + AXIS[row];
            // Непрозрачность не меньше 1: больше from - 1 не получить
            if (cur >= from - 1 || from - 1 <= dist) {
                return;
            }
            int cand = from - eff(x, row, z);
            if (cand <= cur || cand <= dist) {
                return;
            }
            light[idx] = (byte) cand;
            if (cur == 0) {
                touch(idx);
            }
            push(cand, idx);
        }

        /** Распространение по убыванию значения; клетки неба не трогаются */
        void bfs(boolean skyPass) {
            byte[] l = light;
            for (int v = 15; v >= 2; v--) {
                int[] q = queue[v];
                int n = size[v];
                for (int k = 0; k < n; k++) {
                    int idx = q[k];
                    if (l[idx] != v) {
                        continue;
                    }
                    int row = idx / LAYER, xz = idx - row * LAYER;
                    // Раздают только клетки ближе 15 к центру: соседи всегда в области
                    int x = XOF[xz], z = ZOF[xz];
                    step(skyPass, x - 1, row, z, v);
                    step(skyPass, x + 1, row, z, v);
                    step(skyPass, x, row, z - 1, v);
                    step(skyPass, x, row, z + 1, v);
                    step(skyPass, x, row - 1, z, v);
                    step(skyPass, x, row + 1, z, v);
                }
                size[v] = 0;
            }
        }

        private void step(boolean skyPass, int x, int row, int z, int v) {
            if (skyPass && row >= skyFrom[z * W + x]) {
                return;
            }
            relax(x, row, z, v);
        }

        void packSky(Out out) {
            byte[] nib = out.skyl;
            boolean zero = true, full = true, def = true;
            for (int i = 0; i < 4096; i += 2) {
                int row = 16 + (i >> 8), z = 16 + (i >> 4 & 15), x = 16 + (i & 15);
                int xz = z * W + x;
                int at = row * LAYER + xz;
                boolean sa = row >= skyFrom[xz], sb = row >= skyFrom[xz + 1];
                int a = sa ? 15 : light[at];
                int b = sb ? 15 : light[at + 1];
                nib[i >> 1] = (byte) (a | b << 4);
                zero &= (a | b) == 0;
                full &= (a & b) == 15;
                def &= a == (sa ? 15 : 0) && b == (sb ? 15 : 0);
            }
            out.skyZero = zero;
            out.skyFull = full;
            out.skyDefault = def;
        }

        void packBlock(byte[] nib) {
            for (int i = 0; i < 4096; i += 2) {
                int row = 16 + (i >> 8), z = 16 + (i >> 4 & 15), x = 16 + (i & 15);
                int at = row * LAYER + z * W + x;
                nib[i >> 1] = (byte) (light[at] | light[at + 1] << 4);
            }
        }

        void touch(int idx) {
            if (touched == touchedList.length) {
                touchedList = Arrays.copyOf(touchedList, touched * 2);
            }
            touchedList[touched++] = idx;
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
            SafeFill.fill(size, 0);
        }
    }
}
