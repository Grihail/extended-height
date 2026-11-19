package io.github.extendedheight.core.gen;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;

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

    /** Доля старого поколения после сборки мусора, выше которой запасы генерации отпускаются */
    private static final double PRESSURE_SHARE = 0.7;
    /** Старое поколение кучи (там живут чанки); null — JVM его не показывает */
    private static final MemoryPoolMXBean OLD = oldGen();

    private GenBudget() {}

    private static MemoryPoolMXBean oldGen() {
        for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans()) {
            if (p.getType() == MemoryType.HEAP && p.isCollectionUsageThresholdSupported()
                && (p.getName()
                    .contains("Old")
                    || p.getName()
                        .contains("Tenured"))) {
                return p;
            }
        }
        return null;
    }

    /** Память на исходе: после последней сборки мусора старое поколение занято больше чем на 70 % */
    public static boolean pressure() {
        if (OLD == null || uncapped) {
            return false;
        }
        MemoryUsage u = OLD.getCollectionUsage();
        long max = OLD.getUsage()
            .getMax();
        return u != null && max > 0 && u.getUsed() > max * PRESSURE_SHARE;
    }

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

    /** Кубы (C3): предел конвейера в кубах — доля кучи по 10 КБ на куб, не меньше min */
    public static int cubes(int min) {
        long cap = (long) (Runtime.getRuntime()
            .maxMemory() * HEAP_SHARE) / SECTION_BYTES;
        return (int) Math.max(min, Math.min(Integer.MAX_VALUE, cap));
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
