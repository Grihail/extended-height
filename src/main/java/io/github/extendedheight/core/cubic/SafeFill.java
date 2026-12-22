package io.github.extendedheight.core.cubic;

/** Заливка копированием, не циклом: C2 Java 8u51 падает на замене цикла заливки (OptimizeFill) */
public final class SafeFill {

    private SafeFill() {}

    public static void fill(byte[] a, byte v) {
        fill(a, 0, a.length, v);
    }

    public static void fill(byte[] a, int from, int to, byte v) {
        if (from >= to) {
            return;
        }
        a[from] = v;
        int n = to - from;
        for (int len = 1; len < n; len <<= 1) {
            System.arraycopy(a, from, a, from + len, Math.min(len, n - len));
        }
    }

    public static void fill(short[] a, short v) {
        int n = a.length;
        if (n == 0) {
            return;
        }
        a[0] = v;
        for (int len = 1; len < n; len <<= 1) {
            System.arraycopy(a, 0, a, len, Math.min(len, n - len));
        }
    }

    public static void fill(int[] a, int v) {
        int n = a.length;
        if (n == 0) {
            return;
        }
        a[0] = v;
        for (int len = 1; len < n; len <<= 1) {
            System.arraycopy(a, 0, a, len, Math.min(len, n - len));
        }
    }

    public static void fill(long[] a, long v) {
        int n = a.length;
        if (n == 0) {
            return;
        }
        a[0] = v;
        for (int len = 1; len < n; len <<= 1) {
            System.arraycopy(a, 0, a, len, Math.min(len, n - len));
        }
    }

    public static void fill(Object[] a, int from, int to, Object v) {
        if (from >= to) {
            return;
        }
        a[from] = v;
        int n = to - from;
        for (int len = 1; len < n; len <<= 1) {
            System.arraycopy(a, from, a, from + len, Math.min(len, n - len));
        }
    }

    public static void fill(Object[] a, Object v) {
        fill(a, 0, a.length, v);
    }
}
