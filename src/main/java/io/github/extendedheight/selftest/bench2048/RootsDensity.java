package io.github.extendedheight.selftest.bench2048;

/** Чистая плотность мира «корни»: коды блоков секции по (сид, cx, sy, cz), без классов Minecraft */
final class RootsDensity {

    static final byte AIR = 0, STONE = 1, DIRT = 2, GRASS = 3, MOSS = 4;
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

    private final long sTube1, sTube2, sThick, sRough, sBand, sTop, sThk, sPres, sLedge, sLedgeW, sMoss;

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
    }

    private static long sub(long seed, int i) {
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
        int ix = (int) Math.floor(x), iy = (int) Math.floor(y), iz = (int) Math.floor(z);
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

    /** Шум значений 2D в [0, 1), слой layer — независимый срез */
    static double value2(long seed, double x, double z, int layer) {
        int ix = (int) Math.floor(x), iz = (int) Math.floor(z);
        double fx = x - ix, fz = z - iz;
        fx = fx * fx * (3 - 2 * fx);
        fz = fz * fz * (3 - 2 * fz);
        double a = lattice(seed, ix, layer, iz), b = lattice(seed, ix + 1, layer, iz);
        double c = lattice(seed, ix, layer, iz + 1), d = lattice(seed, ix + 1, layer, iz + 1);
        double lo = a + (b - a) * fx, hi = c + (d - c) * fx;
        return lo + (hi - lo) * fz;
    }

    /** Плотность корней в точке: > 0 — камень */
    double tube(int x, int y, int z) {
        double n1 = perlin(sTube1, x * TUBE_SCALE, y * TUBE_SCALE, z * TUBE_SCALE);
        double n2 = perlin(sTube2, x * TUBE_SCALE, y * TUBE_SCALE, z * TUBE_SCALE);
        double t = T_BASE + T_AMP * perlin(sThick, x * THICK_SCALE, y * THICK_SCALE, z * THICK_SCALE);
        double rough = ROUGH_AMP * perlin(sRough, x * ROUGH_SCALE, y * ROUGH_SCALE, z * ROUGH_SCALE);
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
        double[] node = new double[100];
        double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < 5; i++) {
            for (int k = 0; k < 5; k++) {
                for (int j = 0; j < 4; j++) {
                    double d = tube(x0 + 4 * i, y0 + 8 * j, z0 + 4 * k);
                    node[(i * 5 + k) * 4 + j] = d;
                    if (d < min) min = d;
                    if (d > max) max = d;
                }
            }
        }
        // Трилинейная интерполяция — выпуклая комбинация узлов: границы по узлам точны
        if (min > 0) {
            return ALL_STONE;
        }

        // Полосы плато, задевающие y0…y0+19
        int kFrom = Math.floorDiv(y0 - 12 - PLATEAU_PERIOD / 2, PLATEAU_PERIOD);
        int kTo = Math.floorDiv(y0 + 19 + 9, PLATEAU_PERIOD);
        int bandCount = 0;
        int[] bandK = new int[kTo - kFrom + 1];
        for (int k = kFrom; k <= kTo; k++) {
            int b = bandBase(k);
            if (b + 12 >= y0 && b - 9 <= y0 + 19) {
                bandK[bandCount++] = k;
            }
        }
        // Уступы, задевающие секцию
        int lFrom = Math.floorDiv(y0, LEDGE_PERIOD) - 1, lTo = Math.floorDiv(y0 + 19, LEDGE_PERIOD);
        int ledgeCount = 0;
        int[] ledgeK = new int[lTo - lFrom + 1], ledgeYs = new int[ledgeK.length];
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
        double[] bandTop = new double[bandCount * 25], bandThk = new double[bandCount * 25];
        double[] bandPres = new double[bandCount * 25];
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
        double[] ledgeW = new double[ledgeCount * 25];
        for (int n = 0; n < ledgeCount; n++) {
            for (int i = 0; i < 5; i++) {
                for (int kz = 0; kz < 5; kz++) {
                    ledgeW[n * 25 + i * 5 + kz] = value2(sLedgeW, (x0 + 4 * i) / 28.0, (z0 + 4 * kz) / 28.0, ledgeK[n]);
                }
            }
        }

        boolean[] solid = new boolean[20];
        double[] col = new double[4];
        int[] top = new int[bandCount], bottom = new int[bandCount], bases = new int[bandCount];
        for (int n = 0; n < bandCount; n++) {
            bases[n] = bandBase(bandK[n]);
        }
        boolean[] pres = new boolean[bandCount];
        double[] lw = new double[ledgeCount];
        for (int lx = 0; lx < 16; lx++) {
            int i = lx >> 2;
            double fx = (lx & 3) * 0.25;
            for (int lz = 0; lz < 16; lz++) {
                int k = lz >> 2;
                double fz = (lz & 3) * 0.25;
                int c00 = i * 5 + k, c10 = (i + 1) * 5 + k, c01 = i * 5 + k + 1, c11 = (i + 1) * 5 + k + 1;
                for (int j = 0; j < 4; j++) {
                    double a = node[c00 * 4 + j], b = node[c10 * 4 + j];
                    double c = node[c01 * 4 + j], d = node[c11 * 4 + j];
                    double lo = a + (b - a) * fx, hi = c + (d - c) * fx;
                    col[j] = lo + (hi - lo) * fz;
                }
                double cMin = Math.min(Math.min(col[0], col[1]), Math.min(col[2], col[3]));
                double cMax = Math.max(Math.max(col[0], col[1]), Math.max(col[2], col[3]));
                if (cMin > 0 || cMax <= -margin) {
                    // Столбик целиком камень (воздух выше y + 4 не виден) или целиком воздух
                    byte m = cMin > 0 ? STONE : AIR;
                    for (int ly = 0; ly < 16; ly++) codes[ly << 8 | lz << 4 | lx] = m;
                    continue;
                }
                for (int n = 0; n < bandCount; n++) {
                    int o = n * 25;
                    pres[n] = bilerp(bandPres, o, c00, c10, c01, c11, fx, fz) > PLATEAU_PRESENCE;
                    // Верх ступенями по 3 блока: уступы и обрывы
                    int t = bases[n] + 3 * (int) (bilerp(bandTop, o, c00, c10, c01, c11, fx, fz) * 5);
                    top[n] = t;
                    bottom[n] = t - 4 - (int) (bilerp(bandThk, o, c00, c10, c01, c11, fx, fz) * 6);
                }
                for (int n = 0; n < ledgeCount; n++) {
                    lw[n] = LEDGE_MARGIN * bilerp(ledgeW, n * 25, c00, c10, c01, c11, fx, fz);
                }
                for (int ly = 0; ly < 20; ly++) {
                    int j = ly >> 3;
                    double d = col[j] + (col[j + 1] - col[j]) * ((ly & 7) * 0.125);
                    boolean s = d > 0;
                    if (!s) {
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
                // Материал: глубина под ближайшим воздухом сверху (y + 1…y + 4)
                int run = 4;
                for (int ly = 19; ly >= 0; ly--) {
                    if (!solid[ly]) {
                        run = 0;
                        if (ly < 16) codes[ly << 8 | lz << 4 | lx] = AIR;
                        continue;
                    }
                    if (ly < 16) {
                        byte m;
                        if (run == 0) {
                            m = value2(sMoss, (x0 + lx) * MOSS_SCALE, (z0 + lz) * MOSS_SCALE, ly + y0) > MOSS_LEVEL
                                ? MOSS
                                : GRASS;
                        } else {
                            m = run < 4 ? DIRT : STONE;
                        }
                        codes[ly << 8 | lz << 4 | lx] = m;
                    }
                    if (run < 4) run++;
                }
            }
        }
        return MIXED;
    }

    private static double bilerp(double[] v, int o, int c00, int c10, int c01, int c11, double fx, double fz) {
        double lo = v[o + c00] + (v[o + c10] - v[o + c00]) * fx;
        double hi = v[o + c01] + (v[o + c11] - v[o + c01]) * fx;
        return lo + (hi - lo) * fz;
    }
}
