package io.github.extendedheight.client;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

import net.minecraft.world.World;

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
    public static long arrivals, neighborMarks, skippedMarks, nearFixes, staleBuilds;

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
            + ", stale "
            + STALE.size();
    }
}
