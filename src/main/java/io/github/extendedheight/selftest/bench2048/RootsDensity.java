package io.github.extendedheight.selftest.bench2048;

import java.util.Arrays;

/** Чистая плотность мира «корни»: коды блоков секции по (сид, cx, sy, cz), без классов Minecraft */
final class RootsDensity {

    static final byte AIR = 0, STONE = 1, DIRT = 2, GRASS = 3, MOSS = 4, SAND = 5, SANDSTONE = 6, SNOW = 7, PODZOL = 8,
        COARSE = 9, MYCELIUM = 10, GRAVEL = 11;
    /** Итог sample: секция целиком воздух, целиком камень или смешанная (коды заполнены) */
    static final int ALL_AIR = 0, ALL_STONE = 1, MIXED = 2;

    // Корни: пересечение двух шумовых «листов» |n1| < t и |n2| < t
    private static final double TUBE_SCALE = 1.0 / 112;
    private static final double THICK_SCALE = 1.0 / 240;
    private static final double ROUGH_SCALE = 1.0 / 20;
    private static final double T_BASE = 0.22, T_AMP = 0.11, ROUGH_AMP = 0.035;
    // Плато: плоские плиты в полосах высоты, только рядом с корнями
    private static final int PLATEAU_PERIOD = 72;
    private static final double PLATEAU_SCALE = 1.0 / 64;
    private static final double PLATEAU_PRESENCE = 0.42;
    private static final double PLATEAU_MARGIN = 0.20;
    // Уступы на боках корней
    private static final int LEDGE_PERIOD = 23;
    private static final double LEDGE_MARGIN = 0.07;
    // Мох вместо травы пятнами
    private static final double MOSS_SCALE = 1.0 / 18;
    private static final double MOSS_LEVEL = 0.68;
    // Ходы: пересечение двух шумовых листов, приплюснутых по высоте; только внутри корней
    private static final double CAVE_SCALE = 1.0 / 72, CAVE_SCALE_Y = 1.0 / 44, CAVE_W = 0.065;
    // Залы: крупный шум выше порога, со стенкой у края корня
    private static final double HALL_SCALE = 1.0 / 88, HALL_LEVEL = 0.42, HALL_SHELL = 0.05;

    private final long sTube1, sTube2, sThick, sRough, sBand, sTop, sThk, sPres, sLedge, sLedgeW, sMoss;
    private final long sCaveA, sCaveB, sHall;
    private final RootsZones zones;
    /** Рабочие данные потока: узлы прошлой секции и зоны прошлой колонки */
    private final ThreadLocal<Work> work = ThreadLocal.withInitial(Work::new);

    /** Секции колонки идут снизу вверх: два верхних слоя узлов секции — два нижних следующей */
    private static final class Work {

        double[] prev = new double[100], cur = new double[100];
        int cx, sy, cz;
        boolean valid;
        /** Зоны и сдвиги полос клеток 4×4 колонки (zoneCx, zoneCz) */
        final byte[] cellZone = new byte[16];
        final int[] cellJitter = new int[16];
        int zoneCx, zoneCz;
        boolean zoneValid;
        /** Ячейки решётки шумов корней и пещер */
        final Lattice tube1 = new Lattice(), tube2 = new Lattice(), thick = new Lattice(), rough = new Lattice(),
            caveA = new Lattice(), caveB = new Lattice(), hall = new Lattice();
        /** Узлы пещер секции (перезаписываются целиком) */
        final double[] cave = new double[300];
        /** Узлы решётки пятен секции: 16 слоёв по 3×3, действительны при mossStamp == stamp */
        final double[] moss = new double[16 * 9];
        final int[] mossStamp = new int[16 * 9];
        int stamp, mossX, mossY, mossZ;
        /** Буферы секции: полосы плато, уступы, столбик, строки узлов */
        int cap = -1;
        int[] bandK, ledgeK, ledgeYs, top, bottom, bases;
        double[] bandTop, bandThk, bandPres, ledgeW, lw, rowB, rowL;
        boolean[] pres;
        final boolean[] solid = new boolean[20], carved = new boolean[16];
        final double[] dens = new double[20], col = new double[4], ca = new double[4], cb = new double[4],
            ch = new double[4], rowN = new double[20], rowC = new double[45];

