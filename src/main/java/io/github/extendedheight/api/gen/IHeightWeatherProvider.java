package io.github.extendedheight.api.gen;

import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;

/**
 * Осадки по точке, а не по биому. <b>Экспериментальное API</b> (кубический мир). Регистрируется через
 * {@link HeightWeather#register} или реализуется на {@code WorldProvider} (любое измерение) или {@code WorldType}
 * (измерение 0). Зовётся в главном потоке сервера на каждую клетку погоды — должен быть дешёвым.
 */
public interface IHeightWeatherProvider {

    /**
     * @param y     высота осадков столбика: первый y над блоком, который держит дождь
     * @param biome биом в этой точке ({@code ExtendedHeight.getBiome})
     * @return осадки в точке или null — как без провайдера (по биому)
     */
    HeightWeather.Precipitation getPrecipitation(World world, int x, int y, int z, BiomeGenBase biome);
}
