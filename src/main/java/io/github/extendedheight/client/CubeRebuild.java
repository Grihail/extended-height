package io.github.extendedheight.client;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import io.github.extendedheight.core.SectionBlocks;
import io.github.extendedheight.core.cubic.ClientCubicWorld;
import io.github.extendedheight.core.cubic.Cube;
import io.github.extendedheight.core.cubic.CubicHooks;

/** C6, клиент: пришедший куб не пересобирает дальних соседей; собранные без соседа чинятся вблизи камеры */
public final class CubeRebuild {

    /** Ближе стольких кубов (по каждой оси) от камеры сосед пересобирается сразу */
    private static final int NEAR = 2;
    /** Дальше стольких кубов за окном пометка забывается */
    private static final int FORGET = 4;

    /** Кубы, чей рендерер собран без какого-то соседа по грани */
    private static final Set<Long> STALE = new HashSet<>();
    private static int camX = Integer.MIN_VALUE, camY, camZ;

    // ---- счётчики стенда ----
    public static long arrivals, neighborMarks, skippedMarks, nearFixes, staleBuilds, emptySkips, airSkips, builds,
        buildNanos, scanNanos, queueSum;

    private CubeRebuild() {}

    private static long key(int cx, int cy, int cz) {
        return ((long) cx & 0x1FFFFF) << 42 | ((long) cy & 0x1FFFFF) << 21 | (long) cz & 0x1FFFFF;
    }

    private static int[] unkey(long k) {
        return new int[] { (int) (k << 1 >> 43), (int) (k << 22 >> 43), (int) (k << 43 >> 43) };
    }

    private static boolean near(int cx, int cy, int cz) {
        return Math.abs(cx - camX) <= NEAR && Math.abs(cy - camY) <= NEAR && Math.abs(cz - camZ) <= NEAR;
    }

    private static boolean allNeighbors(Object cubic, int cx, int cy, int cz) {
        for (int d = 0; d < 6; d++) {
            if (CubicHooks.clientCube(
                cubic,
                cx + (d == 0 ? 1 : d == 1 ? -1 : 0),
                cy + (d == 2 ? 1 : d == 3 ? -1 : 0),
                cz + (d == 4 ? 1 : d == 5 ? -1 : 0)) == 0) {
                return false;
            }
        }
        return true;
    }

    /** Рендерер куба собран: запомнить, если какого-то соседа не было */
    public static void onBuilt(Object cubic, int cx, int cy, int cz) {
        if (allNeighbors(cubic, cx, cy, cz)) {
            STALE.remove(key(cx, cy, cz));
        } else if (STALE.add(key(cx, cy, cz))) {
            staleBuilds++;
        }
    }

    /** Пришёл куб: пересобрать его; соседа — только если он собран без этого куба и рядом с камерой */
    public static void onArrived(World w, Object cubic, int cx, int cy, int cz) {
        arrivals++;
        int x = cx << 4, y = cy << 4, z = cz << 4;
        // Ваниль расширяет диапазон на блок: внутренний диапазон — ровно этот куб
        w.markBlockRangeForRenderUpdate(x + 1, y + 1, z + 1, x + 14, y + 14, z + 14);
        for (int d = 0; d < 6; d++) {
            int nx = cx + (d == 0 ? 1 : d == 1 ? -1 : 0);
            int ny = cy + (d == 2 ? 1 : d == 3 ? -1 : 0);
            int nz = cz + (d == 4 ? 1 : d == 5 ? -1 : 0);
            long k = key(nx, ny, nz);
            if (!STALE.contains(k)) {
                continue;
            }
            if (!near(nx, ny, nz)) {
                // Дальний сосед собран с «воздухом» на месте куба: дыр нет, починится, когда камера подойдёт
                skippedMarks++;
                continue;
            }
            neighborMarks++;
            STALE.remove(k);
            markInterior(w, nx, ny, nz);
        }
    }

    private static void markInterior(World w, int cx, int cy, int cz) {
        int x = cx << 4, y = cy << 4, z = cz << 4;
        w.markBlockRangeForRenderUpdate(x + 1, y + 1, z + 1, x + 14, y + 14, z + 14);
    }

    /** Кадр пересборки: камера сменила куб — ближние собранные без соседей пересобираются, дальние забываются */
    public static void onCamera(World w, Object cubic, int pcx, int pcy, int pcz, int h, int v) {
        if (pcx == camX && pcy == camY && pcz == camZ) {
            return;
        }
        camX = pcx;
        camY = pcy;
        camZ = pcz;
        if (STALE.isEmpty()) {
            return;
        }
        Iterator<Long> it = STALE.iterator();
        while (it.hasNext()) {
            int[] c = unkey(it.next());
            if (Math.abs(c[0] - pcx) > h + FORGET || Math.abs(c[2] - pcz) > h + FORGET
                || Math.abs(c[1] - pcy) > v + FORGET) {
                it.remove();
                continue;
            }
            if (near(c[0], c[1], c[2]) && allNeighbors(cubic, c[0], c[1], c[2])) {
                it.remove();
                nearFixes++;
                markInterior(w, c[0], c[1], c[2]);
            }
        }
    }

