package io.github.extendedheight.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Счётчики рендера клиента для стенда полёта */
public final class RenderStats {

    /** Сравнение со старым поведением: ванильная пересборка рендер-чанков (все ближние за кадр) */
    public static final boolean VANILLA_REBUILDS = Boolean.getBoolean("extendedheight.vanillaRebuilds");

    /** Сравнение со старым поведением: ванильное небо без тумана за окном рендера (и без отсечения в тумане) */
    public static final boolean VANILLA_SKY = Boolean.getBoolean("extendedheight.vanillaSky");

    /**
     * Сравнение со старым поведением: ванильный цикл до срока кадра, видимые лишь в 2 раза ближе, без ожидания соседей
     */
    public static final boolean OLD_REBUILD = Boolean.getBoolean("extendedheight.oldRebuild");

    /** Замер: собственное время разделов профайлера клиента (без включения ванильного профайлера) */
    public static final boolean FRAME_PROFILE = Boolean.getBoolean("extendedheight.frameProfile");

    /** Время в updateRenderers с запуска, нс (только расширенные миры) */
    public static long rebuildNanos;
    /** Вызовов updateRenderers с запуска */
    public static long updateCalls;
    /** Пометки к пересборке: вызовы и новые грязные рендереры от прихода чанка (столбец) и от мелких изменений */
    public static long markColumn, markSmall, dirtyColumn, dirtySmall;
    /** Отложенных сборок (ждут соседний чанк) с запуска */
    public static long deferred;

    /** Стенд: кубический мир рисует секции по-ванильному (абсолютный Y во float) — снимок «до» */
    public static volatile boolean cubicVanillaClip;

    /** Стенд: считать дыры в кадре (видимые непустые рендер-чанки без собранной геометрии) */
    public static boolean trackHoles;
    /** Дыр в прошлой проверке видимости и расстояние до ближайшей, блоков (-1 — нет) */
    public static int holes;
    public static float nearestHole = -1;

    private RenderStats() {}

    // ---- профайлер разделов ----

    private static final int MAX_DEPTH = 64;
    private static final String[] stackPath = new String[MAX_DEPTH];
    private static final long[] stackStart = new long[MAX_DEPTH];
    private static final long[] stackChild = new long[MAX_DEPTH];
    private static int depth;
    /** Путь раздела -> {собственное время нс, вызовов} */
    private static final Map<String, long[]> sections = new HashMap<>();

    /** Начало раздела профайлера клиента */
    public static void sectionStart(String name) {
        if (depth >= MAX_DEPTH) {
            depth++;
            return;
        }
        stackPath[depth] = depth == 0 ? name : stackPath[depth - 1] + "." + name;
        stackStart[depth] = System.nanoTime();
        stackChild[depth] = 0;
        depth++;
    }

    /** Конец раздела профайлера клиента */
    public static void sectionEnd() {
        if (depth <= 0) {
            return;
        }
        depth--;
        if (depth >= MAX_DEPTH) {
            return;
        }
        long elapsed = System.nanoTime() - stackStart[depth];
        long[] t = sections.get(stackPath[depth]);
        if (t == null) {
            sections.put(stackPath[depth], t = new long[2]);
        }
        t[0] += elapsed - stackChild[depth];
        t[1]++;
        if (depth > 0) {
            stackChild[depth - 1] += elapsed;
        }
    }

    /** Сброс накопленного профиля */
    public static void profileReset() {
        sections.clear();
    }

    /** Разделы по убыванию собственного времени: «путь=мс на кадр» */
    public static String profileTop(int frames, int limit) {
        List<Map.Entry<String, long[]>> list = new ArrayList<>(sections.entrySet());
        list.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
        StringBuilder sb = new StringBuilder();
        double total = 0;
        for (Map.Entry<String, long[]> e : list) {
            total += e.getValue()[0];
        }
        sb.append(String.format(java.util.Locale.ROOT, "sum=%.3f", total / 1e6 / Math.max(1, frames)));
        for (int i = 0; i < Math.min(limit, list.size()); i++) {
            Map.Entry<String, long[]> e = list.get(i);
            sb.append(' ')
                .append(e.getKey())
                .append('=')
                .append(String.format(java.util.Locale.ROOT, "%.3f", e.getValue()[0] / 1e6 / Math.max(1, frames)));
        }
        return sb.toString();
    }
}
