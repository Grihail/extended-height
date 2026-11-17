package io.github.extendedheight.client;

/** Счётчики рендера клиента для стенда полёта */
public final class RenderStats {

    /** Сравнение со старым поведением: ванильная пересборка рендер-чанков (все ближние за кадр) */
    public static final boolean VANILLA_REBUILDS = Boolean.getBoolean("extendedheight.vanillaRebuilds");

    /** Сравнение со старым поведением: ванильное небо без тумана за окном рендера (и без отсечения в тумане) */
    public static final boolean VANILLA_SKY = Boolean.getBoolean("extendedheight.vanillaSky");

    /** Время в updateRenderers с запуска, нс (только расширенные миры) */
    public static long rebuildNanos;

    private RenderStats() {}
}
