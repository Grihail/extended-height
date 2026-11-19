package io.github.extendedheight.selftest;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.WorldServer;

import io.github.extendedheight.api.gen.CubicWorlds;
import io.github.extendedheight.api.gen.ICubicGenerator;
import io.github.extendedheight.core.EhConfig;
import io.github.extendedheight.core.ICubicWorld;
import io.github.extendedheight.core.cubic.Cube;
import io.github.extendedheight.core.cubic.CubicColumn;
import io.github.extendedheight.core.cubic.CubicWorld;
import io.github.extendedheight.core.cubic.gen.CubePipeline;

/** Фаза cubic-light (C4): свет кубов — детерминизм, эталон, правило, сценарии правок, подсказка неба, цена */
final class CubicLightTests {

    static final int DIM = CubicWorldTests.DIM;
    private static final int[][] DIRS = { { 1, 0, 0 }, { -1, 0, 0 }, { 0, 1, 0 }, { 0, -1, 0 }, { 0, 0, 1 },
        { 0, 0, -1 } };

    private final SelfTest t;
    private final MinecraftServer server;
    private WorldServer w;
    private CubicWorld cw;

    CubicLightTests(SelfTest t, MinecraftServer server) {
        this.t = t;
        this.server = server;
    }

    static void preInit() {
        CubicWorldTests.preInit();
    }

    void run() throws Exception {
        w = server.worldServerForDimension(DIM);
        cw = (CubicWorld) ((ICubicWorld) w).eh$cubic();
        t.check("dim " + DIM + " is cubic", CubicWorlds.isCubic(w) && cw != null, cw);
        if (cw == null) {
            return;
        }
        ICubicGenerator g = (ICubicGenerator) w.theChunkProviderServer.currentChunkProvider;
        long seed = w.getSeed();
        int threads0 = EhConfig.terrainThreads;
        try {
            determinism(g, seed);
            cost(g, seed);
            EhConfig.terrainThreads = threads0;
            surface();
            deep();
            torch();
            shaft();
            lateCube(1200, false);
            teleport(1800, false);
            flight();
            // Без подсказки поверхности — в конце: верх неба всех колонок меняется
            CubePipeline.benchIgnoreHints = true;
            cw.light.rebuildTops();
            lateCube(2400, true);
            teleport(2700, true);
        } finally {
            CubePipeline.benchIgnoreHints = false;
            cw.light.rebuildTops();
            EhConfig.terrainThreads = threads0;
        }
        t.info("cubic-light world: " + cw.stats());
    }

    // ---- 1. детерминизм конвейера ----

    /** Свет коробки у верха «корней» одинаков при 0, 1, 2 потоках, маршрутах и сбросах графа */
    private void determinism(ICubicGenerator g, long seed) {
        List<int[]> box = new ArrayList<>();
        for (int y = 60; y <= 64; y++) {
            for (int z = -3; z <= 3; z++) {
                for (int x = -3; x <= 3; x++) {
                    box.add(new int[] { x, y, z });
                }
            }
        }
        int[] kinds = new int[3];
        long[] ref = lightRun(g, seed, 0, box, "raster", kinds, false);
        t.check(
            "light test box has sky-lit, partly lit and block-lit cubes (" + kinds[0]
                + " sky, "
                + kinds[1]
                + " partial, "
                + kinds[2]
                + " block)",
            kinds[0] > 0 && kinds[1] > 0,
            Arrays.toString(kinds));
        Object[][] runs = { { 1, "raster" }, { 1, "down" }, { 2, "raster" }, { 2, "reverse" }, { 2, "up" },
            { 2, "down" }, { 0, "reverse" } };
        for (Object[] r : runs) {
            int n = (Integer) r[0];
            String route = (String) r[1];
            long[] h = lightRun(g, seed, n, box, route, new int[3], false);
            t.check(
                "pipeline light identical: " + n + " threads, route " + route,
                Arrays.equals(h, ref),
                differ(h, ref) + " of " + ref.length + " differ");
        }
        long[] h = lightRun(g, seed, 2, box, "raster", new int[3], true);
        t.check(
            "pipeline light identical with trims and resets every cube",
            Arrays.equals(h, ref),
            differ(h, ref) + " differ");
    }

