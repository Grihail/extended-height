package io.github.extendedheight.core.cubic;

import java.util.ArrayList;
import java.util.List;

/** Разреженная таблица колонки «cy → загруженный куб»: открытая адресация, удаление сдвигом */
public final class CubeTable {

    private int[] keys = new int[32];
    private Cube[] values = new Cube[32];
    private int size;

    public int size() {
        return size;
    }

    public boolean isEmpty() {
        return size == 0;
    }

    private static int slot(int cy, int mask) {
        int h = cy * 0x9E3779B1;
        return (h ^ (h >>> 16)) & mask;
    }

    /** Куб или null; чужой поток читает без гарантий свежести */
    public Cube get(int cy) {
        Cube[] vals = values;
        int[] ks = keys;
        int mask = Math.min(vals.length, ks.length) - 1;
        // Не больше длины таблицы шагов: чужой поток не зациклится при одновременной правке
        for (int i = slot(cy, mask), n = 0; n <= mask; i = (i + 1) & mask, n++) {
            Cube c = vals[i];
            if (c == null) {
                return null;
            }
            if (ks[i] == cy) {
                return c;
            }
        }
        return null;
    }

    public void put(Cube cube) {
        if ((size + 1) * 2 > values.length) {
            grow();
        }
        insert(cube.cy, cube);
    }

    private void insert(int cy, Cube cube) {
        int mask = values.length - 1;
        int i = slot(cy, mask);
        while (values[i] != null) {
            if (keys[i] == cy) {
                values[i] = cube;
                return;
            }
            i = (i + 1) & mask;
        }
        keys[i] = cy;
        values[i] = cube;
        size++;
    }

    private void grow() {
        int[] oldKeys = keys;
        Cube[] oldValues = values;
        int[] newKeys = new int[oldKeys.length * 2];
        Cube[] newValues = new Cube[oldValues.length * 2];
        keys = newKeys;
        values = newValues;
        size = 0;
        for (int i = 0; i < oldValues.length; i++) {
            if (oldValues[i] != null) {
                insert(oldKeys[i], oldValues[i]);
            }
        }
    }

    /** Убирает куб; возвращает убранный или null */
    public Cube remove(int cy) {
        int mask = values.length - 1;
        int i = slot(cy, mask);
        while (values[i] != null) {
            if (keys[i] == cy) {
                Cube removed = values[i];
                shiftBack(i, mask);
                size--;
                return removed;
            }
            i = (i + 1) & mask;
        }
        return null;
    }

    /** Удаление без надгробий: следующие записи цепочки сдвигаются в дыру */
    private void shiftBack(int hole, int mask) {
        int i = hole;
        while (true) {
            i = (i + 1) & mask;
            if (values[i] == null) {
                values[hole] = null;
                return;
            }
            int home = slot(keys[i], mask);
            // Запись остаётся, если её дом лежит циклически в (hole, i]
            boolean stays = hole <= i ? hole < home && home <= i : hole < home || home <= i;
            if (!stays) {
                keys[hole] = keys[i];
                values[hole] = values[i];
                hole = i;
            }
        }
    }

    /** Снимок кубов в произвольном порядке */
    public List<Cube> list() {
        List<Cube> out = new ArrayList<>(size);
        for (Cube c : values) {
            if (c != null) {
                out.add(c);
            }
        }
        return out;
    }
}
