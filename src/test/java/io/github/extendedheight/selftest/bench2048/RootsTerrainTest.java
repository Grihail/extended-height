package io.github.extendedheight.selftest.bench2048;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Locale;

import org.junit.jupiter.api.Test;

/** Рельеф «корни»: детерминированность, доля камня, поверхность через границу секций — без запуска игры */
class RootsTerrainTest {

    private static final int MIN_SECTION = -64, MAX_SECTION = 63;
    private static final long SEED = 20261116L;

    /** Коды секции с раскрытием ALL_AIR и ALL_STONE */
    private static byte[] codes(RootsDensity d, int cx, int sy, int cz) {
        byte[] c = new byte[4096];
        int kind = d.sample(cx, sy, cz, c);
        if (kind == RootsDensity.ALL_AIR) {
            Arrays.fill(c, RootsDensity.AIR);
        } else if (kind == RootsDensity.ALL_STONE) {
            Arrays.fill(c, RootsDensity.STONE);
        }
        return c;
    }

    @Test
    void deterministicPerSeed() {
        RootsDensity a = new RootsDensity(SEED), b = new RootsDensity(SEED), other = new RootsDensity(SEED + 1);
        boolean differs = false;
        for (int cx = -2; cx < 2; cx++) {
            for (int cz = -2; cz < 2; cz++) {
                for (int sy = MIN_SECTION; sy <= MAX_SECTION; sy += 3) {
                    byte[] x = codes(a, cx, sy, cz);
                    assertArrayEquals(x, codes(b, cx, sy, cz), "section " + cx + " " + sy + " " + cz);
                    // Повторный вызов того же объекта: состояния между вызовами нет
                    assertArrayEquals(x, codes(a, cx, sy, cz));
                    differs |= !Arrays.equals(x, codes(other, cx, sy, cz));
                }
            }
        }
        assertTrue(differs, "another seed gives another world");
    }

    @Test
    void solidFractionAndSurface() {
        RootsDensity d = new RootsDensity(SEED);
        long solid = 0, total = 0, solidMid = 0, totalMid = 0, tops = 0;
        int[] kinds = new int[3];
        long t0 = System.nanoTime();
        // 64×64 блока × −1024…1023
        for (int cx = 0; cx < 4; cx++) {
            for (int cz = 0; cz < 4; cz++) {
                byte[] below = null;
                for (int sy = MIN_SECTION; sy <= MAX_SECTION; sy++) {
                    byte[] c = new byte[4096];
                    kinds[d.sample(cx, sy, cz, c)]++;
                    c = codes(d, cx, sy, cz);
                    for (int i = 0; i < 4096; i++) {
                        boolean s = c[i] != RootsDensity.AIR;
                        int y = i >> 8;
                        if (s) solid++;
                        total++;
                        if (sy >= -32 && sy < 32) {
                            if (s) solidMid++;
                            totalMid++;
                        }
                        boolean top = c[i] == RootsDensity.GRASS || c[i] == RootsDensity.MOSS;
                        if (top) tops++;
                        // Внутри секции: верх — ровно там, где сверху воздух
                        if (s && y < 15) {
                            assertEquals(top, c[i + 256] == RootsDensity.AIR, "surface inside section " + sy);
                        }
                    }
                    if (below != null) {
                        // Через границу: верх нижней секции на y 15 — ровно под воздухом y 0 этой
                        for (int xz = 0; xz < 256; xz++) {
                            byte b = below[15 << 8 | xz];
                            if (b == RootsDensity.AIR) continue;
                            boolean top = b == RootsDensity.GRASS || b == RootsDensity.MOSS;
                            assertEquals(
                                top,
                                c[xz] == RootsDensity.AIR,
                                "surface across sections " + (sy - 1) + "/" + sy);
                        }
                    }
                    below = c;
                }
            }
        }
        double ms = (System.nanoTime() - t0) / 1e6;
        double fraction = (double) solid / total, mid = (double) solidMid / totalMid;
        System.out.println(
            String.format(
                Locale.ROOT,
                "roots: solid %.1f%% over 64x64x(-1024..1023), %.1f%% over -512..511, surface %.2f%%, "
                    + "sections air/stone/mixed %d/%d/%d, %.1f ms (2x sample)",
                100 * fraction,
                100 * mid,
                100.0 * tops / total,
                kinds[0],
                kinds[1],
                kinds[2],
                ms));
        assertTrue(fraction > 0.25 && fraction < 0.50, "solid fraction " + fraction);
        assertFalse(tops == 0, "there are grass tops");
    }

    /** Доля камня на редкой выборке 8×8 колонок через 48 блоков: 64×64 меньше длины волны корней */
    @Test
    void wideSolidFraction() {
        RootsDensity d = new RootsDensity(SEED);
        byte[] c = new byte[4096];
        long solid = 0, total = 0;
        for (int i = 0; i < 8; i++) {
            for (int k = 0; k < 8; k++) {
                for (int sy = MIN_SECTION; sy <= MAX_SECTION; sy++) {
                    int kind = d.sample(i * 3, sy, k * 3, c);
                    if (kind == RootsDensity.ALL_STONE) {
                        solid += 4096;
                    } else if (kind == RootsDensity.MIXED) {
                        for (byte b : c) if (b != RootsDensity.AIR) solid++;
                    }
                    total += 4096;
                }
            }
        }
        double fraction = (double) solid / total;
        System.out.println(
            String.format(Locale.ROOT, "roots: solid %.1f%% over 8x8 sparse columns, -1024..1023", 100 * fraction));
        assertTrue(fraction > 0.30 && fraction < 0.45, "solid fraction " + fraction);
    }
}
