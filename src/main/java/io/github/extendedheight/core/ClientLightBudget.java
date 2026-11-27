package io.github.extendedheight.core;

import net.minecraft.world.World;

/**
 * Время клиента на исправление света в тик мира: проверки света чанка (enqueueRelightChecks) и пересчёт промежутков
 * (recheckGaps). Где свет сервера и клиента расходятся или вода меняет высоту столбцов, один вызов — большой BFS
 * (до 130 мс за столбец), и подряд они давали серию тяжёлых кадров. Здесь — бюджет с долгом: каждый тик добавляет
 * {@link #PER_TICK}, работа тратит своё время, и пока долг не погашен, работа ждёт; свет доделывается в следующих
 * тиках. Только главный поток клиента.
 */
public final class ClientLightBudget {

    private static final long PER_TICK = 3_000_000L;

    private static long tick = Long.MIN_VALUE;
    /** Сколько потрачено сверх выданного (наносекунды); выдача — {@link #PER_TICK} за тик */
    private static long spent;
    private static long started;

    private ClientLightBudget() {}

    /** Можно ли начать работу со светом в этом тике */
    public static boolean allowed(World world) {
        long t = world.getTotalWorldTime();
        if (t != tick) {
            long ticks = tick == Long.MIN_VALUE ? 1 : Math.max(1, Math.min(1000, t - tick));
            spent = Math.max(0, spent - ticks * PER_TICK);
            tick = t;
        }
        return spent < PER_TICK;
    }

    public static void begin() {
        started = System.nanoTime();
    }

    public static void end() {
        spent += System.nanoTime() - started;
    }
}
