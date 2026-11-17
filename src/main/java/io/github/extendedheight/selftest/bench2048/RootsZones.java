package io.github.extendedheight.selftest.bench2048;

/** Зоны-биомы «корней» (без пустынь и мес): столбец — по шумам сида, по высоте — полосы без сида */
final class RootsZones {

    static final byte PLAINS = 0, SUNFLOWER = 1, FOREST = 2, FLOWER_FOREST = 3, BIRCH = 4, TALL_BIRCH = 5, ROOFED = 6,
        TAIGA = 7, COLD_TAIGA = 8, MEGA_TAIGA = 9, MEGA_SPRUCE = 10, HILLS = 11, HILLS_PLUS = 12, ICE_PLAINS = 13,
        ICE_SPIKES = 14, SWAMP = 15, JUNGLE = 16, JUNGLE_EDGE = 17, SAVANNA = 18, SAVANNA_PLATEAU = 19, MUSHROOM = 20,
        RIVER = 21, FROZEN_RIVER = 22, BEACH = 23, COLD_BEACH = 24, STONE_BEACH = 25, MUSHROOM_SHORE = 26;
    static final int COUNT = 27;

    /** Ванильный id биома каждой зоны (мутации — id + 128) */
    static final int[] BIOME_IDS = { 1, 129, 4, 132, 27, 155, 29, 5, 30, 32, 160, 3, 34, 12, 140, 6, 21, 23, 35, 36, 14,
        7, 11, 16, 26, 25, 15 };

    // Полосы климата: выше — холоднее, ниже — теплее
    static final int COLD_Y = 448, WARM_Y = -448;
    private static final int JITTER = 40;
    // Постоянный сид дрожания полос: клиенту нужен без сида мира
    private static final long JITTER_SEED = 0x5EEDB00C0FFEEL;
    // Зона на ступень холоднее и на ступень теплее (по коду)
    private static final byte[] COLDER = { ICE_PLAINS, ICE_PLAINS, TAIGA, TAIGA, TAIGA, MEGA_TAIGA, MEGA_TAIGA,
        COLD_TAIGA, COLD_TAIGA, COLD_TAIGA, COLD_TAIGA, HILLS_PLUS, ICE_SPIKES, ICE_PLAINS, ICE_SPIKES, MEGA_TAIGA,
        FOREST, BIRCH, PLAINS, HILLS, MUSHROOM, FROZEN_RIVER, FROZEN_RIVER, COLD_BEACH, COLD_BEACH, STONE_BEACH,
        MUSHROOM_SHORE };
    private static final byte[] WARMER = { SAVANNA, SAVANNA, JUNGLE_EDGE, JUNGLE_EDGE, JUNGLE, JUNGLE, JUNGLE, FOREST,
        TAIGA, ROOFED, ROOFED, SAVANNA_PLATEAU, HILLS, PLAINS, HILLS_PLUS, JUNGLE, JUNGLE, JUNGLE, SAVANNA_PLATEAU,
        SAVANNA_PLATEAU, MUSHROOM, RIVER, RIVER, BEACH, BEACH, STONE_BEACH, MUSHROOM_SHORE };

    // Масштабы шумов в клетках (клетка — 4 блока)
    private static final double SCALE = 1.0 / 64, VARIANT_SCALE = 1.0 / 20, MUSH_SCALE = 1.0 / 40,
        RIVER_SCALE = 1.0 / 36;
    private static final double MUSH_LEVEL = 0.93, SHORE_LEVEL = 0.9;
    private static final double RIVER_W = 0.03, BEACH_W = 0.055;

    private final long sTemp, sHum, sVar, sMush, sRiver;

    RootsZones(long seed) {
        sTemp = RootsDensity.sub(seed, 20);
        sHum = RootsDensity.sub(seed, 21);
        sVar = RootsDensity.sub(seed, 22);
        sMush = RootsDensity.sub(seed, 23);
        sRiver = RootsDensity.sub(seed, 24);
    }

