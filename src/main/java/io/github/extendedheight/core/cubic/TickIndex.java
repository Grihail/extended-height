package io.github.extendedheight.core.cubic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import net.minecraft.world.NextTickListEntry;

/** C6: запланированные тики мира по кубам — сохранение и выгрузка куба без перебора всех тиков */
final class TickIndex {

    /** Список куба длиннее — чистка по очереди мира */
    private static final int COMPACT_AT = 256;

    private final Map<CubePos, ArrayList<NextTickListEntry>> byCube = new HashMap<>();
    private int size;
    // ---- счётчики ----
    long added, removed, compactions;

    private static CubePos keyOf(NextTickListEntry e) {
        return new CubePos(e.xCoord >> 4, e.yCoord >> 4, e.zCoord >> 4);
    }

    /** Тик встал в очередь мира */
    void add(NextTickListEntry e, TreeSet tree) {
        CubePos k = keyOf(e);
        ArrayList<NextTickListEntry> l = byCube.get(k);
        if (l == null) {
            l = new ArrayList<>(4);
            byCube.put(k, l);
        }
        l.add(e);
        size++;
        added++;
        if (l.size() >= COMPACT_AT && (l.size() & (l.size() - 1)) == 0) {
            // Чужие пути могли снять тики мимо индекса: чистка при каждом удвоении
            compact(k, l, tree, null);
        }
    }

    /** Тик снят с очереди мира (исполнен) */
    void remove(NextTickListEntry e) {
        CubePos k = keyOf(e);
        ArrayList<NextTickListEntry> l = byCube.get(k);
        if (l == null) {
            return;
        }
        for (int i = l.size() - 1; i >= 0; i--) {
            if (l.get(i) == e) {
                l.set(i, l.get(l.size() - 1));
                l.remove(l.size() - 1);
                size--;
                removed++;
                break;
            }
        }
        if (l.isEmpty()) {
            byCube.remove(k);
        }
    }

    /** Живые тики куба (сверка с очередями мира); remove — снять их и с мира */
    List<NextTickListEntry> take(int cx, int cy, int cz, TreeSet tree, Set hash, List thisTick, boolean remove) {
        CubePos k = new CubePos(cx, cy, cz);
        ArrayList<NextTickListEntry> l = byCube.get(k);
        if (l == null) {
            return null;
        }
        compact(k, l, tree, thisTick);
        if (l.isEmpty()) {
            return null;
        }
        List<NextTickListEntry> out = new ArrayList<>(l);
        if (remove) {
            for (NextTickListEntry e : out) {
                if (tree != null) {
                    tree.remove(e);
                }
                if (hash != null) {
                    hash.remove(e);
                }
                if (thisTick != null) {
                    thisTick.remove(e);
                }
            }
            size -= l.size();
            byCube.remove(k);
        }
        return out;
    }

    /** Есть ли у куба тики (без сверки) */
    boolean has(int cx, int cy, int cz) {
        return byCube.containsKey(new CubePos(cx, cy, cz));
    }

    /** Убрать тики, которых уже нет в очередях мира */
    private void compact(CubePos k, ArrayList<NextTickListEntry> l, TreeSet tree, List thisTick) {
        compactions++;
        Iterator<NextTickListEntry> it = l.iterator();
        while (it.hasNext()) {
            NextTickListEntry e = it.next();
            boolean live = tree != null && tree.contains(e) || thisTick != null && thisTick.contains(e);
            if (!live) {
                it.remove();
                size--;
            }
        }
        if (l.isEmpty()) {
            byCube.remove(k);
        }
    }

    int size() {
        return size;
    }

    int cubes() {
        return byCube.size();
    }

    void clear() {
        byCube.clear();
        size = 0;
    }
}