    private long[] lightRun(ICubicGenerator g, long seed, int threads, List<int[]> box, String route, int[] kinds,
        boolean squeeze) {
        EhConfig.terrainThreads = threads;
        CubePipeline p = new CubePipeline(seed, g, CubePipeline.segmentFor(g));
        List<int[]> order = new ArrayList<>(box);
        if ("reverse".equals(route)) {
            Collections.reverse(order);
        } else if ("down".equals(route)) {
            order.sort((a, b) -> Integer.compare(b[1], a[1]));
        } else if ("up".equals(route)) {
            order.sort((a, b) -> Integer.compare(a[1], b[1]));
        }
        if (!squeeze) {
            for (int[] c : order) {
                p.request(c[0], c[1], c[2]);
            }
        }
        long[] out = new long[box.size()];
        for (int i = 0; i < box.size(); i++) {
            int[] c = box.get(i);
            if (squeeze) {
                p.setFocus(new double[] { (c[0] << 4) + 8, (c[1] << 4) + 8, (c[2] << 4) + 8, 0, 0, 0 });
                p.request(c[0], c[1], c[2]);
            }
            CubePipeline.Ready r = p.provide(c[0], c[1], c[2]);
            out[i] = CubicGenTests.lightHash(0x811c9dc5L, r);
            if (r.skyLight != null) {
                boolean full = true, any = false;
                for (byte b : r.skyLight) {
                    full &= b == (byte) 0xFF;
                    any |= b != 0;
                }
                kinds[0] += full ? 1 : 0;
                kinds[1] += any && !full ? 1 : 0;
            }
            for (byte b : r.blockLight) {
                if (b != 0) {
                    kinds[2]++;
                    break;
                }
            }
            if (squeeze) {
                p.maintain(2, 1, 64, false, true);
            }
        }
        p.cancel();
        return out;
    }

