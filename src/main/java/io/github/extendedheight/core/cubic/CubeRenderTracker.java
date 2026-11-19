package io.github.extendedheight.core.cubic;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** Кубы, которые внешний рендерер (Angelica) держит секциями: пришёл сам куб и 26 соседей; без массивов на весь Y */
public final class CubeRenderTracker {

    /** Приёмник изменений набора секций */
    public interface Sink {

        /** Куб стал секцией рендера */
        void added(int cx, int cy, int cz);

        /** Секция куба снимается */
        void removed(int cx, int cy, int cz);

        /** Куб пришёл или ушёл: его копии у рендерера устарели */
        void changed(int cx, int cy, int cz);
    }

    /** Позиция куба */
    private static final class Pos {

        final int x, y, z;

        Pos(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Pos)) {
                return false;
            }
            Pos p = (Pos) o;
            return p.x == x && p.y == y && p.z == z;
        }

        @Override
        public int hashCode() {
            return (x * 31 + z) * 1_000_003 + y;
        }
    }

    private final ClientCubicWorld cw;
    /** Кубы, отданные рендереру секциями */
    private final HashSet<Pos> valid = new HashSet<>();
    /** Позиции, чью готовность надо пересчитать */
    private final HashSet<Pos> dirty = new HashSet<>();
    /** Кубы, которые пришли или ушли с прошлой выдачи */
    private final List<Pos> changed = new ArrayList<>();
    /** Без ожидания соседей (настройка Angelica useVanillaChunkTracking) */
    private boolean fast;

    // ---- счётчики ----
    public long added, removed;

    public CubeRenderTracker(ClientCubicWorld cw) {
        this.cw = cw;
        // Кубы, пришедшие до подключения (обычно их нет)
        for (CubicColumn col : cw.columns()) {
            for (Cube c : col.cubeList()) {
                mark(c.cx, c.cy, c.cz);
            }
        }
    }

    /** Куб пришёл */
    void cubeLoaded(int cx, int cy, int cz) {
        mark(cx, cy, cz);
    }

    /** Куб ушёл */
    void cubeUnloaded(int cx, int cy, int cz) {
        mark(cx, cy, cz);
    }

    private void mark(int cx, int cy, int cz) {
        changed.add(new Pos(cx, cy, cz));
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = -1; dy <= 1; dy++) {
                    dirty.add(new Pos(cx + dx, cy + dy, cz + dz));
                }
            }
        }
    }

    /** Раз в кадр: изменения набора секций в приёмник */
    public void drain(boolean fastMode, Sink sink) {
        if (fastMode != fast) {
            fast = fastMode;
            // Сменилось правило: пересчитать всё пришедшее и всё отданное
            dirty.addAll(valid);
            for (CubicColumn col : cw.columns()) {
                for (Cube c : col.cubeList()) {
                    dirty.add(new Pos(c.cx, c.cy, c.cz));
                }
            }
        }
        if (!changed.isEmpty()) {
            for (Pos p : changed) {
                sink.changed(p.x, p.y, p.z);
            }
            changed.clear();
        }
        if (dirty.isEmpty()) {
            return;
        }
        for (Pos p : dirty) {
            if (canRender(p.x, p.y, p.z)) {
                if (valid.add(p)) {
                    added++;
                    sink.added(p.x, p.y, p.z);
                }
            } else if (valid.remove(p)) {
                removed++;
                sink.removed(p.x, p.y, p.z);
            }
        }
        dirty.clear();
    }

    /** Новый менеджер секций рендерера: отдать все готовые кубы заново */
    public void addAll(Sink sink) {
        for (Pos p : valid) {
            sink.added(p.x, p.y, p.z);
        }
    }

    /** Куб уже отдан рендереру секцией */
    public boolean contains(int cx, int cy, int cz) {
        return valid.contains(new Pos(cx, cy, cz));
    }

    public int size() {
        return valid.size();
    }

    /** Куб пришёл, а без быстрого режима — и все 26 соседей (за пределом Y соседей нет) */
    private boolean canRender(int cx, int cy, int cz) {
        if (cw.peekCube(cx, cy, cz) == null) {
            return false;
        }
        if (fast) {
            return true;
        }
        int y0 = Math.max(cy - 1, cw.minCubeY), y1 = Math.min(cy + 1, cw.maxCubeYExcl - 1);
        for (int x = cx - 1; x <= cx + 1; x++) {
            for (int z = cz - 1; z <= cz + 1; z++) {
                CubicColumn col = cw.peekColumn(x, z);
                if (col == null) {
                    return false;
                }
                for (int y = y0; y <= y1; y++) {
                    if (col.get(y) == null) {
                        return false;
                    }
                }
            }
        }
        return true;
    }
}
