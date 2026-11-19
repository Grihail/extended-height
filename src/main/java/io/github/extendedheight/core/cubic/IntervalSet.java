package io.github.extendedheight.core.cubic;

import java.util.Arrays;

/** Множество cy колонки отрезками [lo, hi] по возрастанию, без пересечений и стыков */
public final class IntervalSet {

    /** Пары lo, hi */
    private int[] a = new int[0];

    public boolean isEmpty() {
        return a.length == 0;
    }

    public int intervals() {
        return a.length / 2;
    }

    /** Номер отрезка с v или -(место вставки) - 1 */
    private int find(int v) {
        int lo = 0, hi = a.length / 2 - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (a[mid * 2 + 1] < v) {
                lo = mid + 1;
            } else if (a[mid * 2] > v) {
                hi = mid - 1;
            } else {
                return mid;
            }
        }
        return -lo - 1;
    }

    public boolean contains(int v) {
        return find(v) >= 0;
    }

    /** Добавить [lo, hi]; true — множество изменилось */
    public boolean add(int lo, int hi) {
        if (lo > hi) {
            return false;
        }
        int n = a.length / 2;
        // Первый отрезок, который не левее lo - 1, и первый правее hi + 1
        int i = 0;
        while (i < n && (long) a[i * 2 + 1] < (long) lo - 1) {
            i++;
        }
        int j = i;
        while (j < n && (long) a[j * 2] <= (long) hi + 1) {
            j++;
        }
        if (j - i == 1 && a[i * 2] <= lo && a[i * 2 + 1] >= hi) {
            return false;
        }
        int nlo = lo, nhi = hi;
        if (j > i) {
            nlo = Math.min(lo, a[i * 2]);
            nhi = Math.max(hi, a[(j - 1) * 2 + 1]);
        }
        int[] b = new int[(n - (j - i) + 1) * 2];
        System.arraycopy(a, 0, b, 0, i * 2);
        b[i * 2] = nlo;
        b[i * 2 + 1] = nhi;
        System.arraycopy(a, j * 2, b, i * 2 + 2, (n - j) * 2);
        a = b;
        return true;
    }

    /** Убрать v; true — было */
    public boolean remove(int v) {
        int i = find(v);
        if (i < 0) {
            return false;
        }
        int lo = a[i * 2], hi = a[i * 2 + 1];
        int n = a.length / 2;
        if (lo == hi) {
            int[] b = new int[(n - 1) * 2];
            System.arraycopy(a, 0, b, 0, i * 2);
            System.arraycopy(a, i * 2 + 2, b, i * 2, (n - i - 1) * 2);
            a = b;
        } else if (v == lo) {
            a[i * 2] = lo + 1;
        } else if (v == hi) {
            a[i * 2 + 1] = hi - 1;
        } else {
            int[] b = new int[(n + 1) * 2];
            System.arraycopy(a, 0, b, 0, i * 2);
            b[i * 2] = lo;
            b[i * 2 + 1] = v - 1;
            b[i * 2 + 2] = v + 1;
            b[i * 2 + 3] = hi;
            System.arraycopy(a, i * 2 + 2, b, i * 2 + 4, (n - i - 1) * 2);
            a = b;
        }
        return true;
    }

    /** Наибольшее значение не больше v, которого нет в множестве */
    public int highestMissingAtOrBelow(int v) {
        int i = find(v);
        return i < 0 ? v : a[i * 2] - 1;
    }

    /** Добавить пересечение other с [lo, hi]; true — множество изменилось */
    public boolean addIntersection(IntervalSet other, int lo, int hi) {
        boolean changed = false;
        int[] o = other.a;
        for (int i = 0; i < o.length; i += 2) {
            int l = Math.max(lo, o[i]), h = Math.min(hi, o[i + 1]);
            if (l <= h) {
                changed |= add(l, h);
            }
        }
        return changed;
    }

    public int[] toArray() {
        return a.clone();
    }

    /** Из пар lo, hi (порядок и слияние восстанавливаются) */
    public static IntervalSet of(int[] pairs) {
        IntervalSet s = new IntervalSet();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            s.add(pairs[i], pairs[i + 1]);
        }
        return s;
    }

    @Override
    public String toString() {
        return Arrays.toString(a);
    }
}