        /** Буферы полос и уступов не меньше n */
        void reserve(int n) {
            if (n <= cap) {
                return;
            }
            // Размер запоминается последним: нехватка памяти посреди выделения не оставит пустых массивов
            int size = Math.max(n, 4);
            bandK = new int[size];
            ledgeK = new int[size];
            ledgeYs = new int[size];
            top = new int[size];
            bottom = new int[size];
            bases = new int[size];
            bandTop = new double[size * 25];
            bandThk = new double[size * 25];
            bandPres = new double[size * 25];
            ledgeW = new double[size * 25];
            lw = new double[size];
            rowB = new double[size * 15];
            rowL = new double[size * 5];
            pres = new boolean[size];
            cap = size;
        }
    }

    RootsDensity(long seed) {
        sTube1 = sub(seed, 1);
        sTube2 = sub(seed, 2);
        sThick = sub(seed, 3);
        sRough = sub(seed, 4);
        sBand = sub(seed, 5);
        sTop = sub(seed, 6);
        sThk = sub(seed, 7);
        sPres = sub(seed, 8);
        sLedge = sub(seed, 9);
        sLedgeW = sub(seed, 10);
        sMoss = sub(seed, 11);
        sCaveA = sub(seed, 12);
        sCaveB = sub(seed, 13);
        sHall = sub(seed, 14);
        zones = new RootsZones(seed);
    }

    RootsZones zones() {
        return zones;
    }

    static long sub(long seed, int i) {
        return mix(seed + i * 0x9E3779B97F4A7C15L);
    }

    // ---- шум ----

    static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static long hash(long seed, int x, int y, int z) {
        return mix(seed ^ x * 0x9E3779B97F4A7C15L ^ y * 0xC2B2AE3D27D4EB4FL ^ z * 0x165667B19E3779F9L);
    }

    /** Значение решётки в [0, 1) */
    private static double lattice(long seed, int x, int y, int z) {
        return (hash(seed, x, y, z) >>> 11) * 0x1.0p-53;
    }

    /** Пол без Math.floor (на Java 8 он медленный); для |x| < 2^31 тот же результат */
    static int floor(double x) {
        int i = (int) x;
        return x < i ? i - 1 : i;
    }

    private static double fade(double t) {
        return t * t * t * (t * (t * 6 - 15) + 10);
    }

    private static double grad(long seed, int ix, int iy, int iz, double x, double y, double z) {
        // Градиент из 12 рёбер куба, как в улучшенном шуме Перлина
        int h = (int) (hash(seed, ix, iy, iz) >>> 60);
        double u = h < 8 ? x : y;
        double v = h < 4 ? y : h == 12 || h == 14 ? x : z;
        return ((h & 1) == 0 ? u : -u) + ((h & 2) == 0 ? v : -v);
    }

    /** Градиентный шум 3D, примерно в [-1, 1] */
    static double perlin(long seed, double x, double y, double z) {
        int ix = floor(x), iy = floor(y), iz = floor(z);
        double fx = x - ix, fy = y - iy, fz = z - iz;
        double u = fade(fx), v = fade(fy), w = fade(fz);
        double a = grad(seed, ix, iy, iz, fx, fy, fz), b = grad(seed, ix + 1, iy, iz, fx - 1, fy, fz);
        double c = grad(seed, ix, iy + 1, iz, fx, fy - 1, fz), d = grad(seed, ix + 1, iy + 1, iz, fx - 1, fy - 1, fz);
        double e = grad(seed, ix, iy, iz + 1, fx, fy, fz - 1), f = grad(seed, ix + 1, iy, iz + 1, fx - 1, fy, fz - 1);
        double g = grad(seed, ix, iy + 1, iz + 1, fx, fy - 1, fz - 1);
        double h = grad(seed, ix + 1, iy + 1, iz + 1, fx - 1, fy - 1, fz - 1);
        double ab = a + (b - a) * u, cd = c + (d - c) * u, ef = e + (f - e) * u, gh = g + (h - g) * u;
        double lo = ab + (cd - ab) * v, hi = ef + (gh - ef) * v;
        return lo + (hi - lo) * w;
    }

