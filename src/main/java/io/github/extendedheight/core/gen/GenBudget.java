package io.github.extendedheight.core.gen;

import net.minecraft.server.MinecraftServer;

import io.github.extendedheight.api.HeightRange;
import io.github.extendedheight.core.EhConfig;

/** Пределы в колонках с учётом высоты мира и кучи: колонка высокого мира весит в разы больше */
public final class GenBudget {

    /** Доля кучи на каждый из запасов (подготовленные чанки, конвейер украшения) */
    private static final double HEAP_SHARE = 0.2;
    /** Байт на секцию: блоки, meta и два массива света */
    private static final long SECTION_BYTES = 10240;
    /** Меньше не ограничиваем: иначе генерация впереди игрока теряет смысл */
    private static final int MIN_COLUMNS = 64;

    /** Стенды задают пределы сами: без учёта кучи */
    public static volatile boolean uncapped;

    private GenBudget() {}

    /** Предел из конфига, урезанный до доли кучи для колонок этой высоты */
    public static int columns(int configured, HeightRange range) {
        if (uncapped) {
            return configured;
        }
        long perColumn = range.sectionCount() * SECTION_BYTES;
        long cap = (long) (Runtime.getRuntime()
            .maxMemory() * HEAP_SHARE) / perColumn;
        return (int) Math.max(MIN_COLUMNS, Math.min(configured, cap));
    }

    /** Сторона квадрата, который игроку нужен сразу: дальность сервера и кольцо */
    private static int viewSide() {
        MinecraftServer s = MinecraftServer.getServer();
        int view = s == null || s.getConfigurationManager() == null ? 10
            : s.getConfigurationManager()
                .getViewDistance();
        return 2 * view + 3;
    }

    /** Колонок в работе впереди игрока: четверть запаса, но не меньше видимого квадрата */
    public static int queue(HeightRange range) {
        int side = viewSide();
        return Math.max(columns(EhConfig.maxPreparedChunks, range) / 4, side * side);
    }

    /** Предел конвейера: не меньше рабочего набора очереди (свет n колонок держит рельеф (√n + 4)²) */
    public static int pipeline(HeightRange range) {
        if (uncapped) {
            return EhConfig.pipelineColumns;
        }
        int side = viewSide();
        return Math.max(columns(EhConfig.pipelineColumns, range), side * side + (side + 4) * (side + 4));
    }
}
