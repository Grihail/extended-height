package io.github.extendedheight.selftest.bench2048;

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
        double[] cave = max > 0 ? caveNodes(x0, y0, z0, max) : null;
        if (min > 0 && cave == null) {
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

        boolean[] solid = new boolean[20], carved = new boolean[16];
        double[] dens = new double[20];
        double[] col = new double[4], ca = new double[4], cb = new double[4], ch = new double[4];
        int[] top = new int[bandCount], bottom = new int[bandCount], bases = new int[bandCount];
        for (int n = 0; n < bandCount; n++) {
            bases[n] = bandBase(bandK[n]);
        }
        boolean[] pres = new boolean[bandCount];
        double[] lw = new double[ledgeCount];
        // Зоны клеток 4×4 секции: считаются при первой поверхности
        byte[] cellZone = null;
        int[] cellJitter = null;
        for (int lx = 0; lx < 16; lx++) {
            int i = lx >> 2;
            double fx = (lx & 3) * 0.25;
            for (int lz = 0; lz < 16; lz++) {
                int k = lz >> 2;
                double fz = (lz & 3) * 0.25;
                int c00 = i * 5 + k, c10 = (i + 1) * 5 + k, c01 = i * 5 + k + 1, c11 = (i + 1) * 5 + k + 1;
                for (int j = 0; j < 4; j++) {
                    col[j] = bilerp(node, j, c00 * 4, c10 * 4, c01 * 4, c11 * 4, fx, fz);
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
                        ca[j] = bilerp(cave, j, c00 * 4, c10 * 4, c01 * 4, c11 * 4, fx, fz);
                        cb[j] = bilerp(cave, 100 + j, c00 * 4, c10 * 4, c01 * 4, c11 * 4, fx, fz);
                        ch[j] = bilerp(cave, 200 + j, c00 * 4, c10 * 4, c01 * 4, c11 * 4, fx, fz);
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
                            cellZone = new byte[16];
                            cellJitter = new int[16];
                            for (int n = 0; n < 16; n++) {
                                int gx = (x0 >> 2) + (n >> 2), gz = (z0 >> 2) + (n & 3);
                                cellZone[n] = zones.column(gx, gz);
                                cellJitter[n] = RootsZones.jitter(gx, gz);
                            }
                        }
                        int cell = (lx >> 2) << 2 | lz >> 2;
                        zone = RootsZones.at(cellZone[cell], cellJitter[cell], y0 + ly);
                    }
                    if (ly < 16) {
                        byte m = run >= 4 ? STONE : material(zone, run, x0 + lx, y0 + ly, z0 + lz);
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
    private byte material(byte zone, int run, int x, int y, int z) {
        switch (zone) {
            case RootsZones.RIVER:
            case RootsZones.BEACH:
            case RootsZones.MUSHROOM_SHORE:
                return run < 3 ? SAND : SANDSTONE;
            case RootsZones.FROZEN_RIVER:
            case RootsZones.COLD_BEACH:
                return run == 0 ? SNOW : run < 3 ? SAND : SANDSTONE;
            case RootsZones.STONE_BEACH:
                return run == 0 && patch(x, y, z) < 0.3 ? GRAVEL : STONE;
            case RootsZones.COLD_TAIGA:
            case RootsZones.ICE_PLAINS:
            case RootsZones.ICE_SPIKES:
                return run == 0 ? SNOW : DIRT;
            case RootsZones.MUSHROOM:
                return run == 0 ? MYCELIUM : DIRT;
            case RootsZones.MEGA_TAIGA:
            case RootsZones.MEGA_SPRUCE: {
                if (run > 0) return DIRT;
                double p = patch(x, y, z);
                return p > 0.64 ? COARSE : p < 0.3 ? GRASS : PODZOL;
            }
            case RootsZones.HILLS:
            case RootsZones.HILLS_PLUS: {
                if (run > 0) return run < 2 ? DIRT : STONE;
                double p = patch(x, y, z);
                return p > 0.62 ? STONE : p < 0.22 ? GRAVEL : GRASS;
            }
            case RootsZones.SAVANNA_PLATEAU:
                return run > 0 ? DIRT : patch(x, y, z) > 0.66 ? COARSE : GRASS;
            case RootsZones.JUNGLE:
            case RootsZones.JUNGLE_EDGE:
            case RootsZones.SWAMP:
            case RootsZones.ROOFED:
                return run > 0 ? DIRT : patch(x, y, z) > MOSS_LEVEL ? MOSS : GRASS;
            default:
                return run == 0 ? GRASS : DIRT;
        }
    }

    private double patch(int x, int y, int z) {
        return value2(sMoss, x * MOSS_SCALE, z * MOSS_SCALE, y);
    }

    /** Узлы пещер: ходы A, B и залы подряд по 100; null — в секции пещер заведомо нет */
    private double[] caveNodes(int x0, int y0, int z0, double tubeMax) {
        double[] v = new double[300];
        double minA = Double.POSITIVE_INFINITY, maxA = Double.NEGATIVE_INFINITY;
        double minB = Double.POSITIVE_INFINITY, maxB = Double.NEGATIVE_INFINITY;
        double maxH = Double.NEGATIVE_INFINITY;
        // Пещерам нужны только y0…y0+16: три слоя узлов
        for (int i = 0; i < 5; i++) {
            for (int k = 0; k < 5; k++) {
                for (int j = 0; j < 3; j++) {
                    int x = x0 + 4 * i, y = y0 + 8 * j, z = z0 + 4 * k;
                    int at = (i * 5 + k) * 4 + j;
                    double a = perlin(sCaveA, x * CAVE_SCALE, y * CAVE_SCALE_Y, z * CAVE_SCALE);
                    double h = perlin(sHall, x * HALL_SCALE, y * HALL_SCALE, z * HALL_SCALE);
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

    private static double bilerp(double[] v, int o, int c00, int c10, int c01, int c11, double fx, double fz) {
        double lo = v[o + c00] + (v[o + c10] - v[o + c00]) * fx;
        double hi = v[o + c01] + (v[o + c11] - v[o + c01]) * fx;
        return lo + (hi - lo) * fz;
    }
}