    /** Хеши градиентов углов последней ячейки решётки шума: соседние узлы почти всегда в той же ячейке */
    static final class Lattice {

        int ix = Integer.MIN_VALUE, iy, iz;
        int h0, h1, h2, h3, h4, h5, h6, h7;
    }

    private static int gradIndex(long seed, int ix, int iy, int iz) {
        return (int) (hash(seed, ix, iy, iz) >>> 60);
    }

    /** Градиент по уже посчитанному хешу угла: та же формула, что в grad */
    private static double g(int h, double x, double y, double z) {
        double u = h < 8 ? x : y;
        double v = h < 4 ? y : h == 12 || h == 14 ? x : z;
        return ((h & 1) == 0 ? u : -u) + ((h & 2) == 0 ? v : -v);
    }

    /** Тот же perlin, но хеши углов ячейки берутся из c (у каждого шума свой c) */
    static double perlin(Lattice c, long seed, double x, double y, double z) {
        int ix = floor(x), iy = floor(y), iz = floor(z);
        if (ix != c.ix || iy != c.iy || iz != c.iz) {
            c.h0 = gradIndex(seed, ix, iy, iz);
            c.h1 = gradIndex(seed, ix + 1, iy, iz);
            c.h2 = gradIndex(seed, ix, iy + 1, iz);
            c.h3 = gradIndex(seed, ix + 1, iy + 1, iz);
            c.h4 = gradIndex(seed, ix, iy, iz + 1);
            c.h5 = gradIndex(seed, ix + 1, iy, iz + 1);
            c.h6 = gradIndex(seed, ix, iy + 1, iz + 1);
            c.h7 = gradIndex(seed, ix + 1, iy + 1, iz + 1);
            c.ix = ix;
            c.iy = iy;
            c.iz = iz;
        }
        double fx = x - ix, fy = y - iy, fz = z - iz;
        double u = fade(fx), v = fade(fy), w = fade(fz);
        double a = g(c.h0, fx, fy, fz), b = g(c.h1, fx - 1, fy, fz);
        double cc = g(c.h2, fx, fy - 1, fz), d = g(c.h3, fx - 1, fy - 1, fz);
        double e = g(c.h4, fx, fy, fz - 1), f = g(c.h5, fx - 1, fy, fz - 1);
        double gg = g(c.h6, fx, fy - 1, fz - 1);
        double h = g(c.h7, fx - 1, fy - 1, fz - 1);
        double ab = a + (b - a) * u, cd = cc + (d - cc) * u, ef = e + (f - e) * u, gh = gg + (h - gg) * u;
        double lo = ab + (cd - ab) * v, hi = ef + (gh - ef) * v;
        return lo + (hi - lo) * w;
    }

    /** Шум значений 2D в [0, 1), слой layer — независимый срез */
    static double value2(long seed, double x, double z, int layer) {
        int ix = floor(x), iz = floor(z);
        double fx = x - ix, fz = z - iz;
        fx = fx * fx * (3 - 2 * fx);
        fz = fz * fz * (3 - 2 * fz);
        double a = lattice(seed, ix, layer, iz), b = lattice(seed, ix + 1, layer, iz);
        double c = lattice(seed, ix, layer, iz + 1), d = lattice(seed, ix + 1, layer, iz + 1);
        double lo = a + (b - a) * fx, hi = c + (d - c) * fx;
        return lo + (hi - lo) * fz;
    }

