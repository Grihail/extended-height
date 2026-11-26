package io.github.extendedheight.api.gen;

import io.github.extendedheight.api.IBiomeAtProvider;
import io.github.extendedheight.api.IVoidEffectsProvider;
import io.github.extendedheight.core.DimProviders;

/** Биом по точке и эффекты пустоты по id измерения; <b>экспериментальное API</b> (API 1.1), звать на обеих сторонах */
public final class DimensionProviders {

    private DimensionProviders() {}

    /** Биом по точке для измерения; важнее интерфейса на WorldProvider и WorldType */
    public static void registerBiomeAt(int dimensionId, IBiomeAtProvider provider) {
        if (provider == null) {
            throw new IllegalArgumentException("provider is null");
        }
        DimProviders.setBiomeAt(dimensionId, provider);
    }

    /** Снять провайдер биома, заданный через registerBiomeAt */
    public static void unregisterBiomeAt(int dimensionId) {
        DimProviders.setBiomeAt(dimensionId, null);
    }

    /** Эффекты пустоты для измерения; важнее интерфейса на WorldProvider и WorldType */
    public static void registerVoidEffects(int dimensionId, IVoidEffectsProvider provider) {
        if (provider == null) {
            throw new IllegalArgumentException("provider is null");
        }
        DimProviders.setVoidEffects(dimensionId, provider);
    }

    /** Снять провайдер эффектов пустоты, заданный через registerVoidEffects */
    public static void unregisterVoidEffects(int dimensionId) {
        DimProviders.setVoidEffects(dimensionId, null);
    }
}
