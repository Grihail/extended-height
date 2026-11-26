package io.github.extendedheight.core;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import io.github.extendedheight.api.IBiomeAtProvider;
import io.github.extendedheight.api.IVoidEffectsProvider;

/** Провайдеры биома по точке и эффектов пустоты по id измерения; копия при записи — чтение без блокировок */
public final class DimProviders {

    private static volatile Map<Integer, IBiomeAtProvider> biomeAt = Collections.emptyMap();
    private static volatile Map<Integer, IVoidEffectsProvider> voidEffects = Collections.emptyMap();

    private DimProviders() {}

    /** Задать или снять (null) провайдер биома измерения */
    public static synchronized void setBiomeAt(int dimensionId, IBiomeAtProvider provider) {
        biomeAt = with(biomeAt, dimensionId, provider);
    }

    /** Задать или снять (null) провайдер эффектов пустоты измерения */
    public static synchronized void setVoidEffects(int dimensionId, IVoidEffectsProvider provider) {
        voidEffects = with(voidEffects, dimensionId, provider);
    }

    /** Провайдер биома, заданный по измерению, или null */
    public static IBiomeAtProvider biomeAt(int dimensionId) {
        Map<Integer, IBiomeAtProvider> m = biomeAt;
        return m.isEmpty() ? null : m.get(dimensionId);
    }

    /** Провайдер эффектов пустоты, заданный по измерению, или null */
    public static IVoidEffectsProvider voidEffects(int dimensionId) {
        Map<Integer, IVoidEffectsProvider> m = voidEffects;
        return m.isEmpty() ? null : m.get(dimensionId);
    }

    private static <T> Map<Integer, T> with(Map<Integer, T> old, int dimensionId, T value) {
        Map<Integer, T> m = new HashMap<>(old);
        if (value == null) {
            m.remove(dimensionId);
        } else {
            m.put(dimensionId, value);
        }
        return m.isEmpty() ? Collections.emptyMap() : m;
    }
}