    private static int differ(long[] a, long[] b) {
        int n = 0;
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) {
                n++;
            }
        }
        return n;
    }

    // ---- 2. цена ----

    /** мс процессора на свет куба в конвейере (одним потоком): поверхность и глубина */
    private void cost(ICubicGenerator g, long seed) {
        EhConfig.terrainThreads = 0;
        // Прогрев
        costRun(g, seed, 9000, 62, false);
        costRun(g, seed, 10000, 62, true);
        costRun(g, seed, 11000, -40, true);
    }

    private void costRun(ICubicGenerator g, long seed, int ox, int oy, boolean report) {
        CubePipeline p = new CubePipeline(seed, g, CubePipeline.segmentFor(g));
        int n = 0;
        for (int y = oy - 3; y <= oy + 3; y++) {
            for (int z = -4; z <= 4; z++) {
                for (int x = ox - 4; x <= ox + 4; x++) {
                    p.provide(x, y, z);
                    n++;
                }
            }
        }
        p.cancel();
        if (!report) {
            return;
        }
        double terrain = p.terrainNanos.get() / 1e6, window = p.windowNanos.get() / 1e6,
            light = p.lightNanos.get() / 1e6, snap = p.snapNanos.get() / 1e6;
        long jobs = p.lightJobs.get();
        String tag = oy > 0 ? "surface" : "deep";
        t.info(
            String.format(
                Locale.ROOT,
                "cubic-light cost %s: %d cubes delivered, %d lit (light %.1f ms, snapshots %.1f ms); terrain %.1f ms, "
                    + "windows %.1f ms",
                tag,
                n,
                jobs,
                light,
                snap,
                terrain,
                window));
        t.benchLine(
            String.format(
                Locale.ROOT,
                "cubic-light cost_%s light_ms_per_cube %.4f snapshot_ms_per_cube %.4f light_jobs_per_cube %.2f "
                    + "total_cpu_ms_per_cube %.4f light_share %.2f",
                tag,
                light / Math.max(1, jobs),
                snap / Math.max(1, jobs),
                jobs / (double) n,
                (terrain + window + light + snap) / n,
                (light + snap) / Math.max(1e-9, terrain + window + light + snap)));
    }

    // ---- 3. мир: проверки коробки ----

    /** Кубы коробки в мире (запасной путь), свет досчитан */
    private void load(int x0, int y0, int z0, int x1, int y1, int z1) {
        for (int y = y0; y <= y1; y++) {
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    cw.provideCube(x, y, z);
                }
            }
        }
        cw.light.flush();
    }

    /** Проверки коробки: правило, эталон, пересчёт с нуля; {правило, эталон, пересчёт, клеток, небо 15, 1..14, блок} */
    private long[] verify(String name, int x0, int y0, int z0, int x1, int y1, int z1, boolean recompute) {
        cw.light.flush();
        long[] s = new long[7];
        int missing = 0;
        for (int y = y0; y <= y1; y++) {
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    if (cw.peekCube(x, y, z) == null) {
                        missing++;
                    }
                }
            }
        }
        if (missing > 0) {
            t.check(name + ": light box loaded", false, missing + " cubes missing");
            return s;
        }
        long t0 = System.nanoTime();
        Reference ref = new Reference(x0, y0, z0, x1, y1, z1);
        double refMs = (System.nanoTime() - t0) / 1e6;
        int ix0 = (x0 + 1) << 4, iy0 = (y0 + 1) << 4, iz0 = (z0 + 1) << 4;
        int ix1 = x1 << 4, iy1 = y1 << 4, iz1 = z1 << 4;
        for (int y = iy0; y < iy1; y++) {
            for (int z = iz0; z < iz1; z++) {
                for (int x = ix0; x < ix1; x++) {
                    int sky = w.getSavedLightValue(EnumSkyBlock.Sky, x, y, z);
                    int blk = w.getSavedLightValue(EnumSkyBlock.Block, x, y, z);
                    if (sky != rule(EnumSkyBlock.Sky, x, y, z) || blk != rule(EnumSkyBlock.Block, x, y, z)) {
                        s[0]++;
                    }
                    if (sky != ref.sky(x, y, z) || blk != ref.block(x, y, z)) {
                        if (s[1]++ == 0) {
                            t.info(
                                name + ": first difference with reference at "
                                    + x
                                    + ","
                                    + y
                                    + ","
                                    + z
                                    + ": sky "
                                    + sky
                                    + " vs "
                                    + ref.sky(x, y, z)
                                    + ", block "
                                    + blk
                                    + " vs "
                                    + ref.block(x, y, z));
                        }
                    }
                    s[3]++;
                    s[4] += sky == 15 ? 1 : 0;
                    s[5] += sky > 0 && sky < 15 ? 1 : 0;
                    s[6] += blk > 0 ? 1 : 0;
                }
            }
        }
        if (recompute) {
            // Свет «с нуля» по нынешнему миру — тот же, что получился конвейером и событиями
            for (int y = y0 + 1; y < y1; y++) {
                for (int z = z0 + 1; z < z1; z++) {
                    for (int x = x0 + 1; x < x1; x++) {
                        long before = signature(x, y, z);
                        cw.light.relight(cw.peekCube(x, y, z));
                        if (signature(x, y, z) != before) {
                            s[2]++;
                        }
                    }
                }
            }
        }
        t.check(name + ": light follows computeLightValue in every inner cell", s[0] == 0, s[0] + " of " + s[3]);
        t.check(name + ": light equals the reference flood fill of the whole box", s[1] == 0, s[1] + " of " + s[3]);
        if (recompute) {
            t.check(name + ": recomputing every inner cube from scratch changes nothing", s[2] == 0, s[2]);
        }
        t.info(
            String.format(
                Locale.ROOT,
                "%s: %d inner cells; sky 15: %d, sky 1..14: %d, block-lit: %d; reference %.0f ms",
                name,
                s[3],
                s[4],
                s[5],
                s[6],
                refMs));
        return s;
    }

    /** Хеш сохранённого света куба по клеткам */
    private long signature(int cx, int cy, int cz) {
        long h = 1469598103934665603L;
        for (int i = 0; i < 4096; i++) {
            int x = (cx << 4) + (i & 15), y = (cy << 4) + (i >> 8), z = (cz << 4) + (i >> 4 & 15);
            h = (h ^ w.getSavedLightValue(EnumSkyBlock.Sky, x, y, z)) * 1099511628211L;
            h = (h ^ w.getSavedLightValue(EnumSkyBlock.Block, x, y, z)) * 1099511628211L;
        }
        return h;
    }

    /** Значение клетки по правилу World.computeLightValue над сохранённым светом соседей */
    private int rule(EnumSkyBlock type, int x, int y, int z) {
        if (type == EnumSkyBlock.Sky && w.canBlockSeeTheSky(x, y, z)) {
            return 15;
        }
        Block b = w.getBlock(x, y, z);
        int emission = b.getLightValue(w, x, y, z);
        int own = type == EnumSkyBlock.Sky ? 0 : emission;
        int opacity = b.getLightOpacity(w, x, y, z);
        if (opacity >= 15 && emission > 0) {
            opacity = 1;
        }
        if (opacity < 1) {
            opacity = 1;
        }
        if (opacity >= 15) {
            return 0;
        }
        if (own >= 14) {
            return own;
        }
        int best = own;
        for (int[] d : DIRS) {
            best = Math.max(best, w.getSavedLightValue(type, x + d[0], y + d[1], z + d[2]) - opacity);
        }
        return best;
    }

    /** Эталон: наименьшая неподвижная точка правила по всей коробке; небо — выше верхнего непрозрачного */
    private final class Reference {

        final int bx, by, bz, nx, ny, nz;
        final byte[] sky, block;

        Reference(int x0, int y0, int z0, int x1, int y1, int z1) {
            bx = x0 << 4;
            by = y0 << 4;
            bz = z0 << 4;
            nx = (x1 - x0 + 1) << 4;
            ny = (y1 - y0 + 1) << 4;
            nz = (z1 - z0 + 1) << 4;
            int n = nx * ny * nz;
            byte[] eff = new byte[n], emit = new byte[n];
            boolean[] open = new boolean[n];
            for (int z = 0; z < nz; z++) {
                for (int x = 0; x < nx; x++) {
                    boolean o = w.canBlockSeeTheSky(bx + x, by + ny, bz + z);
                    for (int y = ny - 1; y >= 0; y--) {
                        int wx = bx + x, wy = by + y, wz = bz + z;
                        Block b = w.getBlock(wx, wy, wz);
                        int op = b.getLightOpacity(w, wx, wy, wz), em = b.getLightValue(w, wx, wy, wz);
                        if (op > 0) {
                            o = false;
                        }
                        int i = at(x, y, z);
                        open[i] = o;
                        int e = op >= 15 && em > 0 ? 1 : Math.max(1, Math.min(15, op));
                        eff[i] = (byte) e;
                        emit[i] = (byte) em;
                    }
                }
            }
            sky = solve(eff, emit, open, true);
            block = solve(eff, emit, open, false);
        }

        int at(int x, int y, int z) {
            return (y * nz + z) * nx + x;
        }

        int sky(int x, int y, int z) {
            return sky[at(x - bx, y - by, z - bz)];
        }

        int block(int x, int y, int z) {
            return block[at(x - bx, y - by, z - bz)];
        }

        /** Свипы вперёд и назад до неподвижной точки, с нуля (наименьшая) */
        private byte[] solve(byte[] eff, byte[] emit, boolean[] open, boolean skyPass) {
            int n = eff.length;
            byte[] v = new byte[n];
            boolean changed = true;
            int sweeps = 0;
            while (changed) {
                changed = false;
                sweeps++;
                for (int pass = 0; pass < 2; pass++) {
                    for (int k = 0; k < n; k++) {
                        int i = pass == 0 ? k : n - 1 - k;
                        int nv = value(i, eff, emit, open, skyPass, v);
                        if (nv != v[i]) {
                            v[i] = (byte) nv;
                            changed = true;
                        }
                    }
                }
                if (sweeps > 200) {
                    throw new IllegalStateException("light reference does not converge");
                }
            }
            return v;
        }

        private int value(int i, byte[] eff, byte[] emit, boolean[] open, boolean skyPass, byte[] v) {
            if (skyPass && open[i]) {
                return 15;
            }
            int e = eff[i];
            if (e >= 15) {
                return 0;
            }
            int own = skyPass ? 0 : emit[i];
            if (own >= 14) {
                return own;
            }
            int x = i % nx, z = i / nx % nz, y = i / (nx * nz);
            int best = own;
            if (x > 0) best = Math.max(best, v[i - 1] - e);
            if (x < nx - 1) best = Math.max(best, v[i + 1] - e);
            if (z > 0) best = Math.max(best, v[i - nx] - e);
            if (z < nz - 1) best = Math.max(best, v[i + nx] - e);
            if (y > 0) best = Math.max(best, v[i - nx * nz] - e);
            if (y < ny - 1) best = Math.max(best, v[i + nx * nz] - e);
            return best;
        }
    }

    // ---- 4. сценарии ----

    /** Поверхность «корней∞»: обрывы и навесы (свет неба вбок), крыша над освещённым и снос, долги выгруженного куба */
    private void surface() {
        int sx = 300, sz = 300;
        load(sx - 3, 60, sz - 3, sx + 3, 66, sz + 3);
        long[] s = verify("surface", sx - 3, 60, sz - 3, sx + 3, 66, sz + 3, true);
        t.check(
            "surface: sky light enters from above and spreads sideways under overhangs and cliffs",
            s[4] > 0 && s[5] > 0,
            "sky 15: " + s[4] + ", sky 1..14: " + s[5]);
        long before = boxSignature(sx - 2, 61, sz - 2, sx + 2, 65, sz + 2);

        // Крыша 9×9 над освещённым местом и снос
        int rx = (sx << 4) + 8, rz = (sz << 4) + 8, ry = (65 << 4) + 8;
        roof(rx, ry, rz, Blocks.stone);
        verify("roof built", sx - 3, 60, sz - 3, sx + 3, 66, sz + 3, false);
        int under = w.getSavedLightValue(EnumSkyBlock.Sky, rx, ry - 1, rz);
        t.check("roof: sky light under the roof centre drops below 15 (light from the sides)", under < 15, under);
        roof(rx, ry, rz, Blocks.air);
        verify("roof removed", sx - 3, 60, sz - 3, sx + 3, 66, sz + 3, false);
        t.check(
            "roof removed: light of the box is exactly as before the roof",
            boxSignature(sx - 2, 61, sz - 2, sx + 2, 65, sz + 2) == before,
            "differs");

        // Долги: куб выгружен, над ним строят крышу, куб загружается — пересвет по долгу
        CubicColumn col = cw.peekColumn(sx, sz);
        Cube c = col.get(63);
        long debts0 = cw.light.debtRelights, set0 = cw.light.debtsSet;
        boolean unloaded = cw.unloadCube(col, c, false);
        roof(rx, ry, rz, Blocks.stone);
        cw.light.flush();
        boolean debt = col.lightDebts.contains(63);
        cw.loadCube(sx, 63, sz);
        verify("debts: cube reloaded under a new roof", sx - 3, 60, sz - 3, sx + 3, 66, sz + 3, false);
        t.check(
            "debts: unloaded cube gets a debt and is relit on load",
            unloaded && debt && cw.light.debtRelights > debts0 && cw.light.debtsSet > set0,
            "unloaded " + unloaded
                + ", debt "
                + debt
                + ", debtRelights +"
                + (cw.light.debtRelights - debts0)
                + ", debtsSet +"
                + (cw.light.debtsSet - set0));
        roof(rx, ry, rz, Blocks.air);
        verify("debts: roof removed", sx - 3, 60, sz - 3, sx + 3, 66, sz + 3, false);
    }

    private void roof(int rx, int ry, int rz, Block b) {
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                w.setBlock(rx + dx, ry, rz + dz, b, 0, 3);
            }
        }
    }

    private long boxSignature(int x0, int y0, int z0, int x1, int y1, int z1) {
        long h = 17;
        for (int y = y0; y <= y1; y++) {
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    h = h * 31 + signature(x, y, z);
                }
            }
        }
        return h;
    }

    /** Глубокая пещера: неба нет, свет только от блоков */
    private void deep() {
        int dx = 600, dz = 300;
        load(dx - 2, -40, dz - 2, dx + 2, -36, dz + 2);
        long[] s = verify("deep cave (y -640..-561)", dx - 2, -40, dz - 2, dx + 2, -36, dz + 2, true);
        t.check("deep cave: no sky light under ungenerated ground (surface hint)", s[4] + s[5] == 0, s[4] + s[5]);
    }

    /** Факел на y = −5000: блочный свет 14 и спад, снос — темно */
    private void torch() {
        int cx = 600, cz = 600, y = -5000, cy = y >> 4;
        load(cx - 2, cy - 2, cz - 2, cx + 2, cy + 2, cz + 2);
        int x = (cx << 4) + 8, z = (cz << 4) + 8;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                for (int dy = 0; dy <= 3; dy++) {
                    w.setBlock(x + dx, y + dy, z + dz, Blocks.air, 0, 3);
                }
            }
        }
        w.setBlock(x, y - 1, z, Blocks.stone, 0, 3);
        boolean placed = w.setBlock(x, y, z, Blocks.torch, 5, 3);
        cw.light.flush();
        int at = w.getSavedLightValue(EnumSkyBlock.Block, x, y, z);
        int next = w.getSavedLightValue(EnumSkyBlock.Block, x + 1, y, z);
        int far = w.getSavedLightValue(EnumSkyBlock.Block, x + 3, y, z);
        t.check(
            "torch at y = -5000: block light 14 at the torch, 13 next to it, 11 three blocks away",
            placed && w.getBlock(x, y, z) == Blocks.torch && at == 14 && next == 13 && far == 11,
            "placed " + placed + ", light " + at + " / " + next + " / " + far);
        verify("torch at y = -5000", cx - 2, cy - 2, cz - 2, cx + 2, cy + 2, cz + 2, true);
        w.setBlock(x, y, z, Blocks.air, 0, 3);
        cw.light.flush();
        int after = w.getSavedLightValue(EnumSkyBlock.Block, x, y, z);
        verify("torch removed", cx - 2, cy - 2, cz - 2, cx + 2, cy + 2, cz + 2, false);
        t.check("torch removed: block light gone", after < 14, after);
    }

    /** Шахта в 300 блоков: открыта — небо 15 на дне; блок сверху — темно; снос — снова 15 */
    private void shaft() {
        int hx = 900, hz = 900;
        load(hx - 1, 44, hz - 1, hx + 1, 65, hz + 1);
        int x = (hx << 4) + 8, z = (hz << 4) + 8, top = 1023, bottom = top - 299;
        for (int y = top; y >= bottom; y--) {
            w.setBlock(x, y, z, Blocks.air, 0, 2);
        }
        cw.light.flush();
        int open = w.getSavedLightValue(EnumSkyBlock.Sky, x, bottom, z);
        verify("shaft 300 blocks open", hx - 1, 44, hz - 1, hx + 1, 65, hz + 1, true);
        w.setBlock(x, top, z, Blocks.stone, 0, 3);
        cw.light.flush();
        int closed = w.getSavedLightValue(EnumSkyBlock.Sky, x, bottom, z);
        verify("shaft 300 blocks closed by one block", hx - 1, 44, hz - 1, hx + 1, 65, hz + 1, false);
        w.setBlock(x, top, z, Blocks.air, 0, 3);
        cw.light.flush();
        int reopened = w.getSavedLightValue(EnumSkyBlock.Sky, x, bottom, z);
        verify("shaft 300 blocks reopened", hx - 1, 44, hz - 1, hx + 1, 65, hz + 1, false);
        t.check(
            "shaft: sky 15 at the bottom when open, less when closed by one block 300 above, 15 again after",
            open == 15 && closed < 15 && reopened == 15,
            open + " / " + closed + " / " + reopened);
    }

    /** Кубы выше всех загруженных появляются позже: под ними пересвет событием неба */
    private void lateCube(int lx, boolean noHints) {
        String tag = noHints ? "late cubes above, no surface hint" : "late cubes above";
        int lz = lx;
        long ev0 = cw.light.skyEvents, rel0 = cw.light.relights;
        load(lx - 3, 52, lz - 3, lx + 3, 58, lz + 3);
        long[] a = verify(tag + ": below only", lx - 3, 52, lz - 3, lx + 3, 58, lz + 3, true);
        load(lx - 3, 59, lz - 3, lx + 3, 65, lz + 3);
        long[] b = verify(tag + ": cubes above generated", lx - 3, 52, lz - 3, lx + 3, 65, lz + 3, true);
        t.info(
            String.format(
                Locale.ROOT,
                "%s: sky-lit cells in the lower box %d before, %d of the larger box after; sky events +%d, relights +%d",
                tag,
                a[4] + a[5],
                b[4] + b[5],
                cw.light.skyEvents - ev0,
                cw.light.relights - rel0));
        if (noHints) {
            t.check(
                tag + ": without a hint ungenerated ground counts as air (sky in caves until generated)",
                a[4] + a[5] > 0,
                a[4] + a[5]);
        } else {
            t.check(tag + ": with the hint the lower box is dark until the cubes above exist", a[4] + a[5] == 0, a[4]);
            t.check(tag + ": generating the cubes above produced sky events", cw.light.skyEvents > ev0, "none");
        }
    }

    /** Телепорт на −20 000: с подсказкой — без неба; без подсказки — небо в пещерах (ожидаемо по 5.4) */
    private void teleport(int px, boolean noHints) {
        int pz = px, cy = -20000 >> 4;
        String tag = "teleport to y = -20000" + (noHints ? ", no surface hint" : "");
        long t0 = System.nanoTime();
        load(px - 2, cy - 2, pz - 2, px + 2, cy + 2, pz + 2);
        double ms = (System.nanoTime() - t0) / 1e6;
        long[] s = verify(tag, px - 2, cy - 2, pz - 2, px + 2, cy + 2, pz + 2, false);
        t.info(String.format(Locale.ROOT, "%s: 125 cubes in %.0f ms, sky-lit cells %d", tag, ms, s[4] + s[5]));
        if (noHints) {
            t.check(tag + ": sky light in caves without generated ground above", s[4] > 0, s[4]);
        } else {
            t.check(tag + ": no sky light deep underground", s[4] + s[5] == 0, s[4] + s[5]);
        }
    }

    /** Полёт у верха «корней»: события неба и пересвет на ходу */
    private void flight() throws InterruptedException {
        cw.benchH = 8;
        cw.benchV = 8;
        int ticks = 20 * 20;
        double x0 = 600000, speed = 21.6 / 20;
        try {
            new CubicGenTests(t, server).segment(cw, "surface_light", x0, 1000, 0, speed, 0, 0, ticks / 20);
        } finally {
            cw.benchFocus = null;
            cw.benchH = 0;
            cw.benchV = 0;
        }
        t.info("cubic-light after the surface flight: " + cw.light.stats() + ", queue " + cw.light.queueSize());
        // Свет, который получился в полёте (конвейер и события неба), — по правилу и как эталон
        int cx = (int) Math.floor(x0 + speed * ticks) >> 4;
        verify("after the surface flight", cx - 3, 59, -3, cx + 3, 65, 3, true);
    }
}