    /** Блок по id: 0 — не считался, 1 — непрозрачный обычный куб без тайла, 2 — иначе */
    private static byte[] plain = new byte[4096];

    private static boolean plain(int id) {
        byte[] t = plain;
        if (id >= t.length) {
            plain = t = Arrays.copyOf(t, Math.max(id + 1, t.length * 2));
        }
        byte p = t[id];
        if (p == 0) {
            Block b = Block.getBlockById(id);
            boolean yes = b != null && b != Blocks.air
                && b.isOpaqueCube()
                && b.renderAsNormalBlock()
                && b.getRenderType() == 0;
            for (int m = 0; yes && m < 16; m++) {
                yes = !b.hasTileEntity(m);
            }
            t[id] = p = (byte) (yes ? 1 : 2);
        }
        return p == 1;
    }

    private static int id(ExtendedBlockStorage ebs, byte[] lsb, NibbleArray msb, boolean wide, int i) {
        int id = lsb[i] & 255;
        if (msb != null) {
            if (wide) {
                return SectionBlocks.id(ebs, i);
            }
            id |= (i & 1) == 0 ? (msb.data[i >> 1] & 15) << 8 : (msb.data[i >> 1] >> 4 & 15) << 8;
        }
        return id;
    }

    /** Все блоки хранилища — непрозрачные обычные кубы */
    private static boolean allPlain(ExtendedBlockStorage ebs) {
        byte[] lsb = SectionBlocks.lsb(ebs);
        NibbleArray msb = SectionBlocks.msb(ebs);
        boolean wide = SectionBlocks.isWide(ebs);
        for (int i = 0; i < 4096; i++) {
            if (!plain(id(ebs, lsb, msb, wide, i))) {
                return false;
            }
        }
        return true;
    }

    /** Слой соседа у общей грани (ось, сторона) — весь непрозрачный */
    private static boolean facePlain(ExtendedBlockStorage ebs, int axis, int at) {
        if (ebs == null || ebs.isEmpty()) {
            return false;
        }
        byte[] lsb = SectionBlocks.lsb(ebs);
        NibbleArray msb = SectionBlocks.msb(ebs);
        boolean wide = SectionBlocks.isWide(ebs);
        for (int a = 0; a < 16; a++) {
            for (int b = 0; b < 16; b++) {
                // Индекс хранилища: y << 8 | z << 4 | x
                int i = axis == 0 ? a << 8 | b << 4 | at : axis == 1 ? at << 8 | a << 4 | b : a << 8 | at << 4 | b;
                if (!plain(id(ebs, lsb, msb, wide, i))) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Рендерер куба точно без геометрии: куб пустой или весь из непрозрачных обычных блоков под такими же гранями
     * соседей (ваниль собрала бы его пустым). 1 — пустой, 2 — геометрия может быть, 0 — не все соседи пришли
     */
    public static int noGeometry(Object cubic, int cx, int cy, int cz) {
        ClientCubicWorld cw = (ClientCubicWorld) cubic;
        Cube c = cw.peekCube(cx, cy, cz);
        if (c == null) {
            return 0;
        }
        ExtendedBlockStorage ebs = c.storage();
        if (ebs == null || ebs.isEmpty()) {
            airSkips++;
            return 1;
        }
        ExtendedBlockStorage[] n = new ExtendedBlockStorage[6];
        for (int d = 0; d < 6; d++) {
            Cube nc = cw.peekCube(
                cx + (d == 0 ? 1 : d == 1 ? -1 : 0),
                cy + (d == 2 ? 1 : d == 3 ? -1 : 0),
                cz + (d == 4 ? 1 : d == 5 ? -1 : 0));
            if (nc == null) {
                return 0;
            }
            n[d] = nc.storage();
        }
        if (!allPlain(ebs)) {
            return 2;
        }
        // Грань соседа: +x — его x = 0, -x — x = 15 и так же по y и z
        for (int d = 0; d < 6; d++) {
            if (!facePlain(n[d], d >> 1, (d & 1) == 0 ? 0 : 15)) {
                return 2;
            }
        }
        emptySkips++;
        return 1;
    }

    /** Новый мир: пометки сбрасываются */
    public static void reset() {
        STALE.clear();
        camX = Integer.MIN_VALUE;
    }

    public static int staleCount() {
        return STALE.size();
    }

    public static String stats() {
        return "arrivals " + arrivals
            + ", neighbor marks "
            + neighborMarks
            + ", skipped "
            + skippedMarks
            + ", near fixes "
            + nearFixes
            + ", stale builds "
            + staleBuilds
            + ", solid skips "
            + emptySkips
            + ", builds "
            + builds
            + String.format(
                java.util.Locale.ROOT,
                " (%.0f ms), scans %.0f ms, queue sum %d",
                buildNanos / 1e6,
                scanNanos / 1e6,
                queueSum)
            + ", air skips "
            + airSkips
            + ", stale "
            + STALE.size();
    }
}