    /** Плотность корней в точке: > 0 — камень */
    double tube(Work w, int x, int y, int z) {
        double n1 = perlin(w.tube1, sTube1, x * TUBE_SCALE, y * TUBE_SCALE, z * TUBE_SCALE);
        double n2 = perlin(w.tube2, sTube2, x * TUBE_SCALE, y * TUBE_SCALE, z * TUBE_SCALE);
        double t = T_BASE + T_AMP * perlin(w.thick, sThick, x * THICK_SCALE, y * THICK_SCALE, z * THICK_SCALE);
        double rough = ROUGH_AMP * perlin(w.rough, sRough, x * ROUGH_SCALE, y * ROUGH_SCALE, z * ROUGH_SCALE);
        return t - Math.max(Math.abs(n1), Math.abs(n2)) + rough;
    }

    /** Нижний y полосы плато k; плиты полосы лежат в [base - 9, base + 12] */
    private int bandBase(int k) {
        return k * PLATEAU_PERIOD + (int) (lattice(sBand, k, 0, 0) * (PLATEAU_PERIOD / 2));
    }

    private int ledgeY(int k) {
        return k * LEDGE_PERIOD + (int) (lattice(sLedge, k, 0, 0) * (LEDGE_PERIOD - 4));
    }

    /**
     * Коды блоков секции (индекс y << 8 | z << 4 | x) в codes; при ALL_AIR и ALL_STONE массив не трогается.
     * Чистая функция: соседние секции и мир не нужны, поверхность считается по плотности на y + 1…y + 4.
     */
    int sample(int cx, int sy, int cz, byte[] codes) {
        int x0 = cx << 4, y0 = sy << 4, z0 = cz << 4;
        // Узлы 4×8×4: x, z — 0…16, y — 0…24 (верх нужен для поверхности)
        Work w = work.get();
        double[] node = w.cur, prev = w.prev;
        // Секция над прошлой в той же колонке: слои y0 и y0 + 8 уже посчитаны
        boolean reuse = w.valid && w.cx == cx && w.cz == cz && w.sy == sy - 1;
        double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < 5; i++) {
            for (int k = 0; k < 5; k++) {
                int at = (i * 5 + k) * 4;
                for (int j = 0; j < 4; j++) {
                    double d = reuse && j < 2 ? prev[at + j + 2] : tube(w, x0 + 4 * i, y0 + 8 * j, z0 + 4 * k);
                    node[at + j] = d;
                    if (d < min) min = d;
                    if (d > max) max = d;
                }
            }
        }
        w.cur = prev;
        w.prev = node;
        w.cx = cx;
        w.sy = sy;
        w.cz = cz;
        w.valid = true;
        // Новая секция: кэш пятен прошлой секции недействителен
        if (++w.stamp == 0) {
            Arrays.fill(w.mossStamp, 0);
            w.stamp = 1;
        }
        w.mossX = floor(x0 * MOSS_SCALE);
        w.mossY = y0;
        w.mossZ = floor(z0 * MOSS_SCALE);
        // Трилинейная интерполяция — выпуклая комбинация узлов: границы по узлам точны
        double[] cave = max > 0 ? caveNodes(w, x0, y0, z0, max) : null;
        if (min > 0 && cave == null) {
            return ALL_STONE;
        }

