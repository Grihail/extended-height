package io.github.extendedheight.core.cubic.gen;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import io.github.extendedheight.ExtendedHeightMod;
import io.github.extendedheight.api.gen.ICubicDecorator;
import io.github.extendedheight.api.gen.ICubicGenerator;

/** Реестр ICubicDecorator: отбор по миру, порядок по приоритету и id, сбои — в журнал раз на класс */
public final class CubeDecorators {

    private CubeDecorators() {}

    /** Декоратор в реестре; свойства прочитаны при регистрации */
    public static final class Entry {

        public final String id;
        final ICubicDecorator decorator;
        /** Добавка к сиду Random окна: от id, не 0 */
        final long salt;
        final int priority, minY, maxY;
        final boolean emptyWindows;

        Entry(String id, ICubicDecorator d) {
            this.id = id;
            this.decorator = d;
            this.salt = salt(id);
            this.priority = d.priority();
            this.minY = d.minY();
            this.maxY = d.maxY();
            this.emptyWindows = d.emptyWindows();
        }

        /** Середина окна wy (originY…originY + 15) задевает диапазон y */
        boolean covers(int wy) {
            long lo = ((long) wy << 4) + 8;
            return lo + 15 >= minY && lo <= maxY;
        }
    }

    public static final Entry[] NONE = new Entry[0];
    private static final List<Entry> ALL = new ArrayList<>();
    private static final Comparator<Entry> ORDER = Comparator.<Entry>comparingInt(e -> e.priority)
        .thenComparing(e -> e.id);
    /** Классы, чей сбой уже в журнале */
    private static final Set<String> LOGGED = ConcurrentHashMap.newKeySet();
    /** Сбоев в журнале (по одному на класс) */
    public static final AtomicLong failuresLogged = new AtomicLong();

    /** Регистрация; повтор id — ошибка */
    public static synchronized void register(String id, ICubicDecorator d) {
        if (id == null || id.isEmpty()) {
            throw new IllegalArgumentException("cubic decorator id is empty");
        }
        if (d == null) {
            throw new NullPointerException("cubic decorator " + id + " is null");
        }
        for (Entry e : ALL) {
            if (e.id.equals(id)) {
                throw new IllegalArgumentException("cubic decorator " + id + " is already registered");
            }
        }
        Entry e = new Entry(id, d);
        if (e.minY > e.maxY) {
            throw new IllegalArgumentException("cubic decorator " + id + ": minY " + e.minY + " > maxY " + e.maxY);
        }
        ALL.add(e);
        ExtendedHeightMod.LOG.info(
            "Cubic decorator {} registered ({}, y {}..{}, priority {}{})",
            id,
            d.getClass()
                .getName(),
            e.minY,
            e.maxY,
            e.priority,
            e.emptyWindows ? ", empty windows" : "");
    }

    /** Декораторы мира по порядку; главный поток, при создании конвейера */
    public static synchronized Entry[] resolve(int dimension, ICubicGenerator gen) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : ALL) {
            boolean ok;
            try {
                ok = e.decorator.appliesTo(dimension, gen);
            } catch (RuntimeException | LinkageError t) {
                failed(e, t);
                ok = false;
            }
            if (ok) {
                out.add(e);
            }
        }
        if (out.isEmpty()) {
            return NONE;
        }
        out.sort(ORDER);
        return out.toArray(new Entry[0]);
    }

    /** Сбой декоратора: в журнал один раз на класс */
    static void failed(Entry e, Throwable t) {
        String name = e.decorator.getClass()
            .getName();
        if (LOGGED.add(name)) {
            failuresLogged.incrementAndGet();
            StackTraceElement[] st = t.getStackTrace();
            ExtendedHeightMod.LOG.error(
                "Cubic decorator {} ({}) failed ({}) at {}; skipped, further failures only counted",
                e.id,
                name,
                t,
                st.length > 0 ? st[0] : "?");
        }
    }

    /** FNV-1a по id и перемешивание splitmix64; 0 занят генератором мира */
    static long salt(String id) {
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < id.length(); i++) {
            h = (h ^ id.charAt(i)) * 0x100000001b3L;
        }
        h = (h ^ h >>> 30) * 0xBF58476D1CE4E5B9L;
        h = (h ^ h >>> 27) * 0x94D049BB133111EBL;
        h ^= h >>> 31;
        return h == 0 ? 1 : h;
    }
}
