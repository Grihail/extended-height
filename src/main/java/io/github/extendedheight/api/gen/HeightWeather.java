package io.github.extendedheight.api.gen;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;

import io.github.extendedheight.api.ExtendedHeight;

/**
 * Погода по высоте. <b>Экспериментальное API</b> (кубический мир): серверная погода кубического мира (снег, лёд,
 * наполнение котлов, молнии) спрашивает {@link IHeightWeatherProvider}. Ванильные и фиксированные миры, клиентская
 * отрисовка дождя и {@code World.isRainingAt} провайдер не учитывают.
 */
public final class HeightWeather {

    /** Что выпадает в точке, когда в мире идёт дождь */
    public enum Precipitation {
        /** Ничего: ни снега, ни льда, ни наполнения котлов, ни молний */
        NONE,
        /** Дождь: котлы наполняются, молнии возможны; снега и льда нет */
        RAIN,
        /** Снег: снежный слой и лёд, как в холодном биоме; молний нет */
        SNOW
    }

    private static final Map<Integer, IHeightWeatherProvider> BY_DIM = new ConcurrentHashMap<>();

    private HeightWeather() {}

    /** Провайдер погоды измерения; важнее интерфейса на WorldProvider и WorldType */
    public static void register(int dimensionId, IHeightWeatherProvider provider) {
        if (provider == null) {
            throw new IllegalArgumentException("provider is null");
        }
        BY_DIM.put(dimensionId, provider);
    }

    /** Снять провайдер, заданный через register */
    public static void unregister(int dimensionId) {
        BY_DIM.remove(dimensionId);
    }

    /** Провайдер мира: регистрация по измерению, WorldProvider, WorldType (измерение 0); null — нет */
    public static IHeightWeatherProvider providerOf(World world) {
        IHeightWeatherProvider p = BY_DIM.isEmpty() ? null : BY_DIM.get(world.provider.dimensionId);
        if (p != null) {
            return p;
        }
        if (world.provider instanceof IHeightWeatherProvider) {
            return (IHeightWeatherProvider) world.provider;
        }
        if (world.provider.dimensionId == 0 && world.getWorldInfo()
            .getTerrainType() instanceof IHeightWeatherProvider) {
            return (IHeightWeatherProvider) world.getWorldInfo()
                .getTerrainType();
        }
        return null;
    }

    /** Ответ провайдера в точке; null — провайдера нет или он оставил ваниль */
    public static Precipitation provided(World world, int x, int y, int z, BiomeGenBase biome) {
        IHeightWeatherProvider p = providerOf(world);
        return p == null ? null : p.getPrecipitation(world, x, y, z, biome);
    }

    /** Осадки в точке, как у серверной погоды: провайдер, иначе по биому точки (холодно — снег, дождливый — дождь) */
    public static Precipitation at(World world, int x, int y, int z) {
        BiomeGenBase biome = ExtendedHeight.getBiome(world, x, y, z);
        Precipitation p = provided(world, x, y, z, biome);
        if (p != null) {
            return p;
        }
        if (biome.getFloatTemperature(x, y, z) <= 0.15F) {
            return Precipitation.SNOW;
        }
        return biome.canSpawnLightningBolt() ? Precipitation.RAIN : Precipitation.NONE;
    }
}