        // Полосы плато, задевающие y0…y0+19
        int kFrom = Math.floorDiv(y0 - 12 - PLATEAU_PERIOD / 2, PLATEAU_PERIOD);
        int kTo = Math.floorDiv(y0 + 19 + 9, PLATEAU_PERIOD);
        // Уступы, задевающие секцию
        int lFrom = Math.floorDiv(y0, LEDGE_PERIOD) - 1, lTo = Math.floorDiv(y0 + 19, LEDGE_PERIOD);
        w.reserve(Math.max(kTo - kFrom + 1, lTo - lFrom + 1));
        int bandCount = 0;
        int[] bandK = w.bandK;
        for (int k = kFrom; k <= kTo; k++) {
            int b = bandBase(k);
            if (b + 12 >= y0 && b - 9 <= y0 + 19) {
                bandK[bandCount++] = k;
            }
        }
        int ledgeCount = 0;
        int[] ledgeK = w.ledgeK, ledgeYs = w.ledgeYs;
        for (int k = lFrom; k <= lTo; k++) {
            int ly = ledgeY(k);
            if (ly + 1 >= y0 && ly <= y0 + 19) {
                ledgeYs[ledgeCount] = ly;
                ledgeK[ledgeCount++] = k;
            }
        }
        // Камень вне корней даёт только плато и уступы: без них запас не нужен
        double margin = Math.max(bandCount > 0 ? PLATEAU_MARGIN : 0, ledgeCount > 0 ? LEDGE_MARGIN : 0);
        if (max <= -margin) {
            return ALL_AIR;
        }
        // Верх, толщина и наличие плато, ширина уступов — на сетке 5×5
        double[] bandTop = w.bandTop, bandThk = w.bandThk, bandPres = w.bandPres;
        for (int n = 0; n < bandCount; n++) {
            int k = bandK[n];
            for (int i = 0; i < 5; i++) {
                for (int kz = 0; kz < 5; kz++) {
                    double px = (x0 + 4 * i) * PLATEAU_SCALE, pz = (z0 + 4 * kz) * PLATEAU_SCALE;
                    int at = n * 25 + i * 5 + kz;
                    bandTop[at] = value2(sTop, px * 1.5, pz * 1.5, k);
                    bandThk[at] = value2(sThk, px * 2, pz * 2, k);
                    bandPres[at] = value2(sPres, px, pz, k);
                }
            }
        }
        double[] ledgeW = w.ledgeW;
        for (int n = 0; n < ledgeCount; n++) {
            for (int i = 0; i < 5; i++) {
                for (int kz = 0; kz < 5; kz++) {
                    ledgeW[n * 25 + i * 5 + kz] = value2(sLedgeW, (x0 + 4 * i) / 28.0, (z0 + 4 * kz) / 28.0, ledgeK[n]);
                }
            }
        }