    /** Зона столбца клетки (x >> 2, z >> 2): климат, вариант, острова, реки и берега */
    byte column(int cellX, int cellZ) {
        double px = cellX * SCALE, pz = cellZ * SCALE;
        double t = 0.7 * RootsDensity.value2(sTemp, px, pz, 0) + 0.3 * RootsDensity.value2(sTemp, px * 3, pz * 3, 1);
        double h = 0.7 * RootsDensity.value2(sHum, px, pz, 0) + 0.3 * RootsDensity.value2(sHum, px * 3, pz * 3, 1);
        double w = RootsDensity.value2(sVar, cellX * VARIANT_SCALE, cellZ * VARIANT_SCALE, 0);
        double m = RootsDensity.value2(sMush, cellX * MUSH_SCALE, cellZ * MUSH_SCALE, 0);
        if (m > MUSH_LEVEL) {
            return MUSHROOM;
        }
        if (m > SHORE_LEVEL) {
            return MUSHROOM_SHORE;
        }
        byte base = climate(t, h, w);
        // Реки: узкая полоса около нуля шума, по краям — берег
        double r = Math.abs(RootsDensity.perlin(sRiver, cellX * RIVER_SCALE, 0.37, cellZ * RIVER_SCALE));
        if (r < RIVER_W) {
            return cold(base) ? FROZEN_RIVER : RIVER;
        }
        if (r < BEACH_W && base != SWAMP) {
            return cold(base) ? COLD_BEACH : base == HILLS || base == HILLS_PLUS ? STONE_BEACH : BEACH;
        }
        return base;
    }

    private static byte climate(double t, double h, double w) {
        // Пороги — по квантилям шумов: доли зон близки к задуманным
        if (t < 0.37) {
            return h < 0.47 ? w > 0.7 ? ICE_SPIKES : ICE_PLAINS : COLD_TAIGA;
        }
        if (t < 0.47) {
            if (h < 0.42) {
                return w > 0.6 ? HILLS_PLUS : HILLS;
            }
            if (h < 0.56) {
                return TAIGA;
            }
            return w > 0.6 ? MEGA_SPRUCE : MEGA_TAIGA;
        }
        if (t < 0.61) {
            if (h < 0.42) {
                return w > 0.66 ? SUNFLOWER : PLAINS;
            }
            if (h < 0.51) {
                return w > 0.66 ? FLOWER_FOREST : FOREST;
            }
            if (h < 0.6) {
                return w > 0.66 ? TALL_BIRCH : BIRCH;
            }
            return ROOFED;
        }
        if (h < 0.47) {
            return w > 0.6 ? SAVANNA_PLATEAU : SAVANNA;
        }
        if (h < 0.56) {
            return SWAMP;
        }
        return h < 0.62 ? JUNGLE_EDGE : JUNGLE;
    }

    /** Холодная зона: снег вместо травы, вода замерзает */
    static boolean cold(byte zone) {
        return zone == COLD_TAIGA || zone == ICE_PLAINS
            || zone == ICE_SPIKES
            || zone == FROZEN_RIVER
            || zone == COLD_BEACH;
    }

    /** Сдвиг границ полос для клетки, −JITTER…JITTER; от сида мира не зависит */
    static int jitter(int cellX, int cellZ) {
        return (int) ((RootsDensity.value2(JITTER_SEED, cellX / 6.0, cellZ / 6.0, 0) - 0.5) * 2 * JITTER);
    }

    /** Зона точки: зона столбца, сдвинутая полосой высоты y */
    static byte at(byte column, int jitter, int y) {
        if (y >= COLD_Y + jitter) {
            return COLDER[column];
        }
        if (y < WARM_Y + jitter) {
            return WARMER[column];
        }
        return column;
    }

    /** То же по мировым x, z */
    static byte at(byte column, int x, int y, int z) {
        return at(column, jitter(x >> 2, z >> 2), y);
    }
}