        boolean[] solid = w.solid, carved = w.carved;
        double[] dens = w.dens;
        double[] col = w.col, ca = w.ca, cb = w.cb, ch = w.ch;
        int[] top = w.top, bottom = w.bottom, bases = w.bases;
        for (int n = 0; n < bandCount; n++) {
            bases[n] = bandBase(bandK[n]);
        }
        boolean[] pres = w.pres;
        double[] lw = w.lw;
        // Строки узлов вдоль z при текущем x: интерполяция по x — раз на строку, а не на каждый столбик
        double[] rowN = w.rowN, rowC = w.rowC, rowB = w.rowB, rowL = w.rowL;
        // Зоны клеток 4×4 секции: считаются при первой поверхности
        byte[] cellZone = null;
        int[] cellJitter = null;
        for (int lx = 0; lx < 16; lx++) {
            int i = lx >> 2;
            double fx = (lx & 3) * 0.25;
            for (int k = 0; k < 5; k++) {
                int a0 = (i * 5 + k) * 4, a1 = ((i + 1) * 5 + k) * 4;
                for (int j = 0; j < 4; j++) {
                    rowN[j * 5 + k] = node[a0 + j] + (node[a1 + j] - node[a0 + j]) * fx;
                }
                if (cave != null) {
                    for (int q = 0; q < 3; q++) {
                        for (int j = 0; j < 3; j++) {
                            int o = q * 100 + j;
                            rowC[(q * 3 + j) * 5 + k] = cave[o + a0] + (cave[o + a1] - cave[o + a0]) * fx;
                        }
                    }
                }
                int b0 = i * 5 + k, b1 = (i + 1) * 5 + k;
                for (int n = 0; n < bandCount; n++) {
                    int o = n * 25;
                    rowB[(n * 3) * 5 + k] = bandPres[o + b0] + (bandPres[o + b1] - bandPres[o + b0]) * fx;
                    rowB[(n * 3 + 1) * 5 + k] = bandTop[o + b0] + (bandTop[o + b1] - bandTop[o + b0]) * fx;
                    rowB[(n * 3 + 2) * 5 + k] = bandThk[o + b0] + (bandThk[o + b1] - bandThk[o + b0]) * fx;
                }
                for (int n = 0; n < ledgeCount; n++) {
                    int o = n * 25;
                    rowL[n * 5 + k] = ledgeW[o + b0] + (ledgeW[o + b1] - ledgeW[o + b0]) * fx;
                }
            }
            for (int lz = 0; lz < 16; lz++) {
                int k = lz >> 2;
                double fz = (lz & 3) * 0.25;
                for (int j = 0; j < 4; j++) {
                    col[j] = zlerp(rowN, j * 5 + k, fz);
                }
                double cMin = Math.min(Math.min(col[0], col[1]), Math.min(col[2], col[3]));
                double cMax = Math.max(Math.max(col[0], col[1]), Math.max(col[2], col[3]));
                if (cMax <= -margin) {
                    // Столбик целиком воздух
                    for (int ly = 0; ly < 16; ly++) codes[ly << 8 | lz << 4 | lx] = AIR;
                    continue;
                }
                boolean deep = cMin > 0;
                if (!deep) {
                    for (int n = 0; n < bandCount; n++) {
                        pres[n] = zlerp(rowB, (n * 3) * 5 + k, fz) > PLATEAU_PRESENCE;
                        // Верх ступенями по 3 блока: уступы и обрывы
                        int t = bases[n] + 3 * (int) (zlerp(rowB, (n * 3 + 1) * 5 + k, fz) * 5);
                        top[n] = t;
                        bottom[n] = t - 4 - (int) (zlerp(rowB, (n * 3 + 2) * 5 + k, fz) * 6);
                    }
                    for (int n = 0; n < ledgeCount; n++) {
                        lw[n] = LEDGE_MARGIN * zlerp(rowL, n * 5 + k, fz);
                    }
                }
                for (int ly = 0; ly < 20; ly++) {
                    int j = ly >> 3;
                    double d = col[j] + (col[j + 1] - col[j]) * ((ly & 7) * 0.125);
                    dens[ly] = d;
                    boolean s = d > 0;
                    if (!s && !deep) {
                        int y = y0 + ly;
                        for (int n = 0; n < bandCount && !s; n++) {
                            s = pres[n] && y <= top[n] && y >= bottom[n] && d > -PLATEAU_MARGIN;
                        }
                        for (int n = 0; n < ledgeCount && !s; n++) {
                            int ledge = ledgeYs[n];
                            s = (y == ledge || y == ledge + 1) && d > -lw[n];
                        }
                    }
                    solid[ly] = s;
                }
                // Пещеры режут только толщу корней (плотность > 0), плато и уступы целы
                boolean anyCarved = false;
                if (cave != null && cMax > 0) {
                    for (int j = 0; j < 3; j++) {
                        ca[j] = zlerp(rowC, j * 5 + k, fz);
                        cb[j] = zlerp(rowC, (3 + j) * 5 + k, fz);
                        ch[j] = zlerp(rowC, (6 + j) * 5 + k, fz);
                    }
                    for (int ly = 0; ly < 16; ly++) {
                        boolean c = false;
                        double d = dens[ly];
                        if (d > 0) {
                            int j = ly >> 3;
                            double f = (ly & 7) * 0.125;
                            double a = ca[j] + (ca[j + 1] - ca[j]) * f, b = cb[j] + (cb[j + 1] - cb[j]) * f;
                            c = a < CAVE_W && a > -CAVE_W && b < CAVE_W && b > -CAVE_W;
                            if (!c && d > HALL_SHELL) {
                                c = ch[j] + (ch[j + 1] - ch[j]) * f > HALL_LEVEL;
                            }
                        }
                        carved[ly] = c;
                        anyCarved |= c;
                    }
                }
                if (deep) {
                    for (int ly = 0; ly < 16; ly++) {
                        codes[ly << 8 | lz << 4 | lx] = anyCarved && carved[ly] ? AIR : STONE;
                    }
                    continue;
                }
                // Материал: глубина под ближайшим воздухом сверху (y + 1…y + 4), по зоне поверхности
                int run = 4;
                byte zone = RootsZones.PLAINS;
                for (int ly = 19; ly >= 0; ly--) {
                    if (!solid[ly]) {
                        run = 0;
                        if (ly < 16) codes[ly << 8 | lz << 4 | lx] = AIR;
                        continue;
                    }
                    if (run == 0) {
                        if (cellZone == null) {
                            // Зоны клеток зависят только от колонки: одна выборка на колонку, не на секцию
                            if (!w.zoneValid || w.zoneCx != cx || w.zoneCz != cz) {
                                for (int n = 0; n < 16; n++) {
                                    int gx = (x0 >> 2) + (n >> 2), gz = (z0 >> 2) + (n & 3);
                                    w.cellZone[n] = zones.column(gx, gz);
                                    w.cellJitter[n] = RootsZones.jitter(gx, gz);
                                }
                                w.zoneCx = cx;
                                w.zoneCz = cz;
                                w.zoneValid = true;
                            }
                            cellZone = w.cellZone;
                            cellJitter = w.cellJitter;
                        }
                        int cell = (lx >> 2) << 2 | lz >> 2;
                        zone = RootsZones.at(cellZone[cell], cellJitter[cell], y0 + ly);
                    }
                    if (ly < 16) {
                        byte m = run >= 4 ? STONE : material(w, zone, run, x0 + lx, y0 + ly, z0 + lz);
                        // Песок и гравий без опоры снизу — песчаник и камень: не осыплются
                        if ((m == SAND || m == GRAVEL) && ly > 0 && (!solid[ly - 1] || anyCarved && carved[ly - 1])) {
                            m = m == SAND ? SANDSTONE : STONE;
                        }
                        codes[ly << 8 | lz << 4 | lx] = anyCarved && carved[ly] ? AIR : m;
                    }
                    if (run < 4) run++;
                }
            }
        }
        return MIXED;
    }

    /** Верх (run 0) и подпочва (run 1…3) зоны; пятна — по шуму мха */
    private byte material(Work w, byte zone, int run, int x, int y, int z) {
        switch (zone) {
            case RootsZones.RIVER:
            case RootsZones.BEACH:
            case RootsZones.MUSHROOM_SHORE:
                return run < 3 ? SAND : SANDSTONE;
            case RootsZones.FROZEN_RIVER:
            case RootsZones.COLD_BEACH:
                return run == 0 ? SNOW : run < 3 ? SAND : SANDSTONE;
            case RootsZones.STONE_BEACH:
                return run == 0 && patch(w, x, y, z) < 0.3 ? GRAVEL : STONE;
            case RootsZones.COLD_TAIGA:
            case RootsZones.ICE_PLAINS:
            case RootsZones.ICE_SPIKES:
                return run == 0 ? SNOW : DIRT;
            case RootsZones.MUSHROOM:
                return run == 0 ? MYCELIUM : DIRT;
            case RootsZones.MEGA_TAIGA:
            case RootsZones.MEGA_SPRUCE: {
                if (run > 0) return DIRT;
                double p = patch(w, x, y, z);
                return p > 0.64 ? COARSE : p < 0.3 ? GRASS : PODZOL;
            }
            case RootsZones.HILLS:
            case RootsZones.HILLS_PLUS: {
                if (run > 0) return run < 2 ? DIRT : STONE;
                double p = patch(w, x, y, z);
                return p > 0.62 ? STONE : p < 0.22 ? GRAVEL : GRASS;
            }
            case RootsZones.SAVANNA_PLATEAU:
                return run > 0 ? DIRT : patch(w, x, y, z) > 0.66 ? COARSE : GRASS;
            case RootsZones.JUNGLE:
            case RootsZones.JUNGLE_EDGE:
            case RootsZones.SWAMP:
            case RootsZones.ROOFED:
                return run > 0 ? DIRT : patch(w, x, y, z) > MOSS_LEVEL ? MOSS : GRASS;
            default:
                return run == 0 ? GRASS : DIRT;
        }
    }

    private double patch(Work w, int x, int y, int z) {
        double px = x * MOSS_SCALE, pz = z * MOSS_SCALE;
        int ix = floor(px), iz = floor(pz);
        int ox = ix - w.mossX, oz = iz - w.mossZ, ly = y - w.mossY;
        if (ox < 0 || ox > 1 || oz < 0 || oz > 1 || ly < 0 || ly > 15) {
            return value2(sMoss, px, pz, y);
        }
        // Узлы решётки пятен на слое y секции: считаются один раз на секцию, а не на каждый блок поверхности
        int at = ly * 9 + oz * 3 + ox;
        double a = moss(w, at, ix, y, iz), b = moss(w, at + 1, ix + 1, y, iz);
        double c = moss(w, at + 3, ix, y, iz + 1), d = moss(w, at + 4, ix + 1, y, iz + 1);
        double fx = px - ix, fz = pz - iz;
        fx = fx * fx * (3 - 2 * fx);
        fz = fz * fz * (3 - 2 * fz);
        double lo = a + (b - a) * fx, hi = c + (d - c) * fx;
        return lo + (hi - lo) * fz;
    }

    /** Узел решётки пятен из кэша секции */
    private double moss(Work w, int slot, int ix, int y, int iz) {
        if (w.mossStamp[slot] != w.stamp) {
            w.moss[slot] = lattice(sMoss, ix, y, iz);
            w.mossStamp[slot] = w.stamp;
        }
        return w.moss[slot];
    }

    /** Узлы пещер: ходы A, B и залы подряд по 100; null — в секции пещер заведомо нет */
    private double[] caveNodes(Work w, int x0, int y0, int z0, double tubeMax) {
        double[] v = w.cave;
        double minA = Double.POSITIVE_INFINITY, maxA = Double.NEGATIVE_INFINITY;
        double minB = Double.POSITIVE_INFINITY, maxB = Double.NEGATIVE_INFINITY;
        double maxH = Double.NEGATIVE_INFINITY;
        // Пещерам нужны только y0…y0+16: три слоя узлов
        for (int i = 0; i < 5; i++) {
            for (int k = 0; k < 5; k++) {
                for (int j = 0; j < 3; j++) {
                    int x = x0 + 4 * i, y = y0 + 8 * j, z = z0 + 4 * k;
                    int at = (i * 5 + k) * 4 + j;
                    double a = perlin(w.caveA, sCaveA, x * CAVE_SCALE, y * CAVE_SCALE_Y, z * CAVE_SCALE);
                    double h = perlin(w.hall, sHall, x * HALL_SCALE, y * HALL_SCALE, z * HALL_SCALE);
                    v[at] = a;
                    v[200 + at] = h;
                    if (a < minA) minA = a;
                    if (a > maxA) maxA = a;
                    if (h > maxH) maxH = h;
                }
            }
        }
        boolean worms = minA < CAVE_W && maxA > -CAVE_W;
        for (int i = 0; i < 5; i++) {
            for (int k = 0; k < 5; k++) {
                for (int j = 0; j < 3; j++) {
                    int at = (i * 5 + k) * 4 + j;
                    // Лист A секцию не задевает: B не нужен, ходов нет
                    double b = worms
                        ? perlin(
                            w.caveB,
                            sCaveB,
                            (x0 + 4 * i) * CAVE_SCALE,
                            (y0 + 8 * j) * CAVE_SCALE_Y,
                            (z0 + 4 * k) * CAVE_SCALE)
                        : 1.0;
                    v[100 + at] = b;
                    if (b < minB) minB = b;
                    if (b > maxB) maxB = b;
                }
            }
        }
        worms &= minB < CAVE_W && maxB > -CAVE_W;
        boolean halls = maxH > HALL_LEVEL && tubeMax > HALL_SHELL;
        return worms || halls ? v : null;
    }

    /** Интерполяция по z между соседними узлами строки (после интерполяции строки по x) */
    private static double zlerp(double[] row, int r, double fz) {
        return row[r] + (row[r + 1] - row[r]) * fz;
    }
}
